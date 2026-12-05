package net.coolhome.companion;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Renders encoder output as camera-like luminance images (scale, quiet zone, rotation, perspective,
 * uneven lighting, blur, noise, inverted contrast, damaged codewords) and checks that QrDecoder
 * reads them back. Also unit-tests Reed–Solomon correction and the numeric/alphanumeric modes.
 */
public final class QrDecoderOfflineTest {
  private static int checks;

  private static void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  // ---------------------------------------------------------------- damage

  /** Which block owns each interleaved codeword position (same walk as the encoder). */
  static int[] owners(int ver, QrCode.Ecc ecc) {
    int nb = QrCode.numBlocks(ver, ecc), e = QrCode.eccPerBlock(ver, ecc);
    int raw = QrCode.rawDataModules(ver) / 8, numShort = nb - raw % nb, shortLen = raw / nb;
    int[] own = new int[raw];
    int k = 0;
    for (int i = 0; i < shortLen + 1; i++)
      for (int j = 0; j < nb; j++)
        if (i != shortLen - e || j >= numShort) own[k++] = j;
    return own;
  }

  /** Module coordinates of each codeword bit, in placement order. */
  static List<int[]> dataModules(int ver) {
    boolean[][] fn = QrCode.functionMask(ver);
    int size = ver * 4 + 17;
    List<int[]> out = new ArrayList<>();
    for (int right = size - 1; right >= 1; right -= 2) {
      if (right == 6) right = 5;
      for (int vert = 0; vert < size; vert++)
        for (int j = 0; j < 2; j++) {
          int x = right - j;
          boolean upward = ((right + 1) & 2) == 0;
          int y = upward ? size - 1 - vert : vert;
          if (!fn[y][x]) out.add(new int[] {x, y});
        }
    }
    return out;
  }

