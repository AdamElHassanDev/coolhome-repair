package net.coolhome.companion;

import java.io.IOException;
import java.net.URLDecoder;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Offline checks that timers and sleep curves are sent exactly as the official product panel
 * pe12je v2.0.5 sends them (modules 965/1408 for timers; 1300/1718/1719 for sleep curves).
 */
public final class PanelSchedulesOfflineTest {
  private static int checks;

  private static void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  static final class Call {
    final String method, url, auth, body;

    Call(String method, String url, String auth, String body) {
      this.method = method;
      this.url = url;
      this.auth = auth;
      this.body = body;
    }
  }

  static final class Recorder implements QuecPaas.Transport {
    final List<Call> calls = new ArrayList<>();
    final Deque<String> replies = new ArrayDeque<>();

    Recorder reply(String... r) {
      replies.addAll(Arrays.asList(r));
      return this;
    }

    public String exchange(String method, String url, String auth, String body) {
      calls.add(new Call(method, url, auth, body));
      return replies.isEmpty() ? "{\"code\":200,\"data\":{}}" : replies.removeFirst();
    }
  }

  static TokenSource renewing(final int[] renewals) {
    return new TokenSource() {
      String token = "t1";

      public String current() {
        return token;
      }

      public String renew(String rejected) {
        renewals[0]++;
        return token = "t2";
      }

      public void invalidated(String rejected) {}
    };
  }

  static JSONObject timer() throws Exception {
    JSONArray action =
        new JSONArray()
            .put(QuecTimerClient.item("switch", "Power", "BOOL", "true"))
            .put(QuecTimerClient.item("mode", "Mode", "ENUM", "1"));
    return new JSONObject()
        .put("pk", "pe12je")
        .put("dk", "AABBCCDDEEFF")
        .put("type", QuecTimerClient.CUSTOM)
        .put("dayOfWeek", "1,3,5")
        .put("groupId", "")
        .put("enabled", true)
        .put(
            "timers",
            new JSONArray()
                .put(new JSONObject().put("time", QuecTimerClient.time(7 * 60 + 5)).put("action", action.toString())));
  }

