package net.coolhome.companion;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Validates device-originated MQTT envelopes before they enter authoritative state. Transport
 * authentication and actual MQTT retained metadata must be supplied by the caller. Cloud SENDACK is
 * never proof of device execution. This class does not mutate correlation state.
 */
public final class DeviceFeedback {
  private static final long REPORT_AGE_MS = 90_000L,
      READ_CLOCK_SKEW_MS = 300_000L,
      FUTURE_SKEW_MS = 300_000L;
  private static final Pattern CODE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");

  private DeviceFeedback() {}

  public static final class Feedback {
    public final Map<String, Object> raw;
    public final long timestamp, readId;
    public final Boolean online;
    public final boolean propertyReport;
    public final String type;

    private Feedback(
        Map<String, Object> raw,
        long timestamp,
        long readId,
        Boolean online,
        boolean propertyReport,
        String type) {
      this.raw = Collections.unmodifiableMap(new LinkedHashMap<>(raw));
      this.timestamp = timestamp;
      this.readId = readId;
      this.online = online;
      this.propertyReport = propertyReport;
      this.type = type;
    }
  }

  /**
   * Returns null for unrelated, stale, retained, uncorrelated or malformed events. READRESP allows
   * up to five minutes of wall-clock offset, because a still-pending read ID independently
   * correlates it to a caller request. Callers must expire their pending read IDs. Unsolicited
   * REPORT and ONLINE events must be younger than ninety seconds. A newer valid ONLINE event
   * carries presence only; it must not confirm property commands.
   */
  public static Feedback parse(
      JSONObject envelope,
      String pk,
      String dk,
      Set<Long> pendingReadIds,
      long lastTimestamp,
      long nowMs) {
    if (envelope == null || pk == null || pk.isEmpty() || dk == null || dk.isEmpty() || nowMs < 0)
      return null;
    // QuecMqttStream normalizes transport callbacks as {cmd:"message",data:<device envelope>}.
    // Validate metadata before unwrapping: a nested payload cannot override retained status.
    if (!notRetained(envelope, "_mqttRetained")
        || !notRetained(envelope, "_retained")
        || !notRetained(envelope, "retained")) return null;
    if (envelope.has("cmd")) {
      if (!"message".equals(exactString(envelope.opt("cmd")))) return null;
      if (envelope.has("productKey") && !pk.equals(exactString(envelope.opt("productKey"))))
        return null;
      if (envelope.has("deviceKey") && !dk.equals(exactString(envelope.opt("deviceKey"))))
        return null;
      JSONObject nested = envelope.optJSONObject("data");
      if (nested == null || nested.has("cmd")) return null;
      if (envelope.has("type") && !Objects.equals(envelope.opt("type"), nested.opt("type")))
        return null;
      envelope = nested;
    }
    if (!pk.equals(exactString(envelope.opt("productKey")))
        || !dk.equals(exactString(envelope.opt("deviceKey")))) return null;
    if (!notRetained(envelope, "_mqttRetained")
        || !notRetained(envelope, "_retained")
        || !notRetained(envelope, "retained")) return null;
    Long timestamp = integer(envelope.opt("createdAt"));
    if (timestamp == null || timestamp < 0 || timestamp <= lastTimestamp) return null;
    if (timestamp > nowMs && timestamp - nowMs > FUTURE_SKEW_MS) return null;
    String type = exactString(envelope.opt("type"));
    JSONObject data = envelope.optJSONObject("data");
    if (data == null) return null;
    if ("ONLINE".equals(type)) {
      if (nowMs >= timestamp && nowMs - timestamp >= REPORT_AGE_MS) return null;
      Long value = integer(data.opt("value"));
      if (value == null || (value != 0L && value != 1L)) return null;
      return new Feedback(
          Collections.<String, Object>emptyMap(), timestamp, -1, value == 1L, false, "ONLINE");
    }
    if (!"MATTR".equals(type)) return null;
    String subtype = exactString(envelope.opt("subtype"));
    if (envelope.has("subType")) {
      String alternate = exactString(envelope.opt("subType"));
      if (subtype != null && !subtype.equals(alternate)) return null;
      subtype = alternate;
    }
    long readId = -1;
    if ("READRESP".equals(subtype)) {
      Long id = integer(envelope.opt("msgId"));
      if (id == null || id <= 0 || pendingReadIds == null || !pendingReadIds.contains(id))
        return null;
      if (nowMs >= timestamp && nowMs - timestamp >= READ_CLOCK_SKEW_MS) return null;
      readId = id;
    } else if ("REPORT".equals(subtype)) {
      if (nowMs >= timestamp && nowMs - timestamp >= REPORT_AGE_MS) return null;
    } else return null;
    JSONObject values = data.optJSONObject("kv");
    if (values == null || values.length() == 0 || values.length() > 512) return null;
    Map<String, Object> raw = new LinkedHashMap<>();
    Iterator<String> keys = values.keys();
    while (keys.hasNext()) {
      String code = keys.next();
      if (!CODE.matcher(code).matches()) continue;
      Object value = values.opt(code);
      if (value == JSONObject.NULL) {
        raw.put(code, null);
        continue;
      }
      if (value instanceof String) {
        if (((String) value).length() <= 4096) raw.put(code, value);
      } else if (value instanceof Boolean) raw.put(code, value);
      else if (value instanceof Number && Double.isFinite(((Number) value).doubleValue()))
        raw.put(code, value);
      // Nested diagnostics/arrays need a separate schema-aware decoder; never stringify them as
      // controls.
    }
    if (raw.isEmpty()) return null;
    return new Feedback(raw, timestamp, readId, Boolean.TRUE, true, "MATTR-" + subtype);
  }

  private static boolean notRetained(JSONObject envelope, String key) {
    if (!envelope.has(key)) return true;
    Object value = envelope.opt(key);
    return value instanceof Boolean && !((Boolean) value);
  }

  private static String exactString(Object raw) {
    return raw instanceof String ? (String) raw : null;
  }

  private static Long integer(Object raw) {
    if (!(raw instanceof Number)) return null;
    String s = raw.toString();
    if (s.length() > 32) return null;
    try {
      return new BigDecimal(s).longValueExact();
    } catch (NumberFormatException | ArithmeticException e) {
      return null;
    }
  }
}
