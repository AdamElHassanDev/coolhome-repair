package net.coolhome.companion;

import java.nio.charset.StandardCharsets;

/**
 * A small QR Code Model 2 encoder (ISO/IEC 18004): byte mode (UTF-8), versions 1 to 10, any error
 * correction level, mask chosen by the standard penalty rules. Enough for share codes.
 *
 * <p>The official share page (ZXingUtils.Create2DCode) encodes the bare share code with ZXing's
 * defaults (its hint table is built but not passed to encode), i.e. error correction L, then
 * trims the quiet zone. Any valid symbol of the same text scans to the same code.
 */
public final class QrCode {
  public enum Ecc {
    L(1, 0),
    M(0, 1),
    Q(3, 2),
    H(2, 3);

    final int formatBits;
    final int index;

    Ecc(int formatBits, int index) {
      this.formatBits = formatBits;
      this.index = index;
    }
  }

  public static final int MAX_VERSION = 10;

  // ISO 18004 table 9, versions 1..10 (index 0 unused).
  private static final int[][] ECC_PER_BLOCK = {
    {-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18},
    {-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26},
    {-1, 13, 22, 18, 26, 18, 24, 18, 22, 20, 24},
    {-1, 17, 28, 22, 16, 22, 28, 26, 26, 24, 28},
  };
  private static final int[][] BLOCKS = {
    {-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4},
    {-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5},
    {-1, 1, 1, 2, 2, 4, 4, 6, 6, 8, 8},
    {-1, 1, 1, 2, 4, 4, 4, 5, 6, 8, 8},
  };

  public final int version;
  public final int size;
  public final Ecc ecc;
  public final int mask;
  private final boolean[][] modules; // [y][x], true = dark
  private final boolean[][] function;

  /** Dark module at column x, row y (0-based, no quiet zone). */
  public boolean get(int x, int y) {
    return modules[y][x];
  }

  public static QrCode encode(String text, Ecc ecc) {
    return encode(text.getBytes(StandardCharsets.UTF_8), ecc, -1);
  }

  /** {@code forcedMask} -1 picks the lowest-penalty mask. */
  public static QrCode encode(byte[] data, Ecc ecc, int forcedMask) {
    int version = 1;
    for (; ; version++) {
      if (version > MAX_VERSION) throw new IllegalArgumentException("Text too long for a QR code");
      int ccBits = version <= 9 ? 8 : 16;
      if (data.length < (1 << ccBits) && 4 + ccBits + 8 * data.length <= dataCodewords(version, ecc) * 8) break;
    }
    int ccBits = version <= 9 ? 8 : 16;
    int capacity = dataCodewords(version, ecc);
    BitBuffer bb = new BitBuffer();
    bb.append(0x4, 4);
    bb.append(data.length, ccBits);
    for (byte b : data) bb.append(b & 0xFF, 8);
    bb.append(0, Math.min(4, capacity * 8 - bb.length));
    bb.append(0, (8 - bb.length % 8) % 8);
    for (int pad = 0xEC; bb.length < capacity * 8; pad ^= 0xEC ^ 0x11) bb.append(pad, 8);
    byte[] codewords = new byte[capacity];
    for (int i = 0; i < bb.length; i++) codewords[i >>> 3] |= (byte) (bb.get(i) << (7 - (i & 7)));
    return new QrCode(version, ecc, codewords, forcedMask);
  }

  private QrCode(int version, Ecc ecc, byte[] dataCodewords, int forcedMask) {
    this.version = version;
    this.ecc = ecc;
    this.size = version * 4 + 17;
    modules = new boolean[size][size];
    function = new boolean[size][size];
    drawFunctionPatterns();
    byte[] all = addEccAndInterleave(dataCodewords, version, ecc);
    drawCodewords(all);
    int chosen = forcedMask;
    if (chosen < 0) {
      int best = Integer.MAX_VALUE;
      for (int m = 0; m < 8; m++) {
        applyMask(m);
        drawFormatBits(m);
        int p = penalty();
        if (p < best) {
          best = p;
          chosen = m;
        }
        applyMask(m); // XOR undoes it
      }
    }
    mask = chosen;
    applyMask(mask);
    drawFormatBits(mask);
  }