  public static void main(String[] args) throws Exception {
    // ---- Timers: list
    Recorder r = new Recorder().reply("{\"code\":200,\"data\":{\"list\":[{\"ruleId\":\"r1\"}]}}");
    QuecTimerClient timers = new QuecTimerClient(TokenSource.fixed("tok"), r);
    JSONArray list = timers.list("pe12je", "AABBCCDDEEFF");
    Call c = r.calls.get(0);
    check(c.method.equals("GET"), "list is GET");
    check(
        c.url.equals(
            "https://iot-api.elboni.net/v2/cep/enduserapi/v2/getCronJobList?pk=pe12je&dk=AABBCCDDEEFF&groupId=eblds&pageSize=100"),
        "list URL " + c.url);
    check(c.auth.equals("tok") && c.body == null, "raw token, no body");
    check(list.length() == 1, "data.list parsed");

    // ---- Timers: add → JSON body, groupId forced to eblds, HH:mm:00, action as a JSON string
    timers.add(timer());
    c = r.calls.get(1);
    check(c.method.equals("POST") && c.url.endsWith("/v2/cep/enduserapi/v2/addCornJob"), "add endpoint " + c.url);
    JSONObject b = new JSONObject(c.body);
    check(b.getString("groupId").equals("eblds"), "groupId eblds");
    check(!b.has("ruleId"), "no ruleId on add");
    check(b.getString("dayOfWeek").equals("1,3,5"), "custom days");
    JSONObject t0 = b.getJSONArray("timers").getJSONObject(0);
    check(t0.getString("time").equals("07:05:00"), "time HH:mm:00");
    check(t0.get("action") instanceof String, "action is a JSON string");
    JSONObject a0 = new JSONArray(t0.getString("action")).getJSONObject(0);
    check(
        a0.getString("modelType").equals("PROPERTY") && a0.getString("unit").isEmpty() && a0.getString("value").equals("true"),
        "generateDetailValue shape");

    // Non-custom repeat clears dayOfWeek; update needs a ruleId and uses PUT setCronJob.
    JSONObject daily = timer().put("type", QuecTimerClient.DAILY).put("ruleId", "r1");
    timers.update(daily);
    c = r.calls.get(2);
    b = new JSONObject(c.body);
    check(c.method.equals("PUT") && c.url.endsWith("/v2/cep/enduserapi/v2/setCronJob"), "update endpoint");
    check(b.getString("dayOfWeek").isEmpty() && b.getString("ruleId").equals("r1"), "daily: no days; ruleId kept");
    try {
      timers.update(timer());
      throw new AssertionError("update without ruleId");
    } catch (IllegalArgumentException e) {
      check(true, "ruleId required");
    }
    try {
      timers.add(timer().put("dayOfWeek", ""));
      throw new AssertionError("custom with no days");
    } catch (IllegalArgumentException e) {
      check(true, "custom needs days");
    }

    // ---- Timers: delete → DELETE batchDeleteCronJob, ids in the body and in ?json=
    timers.delete(Collections.singletonList("r1"));
    c = r.calls.get(3);
    check(c.method.equals("DELETE"), "delete is DELETE");
    check(c.url.startsWith("https://iot-api.elboni.net/v2/cep/enduserapi/batchDeleteCronJob?json="), "delete URL");
    String q = URLDecoder.decode(c.url.substring(c.url.indexOf("json=") + 5), "UTF-8");
    check(new JSONObject(q).getJSONArray("ruleIdList").getString(0).equals("r1"), "ids in query");
    check(new JSONObject(c.body).getJSONArray("ruleIdList").getString(0).equals("r1"), "ids in body");

    // Refusal (code != 200) → RejectedException with the cloud's msg.
    r.reply("{\"code\":4001,\"msg\":\"Timer exists\"}");
    try {
      timers.add(timer());
      throw new AssertionError("expected refusal");
    } catch (QuecPaas.RejectedException e) {
      check(e.code == 4001 && e.getMessage().equals("Timer exists"), "refusal message");
    }

    // ---- Session: reads renew and retry once; writes never replay.
    int[] renewals = {0};
    Recorder s = new Recorder().reply("{\"code\":5032}", "{\"code\":200,\"data\":{\"list\":[]}}");
    QuecTimerClient renewed = new QuecTimerClient(renewing(renewals), s);
    renewed.list("pe12je", "dk");
    check(s.calls.size() == 2 && s.calls.get(0).auth.equals("t1") && s.calls.get(1).auth.equals("t2"), "read retried with new token");
    s.calls.clear();
    s.reply("{\"code\":5032}");
    try {
      renewed.add(timer());
      throw new AssertionError("expected session expiry");
    } catch (TokenSource.SessionExpiredException e) {
      check(s.calls.size() == 1, "write not replayed");
    }

    // ---- Sleep curves
    Recorder sr = new Recorder().reply("{\"code\":200,\"data\":[{\"id\":7,\"name\":\"Night\",\"sleepTime\":8,\"status\":1}]}");
    QuecSleepClient sleep = new QuecSleepClient(TokenSource.fixed("tok"), sr);
    JSONArray curves = sleep.list("pe12je", "AABBCCDDEEFF");
    c = sr.calls.get(0);
    check(
        c.method.equals("GET")
            && c.url.equals(
                "https://iot-api.elboni.net/v2/cep/enduserapi/app-sleep-curve/list?deviceKey=AABBCCDDEEFF&productKey=pe12je"),
        "curve list URL " + c.url);
    check(curves.getJSONObject(0).getInt("status") == 1, "array data parsed");

    sleep.setEnabled("7", true);
    c = sr.calls.get(1);
    b = new JSONObject(c.body);
    check(c.method.equals("POST") && c.url.endsWith("/app-sleep-curve/enable"), "enable endpoint");
    check(b.getString("id").equals("7") && b.get("status") instanceof Integer && b.getInt("status") == 1, "status is int 1");
    sleep.setEnabled("7", false);
    check(new JSONObject(sr.calls.get(2).body).getInt("status") == 0, "status 0 to disable");

    sleep.delete("7");
    c = sr.calls.get(3);
    check(c.method.equals("POST") && c.url.endsWith("/app-sleep-curve/delete") && new JSONObject(c.body).getString("id").equals("7"), "delete is POST {id}");

    sr.reply("{\"code\":200,\"data\":{\"details\":[]}}");
    sleep.suggested("1", 8);
    check(sr.calls.get(4).url.endsWith("/app-sleep-curve/getDefault?mode=1&sleepTime=8"), "getDefault params");

    // save: hours+1 nodes, delayTime = index, sleepTime int, jsonValue string
    JSONArray details = new JSONArray();
    for (int i = 0; i <= 6; i++)
      details.put(
          new JSONObject()
              .put("delayTime", i)
              .put("jsonValue", new JSONArray().put(QuecTimerClient.item("temp_set", "Temp", "FLOAT", "26")).toString()));
    JSONObject curve =
        new JSONObject()
            .put("productKey", "pe12je")
            .put("deviceKey", "AABBCCDDEEFF")
            .put("name", "  Night  ")
            .put("mode", "1")
            .put("sleepTime", 6)
            .put("windSpeed", "0")
            .put("details", details);
    sleep.save(curve);
    c = sr.calls.get(5);
    b = new JSONObject(c.body);
    check(c.url.endsWith("/app-sleep-curve/save") && !b.has("id"), "save endpoint, no id");
    check(b.getString("name").equals("Night") && b.get("sleepTime") instanceof Integer, "trimmed name, int hours");
    check(b.getJSONArray("details").length() == 7 && b.getJSONArray("details").getJSONObject(6).getInt("delayTime") == 6, "7 nodes for 6 h");
    check(b.getJSONArray("details").getJSONObject(0).get("jsonValue") instanceof String, "jsonValue is a string");
    for (Object[] bad :
        new Object[][] {
          {"sleepTime", 5}, {"sleepTime", 13}, {"mode", "3"}, {"name", "123456789012345678901"}, {"name", " "}
        }) {
      try {
        sleep.save(new JSONObject(curve.toString()).put((String) bad[0], bad[1]));
        throw new AssertionError("accepted bad " + bad[0] + "=" + bad[1]);
      } catch (IllegalArgumentException e) {
        check(true, "rejects " + bad[0]);
      }
    }
    try {
      sleep.update(curve);
      throw new AssertionError("update without id");
    } catch (IllegalArgumentException e) {
      check(true, "update needs id");
    }
    builders();
    fahrenheit();
    panelRules();
    genericControls();
    faultFeedback();
    System.out.println("PanelSchedulesOfflineTest passed " + checks + " checks");
  }