  /** The symbol as a grid, with whole codewords damaged up to the correctable limit per block. */
  static boolean[][] damaged(QrCode q, Random r, double fraction) {
    int n = q.size;
    boolean[][] g = new boolean[n][n];
    for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) g[y][x] = q.get(x, y);
    int[] own = owners(q.version, q.ecc);
    int budget = QrCode.eccPerBlock(q.version, q.ecc) / 2;
    int[] used = new int[QrCode.numBlocks(q.version, q.ecc)];
    List<int[]> mods = dataModules(q.version);
    List<Integer> order = new ArrayList<>();
    for (int i = 0; i < own.length; i++) order.add(i);
    Collections.shuffle(order, r);
    int want = (int) Math.round(budget * used.length * fraction);
    for (int cwIdx : order) {
      if (want <= 0) break;
      int b = own[cwIdx];
      if (used[b] >= budget) continue;
      used[b]++;
      want--;
      int flips = 1 + r.nextInt(8);
      for (int f = 0; f < flips; f++) {
        int[] m = mods.get(cwIdx * 8 + r.nextInt(8));
        g[m[1]][m[0]] = !g[m[1]][m[0]];
      }
    }
    // A wrong bit or two in one copy of the format information.
    if (r.nextInt(4) == 0) {
      int[][] c1 = {{8, 0}, {8, 1}, {8, 2}, {8, 3}, {8, 4}, {8, 5}, {8, 7}, {8, 8}, {7, 8}, {5, 8}, {4, 8}, {3, 8}, {2, 8}, {1, 8}, {0, 8}};
      for (int f = 0, k = 1 + r.nextInt(2); f < k; f++) {
        int[] m = c1[r.nextInt(15)];
        g[m[1]][m[0]] = !g[m[1]][m[0]];
      }
    }
    return g;
  }

  // ---------------------------------------------------------------- rendering

  static final class Img {
    final int w, h;
    final byte[] lum;

    Img(int w, int h, byte[] lum) {
      this.w = w;
      this.h = h;
      this.lum = lum;
    }
  }

  /**
   * Draws the grid with a quiet zone, mapped through a rotation and a perspective jitter of the
   * corners, 2x2 supersampled, optionally box-blurred, with a lighting gradient and noise.
   */
  static Img render(boolean[][] g, Random r, double moduleSize, int quiet, double angleDeg, double skew, int blur, double noise, boolean invert) {
    int n = g.length, span = n + 2 * quiet;
    double side = span * moduleSize;
    double diag = side * Math.sqrt(2) * (1 + skew);
    int w = (int) Math.ceil(diag) + 20 + r.nextInt(40), h = (int) Math.ceil(diag) + 20 + r.nextInt(40);
    double cx = w / 2.0 + (r.nextDouble() - 0.5) * 10, cy = h / 2.0 + (r.nextDouble() - 0.5) * 10;
    double a = Math.toRadians(angleDeg), cos = Math.cos(a), sin = Math.sin(a);
    double[] dst = new double[8];
    double[][] corners = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
    for (int k = 0; k < 4; k++) {
      double ux = corners[k][0] * side / 2 * (1 + (r.nextDouble() * 2 - 1) * skew);
      double uy = corners[k][1] * side / 2 * (1 + (r.nextDouble() * 2 - 1) * skew);
      dst[2 * k] = cx + ux * cos - uy * sin;
      dst[2 * k + 1] = cy + ux * sin + uy * cos;
    }
    double[] src = {0, 0, span, 0, span, span, 0, span};
    double[] inv = QrDecoder.homography(dst, src);
    int dark = 15 + r.nextInt(70), light = 170 + r.nextInt(80);
    double gx = (r.nextDouble() - 0.5) * 60 / w, gy = (r.nextDouble() - 0.5) * 60 / h;
    double[] img = new double[w * h];
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        double acc = 0;
        for (int sy = 0; sy < 2; sy++)
          for (int sx = 0; sx < 2; sx++) {
            double[] m = QrDecoder.apply(inv, x + 0.25 + 0.5 * sx, y + 0.25 + 0.5 * sy);
            int mx = (int) Math.floor(m[0]) - quiet, my = (int) Math.floor(m[1]) - quiet;
            boolean d = mx >= 0 && my >= 0 && mx < n && my < n && g[my][mx];
            acc += d ? dark : light;
          }
        img[y * w + x] = acc / 4 + x * gx + y * gy;
      }
    for (int pass = 0; pass < blur; pass++) {
      double[] o = new double[w * h];
      for (int y = 0; y < h; y++)
        for (int x = 0; x < w; x++) {
          double s = 0;
          int c = 0;
          for (int dy = -1; dy <= 1; dy++)
            for (int dx = -1; dx <= 1; dx++) {
              int xx = x + dx, yy = y + dy;
              if (xx >= 0 && yy >= 0 && xx < w && yy < h) { s += img[yy * w + xx]; c++; }
            }
          o[y * w + x] = s / c;
        }
      img = o;
    }
    byte[] lum = new byte[w * h];
    for (int i = 0; i < w * h; i++) {
      double v = img[i] + r.nextGaussian() * noise;
      if (invert) v = 255 - v;
      lum[i] = (byte) Math.max(0, Math.min(255, (int) Math.round(v)));
    }
    return new Img(w, h, lum);
  }

  static String randomText(Random r, int len) {
    String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-:/.?=&";
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < len; i++) sb.append(alphabet.charAt(r.nextInt(alphabet.length())));
    return sb.toString();
  }

  // ---------------------------------------------------------------- bit-stream helper for other modes

  static byte[] codewords(String bits, int ver, QrCode.Ecc ecc) {
    int cap = QrCode.dataCodewords(ver, ecc) * 8;
    StringBuilder sb = new StringBuilder(bits);
    for (int i = 0; i < 4 && sb.length() < cap; i++) sb.append('0');
    while (sb.length() % 8 != 0) sb.append('0');
    for (int pad = 0xEC; sb.length() < cap; pad ^= 0xEC ^ 0x11) sb.append(bin(pad, 8));
    byte[] out = new byte[cap / 8];
    for (int i = 0; i < cap; i++) if (sb.charAt(i) == '1') out[i / 8] |= (byte) (0x80 >>> (i % 8));
    return out;
  }

  static String bin(int v, int n) {
    StringBuilder sb = new StringBuilder();
    for (int i = n - 1; i >= 0; i--) sb.append((v >>> i) & 1);
    return sb.toString();
  }

  static String grid(QrCode q) {
    QrDecoder.Bits b = new QrDecoder.Bits(q.size, q.size);
    for (int y = 0; y < q.size; y++) for (int x = 0; x < q.size; x++) b.set(x, y, q.get(x, y));
    return QrDecoder.decodeGrid(b);
  }

  public static void main(String[] args) {
    Random r = new Random(20261205);

    // Reed–Solomon: up to e/2 random symbol errors are corrected exactly.
    for (int t = 0; t < 3000; t++) {
      int e = new int[] {7, 10, 13, 17, 18, 22, 26, 28, 30}[r.nextInt(9)];
      int k = 1 + r.nextInt(60);
      byte[] d = new byte[k];
      r.nextBytes(d);
      byte[] ecc = QrCode.rsRemainder(d, QrCode.rsDivisor(e));
      int[] good = new int[k + e];
      for (int i = 0; i < k; i++) good[i] = d[i] & 0xFF;
      for (int i = 0; i < e; i++) good[k + i] = ecc[i] & 0xFF;
      int[] bad = good.clone();
      int errs = r.nextInt(e / 2 + 1);
      Set<Integer> at = new HashSet<>();
      while (at.size() < errs) at.add(r.nextInt(bad.length));
      for (int p : at) bad[p] ^= 1 + r.nextInt(255);
      check(QrDecoder.ReedSolomon.correct(bad, e), "RS corrects " + errs + "/" + e);
      check(Arrays.equals(bad, good), "RS restores the codeword");
    }
    int caught = 0;
    for (int t = 0; t < 500; t++) {
      int e = 10;
      byte[] d = new byte[16];
      r.nextBytes(d);
      byte[] ecc = QrCode.rsRemainder(d, QrCode.rsDivisor(e));
      int[] good = new int[26];
      for (int i = 0; i < 16; i++) good[i] = d[i] & 0xFF;
      for (int i = 0; i < e; i++) good[16 + i] = ecc[i] & 0xFF;
      int[] bad = good.clone();
      for (int i = 0; i < 9; i++) bad[i * 2] ^= 1 + r.nextInt(255);
      if (!QrDecoder.ReedSolomon.correct(bad, e) || !Arrays.equals(bad, good)) caught++;
    }
    check(caught == 500, "too many errors never come back as the original");

    // Numeric, alphanumeric, mixed segments and ECI UTF-8, straight from the module grid.
    QrCode num = QrCode.fromDataCodewords(1, QrCode.Ecc.M, codewords("0001" + bin(8, 10) + bin(12, 10) + bin(345, 10) + bin(67, 7), 1, QrCode.Ecc.M), 3);
    check("01234567".equals(grid(num)), "numeric (ISO Annex I example)");
    QrCode alq = QrCode.fromDataCodewords(1, QrCode.Ecc.Q, codewords("0010" + bin(5, 9) + bin(10 * 45 + 12, 11) + bin(36 * 45 + 1, 11) + bin(2, 6), 1, QrCode.Ecc.Q), 5);
    check("AC 12".equals(grid(alq)), "alphanumeric: " + grid(alq));
    String mixed = "0100" + bin(6, 8) + bin('s', 8) + bin('h', 8) + bin('a', 8) + bin('r', 8) + bin('e', 8) + bin('_', 8) + "0001" + bin(4, 10) + bin(123, 10) + bin(4, 4);
    check("share_1234".equals(grid(QrCode.fromDataCodewords(2, QrCode.Ecc.L, codewords(mixed, 2, QrCode.Ecc.L), 0))), "byte then numeric");
    byte[] u = "Grüße ✓".getBytes(StandardCharsets.UTF_8);
    StringBuilder eci = new StringBuilder("0111" + bin(26, 8) + "0100" + bin(u.length, 8));
    for (byte b : u) eci.append(bin(b & 0xFF, 8));
    check("Grüße ✓".equals(grid(QrCode.fromDataCodewords(2, QrCode.Ecc.M, codewords(eci.toString(), 2, QrCode.Ecc.M), 6))), "ECI 26 UTF-8");

    // Every version, level and mask straight from the grid, with damage to the limit.
    for (int ver = 1; ver <= QrCode.MAX_VERSION; ver++)
      for (QrCode.Ecc e : QrCode.Ecc.values())
        for (int m = 0; m < 8; m++) {
          int cap = (QrCode.dataCodewords(ver, e) * 8 - 4 - (ver <= 9 ? 8 : 16)) / 8;
          String s = randomText(r, Math.max(1, cap - r.nextInt(Math.max(1, cap / 3))));
          QrCode q = QrCode.encode(s.getBytes(StandardCharsets.UTF_8), e, m);
          if (q.version != ver) continue;
          boolean[][] g = damaged(q, r, 1.0);
          QrDecoder.Bits b = new QrDecoder.Bits(q.size, q.size);
          for (int y = 0; y < q.size; y++) for (int x = 0; x < q.size; x++) b.set(x, y, g[y][x]);
          check(s.equals(QrDecoder.decodeGrid(b)), "grid v" + ver + e + " mask " + m + " at the correction limit");
          check(s.equals(QrDecoder.decodeGrid(b.transpose().transpose())), "transpose round trip");
        }

    // Interop: grids from an independent encoder (the npm "qrcode" package, which also picks
    // numeric/alphanumeric segments), decoded straight and as rendered images.
    int fixtures = 0, identical = 0;
    try {
      for (String line : java.nio.file.Files.readAllLines(java.nio.file.Paths.get("app/src/testOffline/resources/qr-independent-fixtures.jsonl"), StandardCharsets.UTF_8)) {
        if (line.isEmpty()) continue;
        String text = line.substring(line.indexOf("\"text\":\"") + 8, line.indexOf("\",\"ecl\""));
        String ecl = line.substring(line.indexOf("\"ecl\":\"") + 7, line.indexOf("\"ecl\":\"") + 8);
        int mask = Integer.parseInt(line.replaceAll(".*\"mask\":(\\d+).*", "$1"));
        List<String> rows = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([01]+)\"").matcher(line);
        while (m.find()) rows.add(m.group(1));
        int n = rows.size();
        boolean[][] g = new boolean[n][n];
        QrDecoder.Bits b = new QrDecoder.Bits(n, n);
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) { g[y][x] = rows.get(y).charAt(x) == '1'; b.set(x, y, g[y][x]); }
        check(text.equals(QrDecoder.decodeGrid(b)), "independent grid: " + text + " " + ecl);
        for (int k = 0; k < 4; k++) {
          Img img = render(g, r, 3.5 + r.nextDouble() * 3, 4, k * 90 + (r.nextDouble() - 0.5) * 30, 0.02, r.nextInt(2), r.nextDouble() * 6, k == 3);
          check(text.equals(QrDecoder.decode(img.lum, img.w, img.h)), "independent image: " + text + " " + ecl + " view " + k);
        }
        QrCode.Ecc level = QrCode.Ecc.valueOf(ecl);
        QrCode mine = QrCode.encode(text.getBytes(StandardCharsets.UTF_8), level, mask);
        if (mine.size == n) {
          boolean same = true;
          for (int y = 0; y < n && same; y++) for (int x = 0; x < n; x++) if (mine.get(x, y) != g[y][x]) { same = false; break; }
          if (same) identical++;
          if (text.startsWith("Gr") || text.startsWith("https")) check(same, "byte-mode symbol identical to the independent encoder: " + text + " " + ecl);
        }
        fixtures++;
      }
    } catch (java.io.IOException e) {
      throw new AssertionError("fixtures missing", e);
    }
    check(fixtures == 32, "all independent fixtures read");

    // Camera-like images.
    int cases = 3000, ok = 0;
    List<String> failures = new ArrayList<>();
    for (int t = 0; t < cases; t++) {
      QrCode.Ecc e = QrCode.Ecc.values()[r.nextInt(4)];
      String s = t % 3 == 0 ? "share_" + randomText(r, 20 + r.nextInt(30)) : randomText(r, 1 + r.nextInt(60));
      QrCode q;
      try {
        q = QrCode.encode(s, e);
      } catch (IllegalArgumentException tooLong) {
        continue;
      }
      int kind = t % 6;
      double angle = kind == 0 ? 0 : kind == 1 ? 90 : kind == 2 ? 180 : kind == 3 ? 270 : (r.nextBoolean() ? 1 : -1) * (10 + r.nextDouble() * 10) + 90 * r.nextInt(4);
      double module = 3 + r.nextDouble() * 4;
      double skew = r.nextInt(3) == 0 ? 0 : 0.01 + r.nextDouble() * 0.03;
      int blur = r.nextInt(3) == 0 ? 1 : 0;
      double noise = r.nextDouble() * (blur == 1 ? 6 : 12);
      boolean invert = r.nextInt(5) == 0;
      int quiet = 1 + r.nextInt(4);
      boolean[][] g = damaged(q, r, r.nextDouble() * 0.6);
      Img img = render(g, r, module, quiet, angle, skew, blur, noise, invert);
      String got = QrDecoder.decode(img.lum, img.w, img.h);
      check(got == null || got.equals(s), "never a wrong text (case " + t + ")");
      if (s.equals(got)) ok++;
      else if (failures.size() < 10)
        failures.add(String.format("case %d v%d %s angle %.1f module %.1f skew %.2f blur %d noise %.1f invert %b quiet %d", t, q.version, e, angle, module, skew, blur, noise, invert, quiet));
    }
    for (String f : failures) System.out.println("  not read: " + f);
    check(failures.isEmpty(), ok + " of the camera-like images decoded");
    checks += ok;

    // Harsh conditions (blur with heavy noise, stronger skew, smallest modules): reported, high bar.
    int harsh = 400, harshOk = 0;
    for (int t = 0; t < harsh; t++) {
      String s = "share_" + randomText(r, 20 + r.nextInt(30));
      QrCode q = QrCode.encode(s, QrCode.Ecc.values()[r.nextInt(4)]);
      Img img = render(damaged(q, r, r.nextDouble() * 0.3), r, 3 + r.nextDouble() * 1.5, 2, r.nextDouble() * 360, 0.02 + r.nextDouble() * 0.04, 1, 6 + r.nextDouble() * 6, r.nextInt(4) == 0);
      String got = QrDecoder.decode(img.lum, img.w, img.h);
      check(got == null || got.equals(s), "never a wrong text (harsh " + t + ")");
      if (s.equals(got)) harshOk++;
    }
    check(harshOk * 100 >= harsh * 95, "harsh set: " + harshOk + "/" + harsh);

    // A photo-sized image with a small code takes the try-harder path.
    QrCode small = QrCode.encode("share_tryharder", QrCode.Ecc.M);
    Img big = render(damaged(small, r, 0), r, 2.2, 4, 13, 0.03, 0, 4, false);
    check("share_tryharder".equals(QrDecoder.decode(big.lum, big.w, big.h, true)), "try harder");

    // Clutter with no code (rectangles, stripes, fake finder squares) must come back empty.
    for (int t = 0; t < 300; t++) {
      int w = 320, h = 240;
      byte[] f = new byte[w * h];
      for (int i = 0; i < f.length; i++) f[i] = (byte) (170 + r.nextInt(60));
      for (int k = 0; k < 25; k++) {
        int x0 = r.nextInt(w), y0 = r.nextInt(h), rw = 2 + r.nextInt(40), rh = 2 + r.nextInt(40), v = r.nextInt(90);
        for (int y = y0; y < Math.min(h, y0 + rh); y++) for (int x = x0; x < Math.min(w, x0 + rw); x++) f[y * w + x] = (byte) v;
      }
      if (t % 2 == 0)
        for (int k = 0; k < 3; k++) {
          int m = 3 + r.nextInt(3), x0 = 20 + r.nextInt(w - 60), y0 = 20 + r.nextInt(h - 60);
          for (int y = 0; y < 7 * m; y++)
            for (int x = 0; x < 7 * m; x++) {
              int d = Math.max(Math.abs(x / m - 3), Math.abs(y / m - 3));
              if (x0 + x < w && y0 + y < h) f[(y0 + y) * w + x0 + x] = (byte) (d == 2 ? 220 : 20);
            }
        }
      check(QrDecoder.decode(f, w, h) == null, "clutter " + t + " has no code");
    }

    // Nothing to find.
    byte[] blank = new byte[200 * 200];
    Arrays.fill(blank, (byte) 200);
    check(QrDecoder.decode(blank, 200, 200) == null, "blank image");
    byte[] noiseImg = new byte[200 * 200];
    r.nextBytes(noiseImg);
    check(QrDecoder.decode(noiseImg, 200, 200) == null, "noise image");

    System.out.println("QrDecoderOfflineTest: " + checks + " checks passed (" + ok + "/" + cases + " camera-like images, " + harshOk + "/" + harsh + " harsh, " + fixtures + " independent symbols, " + identical + " bit-identical)");
  }
}
