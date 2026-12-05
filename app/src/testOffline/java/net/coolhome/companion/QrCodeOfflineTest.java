package net.coolhome.companion;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Checks the QR encoder against ISO/IEC 18004 reference values (format and version words, the
 * Annex I 1-M Reed-Solomon example, capacities, alignment centres) and decodes every generated
 * symbol with an independent reader (own function-module map, zigzag, de-interleave, syndrome
 * check, byte-mode parse).
 */
public final class QrCodeOfflineTest {
  private static int checks;

  private static void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  // Independent GF(256) with log/antilog tables (generator 2, poly 0x11D).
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

  /** True when the codeword polynomial vanishes at alpha^0..alpha^(ecc-1). */
  static boolean syndromesZero(int[] cw, int ecc) {
    for (int i = 0; i < ecc; i++) {
      int s = 0;
      for (int c : cw) s = mul(s, EXP[i]) ^ c;
      if (s != 0) return false;
    }
    return true;
  }

  static final int[][] ECC = {
    {7, 10, 15, 20, 26, 18, 20, 24, 30, 18}, {10, 16, 26, 18, 24, 16, 18, 22, 22, 26},
    {13, 22, 18, 26, 18, 24, 18, 22, 20, 24}, {17, 28, 22, 16, 22, 28, 26, 26, 24, 28}};
  static final int[][] BLK = {
    {1, 1, 1, 1, 1, 2, 2, 2, 2, 4}, {1, 1, 1, 2, 2, 4, 4, 4, 5, 5},
    {1, 1, 2, 2, 4, 4, 6, 6, 8, 8}, {1, 1, 2, 4, 4, 4, 5, 6, 8, 8}};
  // ISO table 1: total codewords per version 1..10.
  static final int[] TOTAL = {26, 44, 70, 100, 134, 172, 196, 242, 292, 346};
  // ISO table E.1 alignment centres.
  static final int[][] ALIGN = {{}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34}, {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50}};

  static String decode(QrCode q) {
    int n = q.size, v = (n - 17) / 4;
    boolean[][] fn = new boolean[n][n];
    for (int y = 0; y < n; y++)
      for (int x = 0; x < n; x++) {
        if (x == 6 || y == 6) fn[y][x] = true;
        if (x <= 8 && y <= 8 || x >= n - 8 && y <= 8 || x <= 8 && y >= n - 8) fn[y][x] = true;
        if (v >= 7 && (x >= n - 11 && x <= n - 9 && y <= 5 || y >= n - 11 && y <= n - 9 && x <= 5)) fn[y][x] = true;
      }
    int[] al = ALIGN[v - 1];
    for (int a : al)
      for (int b : al) {
        if (a == 6 && b == 6 || a == 6 && b == al[al.length - 1] || a == al[al.length - 1] && b == 6) continue;
        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) fn[b + dy][a + dx] = true;
      }
    // Finder centres and dark module.
    check(q.get(3, 3) && q.get(n - 4, 3) && q.get(3, n - 4), "finder centres dark");
    check(!q.get(1, 1) && q.get(0, 0) && !q.get(7, 7) && q.get(6, 0), "finder rings");
    check(q.get(8, n - 8), "dark module");
    for (int i = 8; i < n - 8; i++) check(q.get(i, 6) == (i % 2 == 0) && q.get(6, i) == (i % 2 == 0), "timing");
    // Format word, both copies.
    int f1 = 0, f2 = 0;
    int[][] c1 = {{8, 0}, {8, 1}, {8, 2}, {8, 3}, {8, 4}, {8, 5}, {8, 7}, {8, 8}, {7, 8}, {5, 8}, {4, 8}, {3, 8}, {2, 8}, {1, 8}, {0, 8}};
    for (int i = 0; i < 15; i++) if (q.get(c1[i][0], c1[i][1])) f1 |= 1 << i;
    for (int i = 0; i < 8; i++) if (q.get(n - 1 - i, 8)) f2 |= 1 << i;
    for (int i = 8; i < 15; i++) if (q.get(8, n - 15 + i)) f2 |= 1 << i;
    check(f1 == f2, "format copies agree");
    int fmt = f1 ^ 0x5412;
    int eccBits = fmt >>> 13, mask = (fmt >>> 10) & 7;
    int level = eccBits == 1 ? 0 : eccBits == 0 ? 1 : eccBits == 3 ? 2 : 3;
    check(mask == q.mask && level == q.ecc.ordinal(), "format says level/mask");
    // Zigzag read, unmasking with the spec's mask conditions.
    List<Integer> bits = new ArrayList<>();
    boolean up = false;
    for (int right = n - 1; right >= 1; right -= 2) {
      if (right == 6) right = 5;
      up = !up;
      for (int k = 0; k < n; k++) {
        int y = up ? n - 1 - k : k;
        for (int x = right; x >= right - 1; x--) {
          if (fn[y][x]) continue;
          int i = y, j = x;
          boolean m;
          switch (mask) {
            case 0: m = (i + j) % 2 == 0; break;
            case 1: m = i % 2 == 0; break;
            case 2: m = j % 3 == 0; break;
            case 3: m = (i + j) % 3 == 0; break;
            case 4: m = (i / 2 + j / 3) % 2 == 0; break;
            case 5: m = (i * j) % 2 + (i * j) % 3 == 0; break;
            case 6: m = ((i * j) % 2 + (i * j) % 3) % 2 == 0; break;
            default: m = ((i * j) % 3 + (i + j) % 2) % 2 == 0;
          }
          bits.add(q.get(x, y) ^ m ? 1 : 0);
        }
      }
    }
    int total = TOTAL[v - 1];
    check(bits.size() / 8 == total, "codeword count v" + v);
    int[] cw = new int[total];
    for (int i = 0; i < total * 8; i++) cw[i / 8] = cw[i / 8] << 1 | bits.get(i);
    int e = ECC[level][v - 1], nb = BLK[level][v - 1];
    int dataTotal = total - e * nb, shortData = dataTotal / nb, longs = dataTotal % nb;
    int[][] blocks = new int[nb][];
    for (int b = 0; b < nb; b++) blocks[b] = new int[shortData + (b >= nb - longs ? 1 : 0) + e];
    int k = 0;
    for (int i = 0; i <= shortData; i++)
      for (int b = 0; b < nb; b++) if (i < blocks[b].length - e) blocks[b][i] = cw[k++];
    for (int i = 0; i < e; i++) for (int b = 0; b < nb; b++) blocks[b][blocks[b].length - e + i] = cw[k++];
    List<Integer> data = new ArrayList<>();
    for (int[] blk : blocks) {
      check(syndromesZero(blk, e), "RS syndromes zero");
      for (int i = 0; i < blk.length - e; i++) data.add(blk[i]);
    }
    // Byte-mode parse.
    int pos = 0;
    int[] dbits = new int[data.size() * 8];
    for (int i = 0; i < dbits.length; i++) dbits[i] = (data.get(i / 8) >>> (7 - i % 8)) & 1;
    int mode = 0;
    for (int i = 0; i < 4; i++) mode = mode << 1 | dbits[pos++];
    check(mode == 4, "byte mode");
    int cc = v <= 9 ? 8 : 16, len = 0;
    for (int i = 0; i < cc; i++) len = len << 1 | dbits[pos++];
    byte[] out = new byte[len];
    for (int b = 0; b < len; b++) {
      int x = 0;
      for (int i = 0; i < 8; i++) x = x << 1 | dbits[pos++];
      out[b] = (byte) x;
    }
    return new String(out, StandardCharsets.UTF_8);
  }

  public static void main(String[] args) {
    // Format words (ISO 18004 table C.1 / Annex C examples).
    check(QrCode.formatWord(QrCode.Ecc.L, 0) == 0b111011111000100, "format L0");
    check(QrCode.formatWord(QrCode.Ecc.M, 0) == 0b101010000010010, "format M0");
    check(QrCode.formatWord(QrCode.Ecc.Q, 0) == 0b011010101011111, "format Q0");
    check(QrCode.formatWord(QrCode.Ecc.H, 0) == 0b001011010001001, "format H0");
    check(QrCode.formatWord(QrCode.Ecc.M, 5) == 0b100000011001110, "format M5 (Annex C example)");
    // Version word (Annex D): version 7 = 000111 110010010100.
    check(QrCode.versionWord(7) == 0b000111110010010100, "version 7 word");
    check(QrCode.versionWord(10) == 0b001010010011010011, "version 10 word");
    // Annex I: 1-M "01234567" data codewords and their 10 EC codewords.
    int[] d = {0x10, 0x20, 0x0C, 0x56, 0x61, 0x80, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11};
    int[] want = {0xA5, 0x24, 0xD4, 0xC1, 0xED, 0x36, 0xC7, 0x87, 0x2C, 0x55};
    byte[] db = new byte[d.length];
    for (int i = 0; i < d.length; i++) db[i] = (byte) d[i];
    byte[] got = QrCode.rsRemainder(db, QrCode.rsDivisor(10));
    for (int i = 0; i < 10; i++) check((got[i] & 0xFF) == want[i], "Annex I EC codeword " + i);
    // Capacities (ISO table 7, byte mode).
    int[][] byteCap = {{17, 14, 11, 7}, {271, 213, 151, 119}};
    QrCode.Ecc[] lv = QrCode.Ecc.values();
    for (int l = 0; l < 4; l++) {
      for (int vi = 0; vi < 2; vi++) {
        int ver = vi == 0 ? 1 : 10, cc = ver <= 9 ? 8 : 16;
        check((QrCode.dataCodewords(ver, lv[l]) * 8 - 4 - cc) / 8 == byteCap[vi][l], "byte capacity v" + ver + lv[l]);
      }
      for (int ver = 1; ver <= 10; ver++)
        check(QrCode.dataCodewords(ver, lv[l]) + ECC[l][ver - 1] * BLK[l][ver - 1] == TOTAL[ver - 1], "total codewords v" + ver);
    }
    for (int ver = 1; ver <= 10; ver++) check(Arrays.equals(QrCode.alignmentPositions(ver), ALIGN[ver - 1]), "alignment v" + ver);
    // Round trips across lengths, levels and all masks.
    Random r = new Random(7);
    String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-";
    for (QrCode.Ecc e : lv)
      for (int len : new int[] {1, 6, 14, 17, 32, 60, 100, 119}) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) sb.append(alphabet.charAt(r.nextInt(alphabet.length())));
        String s = sb.toString();
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        int maxCap = (QrCode.dataCodewords(10, e) * 8 - 20) / 8;
        if (bytes.length > maxCap) continue;
        QrCode best = QrCode.encode(s, e);
        check(decode(best).equals(s), "round trip " + e + " len " + len);
        for (int m = 0; m < 8; m++) {
          QrCode q = QrCode.encode(bytes, e, m);
          check(q.mask == m, "forced mask");
          check(decode(q).equals(s), "round trip " + e + " mask " + m + " len " + len);
          check(best.penalty() <= q.penalty(), "chosen mask has the lowest penalty");
        }
      }
    check(decode(QrCode.encode("Ünïcode ✓", QrCode.Ecc.M)).equals("Ünïcode ✓"), "UTF-8");
    try {
      QrCode.encode(new String(new char[400]).replace('\0', 'x'), QrCode.Ecc.L);
      check(false, "too long must fail");
    } catch (IllegalArgumentException expected) {
    }
    System.out.println("QrCodeOfflineTest: " + checks + " checks passed");
  }
}