  static List<String> codes(JSONArray a) throws Exception {
    List<String> l = new ArrayList<>();
    for (int i = 0; i < a.length(); i++) l.add(a.getJSONObject(i).getString("modelCode"));
    return l;
  }

  static Map<String, String> values(JSONArray a) throws Exception {
    Map<String, String> m = new HashMap<>();
    for (int i = 0; i < a.length(); i++)
      m.put(a.getJSONObject(i).getString("modelCode"), a.getJSONObject(i).getString("value"));
    return m;
  }

  static void builders() throws Exception {
    // Timer power-on: exact order, values as strings.
    JSONArray on = PanelBodies.timerActions(null, true, "1", 22.5, "3", "0");
    check(
        codes(on).equals(Arrays.asList("switch", "mode", "temp_set", "dry", "temp_unit", "fan_speed", "strong_wind_switch", "silent_wind_switch")),
        "timer on order " + codes(on));
    check(values(on).get("temp_set").equals("22.5") && values(on).get("fan_speed").equals("3") && values(on).get("dry").equals("false"), "timer on values");
    check(on.getJSONObject(2).getString("dataType").equals("FLOAT") && on.getJSONObject(0).getString("dataType").equals("BOOL"), "data types");
    // Turbo / Quiet pseudo-values: only the two flags, no fan_speed.
    JSONArray turbo = PanelBodies.timerActions(null, true, "1", 24, "90", "0");
    check(!codes(turbo).contains("fan_speed") && values(turbo).get("strong_wind_switch").equals("true") && values(turbo).get("silent_wind_switch").equals("false"), "turbo");
    JSONArray quiet = PanelBodies.timerActions(null, true, "1", 24, "91", "0");
    check(values(quiet).get("silent_wind_switch").equals("true") && values(quiet).get("strong_wind_switch").equals("false"), "quiet");
    // Auto and Fan force 25 °C; Dry forces low fan.
    check(values(PanelBodies.timerActions(null, true, "0", 18, "5", "0")).get("temp_set").equals("25"), "auto 25");
    check(values(PanelBodies.timerActions(null, true, "4", 18, "5", "0")).get("temp_set").equals("25"), "fan 25");
    check(values(PanelBodies.timerActions(null, true, "3", 20, "5", "0")).get("fan_speed").equals("1"), "dry low fan");
    // °F unit writes whole Fahrenheit degrees.
    check(values(PanelBodies.timerActions(null, true, "1", 24, "0", "1")).get("temp_set").equals("75"), "24 °C → 75 °F");
    // Timer power-off.
    check(codes(PanelBodies.timerActions(null, false, "1", 24, "0", "0")).equals(Arrays.asList("switch", "sleep")), "timer off");
    check(values(PanelBodies.timerActions(null, false, "1", 24, "0", "0")).get("switch").equals("false"), "off is false");

    // Schema-aware: codes the model lacks are left out, names/types come from the schema.
    ModelProfile p =
        ModelProfile.fromTsl(
            new JSONObject(
                "{\"code\":200,\"data\":{\"properties\":["
                    + "{\"code\":\"switch\",\"name\":\"Power\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
                    + "{\"code\":\"mode\",\"name\":\"Mode\",\"dataType\":\"ENUM\",\"subType\":\"RW\",\"specs\":[{\"value\":\"1\",\"name\":\"Cool\"}]},"
                    + "{\"code\":\"temp_set\",\"name\":\"Target\",\"dataType\":\"FLOAT\",\"subType\":\"RW\",\"specs\":{\"min\":\"16\",\"max\":\"31\",\"step\":\"0.5\",\"unit\":\"\"}}]}}"));
    JSONArray limited = PanelBodies.timerActions(p, true, "1", 24, "0", "0");
    check(codes(limited).equals(Arrays.asList("switch", "mode", "temp_set")), "only schema codes " + codes(limited));
    check(limited.getJSONObject(0).getString("modelName").equals("Power"), "schema name");

    // Sleep curve: hours+1 nodes; last adds switch (+ dry=false when Dry is on).
    List<Integer> temps = Arrays.asList(26, 27, 27, 28, 28, 28, 27);
    JSONArray d = PanelBodies.curveDetails(null, temps, "1", "91", false, "0", true);
    check(d.length() == 7 && d.getJSONObject(6).getInt("delayTime") == 6, "7 nodes");
    JSONArray first = new JSONArray(d.getJSONObject(0).getString("jsonValue"));
    check(
        codes(first).equals(Arrays.asList("temp_set", "mode", "temp_unit", "air_conditioning_buzzer", "eco", "strong_wind_switch", "silent_wind_switch")),
        "node order " + codes(first));
    check(values(first).get("air_conditioning_buzzer").equals("false") && values(first).get("eco").equals("false"), "buzzer/eco off");
    check(!codes(first).contains("switch"), "switch only on last node");
    JSONArray last = new JSONArray(d.getJSONObject(6).getString("jsonValue"));
    check(values(last).get("switch").equals("false") && values(last).get("dry").equals("false"), "end: off, dry cleared");
    check(values(last).get("temp_set").equals("27"), "last temp");
    JSONArray keep = new JSONArray(PanelBodies.curveDetails(null, temps, "2", "0", true, "0", false).getJSONObject(6).getString("jsonValue"));
    check(values(keep).get("switch").equals("true") && !values(keep).containsKey("dry") && values(keep).get("fan_speed").equals("0"), "keep running, no dry");
    JSONArray f = new JSONArray(PanelBodies.curveDetails(null, temps, "1", "0", true, "1", false).getJSONObject(0).getString("jsonValue"));
    // 26 °C → 78 °F: the panel's cTofMap (module 935), not the formula's 78.8 → 79 used before.
    check(values(f).get("temp_set").equals("78") && values(f).get("temp_unit").equals("1"), "°F node " + values(f));
  }

