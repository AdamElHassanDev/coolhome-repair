package net.coolhome.companion;

import java.util.*;
import net.coolhome.core.Capability;
import org.json.*;

/** Deterministic anonymized fixtures; no network, credentials or account snapshots. */
public final class ModelProfileTest {
  static int passed;

  interface Case {
    void run() throws Exception;
  }

  static void test(String name, Case c) throws Exception {
    c.run();
    passed++;
    System.out.println("PASS " + name);
  }

  static void eq(Object a, Object b) {
    if (!Objects.equals(a, b)) throw new AssertionError(a + " != " + b);
  }

  static void reject(Runnable r) {
    try {
      r.run();
    } catch (IllegalArgumentException | IllegalStateException expected) {
      return;
    }
    throw new AssertionError("Expected rejection");
  }

  static JSONObject schema() throws Exception {
    return new JSONObject(
        "{\"code\":200,\"data\":{\"properties\":["
            + "{\"code\":\"switch\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"temp_set\",\"dataType\":\"FLOAT\",\"subType\":\"RW\",\"specs\":{\"min\":\"16\",\"max\":\"88\",\"step\":\"0.5\",\"unit\":\"\"}},{\"code\":\"room_temp\",\"dataType\":\"FLOAT\",\"subType\":\"R\",\"specs\":{\"min\":\"-20\",\"max\":\"100\",\"step\":\"0.1\",\"unit\":\"℃"
            + " (Celsius)\"}},"
            + "{\"code\":\"temp_unit\",\"dataType\":\"ENUM\",\"subType\":\"RW\",\"specs\":[{\"value\":\"0\",\"name\":\"Unit\"},{\"value\":\"1\",\"name\":\"Unit\"}]},"
            + "{\"code\":\"mode\",\"dataType\":\"ENUM\",\"subType\":\"RW\",\"specs\":[{\"value\":\"0\",\"name\":\"Auto\"},{\"value\":\"1\",\"name\":\"Cool\"},{\"value\":\"2\",\"name\":\"Heat\"},{\"value\":\"3\",\"name\":\"Dry\"},{\"value\":\"4\",\"name\":\"Fan\"}]},"
            + "{\"code\":\"eco\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"display\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"examination_mode\",\"dataType\":\"BOOL\",\"subType\":\"RW\"}]}}");
  }

  static JSONObject row(String code, Object value, long timestamp) throws Exception {
    return new JSONObject()
        .put("resourceCode", code)
        .put("resourceValce", value)
        .put("createTime", Long.toString(timestamp));
  }

  static Map<String, Object> current() {
    Map<String, Object> m = new HashMap<>();
    m.put("temp_unit", "0");
    m.put("mode", "1");
    m.put("eco", false);
    return m;
  }

