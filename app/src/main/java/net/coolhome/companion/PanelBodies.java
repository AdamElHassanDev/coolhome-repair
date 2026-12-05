package net.coolhome.companion;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The property lists the official panel (pe12je v2.0.5) writes for timers (module 1408) and sleep
 * curve nodes (module 1719), built from the AC's own schema. Set-points are written in the AC's
 * unit ("0" °C, "1" °F) through the panel's own conversion tables (module 935), never a formula.
 */
public final class PanelBodies {
  private PanelBodies() {}

  /** generateDetailValue: {modelCode, modelName, modelType, dataType, unit:"", value}; null if not in the schema. */
  public static JSONObject item(ModelProfile profile, String code, String value) {
    ModelProfile.Property p = profile == null ? null : profile.properties.get(code);
    if (profile != null && p == null) return null;
    return QuecTimerClient.item(
        code, p != null && p.name != null ? p.name : code, p != null ? p.dataType : guessType(code), value);
  }

  static String guessType(String code) {
    switch (code) {
      case "mode":
      case "fan_speed":
      case "temp_unit":
        return "ENUM";
      case "temp_set":
        return "FLOAT";
      default:
        return "BOOL";
    }
  }

  /**
   * The panel's own °C → °F table (module 935 cTofMap), copied verbatim. The official app never
   * uses a formula for set-points: 16 and 16.5 both map to 61, 20/20.5 → 68, 25/25.5 → 77,
   * 30/30.5 → 86, and 31 → 88 (87 has no °C source).
   */
  private static final double[][] C_TO_F = {
    {16, 61}, {16.5, 61}, {17, 62}, {17.5, 63}, {18, 64}, {18.5, 65}, {19, 66}, {19.5, 67},
    {20, 68}, {20.5, 68}, {21, 69}, {21.5, 70}, {22, 71}, {22.5, 72}, {23, 73}, {23.5, 74},
    {24, 75}, {24.5, 76}, {25, 77}, {25.5, 77}, {26, 78}, {26.5, 79}, {27, 80}, {27.5, 81},
    {28, 82}, {28.5, 83}, {29, 84}, {29.5, 85}, {30, 86}, {30.5, 86}, {31, 88}
  };

  /** The panel's °F → °C table (module 935 fTocMap), verbatim; not the inverse of {@link #C_TO_F}. */
  private static final double[][] F_TO_C = {
    {61, 16}, {62, 17}, {63, 17}, {64, 18}, {65, 18}, {66, 19}, {67, 19}, {68, 20}, {69, 21},
    {70, 21}, {71, 22}, {72, 22}, {73, 23}, {74, 23}, {75, 24}, {76, 24}, {77, 25}, {78, 26},
    {79, 26}, {80, 27}, {81, 27}, {82, 28}, {83, 28}, {84, 29}, {85, 29}, {86, 30}, {87, 31},
    {88, 31}
  };

  /** tempCList: every °C key of cTofMap, ascending (16, 16.5 … 31). */
  public static final List<Double> TEMP_C_LIST;

  /** tempFList: the distinct cTofMap values, ascending (61 … 86, 88; there is no 87). */
  public static final List<Double> TEMP_F_LIST;

  static {
    List<Double> c = new ArrayList<>(), f = new ArrayList<>();
    for (double[] row : C_TO_F) {
      c.add(row[0]);
      if (!f.contains(row[1])) f.add(row[1]);
    }
    java.util.Collections.sort(c);
    java.util.Collections.sort(f);
    TEMP_C_LIST = java.util.Collections.unmodifiableList(c);
    TEMP_F_LIST = java.util.Collections.unmodifiableList(f);
  }

  private static double lookup(double[][] table, double t) {
    for (double[] row : table) if (row[0] == t) return row[1];
    return t;
  }

  /** getFTemp: cTofMap[t], or t itself when it is not a table key (e.g. already °F). */
  public static double fahrenheitOf(double t) {
    return lookup(C_TO_F, t);
  }

  /** getCTemp: fTocMap[t], or t itself when it is not a table key (e.g. already °C). */
  public static double celsiusOf(double t) {
    return lookup(F_TO_C, t);
  }

  /**
   * parseTemperature(t, unit) (module 934): a set-point in either unit, expressed in [unit] ("1" °F,
   * anything else °C) through the panel's tables. The two ranges (16–31, 61–88) never overlap, so a
   * value already in [unit] passes through unchanged.
   */
  public static double inUnit(double t, String unit) {
    return "1".equals(unit) ? fahrenheitOf(t) : celsiusOf(t);
  }

  /**
   * Room temperature for display (module 1269): room_temp is always reported in °C; in °F the panel
   * shows convertTempCToTempF = (t × 1.8 + 32).toFixed(1), a formula, not the set-point table.
   */
  public static double roomInUnit(double celsius, String unit) {
    if (!"1".equals(unit)) return celsius;
    return new java.math.BigDecimal(Double.toString(celsius))
        .multiply(new java.math.BigDecimal("1.8"))
        .add(new java.math.BigDecimal(32))
        .setScale(1, java.math.RoundingMode.HALF_UP)
        .doubleValue();
  }

