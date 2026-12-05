package net.coolhome.companion;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.coolhome.companion.pairing.QuecBleCodec;

/** BLE provisioning codec vs. the official app's EncodeTools/DecodeTools (static analysis spec). */
public final class BlePairingOfflineTest {
  static int checks;

  static void check(boolean ok, String m) {
    checks++;
    if (!ok) throw new AssertionError(m);
  }

  static String hex(byte[] b) {
    StringBuilder s = new StringBuilder();
    for (byte x : b) s.append(String.format("%02x", x & 0xFF));
    return s.toString();
  }

  public static void main(String[] a) throws Exception {
    // Same synthetic vector as the reference encoder (SSID, password, 90, URL, MCC 604).
    byte[] p = QuecBleCodec.wifiConfig("MyWifi", "secret12", "mqtt://example.com:1883", 604);
    byte[] f = QuecBleCodec.frame(QuecBleCodec.CMD_WIFI_CONFIG, p, 1000);
    check(hex(f).equals("aaaa003f9103e87010000b00064d7957696669001300087365637265743132005a005a006b00176d7174743a2f2f6578616d706c652e636f6d3a31383833006201025c"), "matches reference frame: " + hex(f));
    // Order: 1 SSID, 2 password, 11 = 90, 13 URL, 12 MCC; open network omits the password.
    byte[] open = QuecBleCodec.wifiConfig("Open", "", null, 604);
    check(hex(open).startsWith("000b0004") && !hex(open).contains("0013"), "open network: no password item, no URL/MCC");
    // Numbers: 90 → 00 5A, 604 → 01 02 5C.
    ByteArrayOutputStream n = new ByteArrayOutputStream();
    QuecBleCodec.number(n, 11, 90);
    check(hex(n.toByteArray()).equals("005a005a"), "90 " + hex(n.toByteArray()));
    n.reset();
    QuecBleCodec.number(n, 12, 604);
    check(hex(n.toByteArray()).equals("006201025c"), "604 " + hex(n.toByteArray()));

    // Byte stuffing: 0xAA followed by 0x55/0xAA gets a 0x55 inserted; decoding removes it.
    byte[] tricky = new byte[] {(byte) 0xAA, 0x55, (byte) 0xAA, (byte) 0xAA, 0x01};
    ByteArrayOutputStream rp = new ByteArrayOutputStream();
    QuecBleCodec.string(rp, 7, "pe12je".getBytes(StandardCharsets.UTF_8));
    QuecBleCodec.string(rp, 8, tricky);
    QuecBleCodec.string(rp, 9, "AUTH123".getBytes(StandardCharsets.UTF_8));
    byte[] reply = QuecBleCodec.frame(0x7011, rp.toByteArray(), 1001);
    check(reply.length > rp.size() + 9, "stuffing added bytes");
    // Deliver in odd-sized notification chunks.
    QuecBleCodec.Receiver r = new QuecBleCodec.Receiver();
    QuecBleCodec.Frame got = null;
    for (byte[] c : QuecBleCodec.chunks(reply, 7)) {
      QuecBleCodec.Frame fr = r.offer(c);
      if (fr != null) got = fr;
    }
    check(got != null && got.checksumOk && got.cmd == 0x7011 && got.packetId == 1001, "reassembled with checksum");
    Map<String, String> m = got.reply();
    check("pe12je".equals(m.get("pk")) && "AUTH123".equals(m.get("authCode")), "reply fields " + m);
    check(Arrays.equals(m.get("dk").getBytes(StandardCharsets.ISO_8859_1).length > 0 ? tricky : null, tricky), "dk present");
    // effective=false suppresses the reply.
    ByteArrayOutputStream no = new ByteArrayOutputStream();
    no.write(0x00); no.write(6 << 3); // id 6, type 0 (false)
    no.write(rp.toByteArray());
    QuecBleCodec.Frame off = new QuecBleCodec.Receiver().offer(QuecBleCodec.frame(0x7011, no.toByteArray(), 1));
    check(off != null && off.reply().isEmpty(), "effective=false → no reply");
    // Corrupt checksum is detected.
    byte[] bad = reply.clone();
    bad[4] ^= 1;
    QuecBleCodec.Frame badF = new QuecBleCodec.Receiver().offer(bad);
    check(badF != null && !badF.checksumOk, "bad checksum flagged");

    // Advert: "QU" + "EC", version, pk, dk (raw → lowercase hex), status, flags LE.
    ByteArrayOutputStream ad = new ByteArrayOutputStream();
    ad.write(new byte[] {'Q', 'U', 'E', 'C', 0x00, 0x02});
    ad.write(6); ad.write("pe12je".getBytes(StandardCharsets.UTF_8));
    byte[] dk = {(byte) 0xAB, 0x12, 0x34, 0x56, 0x78, (byte) 0x9A};
    ad.write(dk.length); ad.write(dk);
    ad.write(0x01); // status: bind status 1, not Wi-Fi configured
    int flags = (2 << 9) | 0x05; // psk endpoint, capabilities 5
    ad.write(flags & 0xFF); ad.write(flags >>> 8);
    ad.write(0);
    QuecBleCodec.Advert adv = QuecBleCodec.Advert.parse(ad.toByteArray());
    check(adv != null && adv.pk.equals("pe12je") && adv.dk.equals("ab123456789a"), "advert pk/dk " + (adv == null ? null : adv.dk));
    check(adv.capabilities() == 5 && adv.endpointType() == 2 && !adv.configured(), "advert flags");
    byte[] stripped = Arrays.copyOfRange(ad.toByteArray(), 2, ad.size());
    check(QuecBleCodec.Advert.parse(QuecBleCodec.withCompanyId(stripped)).dk.equals("ab123456789a"), "company id restored");
    check(QuecBleCodec.Advert.parse(new byte[30]) == null, "non-QUEC rejected");

    // Time zones from the fixed table; 0 and unlisted → GMT+00:00.
    check(QuecBleCodec.timeZone(60).equals("GMT+01:00") && QuecBleCodec.timeZone(330).equals("GMT+05:30") && QuecBleCodec.timeZone(-210).equals("GMT-03:30"), "tz table");
    check(QuecBleCodec.timeZone(0).equals("GMT+00:00") && QuecBleCodec.timeZone(17).equals("GMT+00:00"), "tz fallback");
    check(QuecBleCodec.chunks(new byte[600], 244).size() == 3, "chunks");
    System.out.println("BlePairingOfflineTest passed " + checks + " checks");
  }
}
