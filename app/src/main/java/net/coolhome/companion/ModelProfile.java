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
  /** Never controllable from generic UI: diagnostics, identity, firmware/OTA and reset-like codes. */
  private static final Set<String> DENY_EXACT =
      new HashSet<>(
          Arrays.asList(
              "device_id",
              "device_short_code",
              "protocol_version",
              "firmware",
              "in_control",
              "air_conditio_program_ver_num"));
  private static final Set<String> DENY_WORDS =
      new HashSet<>(
          Arrays.asList(
              "ota", "fota", "sota", "firmware", "upgrade", "update", "version", "ver", "reset",
              "factory", "restore", "reboot", "restart", "recovery", "format", "wipe", "unbind",
              "debug", "selftest", "examination", "test", "calibration", "calibrate"));
  private static final String SCHEMA =
      "Authenticated product TSL; advertised interface, hardware execution unverified";
  public final Map<String, Property> properties;
  public final List<String> warnings;
  /** TSL events (e.g. fault_event, subType WARN) with the property codes they output. */
  public final List<Event> events;

  /** A TSL EVENT: code, name, subType (INFO/WARN/ERROR) and output property codes ($ref ids). */
  public static final class Event {
    public final String code, name, subType;
    public final List<String> outputs;

    Event(String code, String name, String subType, List<String> outputs) {
      this.code = code;
      this.name = name;
      this.subType = subType;
      this.outputs = Collections.unmodifiableList(new ArrayList<>(outputs));
    }
  }

  /** One decoded event message: which event, and its decoded outputs (code → value). */
  public static final class EventReport {
    public final Event event;
    public final Map<String, Object> outputs;

    EventReport(Event event, Map<String, Object> outputs) {
      this.event = event;
      this.outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs));
    }
  }

  private static List<Event> parseEvents(
      JSONArray rows, Map<Integer, String> ids, Map<String, Property> properties, List<String> warnings) {
    List<Event> result = new ArrayList<>();
    if (rows == null || rows.length() > 256) return result;
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < rows.length(); i++) {
      JSONObject e = rows.optJSONObject(i);
      String code = e == null ? null : string(e.opt("code"));
      if (code == null || !code.matches("[A-Za-z0-9_]{1,128}") || properties.containsKey(code) || !seen.add(code)) {
        warnings.add("Malformed or duplicate event excluded at " + i);
        continue;
      }
      String sub = string(e.opt("subType"));
      if (!"INFO".equals(sub) && !"WARN".equals(sub) && !"ERROR".equals(sub)) sub = "INFO";
      List<String> outputs = new ArrayList<>();
      JSONArray out = e.optJSONArray("outputData");
      for (int k = 0; out != null && k < out.length() && k < 64; k++) {
        JSONObject o = out.optJSONObject(k);
        if (o == null) continue;
        String target = null;
        String ref = string(o.opt("$ref"));
        if (ref != null && ref.startsWith("#/properties/id/")) {
          try {
            target = ids.get(Integer.parseInt(ref.substring("#/properties/id/".length())));
          } catch (NumberFormatException ignored) {
          }
        } else target = string(o.opt("code"));
        if (target != null && properties.containsKey(target) && !outputs.contains(target)) outputs.add(target);
      }
      String name = string(e.opt("name"));
      result.add(new Event(code, name == null ? code : name, sub, outputs));
    }
    return result;
  }

  /**
   * Decodes a device event message's values (MQTT MATTR with subtype INFO/WARN/ERROR, as the SDK's
   * DataModelConvertUtil maps them to EVENT_INFO/WARN/ERROR). The SDK keys an event by its code
   * with its outputs inside (dataModelToKv); outputs sent flat beside or instead of it are also
   * accepted. Unknown keys are ignored; outputs are decoded by their own TSL property.
   */
  public List<EventReport> decodeEvents(Map<String, Object> kv) {
    List<EventReport> result = new ArrayList<>();
    if (kv == null) return result;
    for (Event e : events) {
      Object body = kv.get(e.code);
      boolean named = kv.containsKey(e.code);
      Map<String, Object> outputs = new LinkedHashMap<>();
      for (String out : e.outputs) {
        Property p = properties.get(out);
        Object raw = null;
        if (body instanceof JSONObject && ((JSONObject) body).has(out)) raw = ((JSONObject) body).opt(out);
        else if (body instanceof Map && ((Map<?, ?>) body).containsKey(out)) raw = ((Map<?, ?>) body).get(out);
        else if (kv.containsKey(out)) raw = kv.get(out);
        else if (named && e.outputs.size() == 1 && "STRUCT".equals(p.dataType)) raw = body;
        Object v = raw == null ? null : p.normalize(raw);
        if (v != null) outputs.put(out, v);
      }
      if (named || !outputs.isEmpty()) result.add(new EventReport(e, outputs));
    }
    return result;
  }

  /** What an alarm event says: raised STRUCT members / true BOOLs / other values, by TSL name. */
  public List<String> eventMessages(EventReport r) {
    List<String> result = new ArrayList<>();
    for (Map.Entry<String, Object> o : r.outputs.entrySet()) {
      Property p = properties.get(o.getKey());
      if ("STRUCT".equals(p.dataType)) result.addAll(raisedMembers(p.code, o.getValue()));
      else if (Boolean.TRUE.equals(o.getValue())) result.add(p.name);
      else if (!(o.getValue() instanceof Boolean)) result.add(p.name + ": " + p.display(o.getValue()));
    }
    return result;
  }
  /**
   * Verified temp_set ranges per temp_unit value ("0" °C, "1" °F). The TSL envelope (16..88) stays
   * on the property for decoding reports; commands use only the range of the AC's current unit.
   */
  private final Map<String, Range> tempRanges;

  /** One verified set-point range (module 933: 16–31 step 0.5 °C or 61–88 step 1 °F). */
  public static final class Range {
    public final double minimum, maximum, step;
    public final String evidence;

    private Range(double min, double max, double step, String evidence) {
      this.minimum = min;
      this.maximum = max;
      this.step = step;
      this.evidence = evidence;
    }

    /** A number on this range's grid, or null. */
    public Double normalize(Object raw) {
      String number = canonicalNumber(raw);
      if (number == null) return null;
      double n;
      try {
        n = Double.parseDouble(number);
      } catch (NumberFormatException e) {
        return null;
      }
      if (!Double.isFinite(n) || n < minimum || n > maximum) return null;
      if (Math.abs((n - minimum) / step - Math.rint((n - minimum) / step)) > 1e-6) return null;
      return n;
    }
  }

  public static final class Property {
    public final String code, name, dataType, unit, evidence;
    public final boolean declaredWritable, controlEnabled, modelVerified;
    public final Double minimum, maximum, step;
    public final Map<String, String> enums;
    public final int maxLength;
    /** A STRUCT's members in TSL order (read-only breakdown); empty for other types. */
    public final List<Property> fields;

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
      this(code, name, type, unit, declaredWritable, controlEnabled, modelVerified, min, max, step,
          enums, length, evidence, Collections.<Property>emptyList());
    }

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
        String evidence,
        List<Property> fields) {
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
      this.fields = Collections.unmodifiableList(new ArrayList<>(fields));
    }

    /** A STRUCT member by code, or null. */
    public Property field(String code) {
      for (Property f : fields) if (f.code.equals(code)) return f;
      return null;
    }

    /** Display text for a decoded value: the TSL choice name, else the number with its unit. */
    public String display(Object value) {
      if (value == null) return "—";
      if (value instanceof Map) return ((Map<?, ?>) value).size() + " items";
      String key =
          value instanceof Number ? canonicalNumber(value) : String.valueOf(value);
      String named = enums.get(key);
      if (named != null) return named;
      if (value instanceof Boolean) return (Boolean) value ? "Yes" : "No";
      return unit == null || unit.isEmpty() ? key : key + " " + unit;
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
          evidence,
          fields);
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
        case "STRUCT":
          return normalizeStruct(raw);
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

    /**
     * A STRUCT report: a JSON object string (the cloud shadow), an object, or the panel's member list
     * [{code|id, value|stringValue}] (module handledReportDataByStruct). Members are decoded by their
     * own TSL type; unknown or invalid members are dropped. Null if nothing valid remains.
     */
    private Object normalizeStruct(Object raw) {
      if (fields.isEmpty() || raw == null) return null;
      Object parsed = raw;
      try {
        if (raw instanceof String) {
          String t = ((String) raw).trim();
          if (t.length() > 65536) return null;
          parsed = t.startsWith("[") ? new JSONArray(t) : t.startsWith("{") ? new JSONObject(t) : null;
        }
      } catch (org.json.JSONException e) {
        return null;
      }
      Map<String, Object> members = new HashMap<>();
      if (parsed instanceof JSONObject) {
        JSONObject o = (JSONObject) parsed;
        for (Property f : fields) if (o.has(f.code)) members.put(f.code, o.opt(f.code));
      } else if (parsed instanceof Map) {
        for (Map.Entry<?, ?> e : ((Map<?, ?>) parsed).entrySet())
          members.put(String.valueOf(e.getKey()), e.getValue());
      } else if (parsed instanceof JSONArray) {
        JSONArray a = (JSONArray) parsed;
        for (int i = 0; i < a.length() && i < 1024; i++) {
          JSONObject m = a.optJSONObject(i);
          if (m == null) continue;
          String c = string(m.opt("code"));
          if (c == null) c = string(m.opt("resourceCode"));
          if (c == null) continue;
          members.put(c, m.has("stringValue") && !m.isNull("stringValue") ? m.opt("stringValue") : m.opt("value"));
        }
      } else return null;
      Map<String, Object> result = new LinkedHashMap<>();
      for (Property f : fields) {
        if (!members.containsKey(f.code)) continue;
        Object v = members.get(f.code);
        // Struct members may arrive as 0/1 for booleans.
        if ("BOOL".equals(f.dataType) && v instanceof Number) {
          double d = ((Number) v).doubleValue();
          v = d == 1 ? Boolean.TRUE : d == 0 ? Boolean.FALSE : null;
        }
        Object n = f.normalize(v);
        if (n != null) result.put(f.code, n);
      }
      return result.isEmpty() ? null : Collections.unmodifiableMap(result);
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
      Map<String, Property> properties,
      List<String> warnings,
      Map<String, Range> ranges,
      List<Event> events) {
    this.events = Collections.unmodifiableList(new ArrayList<>(events));
    this.properties = Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
    this.tempRanges = Collections.unmodifiableMap(new LinkedHashMap<>(ranges));
  }

  /**
   * Deny-list for generic controls and every spec-driven write: examination_*, identity
   * (device_id…), protocol/firmware versions, in_control, and OTA/factory/reset-like names.
   */
  public static boolean isDenied(String code) {
    if (code == null || !code.matches("[A-Za-z0-9_]{1,128}")) return true;
    String c = code.toLowerCase(Locale.ROOT);
    if (DENY_EXACT.contains(c) || NEVER_ENABLE.contains(c) || c.startsWith("examination_"))
      return true;
    for (String word : c.split("_")) if (DENY_WORDS.contains(word)) return true;
    return c.contains("firmware") || c.contains("factory") || c.contains("reset")
        || c.contains("upgrade");
  }

  /** Types the official universal panel (module 1177) edits inline. */
  private static final Set<String> GENERIC_TYPES =
      new HashSet<>(Arrays.asList("BOOL", "ENUM", "INT", "FLOAT", "DOUBLE"));

  /** Whether a property may become a generic control: RW/W, inline-editable type, not denied. */
  public static boolean isGenericCandidate(Property p) {
    return p != null
        && p.declaredWritable
        && GENERIC_TYPES.contains(p.dataType)
        && !isDenied(p.code)
        && !BASIC.contains(p.code)
        && !p.code.equals("temp_set")
        && !p.code.equals("temp_unit")
        && !p.code.equals("room_temp");
  }

  /**
   * Enables generic controls (switch / choices / stepper) from the TSL itself, as the official
   * universal panel does (quec-universal-panel module 1177): BOOL true/false, any declared ENUM
   * value, numbers within min..max on the step grid. Callers pass only codes this AC reported.
   */
  public ModelProfile verifyGenericControls(Set<String> codes, String evidence) {
    requireEvidence(evidence);
    Map<String, Property> copy = new LinkedHashMap<>(properties);
    for (String code : codes) {
      Property p = properties.get(code);
      if (!isGenericCandidate(p)) throw new IllegalArgumentException("Unsupported generic control: " + code);
      if (!p.dataType.equals("BOOL") && !p.dataType.equals("ENUM")
          && (p.minimum == null || p.maximum == null))
        throw new IllegalArgumentException("Unsupported generic control: " + code);
      if (p.controlEnabled) continue;
      copy.put(code, p.verified(true, null, evidence));
    }
    return new ModelProfile(copy, warnings, tempRanges, events);
  }

  /** A read-only descriptor for a property this AC reports (so its value can be shown). */
  public Capability readCapability(String code) {
    Property p = properties.get(code);
    if (p == null || p.dataType.equals("STRUCT")) return null;
    return p.descriptor(false);
  }

  /**
   * Spec-driven wire check used by every cloud write: the value must match this AC's verified
   * property exactly (BOOL a Boolean; ENUM an integer naming a verified choice; INT a whole number
   * and FLOAT/DOUBLE a finite number, both within min..max on the step grid). temp_set uses the
   * verified range of the unit in the same payload (°C unless the payload carries temp_unit 1, as
   * module 1373 always sends it in °F). Denied codes are refused whatever the profile says.
   */
  public Object validateWire(String code, Object value, Map<String, Object> payload) {
    if (isDenied(code) && !"temp_unit".equals(code))
      throw new IllegalArgumentException("This setting is not enabled for control");
    Property p = properties.get(code);
    if (p == null || !p.declaredWritable || !p.controlEnabled)
      throw new IllegalArgumentException("This setting is not enabled for control");
    switch (p.dataType) {
      case "BOOL":
        if (!(value instanceof Boolean))
          throw new IllegalArgumentException("Boolean setting requires a Boolean value");
        return value;
      case "ENUM":
        {
          if (!(value instanceof Number))
            throw new IllegalArgumentException("Enum setting requires a numeric value");
          double d = ((Number) value).doubleValue();
          if (!Double.isFinite(d) || d != Math.rint(d) || Math.abs(d) > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid enum value");
          if (!p.enums.containsKey(String.valueOf((long) d)))
            throw new IllegalArgumentException("Setting is outside verified values");
          return value;
        }
      case "INT":
      case "FLOAT":
      case "DOUBLE":
        {
          if (!(value instanceof Number))
            throw new IllegalArgumentException("Numeric setting requires a number");
          double d = ((Number) value).doubleValue();
          if (!Double.isFinite(d)) throw new IllegalArgumentException("Invalid number");
          if (code.equals("temp_set")) {
            Object unit = payload == null ? null : payload.get("temp_unit");
            String u = unit instanceof Number && ((Number) unit).doubleValue() == 1 ? "1" : "0";
            Range r = tempRanges.get(u);
            if (r == null || r.normalize(value) == null)
              throw new IllegalArgumentException(
                  "1".equals(u)
                      ? "Only verified whole Fahrenheit settings from 61 to 88 are allowed"
                      : "Only verified Celsius half-degree settings from 16 to 31 are allowed");
            return value;
          }
          if (p.dataType.equals("INT") && d != Math.rint(d))
            throw new IllegalArgumentException("Whole number required");
          if (p.normalize(value) == null)
            throw new IllegalArgumentException("Setting is outside the model's range");
          return value;
        }
      default:
        throw new IllegalArgumentException("This setting is not enabled for control");
    }
  }

  /**
   * Members of a fault/alarm STRUCT that are raised: BOOL members reported true, or ENUM/number
   * members reported non-zero, named from the TSL (e.g. "Indoor Fan Fault").
   */
  public List<String> raisedMembers(String code, Object value) {
    Property p = properties.get(code);
    List<String> result = new ArrayList<>();
    if (p == null || !(value instanceof Map)) return result;
    for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
      Property f = p.field(String.valueOf(e.getKey()));
      Object v = e.getValue();
      boolean raised =
          Boolean.TRUE.equals(v)
              || v instanceof Number && ((Number) v).doubleValue() != 0
              || v instanceof String && !"0".equals(v) && "ENUM".equals(f == null ? null : f.dataType);
      if (!raised || f == null) continue;
      String name = f.name;
      if ("ENUM".equals(f.dataType) || f.dataType.equals("INT") || f.dataType.equals("FLOAT"))
        name = f.name + ": " + f.display(v);
      result.add(name);
    }
    return result;
  }

  /** The verified set-point range for a temp_unit value ("0"/"1"), or null. */
  public Range temperatureRange(Object unit) {
    return unit == null ? null : tempRanges.get(unit.toString());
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
      List<Property> members = Collections.emptyList();
      if (type.equals("STRUCT")) {
        members = structMembers(choices);
        if (members.isEmpty() || writable) malformed = true;
      } else if (!Arrays.asList("BOOL", "ENUM", "INT", "FLOAT", "DOUBLE", "TEXT").contains(type))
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
              SCHEMA,
              members));
    }
    Map<Integer, String> ids = new HashMap<>();
    for (int i = 0; i < rows.length(); i++) {
      JSONObject row = rows.optJSONObject(i);
      String code = row == null ? null : string(row.opt("code"));
      Double id = row == null ? null : finite(row.opt("id"));
      if (code != null && id != null && properties.containsKey(code)) ids.put(id.intValue(), code);
    }
    List<Event> events = parseEvents(data.optJSONArray("events"), ids, properties, warnings);
    return new ModelProfile(properties, warnings, Collections.<String, Range>emptyMap(), events);
  }

  /**
   * A read-only STRUCT's members (BOOL/ENUM/INT/FLOAT/DOUBLE/TEXT). BOOL and ENUM keep their TSL
   * choice names ("Yes"/"None"…) for display. Malformed members are skipped.
   */
  private static List<Property> structMembers(JSONArray specs) {
    List<Property> result = new ArrayList<>();
    if (specs == null || specs.length() > 512) return result;
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < specs.length(); i++) {
      JSONObject m = specs.optJSONObject(i);
      String code = m == null ? null : string(m.opt("code"));
      String type = m == null ? null : string(m.opt("dataType"));
      if (code == null || code.isEmpty() || code.length() > 128 || type == null || !seen.add(code))
        continue;
      Double min = null, max = null, step = null;
      String unit = "";
      Map<String, String> enums = new LinkedHashMap<>();
      JSONObject spec = m.optJSONObject("specs");
      if (spec != null) {
        min = finite(spec.opt("min"));
        max = finite(spec.opt("max"));
        step = finite(spec.opt("step"));
        unit = spec.optString("unit", "");
      }
      JSONArray choices = m.optJSONArray("specs");
      if (choices != null)
        for (int k = 0; k < choices.length() && k < 512; k++) {
          JSONObject c = choices.optJSONObject(k);
          String value = c == null ? null : string(c.opt("value"));
          if (value != null && !enums.containsKey(value)) enums.put(value, c.optString("name", value));
        }
      boolean ok;
      switch (type) {
        case "BOOL":
        case "TEXT":
          ok = true;
          break;
        case "ENUM":
          ok = !enums.isEmpty();
          break;
        case "INT":
        case "FLOAT":
        case "DOUBLE":
          ok = min != null && max != null && min <= max && (step == null || step > 0);
          break;
        default:
          ok = false;
      }
      if (!ok) continue;
      String name = string(m.opt("name"));
      result.add(
          new Property(code, name == null ? code : name, type, unit, false, false, false, min, max,
              step, enums, 4096, SCHEMA));
    }
    return result;
  }

  /**
   * Explicit model evidence is required; never copy the shared 16..88 range into Celsius controls.
   */
  public ModelProfile verifyCelsiusRange(double min, double max, double step, String evidence) {
    return verifyRange("0", 16, 31, min, max, step, evidence, "Celsius");
  }

  /**
   * The °F counterpart (official panel module 933: 61–88 step 1 when temp_unit=1). Used only while
   * the AC itself reports temp_unit=1; the shared range never leaks into Celsius controls.
   */
  public ModelProfile verifyFahrenheitRange(double min, double max, double step, String evidence) {
    return verifyRange("1", 61, 88, min, max, step, evidence, "Fahrenheit");
  }

  private ModelProfile verifyRange(
      String unit,
      double floor,
      double ceiling,
      double min,
      double max,
      double step,
      String evidence,
      String name) {
    requireEvidence(evidence);
    Property p = properties.get("temp_set");
    if (p == null
        || !p.declaredWritable
        || !Arrays.asList("FLOAT", "INT", "DOUBLE").contains(p.dataType)
        || !Double.isFinite(min)
        || !Double.isFinite(max)
        || !Double.isFinite(step)
        || min < floor
        || max > ceiling
        || max < min
        || step <= 0
        || p.minimum == null
        || p.maximum == null
        || min < p.minimum
        || max > p.maximum)
      throw new IllegalArgumentException("Invalid or unsupported verified " + name + " range");
    Map<String, Property> copy = new LinkedHashMap<>(properties);
    // Decoding keeps the TSL envelope so a report in the other unit is not lost on a unit switch.
    copy.put(
        "temp_set",
        new Property(
            p.code,
            p.name,
            p.dataType,
            // °C keeps its historical label/evidence; °F verification never relabels the property.
            "0".equals(unit) ? "°C" : p.unit,
            true,
            true,
            true,
            p.minimum,
            p.maximum,
            p.step,
            p.enums,
            p.maxLength,
            "0".equals(unit) || !p.modelVerified ? evidence : p.evidence));
    Map<String, Range> ranges = new LinkedHashMap<>(tempRanges);
    ranges.put(unit, new Range(min, max, step, evidence));
    return new ModelProfile(copy, warnings, ranges, events);
  }

  /**
   * Enables writing temp_unit ("0" °C / "1" °F), as the official panel's More sheet toggle does
   * (module 1308). Requires both set-point ranges, because the toggle also rewrites temp_set.
   */
  public ModelProfile verifyTemperatureUnitControl(String evidence) {
    requireEvidence(evidence);
    Property p = properties.get("temp_unit");
    if (p == null
        || !p.declaredWritable
        || !"ENUM".equals(p.dataType)
        || !p.enums.containsKey("0")
        || !p.enums.containsKey("1")
        || !tempRanges.containsKey("0")
        || !tempRanges.containsKey("1"))
      throw new IllegalArgumentException("Unsupported temperature unit control");
    Map<String, String> choices = new LinkedHashMap<>();
    choices.put("0", p.enums.get("0"));
    choices.put("1", p.enums.get("1"));
    Map<String, Property> copy = new LinkedHashMap<>(properties);
    copy.put("temp_unit", p.verified(true, choices, evidence));
    return new ModelProfile(copy, warnings, tempRanges, events);
  }

  /**
   * The temp_set that accompanies a unit switch (module 1308 writes temp_unit and the converted
   * temp_set together). Checked against the new unit's verified range only: the panel allows the
   * switch in every mode, so the Auto/Fan/Eco target guard does not apply.
   */
  public Double validateUnitSwitchTarget(String newUnit, Object converted) {
    Property u = properties.get("temp_unit");
    if (u == null || !u.controlEnabled || !u.enums.containsKey(newUnit))
      throw new IllegalArgumentException("Unverified or unsupported control");
    Range r = tempRanges.get(newUnit);
    Double n = r == null ? null : r.normalize(converted);
    if (n == null) throw new IllegalArgumentException("Value outside verified control schema");
    return n;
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
          || NEVER_ENABLE.contains(code)
          || isDenied(code))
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
          || isDenied(p.code)
          || values == null
          || values.isEmpty()
          || !p.enums.keySet().containsAll(values))
        throw new IllegalArgumentException("Unsupported model enum");
      Map<String, String> choices = new LinkedHashMap<>();
      for (String v : values) choices.put(v, p.enums.get(v));
      copy.put(p.code, p.verified(true, choices, evidence));
    }
    return new ModelProfile(copy, warnings, tempRanges, events);
  }

  /** As {@link #capabilities(String)} for the first verified unit (°C, else °F). */
  public Map<String, Capability> capabilities() {
    return capabilities(tempRanges.containsKey("0") ? "0" : tempRanges.containsKey("1") ? "1" : null);
  }

  /** temp_set is writable only within the verified range of [unit], the AC's current temp_unit. */
  public Map<String, Capability> capabilities(String unit) {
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
      } else if (p.code.equals("temp_set") && p.controlEnabled) {
        Range r = temperatureRange(unit);
        result.put(
            p.code,
            r == null
                ? p.descriptor(false)
                : Capability.number(true, r.minimum, r.maximum, r.step, r.evidence));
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
      Range r = unit == null ? null : temperatureRange(unit.value);
      if (r == null || !unit.isRecent(nowMs, maxAgeMs))
        throw new IllegalStateException("Fresh verified temperature unit required");
      Object normalized = r.normalize(desired);
      if (normalized == null)
        throw new IllegalArgumentException("Value outside verified control schema");
      return normalized;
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
      Range r = temperatureRange(decodeValue("temp_unit", currentState.get("temp_unit")));
      if (r == null) throw new IllegalStateException("Verified temperature unit required");
      guardTemperature(
          decodeValue("mode", currentState.get("mode")),
          decodeValue("eco", currentState.get("eco")));
      Object normalized = r.normalize(desired);
      if (normalized == null)
        throw new IllegalArgumentException("Value outside verified control schema");
      return normalized;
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
    Observation observedUnit = observations.get("temp_unit");
    Map<String, Capability> result =
        new LinkedHashMap<>(
            capabilities(
                observedUnit != null && observedUnit.valid ? observedUnit.value.toString() : null));
    for (Property p : properties.values())
      if (p.controlEnabled && !BASIC.contains(p.code)) {
        Observation o = observations.get(p.code);
        boolean fresh = o != null && o.isRecent(nowMs, maxAgeMs);
        if (p.code.equals("temp_set")) {
          Observation unit = observations.get("temp_unit");
          fresh =
              fresh
                  && unit != null
                  && unit.isRecent(nowMs, maxAgeMs)
                  && temperatureRange(unit.value) != null;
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
