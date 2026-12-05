package net.coolhome.companion.pairing;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Quectel BLE Wi-Fi provisioning framing, as the official app V1.2.5 encodes it (blesdk
 * EncodeTools / DecodeTools, unencrypted for pairing): AA AA | len u16 | sum8 | packetId u16 |
 * cmd u16 | TTLV payload, with 0x55 stuffed after an 0xAA that precedes 0x55 or 0xAA.
 */
public final class QuecBleCodec {
  private QuecBleCodec() {}

  public static final int CMD_WIFI_CONFIG = 0x7010;
  public static final int ID_SSID = 1, ID_PASSWORD = 2, ID_TIMEOUT = 11, ID_MCC = 12, ID_URL = 13;
  public static final int ID_EFFECTIVE = 6, ID_PK = 7, ID_DK = 8, ID_AUTH = 9;

  // ------------------------------------------------------------ TTLV

  static void header(ByteArrayOutputStream out, int id, int type) {
    int h = ((id << 3) & 0xFFF8) | (type & 7);
    out.write(h >>> 8);
    out.write(h & 0xFF);
  }

  public static void string(ByteArrayOutputStream out, int id, byte[] data) {
    if (data.length > 0xFFFF) throw new IllegalArgumentException("Too long");
    header(out, id, 3);
    out.write(data.length >>> 8);
    out.write(data.length & 0xFF);
    out.write(data, 0, data.length);
  }

  /** Integer number: descriptor (sign bit7, decimals bits6..3 = 0, byteCount-1 bits2..0) + minimal BE magnitude. */
  public static void number(ByteArrayOutputStream out, int id, long v) {
    header(out, id, 2);
    boolean neg = v < 0;
    long m = Math.abs(v);
    int n = 1;
    while (n < 8 && (m >>> (8 * n)) != 0) n++;
    out.write((neg ? 0x80 : 0) | (n - 1));
    for (int i = n - 1; i >= 0; i--) out.write((int) ((m >>> (8 * i)) & 0xFF));
  }

  /** The 0x7010 Wi-Fi config payload, in the official order. */
  public static byte[] wifiConfig(String ssid, String password, String mqttUrl, Integer mcc) {
    ByteArrayOutputStream p = new ByteArrayOutputStream();
    string(p, ID_SSID, ssid.getBytes(StandardCharsets.UTF_8));
    if (password != null && !password.isEmpty()) string(p, ID_PASSWORD, password.getBytes(StandardCharsets.UTF_8));
    number(p, ID_TIMEOUT, 90);
    if (mqttUrl != null && !mqttUrl.isEmpty()) {
      string(p, ID_URL, mqttUrl.getBytes(StandardCharsets.UTF_8));
      if (mcc != null) number(p, ID_MCC, mcc);
    }
    return p.toByteArray();
  }

  // ------------------------------------------------------------ framing

  public static byte[] frame(int cmd, byte[] payload, int packetId) {
    byte[] body = new byte[4 + payload.length];
    body[0] = (byte) (packetId >>> 8);
    body[1] = (byte) packetId;
    body[2] = (byte) (cmd >>> 8);
    body[3] = (byte) cmd;
    System.arraycopy(payload, 0, body, 4, payload.length);
    int sum = 0;
    for (byte b : body) sum += b & 0xFF;
    int len = payload.length + 5;
    byte[] raw = new byte[5 + body.length];
    raw[0] = (byte) 0xAA;
    raw[1] = (byte) 0xAA;
    raw[2] = (byte) (len >>> 8);
    raw[3] = (byte) len;
    raw[4] = (byte) sum;
    System.arraycopy(body, 0, raw, 5, body.length);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(raw[0]);
    out.write(raw[1]);
    for (int i = 2; i < raw.length; i++) {
      out.write(raw[i]);
      if ((raw[i] & 0xFF) == 0xAA && i + 1 < raw.length && ((raw[i + 1] & 0xFF) == 0x55 || (raw[i + 1] & 0xFF) == 0xAA))
        out.write(0x55);
    }
    return out.toByteArray();
  }

  /** Splits a frame into write chunks. */
  public static List<byte[]> chunks(byte[] frame, int size) {
    List<byte[]> l = new ArrayList<>();
    for (int i = 0; i < frame.length; i += size) {
      byte[] c = new byte[Math.min(size, frame.length - i)];
      System.arraycopy(frame, i, c, 0, c.length);
      l.add(c);
    }
    return l;
  }