  /** The official panel's °C/°F tables (module 935) and their uses (933/934/1269/1308/1408). */
  static void fahrenheit() throws Exception {
    double[][] cToF = {
      {16, 61}, {16.5, 61}, {17, 62}, {17.5, 63}, {18, 64}, {18.5, 65}, {19, 66}, {19.5, 67},
      {20, 68}, {20.5, 68}, {21, 69}, {21.5, 70}, {22, 71}, {22.5, 72}, {23, 73}, {23.5, 74},
      {24, 75}, {24.5, 76}, {25, 77}, {25.5, 77}, {26, 78}, {26.5, 79}, {27, 80}, {27.5, 81},
      {28, 82}, {28.5, 83}, {29, 84}, {29.5, 85}, {30, 86}, {30.5, 86}, {31, 88}
    };
    for (double[] r : cToF) check(PanelBodies.fahrenheitOf(r[0]) == r[1], "cTofMap " + r[0]);
    double[][] fToC = {
      {61, 16}, {62, 17}, {63, 17}, {64, 18}, {65, 18}, {66, 19}, {67, 19}, {68, 20}, {69, 21},
      {70, 21}, {71, 22}, {72, 22}, {73, 23}, {74, 23}, {75, 24}, {76, 24}, {77, 25}, {78, 26},
      {79, 26}, {80, 27}, {81, 27}, {82, 28}, {83, 28}, {84, 29}, {85, 29}, {86, 30}, {87, 31},
      {88, 31}
    };
    for (double[] r : fToC) check(PanelBodies.celsiusOf(r[0]) == r[1], "fTocMap " + r[0]);
    // Lookup, not a formula: 31 °C is 88 (formula 87.8), 16 °C is 61 (60.8), 26 °C is 78 (78.8).
    check(PanelBodies.fahrenheitOf(31) == 88 && PanelBodies.fahrenheitOf(26) == 78, "table, not formula");
    // Passthrough (getFTemp/getCTemp): values already in the target unit are untouched.
    check(PanelBodies.inUnit(75, "1") == 75 && PanelBodies.inUnit(24.5, "0") == 24.5, "passthrough");
    check(PanelBodies.inUnit(75, "0") == 24 && PanelBodies.inUnit(24.5, "1") == 76, "cross-unit");
    // Picker lists (module 1702): 31 °C values; °F has no 87.
    check(PanelBodies.TEMP_C_LIST.size() == 31 && PanelBodies.TEMP_C_LIST.get(1) == 16.5, "tempCList");
    check(PanelBodies.TEMP_F_LIST.size() == 27 && !PanelBodies.TEMP_F_LIST.contains(87.0) && PanelBodies.TEMP_F_LIST.get(26) == 88.0, "tempFList " + PanelBodies.TEMP_F_LIST);
    // Timers keep the picked °F value: every list entry is written back unchanged.
    for (double v : PanelBodies.TEMP_F_LIST)
      check(values(PanelBodies.timerActions(null, true, "1", v, "0", "1")).get("temp_set").equals(PanelBodies.text(v)), "°F timer round-trip " + v);
    for (double v : PanelBodies.TEMP_C_LIST)
      check(values(PanelBodies.timerActions(null, true, "2", v, "0", "0")).get("temp_set").equals(PanelBodies.text(v)), "°C timer round-trip " + v);
    // A timer saved in °C, re-sent while the AC is in °F (parseTemperature on send), and back.
    check(values(PanelBodies.timerActions(null, true, "1", 24.5, "0", "1")).get("temp_set").equals("76"), "°C timer on a °F AC");
    check(values(PanelBodies.timerActions(null, true, "1", 63, "0", "0")).get("temp_set").equals("17"), "°F timer on a °C AC");
    check(values(PanelBodies.timerActions(null, true, "0", 18, "0", "1")).get("temp_set").equals("77"), "auto 25 °C → 77 °F");
    // Room temperature uses the formula, one decimal (module 1269 convertTempCToTempF).
    check(PanelBodies.roomInUnit(26.4, "1") == 79.5 && PanelBodies.roomInUnit(25, "1") == 77.0, "room °F");
    check(PanelBodies.roomInUnit(26.4, "0") == 26.4, "room °C unchanged");
    check(PanelBodies.roomInUnit(21.25, "1") == 70.3, "room rounding half-up");

    // The unit toggle (module 1308) writes temp_unit + the converted target, in the new unit's range.
    ModelProfile p =
        ModelProfile.fromTsl(
                new JSONObject(
                    "{\"code\":200,\"data\":{\"properties\":["
                        + "{\"code\":\"temp_set\",\"name\":\"Target\",\"dataType\":\"FLOAT\",\"subType\":\"RW\",\"specs\":{\"min\":\"16\",\"max\":\"88\",\"step\":\"0.5\",\"unit\":\"\"}},"
                        + "{\"code\":\"temp_unit\",\"name\":\"Unit\",\"dataType\":\"ENUM\",\"subType\":\"RW\",\"specs\":[{\"value\":\"0\",\"name\":\"Unit\"},{\"value\":\"1\",\"name\":\"Unit\"}]}]}}"))
            .verifyCelsiusRange(16, 31, 0.5, "fixture")
            .verifyFahrenheitRange(61, 88, 1, "fixture")
            .verifyTemperatureUnitControl("fixture");
    Map<String, Object> toF = PanelBodies.unitSwitch(p, "1", 24.5);
    check(toF.toString().equals("{temp_unit=1, temp_set=76.0}"), "C→F " + toF);
    check(PanelBodies.unitSwitch(p, "1", 16.5).get("temp_set").equals(61.0), "16.5 → 61");
    check(PanelBodies.unitSwitch(p, "0", 75).get("temp_set").equals(24.0), "F→C");
    check(PanelBodies.unitSwitch(p, "0", 87).get("temp_set").equals(31.0), "87 → 31");
    boolean refused = false;
    try {
      PanelBodies.unitSwitch(p, "1", null);
    } catch (IllegalStateException e) {
      refused = true;
    }
    check(refused, "unknown target is never written as 0");
  }