  // ---------------------------------------------------------------- shared with QrDecoder

  private static final boolean[][][] FUNCTION_CACHE = new boolean[MAX_VERSION + 1][][];

  /** Function-pattern modules ([y][x]) of a version: finders, timing, alignment, format and version areas. */
  static synchronized boolean[][] functionMask(int ver) {
    if (FUNCTION_CACHE[ver] == null)
      FUNCTION_CACHE[ver] = new QrCode(ver, Ecc.L, new byte[dataCodewords(ver, Ecc.L)], 0).function;
    return FUNCTION_CACHE[ver];
  }

  static int numBlocks(int ver, Ecc ecc) {
    return BLOCKS[ecc.index][ver];
  }

  static int eccPerBlock(int ver, Ecc ecc) {
    return ECC_PER_BLOCK[ecc.index][ver];
  }

  static Ecc fromFormatBits(int bits) {
    for (Ecc e : Ecc.values()) if (e.formatBits == bits) return e;
    throw new IllegalArgumentException("format");
  }

  /** A symbol from ready-made data codewords (tests build numeric/alphanumeric streams this way). */
  static QrCode fromDataCodewords(int ver, Ecc ecc, byte[] data, int mask) {
    if (data.length != dataCodewords(ver, ecc)) throw new IllegalArgumentException("length");
    return new QrCode(ver, ecc, data.clone(), mask);
  }

  // ---------------------------------------------------------------- capacity

  static int rawDataModules(int ver) {
    int result = (16 * ver + 128) * ver + 64;
    if (ver >= 2) {
      int numAlign = ver / 7 + 2;
      result -= (25 * numAlign - 10) * numAlign - 55;
      if (ver >= 7) result -= 36;
    }
    return result;
  }

  public static int dataCodewords(int ver, Ecc ecc) {
    return rawDataModules(ver) / 8 - ECC_PER_BLOCK[ecc.index][ver] * BLOCKS[ecc.index][ver];
  }

  // ---------------------------------------------------------------- function patterns

  private void set(int x, int y, boolean dark) {
    modules[y][x] = dark;
    function[y][x] = true;
  }

  private void drawFunctionPatterns() {
    for (int i = 0; i < size; i++) {
      set(6, i, i % 2 == 0);
      set(i, 6, i % 2 == 0);
    }
    finder(3, 3);
    finder(size - 4, 3);
    finder(3, size - 4);
    int[] pos = alignmentPositions(version);
    int n = pos.length;
    for (int i = 0; i < n; i++)
      for (int j = 0; j < n; j++)
        if (!(i == 0 && j == 0 || i == 0 && j == n - 1 || i == n - 1 && j == 0)) alignment(pos[i], pos[j]);
    drawFormatBits(0); // reserve
    drawVersion();
  }

  private void finder(int x, int y) {
    for (int dy = -4; dy <= 4; dy++)
      for (int dx = -4; dx <= 4; dx++) {
        int d = Math.max(Math.abs(dx), Math.abs(dy));
        int xx = x + dx, yy = y + dy;
        if (xx >= 0 && xx < size && yy >= 0 && yy < size) set(xx, yy, d != 2 && d != 4);
      }
  }