  /** Reassembles notified bytes into frames; returns null until a whole, valid frame has arrived. */
  public static final class Receiver {
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

    public synchronized Frame offer(byte[] data) {
      buf.write(data, 0, data.length);
      byte[] all = buf.toByteArray();
      int start = -1;
      for (int i = 0; i + 1 < all.length; i++)
        if ((all[i] & 0xFF) == 0xAA && (all[i + 1] & 0xFF) == 0xAA) {
          start = i;
          break;
        }
      if (start < 0) {
        if (all.length > 4096) buf.reset();
        return null;
      }
      // Unstuff after the two header bytes until the length field says the frame is complete.
      ByteArrayOutputStream u = new ByteArrayOutputStream();
      for (int i = start + 2; i < all.length; i++) {
        u.write(all[i]);
        if ((all[i] & 0xFF) == 0xAA && i + 1 < all.length && (all[i + 1] & 0xFF) == 0x55) i++;
        if (u.size() >= 2) {
          byte[] cur = u.toByteArray();
          int len = ((cur[0] & 0xFF) << 8) | (cur[1] & 0xFF);
          if (len < 5 || len > 4096) {
            buf.reset();
            return null;
          }
          if (cur.length == len + 2) {
            buf.reset();
            buf.write(all, i + 1, all.length - (i + 1));
            return Frame.parse(cur);
          }
        }
      }
      return null;
    }
  }

  /** A decoded frame: cmd and TTLV items (strings as bytes, numbers as Long, bools as Boolean). */
  public static final class Frame {
    public final int packetId, cmd;
    public final boolean checksumOk;
    public final List<Map.Entry<Integer, Object>> items;

    Frame(int packetId, int cmd, boolean ok, List<Map.Entry<Integer, Object>> items) {
      this.packetId = packetId;
      this.cmd = cmd;
      this.checksumOk = ok;
      this.items = items;
    }

    /** {@code u} = len(2) sum(1) packetId(2) cmd(2) payload, unstuffed. */
    static Frame parse(byte[] u) {
      int sum = 0;
      for (int i = 3; i < u.length; i++) sum += u[i] & 0xFF;
      boolean ok = (sum & 0xFF) == (u[2] & 0xFF);
      int pid = ((u[3] & 0xFF) << 8) | (u[4] & 0xFF);
      int cmd = ((u[5] & 0xFF) << 8) | (u[6] & 0xFF);
      List<Map.Entry<Integer, Object>> items = new ArrayList<>();
      parseItems(u, 7, u.length, items);
      return new Frame(pid, cmd, ok, items);
    }

    /** The provisioning reply: pk, dk and authCode in one frame (official DR.analysisData). */
    public Map<String, String> reply() {
      Map<String, String> m = new LinkedHashMap<>();
      for (Map.Entry<Integer, Object> e : items) {
        Object v = e.getValue();
        if (e.getKey() == ID_EFFECTIVE && Boolean.FALSE.equals(v)) return new LinkedHashMap<>();
        String s = v instanceof byte[] ? new String((byte[]) v, StandardCharsets.UTF_8) : String.valueOf(v);
        if (e.getKey() == ID_PK) m.put("pk", s);
        else if (e.getKey() == ID_DK) m.put("dk", s);
        else if (e.getKey() == ID_AUTH) {
          m.put("authCode", s);
          break;
        }
      }
      return m;
    }
  }

  static int parseItems(byte[] b, int i, int end, List<Map.Entry<Integer, Object>> out) {
    while (i + 2 <= end) {
      int next = parseItem(b, i, end, out);
      if (next <= i) break;
      i = next;
    }
    return i;
  }