  /** A set-point as the panel writes it: whole numbers without ".0", halves with one decimal. */
  public static String text(double t) {
    return t == Math.rint(t) ? Long.toString((long) t) : String.format(Locale.US, "%.1f", t);
  }

  /** A set-point in either unit → the AC's unit ("0" °C, "1" °F), as text, via the panel's table. */
  public static String temp(double t, String unit) {
    return text(inUnit(t, unit));
  }

  /**
   * The More sheet's unit toggle (module 1308): writes temp_unit and, with it, the current target
   * re-expressed in the new unit through the table (parseTemperature(temp_set, newUnit)). The panel
   * would write 0 when the target is unknown; here a confirmed target is required instead.
   */
  public static Map<String, Object> unitSwitch(
      ModelProfile profile, String newUnit, Object currentTarget) {
    if (!(currentTarget instanceof Number))
      throw new IllegalStateException("Wait for the AC to report its target temperature");
    double converted = inUnit(((Number) currentTarget).doubleValue(), newUnit);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("temp_unit", newUnit);
    out.put("temp_set", profile.validateUnitSwitchTarget(newUnit, converted));
    return out;
  }

  /**
   * Side effects of a mode change, in the panel's order (module 1330 De, helpers in 936/937): eco,
   * sleep and the sleep curve off, beep on; comfort airflow (2/9/10) back to 0; Dry: Turbo/Quiet
   * off (if on) and Low fan; Fan: Low if the fan was Auto; Auto: Quiet (else Turbo) off and Auto
   * fan; Cool: aux heat off; Heat: Dry off. [confirmed] holds the AC's confirmed values.
   */
  public static Map<String, Object> modeSideEffects(String mode, Map<String, Object> confirmed) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("eco", false);
    v.put("sleep", false);
    v.put("diy_sleep_switch", false);
    v.put("air_conditioning_buzzer", true);
    Object fanType = confirmed.get("fan_type");
    if (fanType != null && Arrays.asList("2", "9", "10").contains(fanType.toString()))
      v.put("fan_type", "0");
    boolean silent = Boolean.TRUE.equals(confirmed.get("silent_wind_switch"));
    boolean strong = Boolean.TRUE.equals(confirmed.get("strong_wind_switch"));
    Object fan = confirmed.get("fan_speed");
    if ("3".equals(mode)) {
      if (silent) v.put("silent_wind_switch", false);
      if (strong) v.put("strong_wind_switch", false);
      v.put("fan_speed", "1");
    } else if ("4".equals(mode)) {
      if (fan != null && "0".equals(fan.toString())) v.put("fan_speed", "1");
    } else if ("0".equals(mode)) {
      if (silent) v.put("silent_wind_switch", false);
      else if (strong) v.put("strong_wind_switch", false);
      v.put("fan_speed", "0");
    }
    if ("1".equals(mode)) v.put("heat", false);
    if ("2".equals(mode)) v.put("dry", false);
    return v;
  }

  /**
   * The up-down tile for a model with five fan_type choices (module 1330): from anything but
   * comfort airflow (2/9/10), Heat → 10 (floor), Cool or Dry → 9 (ceiling), otherwise 2; from
   * comfort airflow back to 0.
   */
  public static String comfortAirflowNext(String current, String mode) {
    if (current != null && Arrays.asList("2", "9", "10").contains(current)) return "0";
    if ("2".equals(mode)) return "10";
    if ("1".equals(mode) || "3".equals(mode)) return "9";
    return "2";
  }

  /** handleWindSpeed: "90" Turbo / "91" Quiet set only the two flags; otherwise fan_speed plus both off. */
  static void wind(List<JSONObject> out, ModelProfile profile, String fan) {
    if ("90".equals(fan) || "91".equals(fan)) {
      out.add(item(profile, "strong_wind_switch", Boolean.toString("90".equals(fan))));
      out.add(item(profile, "silent_wind_switch", Boolean.toString("91".equals(fan))));
    } else {
      out.add(item(profile, "fan_speed", fan));
      out.add(item(profile, "strong_wind_switch", "false"));
      out.add(item(profile, "silent_wind_switch", "false"));
    }
  }

  static JSONArray array(List<JSONObject> items) {
    JSONArray a = new JSONArray();
    for (JSONObject o : items) if (o != null) a.put(o);
    return a;
  }

  /**
   * Timer action. Off: switch=false, sleep=false. On: switch, mode, temp_set, dry=false, temp_unit,
   * then the fan. Auto/Fan force 25 °C (77 °F); Dry forces low fan ("1"). [temp] may be in either
   * unit (the panel keeps the picked value as is); it is written as parseTemperature(temp, unit).
   */
  public static JSONArray timerActions(
      ModelProfile profile, boolean powerOn, String mode, double temp, String fan, String unit) {
    List<JSONObject> l = new ArrayList<>();
    if (!powerOn) {
      l.add(item(profile, "switch", "false"));
      l.add(item(profile, "sleep", "false"));
      return array(l);
    }
    double t = "0".equals(mode) || "4".equals(mode) ? 25.0 : temp;
    l.add(item(profile, "switch", "true"));
    l.add(item(profile, "mode", mode));
    l.add(item(profile, "temp_set", temp(t, unit)));
    l.add(item(profile, "dry", "false"));
    l.add(item(profile, "temp_unit", unit));
    wind(l, profile, "3".equals(mode) ? "1" : fan);
    return array(l);
  }

  /**
   * Sleep-curve details: one node per hour (delayTime = hour). Each: temp_set, mode, temp_unit,
   * buzzer off, eco off, fan. The last node adds switch (keep running?) and, if Dry is on now, dry=false.
   */
  public static JSONArray curveDetails(
      ModelProfile profile,
      List<Integer> tempsC,
      String mode,
      String fan,
      boolean keepRunning,
      String unit,
      boolean dryOn) {
    JSONArray details = new JSONArray();
    try {
      for (int i = 0; i < tempsC.size(); i++) {
        List<JSONObject> n = new ArrayList<>();
        n.add(item(profile, "temp_set", temp(tempsC.get(i), unit)));
        n.add(item(profile, "mode", mode));
        n.add(item(profile, "temp_unit", unit));
        n.add(item(profile, "air_conditioning_buzzer", "false"));
        n.add(item(profile, "eco", "false"));
        wind(n, profile, fan);
        if (i == tempsC.size() - 1) {
          n.add(item(profile, "switch", Boolean.toString(keepRunning)));
          if (dryOn) n.add(item(profile, "dry", "false"));
        }
        details.put(new JSONObject().put("delayTime", i).put("jsonValue", array(n).toString()));
      }
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
    return details;
  }

  // ---------------------------------------------------------------- fault history

  /**
   * The official alarm/fault history (product panel module 739 AlarmFaultPage → native
   * QuecRNUserModule.getUserMessageListWithParams → IUserServiceImpl.queryUserMessageList):
   * GET {mobilepush}/enduserapi/userMsgList with pk, dk, page, pageSize (panel: 15) and msgType 2.
   */
  public static String faultHistoryUrl(String pk, String dk, int page, int pageSize) {
    if (page < 1 || pageSize < 1 || pageSize > 100)
      throw new IllegalArgumentException("Invalid page");
    return QuecPaas.HOST
        + "/v2/mobilepush/enduserapi/userMsgList?pk="
        + enc(checkedId(pk))
        + "&dk="
        + enc(checkedId(dk))
        + "&page="
        + page
        + "&pageSize="
        + pageSize
        + "&msgType=2";
  }

  /** One alarm/fault message as the panel lists it: title and addTime (time_format_long). */
  public static final class FaultRecord {
    public final String title, content;
    public final long timeMs;

    FaultRecord(String title, String content, long timeMs) {
      this.title = title;
      this.content = content;
      this.timeMs = timeMs;
    }
  }

  /** Reads {data: {total, list: [{title, content, addTime}]}}; malformed rows are skipped. */
  public static List<FaultRecord> faultHistory(JSONObject reply) {
    List<FaultRecord> result = new ArrayList<>();
    JSONObject data = reply == null ? null : reply.optJSONObject("data");
    JSONArray list = data == null ? null : data.optJSONArray("list");
    if (list == null) return result;
    for (int i = 0; i < list.length() && i < 200; i++) {
      JSONObject m = list.optJSONObject(i);
      if (m == null) continue;
      String title = m.optString("title", "").trim();
      String content = m.optString("content", "").trim();
      if (title.isEmpty() && content.isEmpty()) continue;
      long t;
      try {
        t = Long.parseLong(m.optString("addTime", "-1").trim());
      } catch (NumberFormatException e) {
        t = -1;
      }
      result.add(new FaultRecord(title.isEmpty() ? content : title, content, t));
    }
    return result;
  }

  private static String checkedId(String v) {
    if (v == null || v.isEmpty() || v.length() > 256 || !v.matches("[A-Za-z0-9_.:-]+"))
      throw new IllegalArgumentException("Valid device identifier required");
    return v;
  }

  private static String enc(String v) {
    try {
      return java.net.URLEncoder.encode(v, "UTF-8");
    } catch (java.io.UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }

  // ---------------------------------------------------------------- countdown

  /** TSL countdown (FLOAT hours, 0–48 step 0.5) as "2 h 30 min"; 0 → "Off". */
  public static String countdownText(double hours) {
    if (!(hours > 0)) return "Off";
    long minutes = Math.round(hours * 60);
    long h = minutes / 60, m = minutes % 60;
    return h == 0 ? m + " min" : m == 0 ? h + " h" : h + " h " + m + " min";
  }
}