  private void alignment(int x, int y) {
    for (int dy = -2; dy <= 2; dy++)
      for (int dx = -2; dx <= 2; dx++) set(x + dx, y + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
  }

  static int[] alignmentPositions(int ver) {
    if (ver == 1) return new int[0];
    int n = ver / 7 + 2;
    int step = (ver * 8 + n * 3 + 5) / (n * 4 - 4) * 2;
    int[] r = new int[n];
    r[0] = 6;
    for (int i = n - 1, p = ver * 4 + 10; i >= 1; i--, p -= step) r[i] = p;
    return r;
  }

  /** 15-bit format word: 2 ECC bits, 3 mask bits, BCH(15,5), XOR 0x5412. */
  static int formatWord(Ecc ecc, int mask) {
    int data = ecc.formatBits << 3 | mask;
    int rem = data;
    for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
    return (data << 10 | rem) ^ 0x5412;
  }

  /** 18-bit version word: 6 version bits, BCH(18,6). */
  static int versionWord(int ver) {
    int rem = ver;
    for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
    return ver << 12 | rem;
  }

  private static boolean bit(int x, int i) {
    return ((x >>> i) & 1) != 0;
  }

  private void drawFormatBits(int mask) {
    int bits = formatWord(ecc, mask);
    for (int i = 0; i <= 5; i++) set(8, i, bit(bits, i));
    set(8, 7, bit(bits, 6));
    set(8, 8, bit(bits, 7));
    set(7, 8, bit(bits, 8));
    for (int i = 9; i < 15; i++) set(14 - i, 8, bit(bits, i));
    for (int i = 0; i < 8; i++) set(size - 1 - i, 8, bit(bits, i));
    for (int i = 8; i < 15; i++) set(8, size - 15 + i, bit(bits, i));
    set(8, size - 8, true); // dark module
  }

  private void drawVersion() {
    if (version < 7) return;
    int bits = versionWord(version);
    for (int i = 0; i < 18; i++) {
      boolean b = bit(bits, i);
      int a = size - 11 + i % 3, c = i / 3;
      set(a, c, b);
      set(c, a, b);
    }
  }

  // ---------------------------------------------------------------- codewords

  static byte[] addEccAndInterleave(byte[] data, int ver, Ecc ecc) {
    int numBlocks = BLOCKS[ecc.index][ver];
    int blockEcc = ECC_PER_BLOCK[ecc.index][ver];
    int raw = rawDataModules(ver) / 8;
    int numShort = numBlocks - raw % numBlocks;
    int shortLen = raw / numBlocks;
    byte[][] blocks = new byte[numBlocks][];
    byte[] divisor = rsDivisor(blockEcc);
    for (int i = 0, k = 0; i < numBlocks; i++) {
      int datLen = shortLen - blockEcc + (i < numShort ? 0 : 1);
      byte[] dat = java.util.Arrays.copyOfRange(data, k, k + datLen);
      k += datLen;
      byte[] block = new byte[shortLen + 1];
      System.arraycopy(dat, 0, block, 0, datLen);
      System.arraycopy(rsRemainder(dat, divisor), 0, block, block.length - blockEcc, blockEcc);
      blocks[i] = block;
    }
    byte[] result = new byte[raw];
    for (int i = 0, k = 0; i < blocks[0].length; i++)
      for (int j = 0; j < numBlocks; j++)
        if (i != shortLen - blockEcc || j >= numShort) result[k++] = blocks[j][i];
    return result;
  }

  static byte[] rsDivisor(int degree) {
    byte[] r = new byte[degree];
    r[degree - 1] = 1;
    int root = 1;
    for (int i = 0; i < degree; i++) {
      for (int j = 0; j < r.length; j++) {
        r[j] = (byte) gfMul(r[j] & 0xFF, root);
        if (j + 1 < r.length) r[j] ^= r[j + 1];
      }
      root = gfMul(root, 0x02);
    }
    return r;
  }

  static byte[] rsRemainder(byte[] data, byte[] divisor) {
    byte[] r = new byte[divisor.length];
    for (byte b : data) {
      int factor = (b ^ r[0]) & 0xFF;
      System.arraycopy(r, 1, r, 0, r.length - 1);
      r[r.length - 1] = 0;
      for (int i = 0; i < r.length; i++) r[i] ^= (byte) gfMul(divisor[i] & 0xFF, factor);
    }
    return r;
  }

  /** GF(2^8) multiply modulo x^8+x^4+x^3+x^2+1. */
  static int gfMul(int x, int y) {
    int z = 0;
    for (int i = 7; i >= 0; i--) {
      z = (z << 1) ^ ((z >>> 7) * 0x11D);
      z ^= ((y >>> i) & 1) * x;
    }
    return z;
  }

  private void drawCodewords(byte[] data) {
    int i = 0;
    for (int right = size - 1; right >= 1; right -= 2) {
      if (right == 6) right = 5;
      for (int vert = 0; vert < size; vert++)
        for (int j = 0; j < 2; j++) {
          int x = right - j;
          boolean upward = ((right + 1) & 2) == 0;
          int y = upward ? size - 1 - vert : vert;
          if (!function[y][x] && i < data.length * 8) {
            modules[y][x] = bit(data[i >>> 3], 7 - (i & 7));
            i++;
          }
        }
    }
  }

  static boolean maskBit(int mask, int x, int y) {
    switch (mask) {
      case 0: return (x + y) % 2 == 0;
      case 1: return y % 2 == 0;
      case 2: return x % 3 == 0;
      case 3: return (x + y) % 3 == 0;
      case 4: return (x / 3 + y / 2) % 2 == 0;
      case 5: return x * y % 2 + x * y % 3 == 0;
      case 6: return (x * y % 2 + x * y % 3) % 2 == 0;
      case 7: return ((x + y) % 2 + x * y % 3) % 2 == 0;
      default: throw new IllegalArgumentException("mask");
    }
  }

  private void applyMask(int mask) {
    for (int y = 0; y < size; y++)
      for (int x = 0; x < size; x++) if (!function[y][x] && maskBit(mask, x, y)) modules[y][x] = !modules[y][x];
  }

  // ---------------------------------------------------------------- penalty (ZXing MaskUtil rules)

  private boolean at(int x, int y, boolean rows) {
    return rows ? modules[y][x] : modules[x][y];
  }

  int penalty() {
    int p = 0;
    for (int pass = 0; pass < 2; pass++) {
      boolean rows = pass == 0;
      for (int a = 0; a < size; a++) {
        int run = 0;
        boolean prev = false;
        for (int b = 0; b < size; b++) {
          boolean v = at(b, a, rows);
          if (b > 0 && v == prev) run++;
          else {
            if (run >= 5) p += 3 + (run - 5);
            run = 1;
            prev = v;
          }
        }
        if (run >= 5) p += 3 + (run - 5);
      }
    }
    for (int y = 0; y < size - 1; y++)
      for (int x = 0; x < size - 1; x++) {
        boolean v = modules[y][x];
        if (v == modules[y][x + 1] && v == modules[y + 1][x] && v == modules[y + 1][x + 1]) p += 3;
      }
    for (int y = 0; y < size; y++)
      for (int x = 0; x < size; x++) {
        if (x + 6 < size && finderLike(x, y, true)) p += 40;
        if (y + 6 < size && finderLike(y, x, false)) p += 40;
      }
    int dark = 0;
    for (boolean[] row : modules) for (boolean v : row) if (v) dark++;
    int total = size * size;
    p += Math.abs(dark * 2 - total) * 10 / total * 10;
    return p;
  }

  /** 1:1:3:1:1 at b..b+6 along line a, with four light modules before or after. */
  private boolean finderLike(int b, int a, boolean rows) {
    boolean[] pat = {true, false, true, true, true, false, true};
    for (int i = 0; i < 7; i++) if (at(b + i, a, rows) != pat[i]) return false;
    return lightRun(b - 4, b, a, rows) || lightRun(b + 7, b + 11, a, rows);
  }

  private boolean lightRun(int from, int to, int a, boolean rows) {
    if (from < 0 || to > size) return false;
    for (int i = from; i < to; i++) if (at(i, a, rows)) return false;
    return true;
  }

  private static final class BitBuffer {
    private final java.util.BitSet bits = new java.util.BitSet();
    int length;

    void append(int value, int count) {
      for (int i = count - 1; i >= 0; i--) bits.set(length++, ((value >>> i) & 1) != 0);
    }

    int get(int i) {
      return bits.get(i) ? 1 : 0;
    }
  }
}