  public static void main(String[] args) throws Exception {
    test(
        "basic schema controls supported; no absent gear invented",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          eq(true, p.capabilities().get("switch").writable);
          eq(false, p.properties.containsKey("gear"));
          eq(false, p.capabilities().get("temp_set").writable);
        });
    test(
        "resourceValce typo decoded strictly",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          Map<String, ModelProfile.Observation> o =
              p.decodeRows(
                  new JSONArray()
                      .put(row("switch", "false", 100))
                      .put(row("room_temp", "22.5", 100)));
          eq(false, o.get("switch").value);
          eq(22.5, o.get("room_temp").value);
          eq("cloud-shadow", o.get("room_temp").evidence);
        });
    test(
        "invalid numeric and boolean values are unavailable",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          for (Object v :
              Arrays.asList("NaN", "Infinity", "undefined", "22x", "1e99999999", true, 101)) {
            eq(null, p.decodeValue("room_temp", v));
          }
          eq(null, p.decodeValue("switch", "1"));
          eq(null, p.decodeValue("switch", 1));
        });
    test(
        "target and measured unit remain separate",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          Map<String, ModelProfile.Observation> o =
              p.decodeRows(new JSONArray().put(row("temp_unit", "1", 100)));
          eq("°F", p.temperatureUnit(o));
          eq("℃ (Celsius)", p.properties.get("room_temp").unit);
          eq("", p.properties.get("temp_set").unit);
        });
    test(
        "Celsius range verified explicitly; 88C always rejected",
        () -> {
          ModelProfile p =
              ModelProfile.fromTsl(schema())
                  .verifyCelsiusRange(16, 31, 0.5, "model panel module933 fixture");
          eq(true, p.capabilities().get("temp_set").writable);
          eq(24.5, p.validateCommand("temp_set", 24.5, current()));
          reject(() -> p.validateCommand("temp_set", 88, current()));
          reject(() -> p.validateCommand("temp_set", 24.25, current()));
        });
    test(
        "Auto Fan Eco and unknown block target commands",
        () -> {
          ModelProfile p =
              ModelProfile.fromTsl(schema())
                  .verifyCelsiusRange(16, 31, 0.5, "model panel module933 fixture");
          for (String mode : Arrays.asList("0", "4", "99")) {
            Map<String, Object> m = current();
            m.put("mode", mode);
            reject(() -> p.validateCommand("temp_set", 24, m));
          }
          Map<String, Object> m = current();
          m.put("eco", true);
          reject(() -> p.validateCommand("temp_set", 24, m));
          m.remove("eco");
          reject(() -> p.validateCommand("temp_set", 24, m));
        });
    test(
        "Fahrenheit or missing unit never receives Celsius command",
        () -> {
          ModelProfile p =
              ModelProfile.fromTsl(schema())
                  .verifyCelsiusRange(16, 31, 0.5, "model panel module933 fixture");
          Map<String, Object> m = current();
          m.put("temp_unit", "1");
          reject(() -> p.validateCommand("temp_set", 24, m));
          m.remove("temp_unit");
          reject(() -> p.validateCommand("temp_set", 24, m));
        });
    test(
        "generic advanced defaults remain candidates",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          eq(Capability.Confidence.CANDIDATE, p.capabilities().get("display").confidence);
          eq(false, p.capabilities().get("display").writable);
        });
    test(
        "model whitelist advanced requires recent report",
        () -> {
          ModelProfile p =
              ModelProfile.fromTsl(schema())
                  .verifyModelControls(
                      Collections.singleton("display"),
                      Collections.emptyMap(),
                      "actual model panel fixture");
          Map<String, ModelProfile.Observation> old =
              p.decodeRows(new JSONArray().put(row("display", "true", 100)));
          eq(false, p.capabilities(old, 10000, 1000).get("display").writable);
          eq(true, p.capabilities(old, 101, 1000).get("display").writable);
        });
    test(
        "inspection and unit writes never enabled",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          reject(
              () ->
                  p.verifyModelControls(
                      Collections.singleton("examination_mode"),
                      Collections.emptyMap(),
                      "fixture"));
          Map<String, Set<String>> e = new HashMap<>();
          e.put("temp_unit", Collections.singleton("0"));
          reject(() -> p.verifyModelControls(Collections.emptySet(), e, "fixture"));
        });
    test(
        "older attributes cannot overwrite newer observation",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          Map<String, ModelProfile.Observation> o =
              p.decodeRows(
                  new JSONArray().put(row("switch", "true", 200)).put(row("switch", "false", 100)));
          eq(true, o.get("switch").value);
          eq(200L, o.get("switch").reportedAtMs);
        });
    test(
        "same timestamp conflict fails closed",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          Map<String, ModelProfile.Observation> o =
              p.decodeRows(
                  new JSONArray().put(row("switch", "true", 100)).put(row("switch", "false", 100)));
          eq(false, o.get("switch").valid);
        });
    test(
        "missing timestamp cannot prove freshness",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          JSONObject row = row("switch", "true", 100);
          row.remove("createTime");
          ModelProfile.Observation o = p.decodeRows(new JSONArray().put(row)).get("switch");
          eq(true, o.valid);
          eq(false, o.isRecent(100, 1000));
        });
    test(
        "duplicate TSL properties excluded",
        () -> {
          JSONObject s = schema();
          JSONArray a = s.getJSONObject("data").getJSONArray("properties");
          a.put(a.getJSONObject(0));
          ModelProfile p = ModelProfile.fromTsl(s);
          eq(false, p.properties.containsKey("switch"));
        });
    test(
        "unknown enum and missing values rejected",
        () -> {
          ModelProfile p = ModelProfile.fromTsl(schema());
          eq(null, p.decodeValue("mode", "5"));
          eq(null, p.decodeValue("mode", "1.0"));
          eq("1", p.decodeValue("mode", 1));
          JSONObject r = row("switch", "true", 100);
          r.remove("resourceValce");
          eq(false, p.decodeRows(new JSONArray().put(r)).get("switch").valid);
        });
    System.out.println(
        passed + " model-profile tests passed; no hardware commands or account data used.");
  }
}
