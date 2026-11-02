package net.coolhome.companion;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import net.coolhome.core.Capability;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Strict adapter for the observed Philips TSL and cloud-shadow attribute format. Schema presence
 * and a cached default never constitute hardware validation or device reachability.
 */
public final class ModelProfile {
  private static final Pattern NUMBER =
      Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");
  private static final Set<String> BASIC =
      new HashSet<>(Arrays.asList("switch", "mode", "fan_speed"));
  private static final Set<String> NEVER_ENABLE =
      new HashSet<>(Arrays.asList("examination_mode", "temp_unit"));
  private static final String SCHEMA =
      "Authenticated product TSL; advertised interface, hardware execution unverified";
  public final Map<String, Property> properties;
  public final List<String> warnings;
  private final boolean celsiusRangeVerified;

  public static final class Property {
    public final String code, name, dataType, unit, evidence;
    public final boolean declaredWritable, controlEnabled, modelVerified;
    public final Double minimum, maximum, step;
    public final Map<String, String> enums;
    public final int maxLength;

    private Property(
        String code,
        String name,
        String type,
        String unit,
        boolean declaredWritable,
        boolean controlEnabled,
        boolean modelVerified,
        Double min,
        Double max,
        Double step,
        Map<String, String> enums,
        int length,
        String evidence) {
      this.code = code;
      this.name = name;
      this.dataType = type;
      this.unit = unit;
      this.declaredWritable = declaredWritable;
      this.controlEnabled = controlEnabled;
      this.modelVerified = modelVerified;
      this.minimum = min;
      this.maximum = max;
      this.step = step;
      this.enums = Collections.unmodifiableMap(new LinkedHashMap<>(enums));
      this.maxLength = length;
      this.evidence = evidence;
    }

    public boolean isAdvancedCandidate() {
      return !BASIC.contains(code)
          && !code.equals("temp_set")
          && !code.equals("room_temp")
          && !code.equals("temp_unit")
          && !modelVerified;
    }

    private Property verified(boolean enabled, Map<String, String> narrowed, String evidence) {
      return new Property(
          code,
          name,
          dataType,
          unit,
          declaredWritable,
          enabled,
          true,
          minimum,
          maximum,
          step,
          narrowed == null ? enums : narrowed,
          maxLength,
          evidence);
    }

    private Capability descriptor(boolean writable) {
      switch (dataType) {
        case "BOOL":
          return Capability.bool(writable, evidence);
        case "ENUM":
          return Capability.enumeration(writable, enums.keySet(), evidence);
        case "INT":
        case "FLOAT":
        case "DOUBLE":
          return Capability.number(writable, minimum, maximum, step, evidence);
        case "TEXT":
          return Capability.text(evidence);
        default:
          return Capability.candidate(Capability.Kind.TEXT, "Unsupported TSL type: " + dataType);
      }
    }

    private Object normalize(Object raw) {
      if (raw == null || raw == JSONObject.NULL) return null;
      switch (dataType) {
        case "BOOL":
          if (raw instanceof Boolean) return raw;
          return "true".equals(raw) ? Boolean.TRUE : "false".equals(raw) ? Boolean.FALSE : null;
        case "ENUM":
          String value =
              raw instanceof String
                  ? (String) raw
                  : raw instanceof Number ? canonicalNumber(raw) : null;
          return enums.containsKey(value) ? value : null;
        case "INT":
        case "FLOAT":
        case "DOUBLE":
          String number = canonicalNumber(raw);
          if (number == null) return null;
          double n;
          try {
            n = Double.parseDouble(number);
          } catch (NumberFormatException e) {
            return null;
          }
          if (!Double.isFinite(n)
              || minimum == null
              || maximum == null
              || n < minimum
              || n > maximum) return null;
          if (dataType.equals("INT") && n != Math.rint(n)) return null;
          if (step != null
              && Math.abs((n - minimum) / step - Math.rint((n - minimum) / step)) > 1e-6)
            return null;
          return n;
        case "TEXT":
          if (!(raw instanceof String)) return null;
          String s = (String) raw;
          return s.isEmpty()
                  || s.length() > maxLength
                  || s.equalsIgnoreCase("nan")
                  || s.equalsIgnoreCase("undefined")
                  || s.equalsIgnoreCase("null")
              ? null
              : s;
        default:
          return null;
      }
    }
  }

  public static final class Observation {
    public final String code, reason;
    public final Object value;
    public final boolean valid;
    public final long reportedAtMs;
    public final String evidence = "cloud-shadow";

    private Observation(String code, Object value, long time, String reason) {
      this.code = code;
      this.value = value;
      this.valid = value != null;
      this.reportedAtMs = time;
      this.reason = reason;
    }