  /** Parses one item at {@code i}; returns the index after it, or {@code i} if it's malformed. */
  static int parseItem(byte[] b, int i, int end, List<Map.Entry<Integer, Object>> out) {
    int start = i;
    if (i + 2 > end) return start;
    int h = ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    i += 2;
    int id = h >>> 3, type = h & 7;
    Object v;
    switch (type) {
      case 0:
        v = Boolean.FALSE;
        break;
      case 1:
        v = Boolean.TRUE;
        break;
      case 2: {
        if (i >= end) return start;
        int d = b[i++] & 0xFF;
        int n = (d & 7) + 1;
        if (i + n > end) return start;
        long m = 0;
        for (int k = 0; k < n; k++) m = (m << 8) | (b[i++] & 0xFF);
        v = (d & 0x80) != 0 ? -m : m;
        break;
      }
      case 3:
      case 5: {
        if (i + 2 > end) return start;
        int len = ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
        i += 2;
        if (i + len > end) return start;
        v = java.util.Arrays.copyOfRange(b, i, i + len);
        i += len;
        break;
      }
      case 4: {
        if (i + 2 > end) return start;
        int count = ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
        i += 2;
        List<Map.Entry<Integer, Object>> nested = new ArrayList<>();
        for (int k = 0; k < count; k++) {
          int next = parseItem(b, i, end, nested);
          if (next <= i) return start;
          i = next;
        }
        v = nested;
        break;
      }
      default:
        return start;
    }
    out.add(new java.util.AbstractMap.SimpleEntry<>(id, v));
    return i;
  }

  // ------------------------------------------------------------ advertisement

  /** A "new" Quectel device from its manufacturer data (WITH the 2-byte company id "QU"). */
  public static final class Advert {
    public final String pk, dk;
    public final int version, status, flags;

    Advert(String pk, String dk, int version, int status, int flags) {
      this.pk = pk;
      this.dk = dk;
      this.version = version;
      this.status = status;
      this.flags = flags;
    }

    public int capabilities() {
      return flags & 0x0F;
    }

    /** 1 tcpAddr, 2 pskAddr, 3 tlsAddr, 4 cerAddr; 0 = send no address. */
    public int endpointType() {
      return (flags >>> 9) & 7;
    }

    /** Already set up on Wi-Fi (the app hides these). */
    public boolean configured() {
      return ((status >>> 2) & 1) == 1;
    }

    public static Advert parse(byte[] mfr) {
      if (mfr == null || mfr.length < 21) return null;
      if (mfr[0] != 'Q' || mfr[1] != 'U' || mfr[2] != 'E' || mfr[3] != 'C') return null;
      try {
        int version = ((mfr[4] & 0xFF) << 8) | (mfr[5] & 0xFF);
        int b = mfr[6] & 0xFF;
        String pk = new String(mfr, 7, b, StandardCharsets.UTF_8);
        int b2 = mfr[7 + b] & 0xFF;
        StringBuilder dk = new StringBuilder();
        for (int i = 0; i < b2; i++) dk.append(String.format(Locale.ROOT, "%02x", mfr[8 + b + i] & 0xFF));
        int status = mfr[8 + b + b2] & 0xFF;
        int flags = 0;
        if (mfr.length >= b + b2 + 11)
          flags = ((mfr[10 + b + b2] & 0xFF) << 8) | (mfr[9 + b + b2] & 0xFF);
        String d = dk.toString();
        if ((flags & 0x100) != 0 && d.endsWith("0")) d = d.substring(0, d.length() - 1);
        if ((flags & 0x1000) != 0) d = d.toUpperCase(Locale.ROOT);
        return new Advert(pk, d, version, status, flags);
      } catch (RuntimeException e) {
        return null;
      }
    }
  }

  /** Android strips the company id; put "QU" (0x5551 LE) back so the official offsets apply. */
  public static byte[] withCompanyId(byte[] stripped) {
    if (stripped == null) return null;
    byte[] m = new byte[stripped.length + 2];
    m[0] = 0x51;
    m[1] = 0x55;
    System.arraycopy(stripped, 0, m, 2, stripped.length);
    return m;
  }

  /** "GMT±HH:MM" from the official fixed table (current offset incl. DST); anything else → GMT+00:00. */
  public static String timeZone(int offsetMinutes) {
    int[] table = {-720, -660, -600, -540, -480, -420, -360, -300, -240, -210, -180, -120, -60, 60, 120, 180, 210, 240, 270, 300, 330, 345, 360, 390, 420, 480, 540, 570, 600, 630, 660, 720, 780};
    for (int t : table)
      if (t == offsetMinutes) {
        int a = Math.abs(t);
        return String.format(Locale.ROOT, "GMT%s%02d:%02d", t < 0 ? "-" : "+", a / 60, a % 60);
      }
    return "GMT+00:00";
  }
}
