package net.coolhome.companion;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads a QR code (Model 2, versions 1 to {@link QrCode#MAX_VERSION}) from an 8-bit luminance
 * image. No Android dependencies, so it runs in the offline tests.
 *
 * <p>Pipeline: hybrid local-threshold binarizer, finder-pattern scan (1:1:3:1:1 with vertical,
 * horizontal and diagonal cross-checks), version from module size, alignment-pattern search for
 * version 2 and up, perspective transform and grid sampling, format/version information with
 * Hamming tolerance, unmasking, de-interleaving, Reed–Solomon error correction
 * (Berlekamp–Massey, Chien, Forney) and numeric / alphanumeric / byte / kanji / ECI segments.
 * Inverted (light-on-dark) and mirrored symbols are tried too.
 */
public final class QrDecoder {
  private QrDecoder() {}

  /** The decoded text, or null when no readable QR code was found. */
  public static String decode(byte[] luminance, int width, int height) {
    return decode(luminance, width, height, false);
  }

  /** {@code tryHarder} scans every row (slower; for still photos). */
  public static String decode(byte[] luminance, int width, int height, boolean tryHarder) {
    if (luminance == null || width <= 0 || height <= 0 || luminance.length < width * height) return null;
    String r = detectAndDecode(binarize(luminance, width, height), tryHarder);
    if (r != null) return r;
    // Sensor noise breaks the 1:1:3:1:1 runs at small module sizes; a 3x3 mean restores them.
    byte[] smooth = smooth(luminance, width, height);
    r = detectAndDecode(binarize(smooth, width, height), tryHarder);
    if (r != null) return r;
    // Light-on-dark: invert the luminance (not the bits), so the binarizer still treats flat areas as background.
    for (byte[] src : new byte[][] {luminance, smooth}) {
      byte[] inv = new byte[width * height];
      for (int i = 0; i < inv.length; i++) inv[i] = (byte) (255 - (src[i] & 0xFF));
      r = detectAndDecode(binarize(inv, width, height), tryHarder);
      if (r != null) return r;
    }
    return null;
  }

  static byte[] smooth(byte[] lum, int w, int h) {
    byte[] out = new byte[w * h];
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        int s = 0, c = 0;
        for (int dy = -1; dy <= 1; dy++) {
          int yy = y + dy;
          if (yy < 0 || yy >= h) continue;
          for (int dx = -1; dx <= 1; dx++) {
            int xx = x + dx;
            if (xx < 0 || xx >= w) continue;
            s += lum[yy * w + xx] & 0xFF;
            c++;
          }
        }
        out[y * w + x] = (byte) (s / c);
      }
    return out;
  }

  // ================================================================ bit matrix

  static final class Bits {
    final int width, height;
    final boolean[] b;

    Bits(int width, int height) {
      this.width = width;
      this.height = height;
      b = new boolean[width * height];
    }

    boolean get(int x, int y) {
      return b[y * width + x];
    }

    void set(int x, int y, boolean v) {
      b[y * width + x] = v;
    }

    void invert() {
      for (int i = 0; i < b.length; i++) b[i] = !b[i];
    }

    Bits transpose() {
      Bits t = new Bits(height, width);
      for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) t.set(y, x, get(x, y));
      return t;
    }
  }

  // ================================================================ binarizer

  private static int cap(int v, int min, int max) {
    return v < min ? min : v > max ? max : v;
  }

  /** Local thresholds over 8x8 blocks averaged across 5x5 neighbourhoods; Otsu for tiny images. */
  static Bits binarize(byte[] lum, int w, int h) {
    Bits m = new Bits(w, h);
    if (w < 40 || h < 40) {
      int t = otsu(lum, w * h);
      for (int i = 0; i < w * h; i++) m.b[i] = (lum[i] & 0xFF) <= t;
      return m;
    }
    int subW = (w + 7) >> 3, subH = (h + 7) >> 3;
    int[][] bp = new int[subH][subW];
    for (int y = 0; y < subH; y++) {
      int yo = Math.min(y << 3, h - 8);
      for (int x = 0; x < subW; x++) {
        int xo = Math.min(x << 3, w - 8);
        int sum = 0, min = 255, max = 0;
        for (int yy = 0; yy < 8; yy++) {
          int row = (yo + yy) * w + xo;
          for (int xx = 0; xx < 8; xx++) {
            int p = lum[row + xx] & 0xFF;
            sum += p;
            if (p < min) min = p;
            if (p > max) max = p;
          }
        }
        int avg = sum >> 6;
        if (max - min <= 24) {
          avg = min / 2;
          if (y > 0 && x > 0) {
            int nb = (bp[y - 1][x] + 2 * bp[y][x - 1] + bp[y - 1][x - 1]) / 4;
            if (min < nb) avg = nb;
          }
        }
        bp[y][x] = avg;
      }
    }
    for (int y = 0; y < subH; y++) {
      int yo = Math.min(y << 3, h - 8);
      int top = cap(y, 2, subH - 3);
      for (int x = 0; x < subW; x++) {
        int xo = Math.min(x << 3, w - 8);
        int left = cap(x, 2, subW - 3);
        int sum = 0;
        for (int z = -2; z <= 2; z++) {
          int[] r = bp[cap(top + z, 0, subH - 1)];
          for (int k = -2; k <= 2; k++) sum += r[cap(left + k, 0, subW - 1)];
        }
        int t = sum / 25;
        for (int yy = 0; yy < 8; yy++) {
          int row = (yo + yy) * w + xo;
          for (int xx = 0; xx < 8; xx++) if ((lum[row + xx] & 0xFF) <= t) m.b[row + xx] = true;
        }
      }
    }
    return m;
  }

  private static int otsu(byte[] lum, int n) {
    int[] hist = new int[256];
    for (int i = 0; i < n; i++) hist[lum[i] & 0xFF]++;
    long total = 0;
    for (int i = 0; i < 256; i++) total += (long) i * hist[i];
    long sumB = 0;
    int wB = 0, best = 127;
    double max = -1;
    for (int t = 0; t < 256; t++) {
      wB += hist[t];
      if (wB == 0) continue;
      int wF = n - wB;
      if (wF == 0) break;
      sumB += (long) t * hist[t];
      double mB = (double) sumB / wB, mF = (double) (total - sumB) / wF;
      double between = (double) wB * wF * (mB - mF) * (mB - mF);
      if (between > max) {
        max = between;
        best = t;
      }
    }
    return best;
  }

  // ================================================================ finder patterns

  static final class Pattern {
    final float x, y, size;
    final int count;

    Pattern(float x, float y, float size, int count) {
      this.x = x;
      this.y = y;
      this.size = size;
      this.count = count;
    }

    boolean aboutEquals(float moduleSize, float i, float j) {
      if (Math.abs(i - y) <= moduleSize && Math.abs(j - x) <= moduleSize) {
        float d = Math.abs(moduleSize - size);
        return d <= 1f || d <= size;
      }
      return false;
    }

    Pattern combine(float i, float j, float newSize) {
      int c = count + 1;
      return new Pattern((count * x + j) / c, (count * y + i) / c, (count * size + newSize) / c, c);
    }
  }

  private static boolean foundPatternCross(int[] s) {
    return foundPatternCross(s, 0.5f);
  }

  /** {@code tol}: allowed deviation per run, in modules (0.5 strict; looser for blurred frames). */
  private static boolean foundPatternCross(int[] s, float tol) {
    int total = 0;
    for (int c : s) {
      if (c == 0) return false;
      total += c;
    }
    if (total < 7) return false;
    float m = total / 7f, v = m * tol;
    return Math.abs(m - s[0]) < v && Math.abs(m - s[1]) < v && Math.abs(3f * m - s[2]) < 3 * v && Math.abs(m - s[3]) < v && Math.abs(m - s[4]) < v;
  }

  private static boolean foundPatternDiagonal(int[] s) {
    int total = 0;
    for (int c : s) {
      if (c == 0) return false;
      total += c;
    }
    if (total < 7) return false;
    float m = total / 7f, v = m / 1.333f;
    return Math.abs(m - s[0]) < v && Math.abs(m - s[1]) < v && Math.abs(3f * m - s[2]) < 3 * v && Math.abs(m - s[3]) < v && Math.abs(m - s[4]) < v;
  }

  private static float centerFromEnd(int[] s, int end) {
    return (end - s[4] - s[3]) - s[2] / 2f;
  }

  static final class FinderScan {
    final Bits img;
    final List<Pattern> centers = new ArrayList<>();
    float tol = 0.5f;

    FinderScan(Bits img) {
      this.img = img;
    }

    void scan(int iSkip) {
      int maxI = img.height, maxJ = img.width;
      int[] s = new int[5];
      for (int i = iSkip - 1; i < maxI; i += iSkip) {
        java.util.Arrays.fill(s, 0);
        int state = 0;
        for (int j = 0; j < maxJ; j++) {
          if (img.get(j, i)) {
            if ((state & 1) == 1) state++;
            s[state]++;
          } else if ((state & 1) == 0) {
            if (state == 4) {
              if (foundPatternCross(s, tol) && handle(s, i, j)) {
                java.util.Arrays.fill(s, 0);
                state = 0;
              } else {
                s[0] = s[2];
                s[1] = s[3];
                s[2] = s[4];
                s[3] = 1;
                s[4] = 0;
                state = 3;
              }
            } else s[++state]++;
          } else s[state]++;
        }
        if (foundPatternCross(s, tol)) handle(s, i, maxJ);
      }
    }

    private boolean handle(int[] s, int i, int j) {
      int total = s[0] + s[1] + s[2] + s[3] + s[4];
      float cj = centerFromEnd(s, j);
      float ci = crossCheckVertical(i, (int) cj, s[2], total);
      if (Float.isNaN(ci)) return false;
      cj = crossCheckHorizontal((int) cj, (int) ci, s[2], total);
      if (Float.isNaN(cj) || !crossCheckDiagonal((int) ci, (int) cj)) return false;
      float size = total / 7f;
      for (int k = 0; k < centers.size(); k++) {
        Pattern p = centers.get(k);
        if (p.aboutEquals(size, ci, cj)) {
          centers.set(k, p.combine(ci, cj, size));
          return true;
        }
      }
      centers.add(new Pattern(cj, ci, size, 1));
      return true;
    }

    private float crossCheckVertical(int startI, int cj, int maxCount, int originalTotal) {
      int maxI = img.height;
      int[] s = new int[5];
      int i = startI;
      while (i >= 0 && img.get(cj, i)) { s[2]++; i--; }
      if (i < 0) return Float.NaN;
      while (i >= 0 && !img.get(cj, i) && s[1] <= maxCount) { s[1]++; i--; }
      if (i < 0 || s[1] > maxCount) return Float.NaN;
      while (i >= 0 && img.get(cj, i) && s[0] <= maxCount) { s[0]++; i--; }
      if (s[0] > maxCount) return Float.NaN;
      i = startI + 1;
      while (i < maxI && img.get(cj, i)) { s[2]++; i++; }
      if (i == maxI) return Float.NaN;
      while (i < maxI && !img.get(cj, i) && s[3] < maxCount) { s[3]++; i++; }
      if (i == maxI || s[3] >= maxCount) return Float.NaN;
      while (i < maxI && img.get(cj, i) && s[4] < maxCount) { s[4]++; i++; }
      if (s[4] >= maxCount) return Float.NaN;
      int total = s[0] + s[1] + s[2] + s[3] + s[4];
      if (5 * Math.abs(total - originalTotal) >= 2 * originalTotal) return Float.NaN;
      return foundPatternCross(s, tol) ? centerFromEnd(s, i) : Float.NaN;
    }

    private float crossCheckHorizontal(int startJ, int ci, int maxCount, int originalTotal) {
      int maxJ = img.width;
      int[] s = new int[5];
      int j = startJ;
      while (j >= 0 && img.get(j, ci)) { s[2]++; j--; }
      if (j < 0) return Float.NaN;
      while (j >= 0 && !img.get(j, ci) && s[1] <= maxCount) { s[1]++; j--; }
      if (j < 0 || s[1] > maxCount) return Float.NaN;
      while (j >= 0 && img.get(j, ci) && s[0] <= maxCount) { s[0]++; j--; }
      if (s[0] > maxCount) return Float.NaN;
      j = startJ + 1;
      while (j < maxJ && img.get(j, ci)) { s[2]++; j++; }
      if (j == maxJ) return Float.NaN;
      while (j < maxJ && !img.get(j, ci) && s[3] < maxCount) { s[3]++; j++; }
      if (j == maxJ || s[3] >= maxCount) return Float.NaN;
      while (j < maxJ && img.get(j, ci) && s[4] < maxCount) { s[4]++; j++; }
      if (s[4] >= maxCount) return Float.NaN;
      int total = s[0] + s[1] + s[2] + s[3] + s[4];
      if (5 * Math.abs(total - originalTotal) >= originalTotal) return Float.NaN;
      return foundPatternCross(s, tol) ? centerFromEnd(s, j) : Float.NaN;
    }

    private boolean crossCheckDiagonal(int ci, int cj) {
      int[] s = new int[5];
      int i = 0;
      while (ci >= i && cj >= i && img.get(cj - i, ci - i)) { s[2]++; i++; }
      if (s[2] == 0) return false;
      while (ci >= i && cj >= i && !img.get(cj - i, ci - i)) { s[1]++; i++; }
      if (s[1] == 0) return false;
      while (ci >= i && cj >= i && img.get(cj - i, ci - i)) { s[0]++; i++; }
      if (s[0] == 0) return false;
      int maxI = img.height, maxJ = img.width;
      i = 1;
      while (ci + i < maxI && cj + i < maxJ && img.get(cj + i, ci + i)) { s[2]++; i++; }
      while (ci + i < maxI && cj + i < maxJ && !img.get(cj + i, ci + i)) { s[3]++; i++; }
      if (s[3] == 0) return false;
      while (ci + i < maxI && cj + i < maxJ && img.get(cj + i, ci + i)) { s[4]++; i++; }
      if (s[4] == 0) return false;
      return foundPatternDiagonal(s);
    }
  }

  private static float dist2(Pattern a, Pattern b) {
    float dx = a.x - b.x, dy = a.y - b.y;
    return dx * dx + dy * dy;
  }

  /** Candidate (bottomLeft, topLeft, topRight) triples, best first. */
  static List<Pattern[]> triples(List<Pattern> all) {
    List<Pattern> c = new ArrayList<>(all);
    c.sort((a, b) -> b.count - a.count);
    if (c.size() > 12) c = c.subList(0, 12);
    List<Object[]> scored = new ArrayList<>();
    for (int a = 0; a < c.size(); a++)
      for (int b = a + 1; b < c.size(); b++)
        for (int d = b + 1; d < c.size(); d++) {
          Pattern p = c.get(a), q = c.get(b), r = c.get(d);
          float min = Math.min(p.size, Math.min(q.size, r.size)), max = Math.max(p.size, Math.max(q.size, r.size));
          if (max > min * 1.6f) continue;
          float[] e = {dist2(p, q), dist2(q, r), dist2(p, r)};
          java.util.Arrays.sort(e);
          if (e[0] <= 0) continue;
          double score = Math.abs(e[2] - (e[0] + e[1])) / e[2] + Math.abs(e[1] - e[0]) / e[1];
          if (score > 0.8) continue;
          float avg = (p.size + q.size + r.size) / 3f;
          double modules = Math.sqrt(e[0]) / avg + 7;
          if (modules < 15 || modules > 4 * QrCode.MAX_VERSION + 17 + 12) continue;
          int counts = p.count + q.count + r.count;
          scored.add(new Object[] {score - Math.min(counts, 12) * 0.01, order(p, q, r)});
        }
    scored.sort((x, y) -> Double.compare((Double) x[0], (Double) y[0]));
    List<Pattern[]> out = new ArrayList<>();
    for (Object[] o : scored) {
      out.add((Pattern[]) o[1]);
      if (out.size() == 5) break;
    }
    return out;
  }

  /** Top-left is opposite the longest side; the cross product puts bottom-left and top-right in place. */
  static Pattern[] order(Pattern p0, Pattern p1, Pattern p2) {
    float d01 = dist2(p0, p1), d12 = dist2(p1, p2), d02 = dist2(p0, p2);
    Pattern a, b, c;
    if (d12 >= d01 && d12 >= d02) { b = p0; a = p1; c = p2; }
    else if (d02 >= d12 && d02 >= d01) { b = p1; a = p0; c = p2; }
    else { b = p2; a = p0; c = p1; }
    float cross = (c.x - b.x) * (a.y - b.y) - (c.y - b.y) * (a.x - b.x);
    if (cross < 0) { Pattern t = a; a = c; c = t; }
    return new Pattern[] {a, b, c};
  }

  // ================================================================ detector

  private static String detectAndDecode(Bits img, boolean tryHarder) {
    FinderScan f = new FinderScan(img);
    int skip = tryHarder ? 1 : Math.max(2, (3 * img.height) / (4 * 97));
    f.scan(skip);
    String r = decodeCenters(img, f.centers);
    if (r == null && !tryHarder && skip > 1) {
      FinderScan g = new FinderScan(img);
      g.scan(1);
      r = decodeCenters(img, g.centers);
    }
    if (r == null) {
      // Blur thins the one-module rings; accept rougher ratios (the geometry and RS checks still apply).
      FinderScan g = new FinderScan(img);
      g.tol = 0.8f;
      g.scan(1);
      r = decodeCenters(img, g.centers);
    }
    return r;
  }

  private static String decodeCenters(Bits img, List<Pattern> centers) {
    if (centers.size() < 3) return null;
    for (Pattern[] t : triples(centers)) {
      String r = decodeTriple(img, t[1], t[2], t[0]);
      if (r != null) return r;
    }
    return null;
  }

  private static float sizeOfBlackWhiteBlackRun(Bits img, int fromX, int fromY, int toX, int toY) {
    boolean steep = Math.abs(toY - fromY) > Math.abs(toX - fromX);
    if (steep) {
      int t = fromX; fromX = fromY; fromY = t;
      t = toX; toX = toY; toY = t;
    }
    int dx = Math.abs(toX - fromX), dy = Math.abs(toY - fromY);
    int error = -dx / 2;
    int xstep = fromX < toX ? 1 : -1, ystep = fromY < toY ? 1 : -1;
    int state = 0;
    int xLimit = toX + xstep;
    for (int x = fromX, y = fromY; x != xLimit; x += xstep) {
      int rx = steep ? y : x, ry = steep ? x : y;
      if (rx < 0 || ry < 0 || rx >= img.width || ry >= img.height) break;
      if ((state == 1) == img.get(rx, ry)) {
        if (state == 2) return (float) Math.hypot(x - fromX, y - fromY);
        state++;
      }
      error += dy;
      if (error > 0) {
        if (y == toY) break;
        y += ystep;
        error -= dx;
      }
    }
    if (state == 2) return (float) Math.hypot(toX + xstep - fromX, toY - fromY);
    return Float.NaN;
  }

  private static float sizeOfBlackWhiteBlackRunBothWays(Bits img, int fromX, int fromY, int toX, int toY) {
    float result = sizeOfBlackWhiteBlackRun(img, fromX, fromY, toX, toY);
    float scale = 1f;
    int otherToX = fromX - (toX - fromX);
    if (otherToX < 0) {
      scale = fromX / (float) (fromX - otherToX);
      otherToX = 0;
    } else if (otherToX >= img.width) {
      scale = (img.width - 1 - fromX) / (float) (otherToX - fromX);
      otherToX = img.width - 1;
    }
    int otherToY = (int) (fromY - (toY - fromY) * scale);
    scale = 1f;
    if (otherToY < 0) {
      scale = fromY / (float) (fromY - otherToY);
      otherToY = 0;
    } else if (otherToY >= img.height) {
      scale = (img.height - 1 - fromY) / (float) (otherToY - fromY);
      otherToY = img.height - 1;
    }
    otherToX = (int) (fromX + (otherToX - fromX) * scale);
    result += sizeOfBlackWhiteBlackRun(img, fromX, fromY, otherToX, otherToY);
    return result - 1f;
  }

  private static float moduleSizeOneWay(Bits img, Pattern p, Pattern o) {
    float a = sizeOfBlackWhiteBlackRunBothWays(img, (int) p.x, (int) p.y, (int) o.x, (int) o.y);
    float b = sizeOfBlackWhiteBlackRunBothWays(img, (int) o.x, (int) o.y, (int) p.x, (int) p.y);
    if (Float.isNaN(a)) return b / 7f;
    if (Float.isNaN(b)) return a / 7f;
    return (a + b) / 14f;
  }

  private static String decodeTriple(Bits img, Pattern tl, Pattern tr, Pattern bl) {
    float module = (moduleSizeOneWay(img, tl, tr) + moduleSizeOneWay(img, tl, bl)) / 2f;
    if (Float.isNaN(module) || module < 1f) return null;
    int tltr = Math.round((float) Math.sqrt(dist2(tl, tr)) / module);
    int tlbl = Math.round((float) Math.sqrt(dist2(tl, bl)) / module);
    int dim = (tltr + tlbl) / 2 + 7;
    switch (dim & 3) {
      case 0: dim++; break;
      case 2: dim--; break;
      case 3: dim -= 2; break;
      default: break;
    }
    // The estimate can be one version off under perspective; neighbours are cheap to try.
    for (int d : new int[] {dim, dim + 4, dim - 4}) {
      int ver = (d - 17) / 4;
      if (ver < 1 || ver > QrCode.MAX_VERSION) continue;
      String r = sampleAndDecode(img, tl, tr, bl, d, module);
      if (r != null) return r;
    }
    return null;
  }

  private static String sampleAndDecode(Bits img, Pattern tl, Pattern tr, Pattern bl, int dim, float module) {
    float brX = tr.x - tl.x + bl.x, brY = tr.y - tl.y + bl.y;
    Pattern align = null;
    if (dim > 21) {
      float corr = 1f - 3f / (dim - 7);
      int ex = (int) (tl.x + corr * (brX - tl.x)), ey = (int) (tl.y + corr * (brY - tl.y));
      for (int f = 4; f <= 16 && align == null; f <<= 1) align = findAlignment(img, module, ex, ey, f);
    }
    double three = dim - 3.5;
    List<double[]> tries = new ArrayList<>();
    if (align != null)
      tries.add(new double[] {3.5, 3.5, three, 3.5, three - 3, three - 3, 3.5, three, tl.x, tl.y, tr.x, tr.y, align.x, align.y, bl.x, bl.y});
    tries.add(new double[] {3.5, 3.5, three, 3.5, three, three, 3.5, three, tl.x, tl.y, tr.x, tr.y, brX, brY, bl.x, bl.y});
    if (dim == 21) {
      // Version 1 has no alignment pattern to pin the fourth corner: nudge the parallelogram guess (perspective moves it).
      float step = module * 0.5f;
      for (int dy = -2; dy <= 2; dy++)
        for (int dx = -2; dx <= 2; dx++)
          if (dx != 0 || dy != 0)
            tries.add(new double[] {3.5, 3.5, three, 3.5, three, three, 3.5, three, tl.x, tl.y, tr.x, tr.y, brX + dx * step, brY + dy * step, bl.x, bl.y});
    }
    for (double[] t : tries) {
      double[] h = homography(java.util.Arrays.copyOfRange(t, 0, 8), java.util.Arrays.copyOfRange(t, 8, 16));
      if (h == null) continue;
      Bits grid = sample(img, h, dim, false);
      if (grid == null) continue;
      String r = decodeGrid(grid);
      if (r == null) r = decodeGrid(grid.transpose());
      if (r != null) return r;
    }
    return null;
  }

  private static Pattern findAlignment(Bits img, float module, int ex, int ey, float factor) {
    int allowance = (int) (factor * module);
    int left = Math.max(0, ex - allowance), right = Math.min(img.width - 1, ex + allowance);
    int top = Math.max(0, ey - allowance), bottom = Math.min(img.height - 1, ey + allowance);
    if (right - left < module * 3 || bottom - top < module * 3) return null;
    int width = right - left, height = bottom - top, maxJ = left + width, middleI = top + height / 2;
    List<Pattern> found = new ArrayList<>();
    int[] s = new int[3];
    for (int g = 0; g < height; g++) {
      int i = middleI + ((g & 1) == 0 ? (g + 1) / 2 : -((g + 1) / 2));
      if (i < 0 || i >= img.height) continue;
      s[0] = s[1] = s[2] = 0;
      int j = left;
      while (j < maxJ && !img.get(j, i)) j++;
      int state = 0;
      while (j < maxJ) {
        if (img.get(j, i)) {
          if (state == 1) s[1]++;
          else if (state == 2) {
            if (alignCross(s, module)) {
              Pattern p = alignCenter(img, s, i, j, module, found);
              if (p != null) return p;
            }
            s[0] = s[2];
            s[1] = 1;
            s[2] = 0;
            state = 1;
          } else s[++state]++;
        } else {
          if (state == 1) state++;
          s[state]++;
        }
        j++;
      }
      if (alignCross(s, module)) {
        Pattern p = alignCenter(img, s, i, maxJ, module, found);
        if (p != null) return p;
      }
    }
    return found.isEmpty() ? null : found.get(0);
  }

  private static boolean alignCross(int[] s, float module) {
    float v = module / 2f;
    for (int c : s) if (Math.abs(module - c) >= v) return false;
    return true;
  }

  private static Pattern alignCenter(Bits img, int[] s, int i, int j, float module, List<Pattern> found) {
    int total = s[0] + s[1] + s[2];
    float cj = (j - s[2]) - s[1] / 2f;
    int maxCount = 2 * s[1];
    int[] v = new int[3];
    int x = (int) cj, k = i;
    if (x < 0 || x >= img.width) return null;
    while (k >= 0 && img.get(x, k) && v[1] <= maxCount) { v[1]++; k--; }
    if (k < 0 || v[1] > maxCount) return null;
    while (k >= 0 && !img.get(x, k) && v[0] <= maxCount) { v[0]++; k--; }
    if (v[0] > maxCount) return null;
    k = i + 1;
    while (k < img.height && img.get(x, k) && v[1] <= maxCount) { v[1]++; k++; }
    if (k == img.height || v[1] > maxCount) return null;
    while (k < img.height && !img.get(x, k) && v[2] <= maxCount) { v[2]++; k++; }
    if (v[2] > maxCount) return null;
    int vt = v[0] + v[1] + v[2];
    if (5 * Math.abs(vt - total) >= 2 * total || !alignCross(v, module)) return null;
    float ci = (k - v[2]) - v[1] / 2f;
    float size = total / 3f;
    for (int n = 0; n < found.size(); n++) {
      Pattern p = found.get(n);
      if (p.aboutEquals(size, ci, cj)) return p.combine(ci, cj, size);
    }
    found.add(new Pattern(cj, ci, size, 1));
    return null;
  }

  /** Projective map from four source points to four destination points (h33 = 1), by Gaussian elimination. */
  static double[] homography(double[] src, double[] dst) {
    double[][] a = new double[8][9];
    for (int k = 0; k < 4; k++) {
      double u = src[2 * k], v = src[2 * k + 1], x = dst[2 * k], y = dst[2 * k + 1];
      a[2 * k] = new double[] {u, v, 1, 0, 0, 0, -u * x, -v * x, x};
      a[2 * k + 1] = new double[] {0, 0, 0, u, v, 1, -u * y, -v * y, y};
    }
    for (int c = 0; c < 8; c++) {
      int p = c;
      for (int r = c + 1; r < 8; r++) if (Math.abs(a[r][c]) > Math.abs(a[p][c])) p = r;
      if (Math.abs(a[p][c]) < 1e-12) return null;
      double[] t = a[c]; a[c] = a[p]; a[p] = t;
      for (int r = 0; r < 8; r++) {
        if (r == c) continue;
        double f = a[r][c] / a[c][c];
        if (f != 0) for (int k = c; k < 9; k++) a[r][k] -= f * a[c][k];
      }
    }
    double[] h = new double[9];
    for (int i = 0; i < 8; i++) h[i] = a[i][8] / a[i][i];
    h[8] = 1;
    return h;
  }

  static double[] apply(double[] h, double u, double v) {
    double w = h[6] * u + h[7] * v + h[8];
    return new double[] {(h[0] * u + h[1] * v + h[2]) / w, (h[3] * u + h[4] * v + h[5]) / w};
  }

  /** {@code vote}: majority of the 3x3 pixels around each module centre, which rides out noise. */
  private static Bits sample(Bits img, double[] h, int dim, boolean vote) {
    Bits g = new Bits(dim, dim);
    for (int y = 0; y < dim; y++)
      for (int x = 0; x < dim; x++) {
        double[] p = apply(h, x + 0.5, y + 0.5);
        if (Double.isNaN(p[0]) || Double.isNaN(p[1])) return null;
        int px = (int) Math.floor(p[0]), py = (int) Math.floor(p[1]);
        if (px < -1 || py < -1 || px > img.width || py > img.height) return null;
        px = cap(px, 0, img.width - 1);
        py = cap(py, 0, img.height - 1);
        if (!vote) g.set(x, y, img.get(px, py));
        else {
          int dark = 0;
          for (int dy = -1; dy <= 1; dy++)
            for (int dx = -1; dx <= 1; dx++) if (img.get(cap(px + dx, 0, img.width - 1), cap(py + dy, 0, img.height - 1))) dark++;
          g.set(x, y, dark >= 5);
        }
      }
    return g;
  }

  // ================================================================ symbol decoding

  private static final int[][] FORMAT_COPY1 = {
    {8, 0}, {8, 1}, {8, 2}, {8, 3}, {8, 4}, {8, 5}, {8, 7}, {8, 8}, {7, 8}, {5, 8}, {4, 8}, {3, 8}, {2, 8}, {1, 8}, {0, 8}
  };

  /** {ecc formatBits, mask} of the nearest valid format word within Hamming distance 3, or null. */
  static int[] readFormat(Bits g) {
    int n = g.width, f1 = 0, f2 = 0;
    for (int i = 0; i < 15; i++) if (g.get(FORMAT_COPY1[i][0], FORMAT_COPY1[i][1])) f1 |= 1 << i;
    for (int i = 0; i < 8; i++) if (g.get(n - 1 - i, 8)) f2 |= 1 << i;
    for (int i = 8; i < 15; i++) if (g.get(8, n - 15 + i)) f2 |= 1 << i;
    int best = 99;
    int[] out = null;
    for (QrCode.Ecc e : QrCode.Ecc.values())
      for (int m = 0; m < 8; m++) {
        int w = QrCode.formatWord(e, m);
        int d = Math.min(Integer.bitCount(f1 ^ w), Integer.bitCount(f2 ^ w));
        if (d < best) {
          best = d;
          out = new int[] {e.formatBits, m};
        }
      }
    return best <= 3 ? out : null;
  }

  /** Version from the version-information blocks (versions 7+), or -1. */
  static int readVersion(Bits g) {
    int n = g.width, v1 = 0, v2 = 0;
    for (int i = 0; i < 18; i++) {
      int a = n - 11 + i % 3, c = i / 3;
      if (g.get(a, c)) v1 |= 1 << i;
      if (g.get(c, a)) v2 |= 1 << i;
    }
    int best = 99, ver = -1;
    for (int v = 7; v <= 40; v++) {
      int w = QrCode.versionWord(v);
      int d = Math.min(Integer.bitCount(v1 ^ w), Integer.bitCount(v2 ^ w));
      if (d < best) {
        best = d;
        ver = v;
      }
    }
    return best <= 3 ? ver : -1;
  }

  /** Decodes a sampled module grid (true = dark), or null. */
  static String decodeGrid(Bits g) {
    int dim = g.width;
    if (g.height != dim || dim < 21 || (dim - 17) % 4 != 0) return null;
    int ver = (dim - 17) / 4;
    if (ver > QrCode.MAX_VERSION) return null;
    if (ver >= 7) {
      int v = readVersion(g);
      if (v > 0 && v != ver) return null;
    }
    int[] fmt = readFormat(g);
    if (fmt == null) return null;
    QrCode.Ecc ecc = QrCode.fromFormatBits(fmt[0]);
    int mask = fmt[1];
    boolean[][] fn = QrCode.functionMask(ver);
    int total = QrCode.rawDataModules(ver) / 8;
    int[] cw = new int[total];
    int bit = 0;
    for (int right = dim - 1; right >= 1 && bit < total * 8; right -= 2) {
      if (right == 6) right = 5;
      for (int vert = 0; vert < dim; vert++)
        for (int j = 0; j < 2; j++) {
          int x = right - j;
          boolean upward = ((right + 1) & 2) == 0;
          int y = upward ? dim - 1 - vert : vert;
          if (!fn[y][x] && bit < total * 8) {
            boolean dark = g.get(x, y) ^ QrCode.maskBit(mask, x, y);
            if (dark) cw[bit >>> 3] |= 1 << (7 - (bit & 7));
            bit++;
          }
        }
    }
    byte[] data = deinterleaveAndCorrect(cw, ver, ecc);
    if (data == null) return null;
    try {
      return parse(data, ver);
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** Splits the interleaved codewords into blocks, corrects each, and joins the data parts. */
  static byte[] deinterleaveAndCorrect(int[] cw, int ver, QrCode.Ecc ecc) {
    int numBlocks = QrCode.numBlocks(ver, ecc), e = QrCode.eccPerBlock(ver, ecc);
    int raw = cw.length, numShort = numBlocks - raw % numBlocks, shortLen = raw / numBlocks;
    // Same walk as QrCode.addEccAndInterleave: short blocks leave slot (shortLen - e) empty.
    int[][] full = new int[numBlocks][shortLen + 1];
    int k = 0;
    for (int i = 0; i < shortLen + 1; i++)
      for (int j = 0; j < numBlocks; j++)
        if (i != shortLen - e || j >= numShort) full[j][i] = cw[k++];
    int[][] blocks = new int[numBlocks][];
    for (int j = 0; j < numBlocks; j++) {
      if (j >= numShort) blocks[j] = full[j];
      else {
        blocks[j] = new int[shortLen];
        System.arraycopy(full[j], 0, blocks[j], 0, shortLen - e);
        System.arraycopy(full[j], shortLen - e + 1, blocks[j], shortLen - e, e);
      }
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (int[] b : blocks) {
      if (!ReedSolomon.correct(b, e)) return null;
      for (int i = 0; i < b.length - e; i++) out.write(b[i]);
    }
    return out.toByteArray();
  }

  // ================================================================ Reed–Solomon over GF(256), poly 0x11D, roots α^0..α^(e-1)

  static final class ReedSolomon {
    static final int[] EXP = new int[512], LOG = new int[256];

    static {
      int x = 1;
      for (int i = 0; i < 255; i++) {
        EXP[i] = x;
        LOG[x] = i;
        x <<= 1;
        if (x >= 256) x ^= 0x11D;
      }
      for (int i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
    }

    static int mul(int a, int b) {
      return a == 0 || b == 0 ? 0 : EXP[LOG[a] + LOG[b]];
    }

    static int div(int a, int b) {
      if (b == 0) throw new ArithmeticException();
      return a == 0 ? 0 : EXP[(LOG[a] + 255 - LOG[b]) % 255];
    }

    /** Ascending coefficients p[0] + p[1] x + ... */
    static int eval(int[] p, int x) {
      int r = 0;
      for (int i = p.length - 1; i >= 0; i--) r = mul(r, x) ^ p[i];
      return r;
    }

    /** Corrects up to e/2 symbol errors in place; false if the block is beyond repair. */
    static boolean correct(int[] cw, int e) {
      int n = cw.length;
      int[] syn = new int[e];
      boolean any = false;
      for (int i = 0; i < e; i++) {
        int s = 0;
        for (int c : cw) s = mul(s, EXP[i]) ^ c;
        syn[i] = s;
        if (s != 0) any = true;
      }
      if (!any) return true;
      // Berlekamp–Massey.
      int[] C = new int[e + 1], B = new int[e + 1];
      C[0] = B[0] = 1;
      int L = 0, m = 1, b = 1;
      for (int r = 0; r < e; r++) {
        int d = syn[r];
        for (int i = 1; i <= L; i++) d ^= mul(C[i], syn[r - i]);
        if (d == 0) {
          m++;
        } else if (2 * L <= r) {
          int[] T = C.clone();
          int coef = div(d, b);
          for (int i = 0; i + m <= e; i++) C[i + m] ^= mul(coef, B[i]);
          L = r + 1 - L;
          B = T;
          b = d;
          m = 1;
        } else {
          int coef = div(d, b);
          for (int i = 0; i + m <= e; i++) C[i + m] ^= mul(coef, B[i]);
          m++;
        }
      }
      if (2 * L > e) return false;
      int[] lambda = java.util.Arrays.copyOf(C, L + 1);
      // Chien search over the positions that exist in this block.
      List<Integer> pos = new ArrayList<>();
      for (int k = 0; k < n; k++) {
        int power = n - 1 - k;
        int xinv = EXP[(255 - power % 255) % 255];
        if (eval(lambda, xinv) == 0) pos.add(k);
      }
      if (pos.size() != L) return false;
      // Ω = S·Λ mod x^e.
      int[] omega = new int[e];
      for (int i = 0; i < e; i++) {
        int v = 0;
        for (int j = 0; j <= Math.min(i, L); j++) v ^= mul(syn[i - j], lambda[j]);
        omega[i] = v;
      }
      // Λ'(x): only odd terms survive in characteristic 2.
      int[] deriv = new int[Math.max(1, L)];
      for (int i = 1; i <= L; i++) if ((i & 1) == 1) deriv[i - 1] = lambda[i];
      for (int k : pos) {
        int power = n - 1 - k;
        int x = EXP[power % 255];
        int xinv = EXP[(255 - power % 255) % 255];
        int den = eval(deriv, xinv);
        if (den == 0) return false;
        cw[k] ^= mul(x, div(eval(omega, xinv), den));
      }
      for (int i = 0; i < e; i++) {
        int s = 0;
        for (int c : cw) s = mul(s, EXP[i]) ^ c;
        if (s != 0) return false;
      }
      return true;
    }
  }

  // ================================================================ bit stream

  private static final String ALNUM = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:";

  private static final class BitSource {
    final byte[] d;
    int pos;

    BitSource(byte[] d) {
      this.d = d;
    }

    int available() {
      return d.length * 8 - pos;
    }

    int read(int n) {
      if (n > available()) throw new IllegalStateException("short");
      int v = 0;
      for (int i = 0; i < n; i++, pos++) v = v << 1 | ((d[pos >>> 3] >>> (7 - (pos & 7))) & 1);
      return v;
    }
  }

  static String parse(byte[] data, int ver) {
    BitSource s = new BitSource(data);
    StringBuilder out = new StringBuilder();
    Charset eci = null;
    int band = ver <= 9 ? 0 : ver <= 26 ? 1 : 2;
    while (s.available() >= 4) {
      int mode = s.read(4);
      if (mode == 0) break;
      switch (mode) {
        case 1: {
          int n = s.read(new int[] {10, 12, 14}[band]);
          while (n >= 3) {
            int v = s.read(10);
            if (v >= 1000) throw new IllegalStateException("numeric");
            out.append(String.format("%03d", v));
            n -= 3;
          }
          if (n == 2) {
            int v = s.read(7);
            if (v >= 100) throw new IllegalStateException("numeric");
            out.append(String.format("%02d", v));
          } else if (n == 1) {
            int v = s.read(4);
            if (v >= 10) throw new IllegalStateException("numeric");
            out.append(v);
          }
          break;
        }
        case 2: {
          int n = s.read(new int[] {9, 11, 13}[band]);
          while (n >= 2) {
            int v = s.read(11);
            if (v >= 45 * 45) throw new IllegalStateException("alnum");
            out.append(ALNUM.charAt(v / 45)).append(ALNUM.charAt(v % 45));
            n -= 2;
          }
          if (n == 1) {
            int v = s.read(6);
            if (v >= 45) throw new IllegalStateException("alnum");
            out.append(ALNUM.charAt(v));
          }
          break;
        }
        case 4: {
          int n = s.read(band == 0 ? 8 : 16);
          byte[] b = new byte[n];
          for (int i = 0; i < n; i++) b[i] = (byte) s.read(8);
          out.append(bytesToText(b, eci));
          break;
        }
        case 8: {
          int n = s.read(new int[] {8, 10, 12}[band]);
          byte[] b = new byte[2 * n];
          for (int i = 0; i < n; i++) {
            int v = s.read(13);
            int a = (v / 0xC0) << 8 | (v % 0xC0);
            a += a < 0x1F00 ? 0x8140 : 0xC140;
            b[2 * i] = (byte) (a >> 8);
            b[2 * i + 1] = (byte) a;
          }
          out.append(new String(b, charset("Shift_JIS", StandardCharsets.ISO_8859_1)));
          break;
        }
        case 7: {
          int first = s.read(8), value;
          if ((first & 0x80) == 0) value = first & 0x7F;
          else if ((first & 0xC0) == 0x80) value = (first & 0x3F) << 8 | s.read(8);
          else if ((first & 0xE0) == 0xC0) value = (first & 0x1F) << 16 | s.read(16);
          else throw new IllegalStateException("eci");
          eci = value == 26 ? StandardCharsets.UTF_8 : value == 1 || value == 3 ? StandardCharsets.ISO_8859_1
              : value == 20 ? charset("Shift_JIS", null) : value == 27 || value == 170 ? StandardCharsets.US_ASCII : null;
          break;
        }
        case 3:
          s.read(16); // structured append: sequence and parity
          break;
        case 5:
          break; // FNC1 first position
        case 9:
          s.read(8); // FNC1 second position: application indicator
          break;
        default:
          throw new IllegalStateException("mode");
      }
    }
    return out.toString();
  }

  private static Charset charset(String name, Charset fallback) {
    try {
      return Charset.forName(name);
    } catch (Exception e) {
      return fallback;
    }
  }

  /** ECI charset when given; otherwise UTF-8 when the bytes are valid UTF-8, else ISO-8859-1. */
  private static String bytesToText(byte[] b, Charset eci) {
    if (eci != null) return new String(b, eci);
    try {
      return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(b)).toString();
    } catch (CharacterCodingException e) {
      return new String(b, StandardCharsets.ISO_8859_1);
    }
  }
}