    public boolean isRecent(long nowMs, long maxAgeMs) {
      return valid
          && reportedAtMs >= 0
          && maxAgeMs > 0
          && nowMs >= reportedAtMs
          && nowMs - reportedAtMs < maxAgeMs;
    }
  }

  private ModelProfile(
      Map<String, Property> properties, List<String> warnings, boolean rangeVerified) {
    this.properties = Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
    this.celsiusRangeVerified = rangeVerified;
  }

  public static ModelProfile fromTsl(JSONObject envelope) {
    if (envelope == null) throw new IllegalArgumentException("Missing product TSL");
    if (envelope.has("code")
        && (!(envelope.opt("code") instanceof Number)
            || ((Number) envelope.opt("code")).doubleValue() != 200))
      throw new IllegalArgumentException("Rejected TSL envelope");
    JSONObject data = envelope.optJSONObject("data");
    if (data == null) data = envelope;
    JSONArray rows = data.optJSONArray("properties");
    if (rows == null || rows.length() > 512)
      throw new IllegalArgumentException("Missing or excessive TSL properties");
    Map<String, Property> properties = new LinkedHashMap<>();
    List<String> warnings = new ArrayList<>();
    Set<String> duplicates = new HashSet<>();
    for (int i = 0; i < rows.length(); i++) {
      JSONObject p = rows.optJSONObject(i);
      if (p == null) {
        warnings.add("Malformed property at " + i);
        continue;
      }
      String code = string(p.opt("code"));
      if (code == null || code.isEmpty() || code.length() > 128) {
        warnings.add("Missing property code at " + i);
        continue;
      }
      if (properties.containsKey(code) || duplicates.contains(code)) {
        properties.remove(code);
        duplicates.add(code);
        warnings.add("Duplicate property excluded: " + code);
        continue;
      }
      String type = string(p.opt("dataType")),
          name = string(p.opt("name")),
          subType = string(p.opt("subType"));
      if (type == null) type = "UNKNOWN";
      boolean writable = "RW".equals(subType) || "W".equals(subType);
      JSONObject specs = p.optJSONObject("specs");
      Double min = null, max = null, step = null;
      String unit = "";
      int length = 4096;
      Map<String, String> enums = new LinkedHashMap<>();
      if (specs != null) {
        min = finite(specs.opt("min"));
        max = finite(specs.opt("max"));
        step = finite(specs.opt("step"));
        unit = specs.optString("unit", "");
        Double len = finite(specs.opt("length"));
        if (len != null && len >= 1 && len <= 4096 && len == Math.rint(len))
          length = len.intValue();
      }
      JSONArray choices = p.optJSONArray("specs");
      boolean malformed = false;
      if (type.equals("ENUM")) {
        if (choices == null || choices.length() == 0 || choices.length() > 512) malformed = true;
        else
          for (int k = 0; k < choices.length(); k++) {
            JSONObject choice = choices.optJSONObject(k);
            String value = choice == null ? null : string(choice.opt("value"));
            if (value == null || enums.containsKey(value)) {
              malformed = true;
              break;
            }
            enums.put(value, choice.optString("name", value));
          }
      }
      if (type.equals("INT") || type.equals("FLOAT") || type.equals("DOUBLE")) {
        if (min == null || max == null || min > max || step != null && step <= 0) malformed = true;
      }
      if (!Arrays.asList("BOOL", "ENUM", "INT", "FLOAT", "DOUBLE", "TEXT").contains(type))
        malformed = true;
      if (malformed) {
        warnings.add("Unsupported or malformed property excluded: " + code);
        continue;
      }
      boolean basic =
          BASIC.contains(code)
              && ((code.equals("switch") && type.equals("BOOL"))
                  || (!code.equals("switch") && type.equals("ENUM")));
      properties.put(
          code,
          new Property(
              code,
              name == null ? code : name,
              type,
              unit,
              writable,
              writable && basic,
              false,
              min,
              max,
              step,
              enums,
              length,
              SCHEMA));
    }
    return new ModelProfile(properties, warnings, false);
  }

  /**
   * Explicit model evidence is required; never copy the shared 16..88 range into Celsius controls.
   */
  public ModelProfile verifyCelsiusRange(double min, double max, double step, String evidence) {
    requireEvidence(evidence);
    Property p = properties.get("temp_set");
    if (p == null
        || !p.declaredWritable
        || !Arrays.asList("FLOAT", "INT", "DOUBLE").contains(p.dataType)
        || !Double.isFinite(min)
        || !Double.isFinite(max)
        || !Double.isFinite(step)
        || min < 16
        || max > 31
        || max < min
        || step <= 0
        || p.minimum == null
        || p.maximum == null
        || min < p.minimum
        || max > p.maximum)
      throw new IllegalArgumentException("Invalid or unsupported verified Celsius range");
    Map<String, Property> copy = new LinkedHashMap<>(properties);
    copy.put(
        "temp_set",
        new Property(
            p.code,
            p.name,
            p.dataType,
            "°C",
            true,
            true,
            true,
            min,
            max,
            step,
            p.enums,
            p.maxLength,
            evidence));
    return new ModelProfile(copy, warnings, true);
  }