  /** Pure parts of the panel's interlocks (modules 1330/936/937). */
  static void panelRules() {
    Map<String, Object> now = new HashMap<>();
    now.put("fan_type", "9");
    now.put("strong_wind_switch", true);
    now.put("silent_wind_switch", false);
    now.put("fan_speed", "5");
    check(
        PanelBodies.modeSideEffects("3", now).toString()
            .equals("{eco=false, sleep=false, diy_sleep_switch=false, air_conditioning_buzzer=true, fan_type=0, strong_wind_switch=false, fan_speed=1}"),
        "dry side effects " + PanelBodies.modeSideEffects("3", now));
    now.put("silent_wind_switch", true);
    Map<String, Object> auto = PanelBodies.modeSideEffects("0", now);
    check(auto.get("silent_wind_switch").equals(false) && !auto.containsKey("strong_wind_switch") && auto.get("fan_speed").equals("0"), "auto: quiet else turbo");
    now.put("fan_speed", "0");
    check(PanelBodies.modeSideEffects("4", now).get("fan_speed").equals("1"), "fan: auto → low");
    now.put("fan_speed", "3");
    check(!PanelBodies.modeSideEffects("4", now).containsKey("fan_speed"), "fan keeps a set speed");
    check(PanelBodies.modeSideEffects("1", now).get("heat").equals(false) && !PanelBodies.modeSideEffects("1", now).containsKey("dry"), "cool: aux heat off");
    check(PanelBodies.modeSideEffects("2", now).get("dry").equals(false), "heat: dry off");
    now.put("fan_type", "1");
    check(!PanelBodies.modeSideEffects("2", now).containsKey("fan_type"), "plain swing kept");
    check(PanelBodies.comfortAirflowNext("0", "2").equals("10") && PanelBodies.comfortAirflowNext("1", "1").equals("9")
        && PanelBodies.comfortAirflowNext("0", "3").equals("9") && PanelBodies.comfortAirflowNext("0", "4").equals("2")
        && PanelBodies.comfortAirflowNext("9", "1").equals("0"), "comfort airflow");
  }
  static boolean throwsOn(Runnable r) {
    try {
      r.run();
      return false;
    } catch (IllegalArgumentException | IllegalStateException e) {
      return true;
    }
  }