  /**
   * Whitelist only controls proven for this model/firmware. Enum choices must be explicitly
   * narrowed.
   */
  public ModelProfile verifyModelControls(
      Set<String> booleans, Map<String, Set<String>> enumValues, String evidence) {
    requireEvidence(evidence);
    Map<String, Property> copy = new LinkedHashMap<>(properties);
    for (String code : booleans) {
      Property p = properties.get(code);
      if (p == null
          || !p.declaredWritable
          || !p.dataType.equals("BOOL")
          || NEVER_ENABLE.contains(code))
        throw new IllegalArgumentException("Unsupported model boolean: " + code);
      copy.put(code, p.verified(true, null, evidence));
    }
    for (Map.Entry<String, Set<String>> item : enumValues.entrySet()) {
      Property p = properties.get(item.getKey());
      Set<String> values = item.getValue();
      if (p == null
          || !p.declaredWritable
          || !p.dataType.equals("ENUM")
          || NEVER_ENABLE.contains(p.code)
          || values == null
          || values.isEmpty()
          || !p.enums.keySet().containsAll(values))
        throw new IllegalArgumentException("Unsupported model enum");
      Map<String, String> choices = new LinkedHashMap<>();
      for (String v : values) choices.put(v, p.enums.get(v));
      copy.put(p.code, p.verified(true, choices, evidence));
    }
    return new ModelProfile(copy, warnings, celsiusRangeVerified);
  }

  public Map<String, Capability> capabilities() {
    Map<String, Capability> result = new LinkedHashMap<>();
    for (Property p : properties.values()) {
      if (p.isAdvancedCandidate()) {
        Capability.Kind k =
            p.dataType.equals("BOOL")
                ? Capability.Kind.BOOLEAN
                : p.dataType.equals("ENUM")
                    ? Capability.Kind.ENUM
                    : p.dataType.equals("TEXT") ? Capability.Kind.TEXT : Capability.Kind.NUMBER;
        result.put(
            p.code,
            Capability.candidate(k, "Shared TSL candidate; no model/firmware support evidence"));
      } else result.put(p.code, p.descriptor(p.controlEnabled));
    }
    return Collections.unmodifiableMap(result);
  }

  public Object decodeValue(String code, Object raw) {
    Property p = properties.get(code);
    return p == null ? null : p.normalize(raw);
  }

  public Map<String, Observation> decodeAttributes(JSONObject envelope) {
    if (envelope == null) throw new IllegalArgumentException("Missing attribute response");
    JSONObject data = envelope.optJSONObject("data");
    if (data == null) data = envelope;
    JSONArray rows = data.optJSONArray("customizeTslInfo");
    if (rows == null) throw new IllegalArgumentException("Missing attribute observations");
    return decodeRows(rows);
  }

  public Map<String, Observation> decodeRows(JSONArray rows) {
    if (rows == null || rows.length() > 2048)
      throw new IllegalArgumentException("Invalid attribute count");
    Map<String, Observation> result = new LinkedHashMap<>();
    for (int i = 0; i < rows.length(); i++) {
      JSONObject row = rows.optJSONObject(i);
      if (row == null) continue;
      String code = string(row.opt("resourceCode"));
      if (code == null) code = string(row.opt("code"));
      Property p = properties.get(code);
      if (p == null) continue;
      Object raw = row.has("resourceValce") ? row.opt("resourceValce") : row.opt("value");
      Object value = p.normalize(raw);
      String reason =
          value == null
              ? "Missing, malformed or out-of-schema value"
              : "Validated cloud-shadow value; device execution unverified";
      if (row.has("resourceValce")
          && row.has("value")
          && !Objects.equals(value, p.normalize(row.opt("value")))) {
        value = null;
        reason = "Conflicting value fields";
      }
      long time = timestamp(row.opt("createTime"));
      Observation old = result.get(code);
      if (old != null && old.reportedAtMs > time) continue;
      if (old != null && old.reportedAtMs == time && !Objects.equals(old.value, value)) {
        value = null;
        reason = "Conflicting observations at the same timestamp";
      }
      result.put(code, new Observation(code, value, time, reason));
    }
    return Collections.unmodifiableMap(result);
  }

  /**
   * Vendor SceneActionLogicManager.checkTempSetProperty maps 1->Fahrenheit, 0->Celsius. This method
   * does not infer a missing unit or reinterpret room_temp's explicit Celsius schema.
   */
  public String temperatureUnit(Map<String, Observation> observations) {
    Observation unit = observations.get("temp_unit");
    if (unit == null || !unit.valid) return "";
    return "0".equals(unit.value) ? "°C" : "1".equals(unit.value) ? "°F" : "";
  }