  /** Spec-driven validation (universal panel module 1177 rules), deny-list, STRUCT, faults, countdown. */
  static void genericControls() throws Exception {
    String bool = "{\"specs\":[{\"value\":\"true\",\"name\":\"Yes\"},{\"value\":\"false\",\"name\":\"None\"}]";
    String tsl =
        "{\"code\":200,\"data\":{\"properties\":["
            + "{\"code\":\"switch\",\"name\":\"Power\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"temp_set\",\"name\":\"Target\",\"dataType\":\"FLOAT\",\"subType\":\"RW\",\"specs\":{\"min\":\"16\",\"max\":\"88\",\"step\":\"0.5\",\"unit\":\"\"}},"
            + "{\"code\":\"temp_unit\",\"name\":\"Unit\",\"dataType\":\"ENUM\",\"subType\":\"RW\",\"specs\":[{\"value\":\"0\",\"name\":\"C\"},{\"value\":\"1\",\"name\":\"F\"}]},"
            + "{\"code\":\"gear\",\"name\":\"Gear\",\"dataType\":\"ENUM\",\"subType\":\"RW\",\"specs\":[{\"value\":\"1\",\"name\":\"Low\"},{\"value\":\"2\",\"name\":\"Mid\"},{\"value\":\"3\",\"name\":\"High\"}]},"
            + "{\"code\":\"power_limit\",\"name\":\"Power limit\",\"dataType\":\"INT\",\"subType\":\"RW\",\"specs\":{\"min\":\"30\",\"max\":\"100\",\"step\":\"10\",\"unit\":\"%\"}},"
            + "{\"code\":\"countdown\",\"name\":\"Countdown\",\"dataType\":\"FLOAT\",\"subType\":\"RW\",\"specs\":{\"min\":\"0\",\"max\":\"48\",\"step\":\"0.5\",\"unit\":\"h\"}},"
            + "{\"code\":\"quiet_more\",\"name\":\"Quiet\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"examination_mode\",\"name\":\"Exam\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"ota_upgrade\",\"name\":\"OTA\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"factory_reset\",\"name\":\"Reset\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"in_control\",\"name\":\"In control\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
            + "{\"code\":\"device_id\",\"name\":\"Id\",\"dataType\":\"TEXT\",\"subType\":\"R\"},"
            + "{\"code\":\"fault\",\"name\":\"Alarm Content\",\"dataType\":\"STRUCT\",\"subType\":\"R\",\"specs\":["
            + "{\"code\":\"indoor_fan_fault\",\"name\":\"Indoor Fan Fault\",\"dataType\":\"BOOL\"," + bool.substring(1) + "},"
            + "{\"code\":\"water_full_protection\",\"name\":\"Water Full Protection\",\"dataType\":\"BOOL\"," + bool.substring(1) + "},"
            + "{\"code\":\"err\",\"name\":\"Error\",\"dataType\":\"INT\",\"specs\":{\"min\":\"0\",\"max\":\"99\",\"step\":\"1\"}}]}"
            + "]}}";
    final ModelProfile raw = ModelProfile.fromTsl(new JSONObject(tsl));

    // Deny-list.
    for (String c : new String[] {"examination_mode", "examination_score", "device_id", "protocol_version", "firmware",
        "in_control", "ota_upgrade", "fota_state", "factory_reset", "reset", "wifi_reset_more", "air_conditio_program_ver_num", "mcu_version", "reboot_device"})
      check(ModelProfile.isDenied(c), "denied " + c);
    for (String c : new String[] {"gear", "power_limit", "countdown", "child_lock", "quiet_more", "rotation", "total_power", "health", "fresh_air_damper_setting"})
      check(!ModelProfile.isDenied(c), "allowed " + c);
    check(ModelProfile.isDenied(null) && ModelProfile.isDenied("bad code"), "malformed codes denied");

    // STRUCT decoding: shadow JSON string, object, and the panel's member list.
    check(raw.properties.get("fault").fields.size() == 3, "struct members kept");
    Object f = raw.decodeValue("fault", "{\"indoor_fan_fault\":true,\"water_full_protection\":false,\"err\":0,\"bogus\":true}");
    check(f instanceof Map && ((Map<?, ?>) f).toString().equals("{indoor_fan_fault=true, water_full_protection=false, err=0.0}"), "struct " + f);
    Object g = raw.decodeValue("fault", new JSONArray("[{\"code\":\"water_full_protection\",\"value\":1},{\"code\":\"err\",\"stringValue\":\"7\"}]"));
    check(String.valueOf(g).equals("{water_full_protection=true, err=7.0}"), "struct list " + g);
    check(raw.decodeValue("fault", "not json") == null && raw.decodeValue("fault", "{\"err\":200}") == null, "bad struct dropped");
    check(raw.raisedMembers("fault", f).equals(Arrays.asList("Indoor Fan Fault")), "raised " + raw.raisedMembers("fault", f));
    check(raw.raisedMembers("fault", g).equals(Arrays.asList("Water Full Protection", "Error: 7")), "raised " + raw.raisedMembers("fault", g));
    check(raw.readCapability("fault") == null && raw.readCapability("device_id") != null, "read caps");

    // Nothing is writable before verification; generic verification is spec-driven and deny-aware.
    check(throwsOn(() -> raw.validateWire("gear", 2, Collections.<String, Object>emptyMap())), "gear unverified");
    for (String c : new String[] {"examination_mode", "ota_upgrade", "factory_reset", "in_control", "temp_set", "temp_unit", "switch", "device_id", "fault"})
      check(throwsOn(() -> raw.verifyGenericControls(Collections.singleton(c), "fixture")), "never generic " + c);
    check(throwsOn(() -> raw.verifyGenericControls(Collections.singleton("gear"), " ")), "evidence required");
    final ModelProfile p =
        raw.verifyGenericControls(new LinkedHashSet<>(Arrays.asList("gear", "power_limit", "countdown", "quiet_more")), "fixture")
            .verifyCelsiusRange(16, 31, 0.5, "fixture")
            .verifyFahrenheitRange(61, 88, 1, "fixture")
            .verifyTemperatureUnitControl("fixture");
    final Map<String, Object> none = Collections.emptyMap();
    // BOOL
    check(p.validateWire("quiet_more", true, none).equals(true), "bool ok");
    check(throwsOn(() -> p.validateWire("quiet_more", "true", none)) && throwsOn(() -> p.validateWire("quiet_more", 1, none)), "bool typed");
    // ENUM: an integer naming a declared choice.
    check(p.validateWire("gear", 2, none).equals(2), "enum ok");
    check(throwsOn(() -> p.validateWire("gear", 4, none)) && throwsOn(() -> p.validateWire("gear", "2", none))
        && throwsOn(() -> p.validateWire("gear", 2.5, none)) && throwsOn(() -> p.validateWire("gear", true, none)), "enum bounds");
    // INT: whole, in range, on the step grid.
    check(p.validateWire("power_limit", 40, none).equals(40) && p.validateWire("power_limit", 100L, none).equals(100L), "int ok");
    check(throwsOn(() -> p.validateWire("power_limit", 45, none)) && throwsOn(() -> p.validateWire("power_limit", 40.5, none))
        && throwsOn(() -> p.validateWire("power_limit", 110, none)) && throwsOn(() -> p.validateWire("power_limit", 20, none)), "int bounds");
    // FLOAT: finite, in range, on the step grid.
    check(p.validateWire("countdown", 1.5, none).equals(1.5) && p.validateWire("countdown", 0.0, none).equals(0.0), "float ok");
    check(throwsOn(() -> p.validateWire("countdown", 1.25, none)) && throwsOn(() -> p.validateWire("countdown", 48.5, none))
        && throwsOn(() -> p.validateWire("countdown", Double.NaN, none)) && throwsOn(() -> p.validateWire("countdown", -0.5, none)), "float bounds");
    // Denied or unknown codes are refused even if asked directly.
    for (String c : new String[] {"examination_mode", "ota_upgrade", "device_id", "fault", "nope"})
      check(throwsOn(() -> p.validateWire(c, true, none)), "refused " + c);
    // Generic verification leaves the profile's existing rules alone.
    check(p.properties.get("gear").enums.keySet().equals(new LinkedHashSet<>(Arrays.asList("1", "2", "3"))), "all choices");

    // °F interplay: temp_set uses the range of the unit in the same payload (°C unless temp_unit 1).
    Map<String, Object> f1 = new LinkedHashMap<>();
    f1.put("temp_unit", 1);
    check(p.validateWire("temp_set", 23.5, none).equals(23.5), "°C target");
    check(p.validateWire("temp_set", 75, f1).equals(75) && p.validateWire("temp_unit", 1, f1).equals(1), "°F target beside temp_unit 1");
    check(throwsOn(() -> p.validateWire("temp_set", 75, none)), "°F target without temp_unit is out of the °C range");
    check(throwsOn(() -> p.validateWire("temp_set", 23.5, f1)) && throwsOn(() -> p.validateWire("temp_set", 75.5, f1)), "°F range");
    check(throwsOn(() -> p.validateWire("temp_set", 31.5, none)) && throwsOn(() -> p.validateWire("temp_set", 22.25, none)), "°C range");
    check(throwsOn(() -> p.validateWire("temp_unit", 2, none)), "unit choices");
    // A °F unit switch as DeviceRepository sends it: {temp_unit: 1, temp_set: 76}.
    Map<String, Object> pair = new LinkedHashMap<>();
    for (Map.Entry<String, Object> e : PanelBodies.unitSwitch(p, "1", 24.5).entrySet())
      pair.put(e.getKey(), e.getKey().equals("temp_unit") ? Integer.valueOf(e.getValue().toString()) : e.getValue());
    for (Map.Entry<String, Object> e : pair.entrySet()) p.validateWire(e.getKey(), e.getValue(), pair);
    check(true, "unit switch payload validates");

    // Fault history request (official AlarmFaultPage → userMsgList, msgType 2, pageSize 15).
    check(
        PanelBodies.faultHistoryUrl("pe12je", "AABBCCDDEEFF", 1, 15)
            .equals("https://iot-api.elboni.net/v2/mobilepush/enduserapi/userMsgList?pk=pe12je&dk=AABBCCDDEEFF&page=1&pageSize=15&msgType=2"),
        "fault history URL " + PanelBodies.faultHistoryUrl("pe12je", "AABBCCDDEEFF", 1, 15));
    check(throwsOn(() -> PanelBodies.faultHistoryUrl("pe12je", "AA&dk=x", 1, 15)) && throwsOn(() -> PanelBodies.faultHistoryUrl("pe12je", "AA", 0, 15)), "fault history args");
    List<PanelBodies.FaultRecord> h =
        PanelBodies.faultHistory(new JSONObject(
            "{\"code\":200,\"data\":{\"total\":2,\"list\":[{\"title\":\"Indoor Fan Fault\",\"content\":\"E1\",\"addTime\":\"1793616239816\"},{\"title\":\"\",\"content\":\"\"},{\"content\":\"Water full\",\"addTime\":1793616239000}]}}"));
    check(h.size() == 2 && h.get(0).title.equals("Indoor Fan Fault") && h.get(0).timeMs == 1793616239816L && h.get(1).title.equals("Water full")
        && h.get(1).timeMs == 1793616239000L, "fault history parse");
    check(PanelBodies.faultHistory(new JSONObject("{\"code\":200}")).isEmpty(), "empty history");

    // Countdown text.
    check(PanelBodies.countdownText(0).equals("Off") && PanelBodies.countdownText(0.5).equals("30 min")
        && PanelBodies.countdownText(2).equals("2 h") && PanelBodies.countdownText(2.5).equals("2 h 30 min"), "countdown text");
  }
  static JSONObject mqtt(String subtype, JSONObject kv, long createdAt) throws Exception {
    return new JSONObject()
        .put("cmd", "message")
        .put("_mqttRetained", false)
        .put(
            "data",
            new JSONObject()
                .put("productKey", "pe12je")
                .put("deviceKey", "AABBCCDDEEFF")
                .put("createdAt", createdAt)
                .put("type", "MATTR")
                .put("subtype", subtype)
                .put("data", new JSONObject().put("kv", kv)));
  }