  public Object validateCommand(
      String code,
      Object desired,
      Map<String, Observation> observations,
      long nowMs,
      long maxAgeMs) {
    Property p = properties.get(code);
    if (p == null || !p.controlEnabled)
      throw new IllegalArgumentException("Unverified or unsupported control");
    if (code.equals("temp_set")) {
      Observation mode = observations.get("mode"), eco = observations.get("eco");
      if (mode == null
          || !mode.isRecent(nowMs, maxAgeMs)
          || eco == null
          || !eco.isRecent(nowMs, maxAgeMs))
        throw new IllegalStateException("Fresh mode and Eco feedback required");
      guardTemperature(mode.value, eco.value);
      Observation unit = observations.get("temp_unit");
      if (!celsiusRangeVerified
          || unit == null
          || !unit.isRecent(nowMs, maxAgeMs)
          || !"0".equals(unit.value))
        throw new IllegalStateException("Fresh verified Celsius unit required");
    }
    Object normalized = p.normalize(desired);
    if (normalized == null)
      throw new IllegalArgumentException("Value outside verified control schema");
    return normalized;
  }

  /** For a broker that has already enforced per-property freshness/device provenance. */
  public Object validateCommand(String code, Object desired, Map<String, Object> currentState) {
    Property p = properties.get(code);
    if (p == null || !p.controlEnabled)
      throw new IllegalArgumentException("Unverified or unsupported control");
    if (code.equals("temp_set")) {
      if (!celsiusRangeVerified
          || !"0".equals(decodeValue("temp_unit", currentState.get("temp_unit"))))
        throw new IllegalStateException("Verified Celsius unit required");
      guardTemperature(
          decodeValue("mode", currentState.get("mode")),
          decodeValue("eco", currentState.get("eco")));
    }
    Object normalized = p.normalize(desired);
    if (normalized == null)
      throw new IllegalArgumentException("Value outside verified control schema");
    return normalized;
  }

  private static void guardTemperature(Object mode, Object eco) {
    if (!Arrays.asList("1", "2", "3").contains(mode) || !Boolean.FALSE.equals(eco))
      throw new IllegalStateException(
          "Target temperature is unavailable in Auto, Fan, Eco or unknown operating state");
  }

  /**
   * Reversible advanced controls remain disabled until their own property is recent, not a shared
   * default.
   */
  public Map<String, Capability> capabilities(
      Map<String, Observation> observations, long nowMs, long maxAgeMs) {
    Map<String, Capability> result = new LinkedHashMap<>(capabilities());
    for (Property p : properties.values())
      if (p.controlEnabled && !BASIC.contains(p.code)) {
        Observation o = observations.get(p.code);
        boolean fresh = o != null && o.isRecent(nowMs, maxAgeMs);
        if (p.code.equals("temp_set")) {
          Observation unit = observations.get("temp_unit");
          fresh = fresh && unit != null && unit.isRecent(nowMs, maxAgeMs) && "0".equals(unit.value);
        }
        if (!fresh) result.put(p.code, p.descriptor(false));
      }
    return Collections.unmodifiableMap(result);
  }

  public Map<String, Object> validValues(Map<String, Observation> observations) {
    Map<String, Object> result = new LinkedHashMap<>();
    for (Observation o : observations.values()) if (o.valid) result.put(o.code, o.value);
    return Collections.unmodifiableMap(result);
  }

  private static void requireEvidence(String evidence) {
    if (evidence == null || evidence.trim().isEmpty())
      throw new IllegalArgumentException("Model evidence required");
  }

  private static String string(Object raw) {
    return raw instanceof String ? (String) raw : null;
  }

  private static String canonicalNumber(Object raw) {
    if (!(raw instanceof Number) && !(raw instanceof String)) return null;
    String s = raw.toString();
    if (s.length() > 128 || !NUMBER.matcher(s).matches()) return null;
    try {
      BigDecimal n = new BigDecimal(s).stripTrailingZeros();
      if (Math.abs((long) n.scale()) > 128 || n.precision() > 128) return null;
      return n.toPlainString();
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static Double finite(Object raw) {
    String s = canonicalNumber(raw);
    if (s == null) return null;
    try {
      double n = Double.parseDouble(s);
      return Double.isFinite(n) ? n : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static long timestamp(Object raw) {
    String s = canonicalNumber(raw);
    if (s == null) return -1;
    try {
      long n = Long.parseLong(s);
      return n >= 0 ? n : -1;
    } catch (NumberFormatException e) {
      return -1;
    }
  }
}