  /** Live alarms: fault-only reports and TSL events (MATTR + INFO/WARN/ERROR, SDK DataModelConvertUtil). */
  static void faultFeedback() throws Exception {
    String bool = "\"specs\":[{\"value\":\"true\",\"name\":\"Yes\"},{\"value\":\"false\",\"name\":\"None\"}]";
    ModelProfile p =
        ModelProfile.fromTsl(
            new JSONObject(
                "{\"code\":200,\"data\":{\"properties\":["
                    + "{\"id\":1,\"code\":\"switch\",\"name\":\"Power\",\"dataType\":\"BOOL\",\"subType\":\"RW\"},"
                    + "{\"id\":48,\"code\":\"fault\",\"name\":\"Alarm Content\",\"dataType\":\"STRUCT\",\"subType\":\"R\",\"specs\":["
                    + "{\"id\":1,\"code\":\"indoor_fan_fault\",\"name\":\"Indoor Fan Fault\",\"dataType\":\"BOOL\"," + bool + "},"
                    + "{\"id\":2,\"code\":\"water_full_protection\",\"name\":\"Water Full Protection\",\"dataType\":\"BOOL\"," + bool + "}]}],"
                    + "\"events\":[{\"id\":49,\"code\":\"fault_event\",\"name\":\"Fault Alarm\",\"subType\":\"WARN\",\"type\":\"EVENT\","
                    + "\"outputData\":[{\"$ref\":\"#/properties/id/48\"}]}]}}"));
    check(p.events.size() == 1 && p.events.get(0).outputs.equals(Arrays.asList("fault")) && p.events.get(0).subType.equals("WARN"), "event $ref resolved");
    long now = 1_800_000_000_000L;
    JSONObject fault = new JSONObject().put("indoor_fan_fault", true).put("water_full_protection", false);

    // 2. A report holding only the fault group is still read (it used to be dropped as empty).
    DeviceFeedback.Feedback f =
        DeviceFeedback.parse(mqtt("REPORT", new JSONObject().put("fault", fault), now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now);
    check(f != null && f.propertyReport && f.raw.isEmpty() && f.eventLevel == null && f.nested.containsKey("fault"), "fault-only report kept");
    JSONArray rows = new JSONArray().put(new JSONObject().put("code", "fault").put("value", f.nested.get("fault")).put("createTime", f.timestamp));
    ModelProfile.Observation o = p.decodeRows(rows).get("fault");
    check(o.valid && p.raisedMembers("fault", o.value).equals(Arrays.asList("Indoor Fan Fault")), "fault-only report decoded");
    // Flat values still go to raw, nested ones apart.
    f = DeviceFeedback.parse(mqtt("REPORT", new JSONObject().put("switch", true).put("fault", fault), now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now);
    check(f.raw.keySet().equals(Collections.singleton("switch")) && f.nested.keySet().equals(Collections.singleton("fault")), "flat and nested split");
    check(DeviceFeedback.parse(mqtt("REPORT", new JSONObject(), now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now) == null, "empty report dropped");

    // 1. Live fault_event (WARN): never property state, decoded through the TSL event.
    f = DeviceFeedback.parse(mqtt("WARN", new JSONObject().put("fault_event", new JSONObject().put("fault", fault)), now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now);
    check(f != null && "WARN".equals(f.eventLevel) && !f.propertyReport && f.raw.isEmpty() && f.readId == -1, "event is not a report");
    List<ModelProfile.EventReport> ev = p.decodeEvents(f.nested);
    check(ev.size() == 1 && ev.get(0).event.code.equals("fault_event") && ev.get(0).outputs.containsKey("fault"), "event outputs");
    check(p.eventMessages(ev.get(0)).equals(Arrays.asList("Indoor Fan Fault")), "alarm message " + p.eventMessages(ev.get(0)));
    // Tolerated shapes: outputs flat beside the event, the STRUCT as the event body, or a bare event.
    ev = p.decodeEvents(DeviceFeedback.parse(mqtt("WARN", new JSONObject().put("fault", fault), now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now).nested);
    check(ev.size() == 1 && p.eventMessages(ev.get(0)).equals(Arrays.asList("Indoor Fan Fault")), "flat event outputs");
    ev = p.decodeEvents(DeviceFeedback.parse(mqtt("ERROR", new JSONObject().put("fault_event", new JSONObject().put("water_full_protection", true)), now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now).nested);
    check(ev.size() == 1 && p.eventMessages(ev.get(0)).equals(Arrays.asList("Water Full Protection")), "struct as event body");
    ev = p.decodeEvents(DeviceFeedback.parse(mqtt("WARN", new JSONObject().put("fault_event", true), now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now).nested);
    check(ev.size() == 1 && ev.get(0).outputs.isEmpty() && ev.get(0).event.name.equals("Fault Alarm"), "bare event named from TSL");
    check(p.decodeEvents(Collections.<String, Object>singletonMap("other", true)).isEmpty(), "unknown event ignored");
    // Same safety as reports: stale, retained, other device, unknown subtype → dropped.
    JSONObject warn = new JSONObject().put("fault_event", new JSONObject().put("fault", fault));
    check(DeviceFeedback.parse(mqtt("WARN", warn, now - 120_000), "pe12je", "AABBCCDDEEFF", null, -1, now) == null, "stale event dropped");
    JSONObject retained = mqtt("WARN", warn, now - 1000).put("_mqttRetained", true);
    check(DeviceFeedback.parse(retained, "pe12je", "AABBCCDDEEFF", null, -1, now) == null, "retained event dropped");
    check(DeviceFeedback.parse(mqtt("WARN", warn, now - 1000), "pe12je", "OTHER", null, -1, now) == null, "other AC dropped");
    check(DeviceFeedback.parse(mqtt("OUTPUT", warn, now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now) == null, "service output not an alarm");
    check("INFO".equals(DeviceFeedback.parse(mqtt("INFO", warn, now - 1000), "pe12je", "AABBCCDDEEFF", null, -1, now).eventLevel), "info event level");
  }
}
