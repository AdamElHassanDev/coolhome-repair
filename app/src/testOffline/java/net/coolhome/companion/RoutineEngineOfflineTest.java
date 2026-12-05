package net.coolhome.companion;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pins the automation/scene engine features beyond the basics (official app V1.2.5 shapes): delay
 * and device-group steps, the official resets, "is not", active hours (precondition), the default
 * name, test runs (automation/test, getTestAutomation, sceneTest) and the run-history reads. No
 * network: every request goes to a fake connection.
 */
public final class RoutineEngineOfflineTest {
  private static int checks;
  private static final ZoneOffset PLUS3 = ZoneOffset.ofHours(3);

  private static void check(boolean condition, String message) {
    checks++;
    if (!condition) throw new AssertionError(message);
  }

  private interface Work {
    void run() throws Exception;
  }

  private static void rejects(Work work, String fragment) {
    try {
      work.run();
    } catch (IllegalArgumentException e) {
      check(e.getMessage() != null && e.getMessage().contains(fragment), "message: " + e.getMessage());
      return;
    } catch (Exception e) {
      throw new AssertionError("unexpected " + e, e);
    }
    throw new AssertionError("expected rejection containing: " + fragment);
  }

  private static String canon(Object o) throws Exception {
    return AutomationRepository.canonical(o);
  }

  private static Map<String, String> settings(String... pairs) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
    return m;
  }

  private static Map<String, String> values(JSONObject action) {
    Map<String, String> m = new LinkedHashMap<>();
    JSONArray p = action.getJSONArray("property");
    for (int i = 0; i < p.length(); i++) m.put(p.getJSONObject(i).getString("code"), p.getJSONObject(i).getString("value"));
    return m;
  }

  private static final class Fake extends HttpsURLConnection {
    String response = "{\"code\":200,\"data\":4242}";
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    boolean wrote;

    Fake(URL url) {
      super(url);
    }

    @Override
    public OutputStream getOutputStream() {
      wrote = true;
      return out;
    }

    @Override
    public int getResponseCode() {
      return 200;
    }

    @Override
    public InputStream getInputStream() {
      return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void disconnect() {}

    @Override
    public boolean usingProxy() {
      return false;
    }

    @Override
    public void connect() {}

    @Override
    public String getCipherSuite() {
      return "fake";
    }

    @Override
    public java.security.cert.Certificate[] getLocalCertificates() {
      return null;
    }

    @Override
    public java.security.cert.Certificate[] getServerCertificates() {
      return null;
    }

    String body() {
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
  }

  public static void main(String[] args) throws Exception {
    String tsl =
        new String(
            java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("app/src/debug/assets/demo-tsl.json")),
            StandardCharsets.UTF_8);
    JSONObject schema = new JSONObject(tsl).getJSONObject("data");
    Map<String, JSONObject> schemas = new java.util.HashMap<>();
    schemas.put("pe12je", schema);

    delayTests(schema, schemas);
    groupTests(schema, schemas);
    resetTests(schema);
    compareTests(schema);
    preconditionTests(schema, schemas);
    nameTests(schema);
    testRunTests(schema);
    historyTests();
    iconTests();
    SessionHolder.overrideForTest(true, "test-token");
    pipelineTests(schema);
    favouriteTests(schema);
    System.out.println("RoutineEngineOfflineTest passed " + checks + " checks");
  }

  private static JSONObject base(JSONObject schema, String name) throws Exception {
    JSONObject draft = RoutineOperations.newAutomation(name, RoutineOperations.MATCH_ANY, PLUS3);
    draft.getJSONArray("conditions").put(RoutineOperations.timerCondition("07:30", new HashSet<>(Arrays.asList(1, 2, 3, 4, 5)), PLUS3));
    draft.getJSONArray("actions").put(RoutineOperations.deviceAction("pe12je", "dk1", "Living room", schema, settings("switch", "true")));
    return draft;
  }

  // ------------------------------------------------------------------ delay (ActionType 1)

  private static void delayTests(JSONObject schema, Map<String, JSONObject> schemas) throws Exception {
    check(canon(RoutineOperations.delayAction(90)).equals(canon(new JSONObject("{\"type\":1,\"delayTime\":90,\"tempUnitValue\":\"0\"}"))), "delay shape");
    check(RoutineOperations.delayAction(3599).getInt("delayTime") == 3599, "59:59 allowed");
    rejects(() -> RoutineOperations.delayAction(0), "between 1 second");
    rejects(() -> RoutineOperations.delayAction(3600), "between 1 second");
    check(AutomationActionPolicy.isDelayAction(RoutineOperations.delayAction(5)), "is delay");
    check(!AutomationActionPolicy.isDelayAction(new JSONObject("{\"type\":1,\"delayTime\":5,\"productKey\":\"x\"}")), "delay with device fields is not a delay");
    check(!AutomationActionPolicy.isDelayAction(new JSONObject("{\"type\":1,\"delayTime\":1.5}")), "fractional delay");

    // AC → wait 2 min → AC off: the exact save body.
    JSONObject draft = base(schema, "Cool then off");
    draft.getJSONArray("actions").put(RoutineOperations.delayAction(120));
    draft.getJSONArray("actions").put(RoutineOperations.deviceAction("pe12je", "dk1", "Living room", schema, settings("switch", "false")));
    RoutineOperations.resort(draft);
    RoutineOperations.validateDraft(draft, schemas, null, true);
    Fake[] conn = new Fake[1];
    QuecAutomationClient client = new QuecAutomationClient("test-token", url -> conn[0] = new Fake(url));
    client.create("F", draft);
    JSONArray sent = new JSONObject(conn[0].body()).getJSONArray("actions");
    check(
        canon(sent.get(1)).equals(canon(new JSONObject("{\"type\":1,\"delayTime\":120,\"sort\":2,\"tempUnitValue\":\"0\"}"))),
        "delay row in save body " + sent.get(1));
    check(sent.getJSONObject(2).getInt("sort") == 3, "step after the delay");

    // A trailing delay is refused before anything is opened (autoSaveCheck -1).
    JSONObject trailing = base(schema, "Bad");
    trailing.getJSONArray("actions").put(RoutineOperations.delayAction(30));
    RoutineOperations.resort(trailing);
    rejects(() -> RoutineOperations.validateDraft(trailing, schemas, null, true), "last step");
    conn[0] = null;
    rejects(() -> client.create("F", trailing), "last step");
    check(conn[0] == null, "nothing opened for trailing delay");
    // An out-of-range delay row (hand-built) is refused too.
    JSONObject long1 = base(schema, "Long");
    JSONObject only = long1.getJSONArray("actions").getJSONObject(0);
    long1.put("actions", new JSONArray().put(new JSONObject("{\"type\":1,\"delayTime\":7200}")).put(only));
    rejects(() -> AutomationActionPolicy.validateAutomationActions(long1, null, true), "between 1 second");

    // Readback: the delay length is part of the meaning.
    JSONObject echo = new JSONObject(draft.toString());
    echo.getJSONArray("actions").getJSONObject(1).put("id", 9).put("delayTime", 120.0);
    check(RoutineOperations.sameMeaning(draft, echo), "same delay, other spelling");
    echo.getJSONArray("actions").getJSONObject(1).put("delayTime", 60);
    check(!RoutineOperations.sameMeaning(draft, echo), "different delay detected");
  }

  // ------------------------------------------------------------------ groups (ActionType 3)

  private static void groupTests(JSONObject schema, Map<String, JSONObject> schemas) throws Exception {
    JSONObject group = RoutineOperations.groupAction("pe12je", "G-77", "Upstairs", schema, settings("switch", "true", "mode", "1"));
    check(group.getInt("type") == 3 && group.getString("deviceKey").equals("G-77") && group.getString("productKey").equals("pe12je"), "group identity");
    check(values(group).toString().equals("{switch=true, mode=1, sleep=false, fan_type=0}"), "group carries official resets " + values(group));
    JSONObject draft = base(schema, "Groups");
    draft.getJSONArray("actions").put(group);
    RoutineOperations.resort(draft);
    RoutineOperations.validateDraft(draft, schemas, null, true);
    JSONObject echo = new JSONObject(draft.toString());
    check(RoutineOperations.sameMeaning(draft, echo), "group readback");
    echo.getJSONArray("actions").getJSONObject(1).put("deviceKey", "G-78");
    check(!RoutineOperations.sameMeaning(draft, echo), "other group detected");
    JSONObject noGroup = base(schema, "No group");
    noGroup.getJSONArray("actions").put(new JSONObject(group.toString()).put("deviceKey", ""));
    rejects(() -> AutomationActionPolicy.validateAutomationActions(noGroup, null, true), "missing its group");
    JSONObject unverified = base(schema, "Odd group");
    JSONObject bad = new JSONObject(group.toString());
    bad.getJSONArray("property").put(new JSONObject("{\"id\":30,\"code\":\"in_control\",\"dataType\":\"BOOL\",\"value\":\"false\"}"));
    unverified.getJSONArray("actions").put(bad);
    rejects(() -> AutomationActionPolicy.validateAutomationActions(unverified, null, true), "in_control");

    // Read-only group list: the official picker's query, groups = rows with a gdid.
    Fake[] conn = new Fake[1];
    QuecAutomationClient client = new QuecAutomationClient("test-token", url -> {
      Fake f = new Fake(url);
      f.response =
          "{\"code\":200,\"data\":{\"list\":[{\"productKey\":\"pe12je\",\"deviceKey\":\"dk1\",\"deviceName\":\"Living room\"},"
              + "{\"productKey\":\"pe12je\",\"gdid\":\"G-77\",\"deviceName\":\"Upstairs\"},{\"productKey\":\"\",\"gdid\":\"G-0\"}]}}";
      return conn[0] = f;
    });
    JSONObject list = client.familyDevicesWithGroups("F 1", 1);
    check(
        conn[0].getURL().toString().equals(
            "https://iot-api.elboni.net/v2/family/enduserapi/getFamilyDeviceList?deviceName=&fid=F+1&isAddOwnerDevice=true&isAssociation=false&isGroupDeviceShow=true&page=1&pageSize=20"),
        "group list URL " + conn[0].getURL());
    check(conn[0].getRequestMethod().equals("GET") && !conn[0].wrote, "group list is a GET without body");
    List<JSONObject> groups = QuecAutomationClient.groupRows(list);
    check(groups.size() == 1 && groups.get(0).getString("gdid").equals("G-77"), "only real groups");
    rejects(() -> client.familyDevicesWithGroups("F", 0), "page");
  }

  // ------------------------------------------------------------------ official resets

  private static void resetTests(JSONObject schema) throws Exception {
    JSONObject dry = RoutineOperations.deviceAction(2, "pe12je", "dk1", "AC", schema, settings("switch", "true", "mode", "3", "temp_set", "25"), true);
    check(
        values(dry).toString().equals("{switch=true, mode=3, temp_set=25, temp_unit=0, fan_speed=1, strong_wind_switch=false, silent_wind_switch=false, sleep=false, fan_type=0}"),
        "dry-mode resets " + values(dry));
    JSONObject chosen = RoutineOperations.deviceAction(2, "pe12je", "dk1", "AC", schema, settings("switch", "true", "sleep", "true", "fan_type", "1"), true);
    check(values(chosen).get("sleep").equals("true") && values(chosen).get("fan_type").equals("1"), "user choice never overwritten");
    JSONObject off = RoutineOperations.deviceAction(2, "pe12je", "dk1", "AC", schema, settings("switch", "false"), true);
    check(values(off).toString().equals("{switch=false}"), "no resets with power off");
    for (String code : values(dry).keySet()) check(AutomationActionPolicy.stable(code), "only stable codes injected: " + code);
    JSONObject plain = RoutineOperations.deviceAction("pe12je", "dk1", "AC", schema, settings("switch", "true"));
    check(values(plain).toString().equals("{switch=true}"), "5-arg builder unchanged");
  }

  // ------------------------------------------------------------------ comparisons

  private static void compareTests(JSONObject schema) throws Exception {
    JSONObject power = SceneDraft.property(schema, "switch");
    JSONObject notOn = RoutineOperations.deviceCondition("pe12je", "dk1", "AC", power, "!=", "true");
    JSONObject row = notOn.getJSONArray("property").getJSONObject(0);
    check(row.getString("compare").equals("!=") && row.getString("value").equals("true"), "is not (BOOL)");
    rejects(() -> RoutineOperations.deviceCondition("pe12je", "dk1", "AC", power, ">=", "true"), "is not");
    JSONObject room = SceneDraft.property(schema, "room_temp");
    check(
        RoutineOperations.deviceCondition("pe12je", "dk1", "AC", room, "!=", "25").getJSONArray("property").getJSONObject(0).getString("compare").equals("!="),
        "is not (number)");
    rejects(() -> RoutineOperations.deviceCondition("pe12je", "dk1", "AC", room, "~", "25"), "Invalid comparison");
    check(AutomationActionPolicy.OFFICIAL_NUMBER_COMPARE.equals(Arrays.asList(">", "<", "==")), "official picker set");
  }

  // ------------------------------------------------------------------ active hours

  private static void preconditionTests(JSONObject schema, Map<String, JSONObject> schemas) throws Exception {
    JSONObject window = RoutineOperations.precondition(3, "22:00", "06:00", 1, "6", "31.2,30.0", PLUS3);
    check(
        canon(window).equals(canon(new JSONObject(
            "{\"effectTimeType\":3,\"effectDateType\":1,\"effectDate\":\"6\",\"location\":\"\",\"timeZone\":\"GMT+03:00\",\"startTime\":\"22:00\",\"endTime\":\"06:00\"}"))),
        "custom window, weekly " + window);
    JSONObject night = RoutineOperations.precondition(1, "22:00", "06:00", 0, "ignored", " 31.2,30.0 ", PLUS3);
    check(
        canon(night).equals(canon(new JSONObject(
            "{\"effectTimeType\":1,\"effectDateType\":0,\"effectDate\":\"\",\"location\":\"31.2,30.0\",\"timeZone\":\"GMT+03:00\"}"))),
        "night: location, no window " + night);
    check(RoutineOperations.precondition(2, null, null, 2, "31", null, PLUS3).getString("effectDate").equals("31"), "monthly");
    check(RoutineOperations.precondition(2, null, null, 3, "03/01 - 09/30", null, PLUS3).getString("effectDate").equals("03/01 - 09/30"), "date range");
    rejects(() -> RoutineOperations.precondition(0, null, null, 0, "", "", PLUS3), "location");
    rejects(() -> RoutineOperations.precondition(3, "22:00", null, 0, "", null, PLUS3), "HH:mm");
    rejects(() -> RoutineOperations.precondition(2, null, null, 1, "8", null, PLUS3), "weekday");
    rejects(() -> RoutineOperations.precondition(2, null, null, 2, "32", null, PLUS3), "day of the month");
    rejects(() -> RoutineOperations.precondition(2, null, null, 3, "09/30 - 03/01", null, PLUS3), "end date");
    rejects(() -> RoutineOperations.precondition(2, null, null, 3, "9/30 - 10/01", null, PLUS3), "MM/dd");

    // Time triggers must sit inside the window; an overnight window wraps midnight.
    JSONObject draft = base(schema, "Night only");
    draft.put("precondition", RoutineOperations.precondition(3, "22:00", "06:00", 0, "", null, PLUS3));
    draft.getJSONArray("conditions").put(0, RoutineOperations.timerCondition("23:30", new HashSet<>(), PLUS3));
    RoutineOperations.resort(draft);
    RoutineOperations.validateDraft(draft, schemas, null, true);
    draft.getJSONArray("conditions").getJSONObject(0).getJSONObject("timer").put("time", "01:00");
    RoutineOperations.validateDraft(draft, schemas, null, true);
    draft.getJSONArray("conditions").getJSONObject(0).getJSONObject("timer").put("time", "12:00");
    rejects(() -> RoutineOperations.validateDraft(draft, schemas, null, true), "outside the active hours");
    JSONObject day = base(schema, "Day window");
    day.put("precondition", RoutineOperations.precondition(3, "08:00", "18:00", 0, "", null, PLUS3));
    rejects(() -> RoutineOperations.validateDraft(day, schemas, null, true), "outside the active hours");
    day.getJSONArray("conditions").getJSONObject(0).getJSONObject("timer").put("time", "08:00");
    RoutineOperations.validateDraft(day, schemas, null, true);
    // Weekly: weekday timers must include the active day (validateTimeWeek).
    JSONObject weekly = base(schema, "Saturdays");
    weekly.put("precondition", RoutineOperations.precondition(2, null, null, 1, "6", null, PLUS3));
    rejects(() -> RoutineOperations.validateDraft(weekly, schemas, null, true), "active weekday");
    weekly.getJSONArray("conditions").put(0, RoutineOperations.timerCondition("07:30", new HashSet<>(Arrays.asList(6, 7)), PLUS3));
    RoutineOperations.validateDraft(weekly, schemas, null, true);

    // The precondition reaches automation/save unchanged.
    Fake[] conn = new Fake[1];
    QuecAutomationClient client = new QuecAutomationClient("test-token", url -> conn[0] = new Fake(url));
    RoutineOperations.resort(weekly);
    client.create("F", weekly);
    check(canon(new JSONObject(conn[0].body()).get("precondition")).equals(canon(weekly.get("precondition"))), "precondition sent");

    // Readback meaning includes the precondition.
    JSONObject echo = new JSONObject(weekly.toString());
    echo.getJSONObject("precondition").put("timeZone", "+03:00").put("regionName", "Cairo");
    check(RoutineOperations.sameMeaning(weekly, echo), "same active hours");
    echo.getJSONObject("precondition").put("effectDate", "7");
    check(!RoutineOperations.sameMeaning(weekly, echo), "other weekday detected");
    JSONObject dropped = new JSONObject(weekly.toString());
    dropped.remove("precondition");
    check(!RoutineOperations.sameMeaning(weekly, dropped), "dropped active hours detected");
    JSONObject plain = base(schema, "Plain");
    JSONObject plainEcho = new JSONObject(plain.toString());
    plainEcho.remove("precondition");
    check(RoutineOperations.sameMeaning(plain, plainEcho), "default may be omitted");

    // Edit: an existing precondition the official app wrote (localised "every day" text, region) is
    // preserved untouched without passing today's create rules.
    JSONObject existing = base(schema, "Old");
    existing.put(
        "precondition",
        new JSONObject("{\"effectTimeType\":0,\"effectDateType\":0,\"effectDate\":\"Every day\",\"location\":\"31.2,30.0\",\"regionName\":\"Cairo\",\"timeZone\":\"+03:00\",\"effectDateShow\":\"x\"}"));
    RoutineOperations.resort(existing);
    JSONObject edited = new JSONObject(existing.toString()).put("name", "Old 2");
    RoutineOperations.validateDraft(edited, schemas, existing, false);
    check(canon(edited.get("precondition")).equals(canon(existing.get("precondition"))), "untouched precondition round-trips");
    edited.getJSONObject("precondition").put("location", "");
    rejects(() -> RoutineOperations.validateDraft(edited, schemas, existing, false), "location");
  }

  // ------------------------------------------------------------------ default name

  private static void nameTests(JSONObject schema) throws Exception {
    JSONObject draft = base(schema, "");
    check(RoutineOperations.defaultName(draft).equals("07:30 execute Living room"), "one trigger, one step: " + RoutineOperations.defaultName(draft));
    draft.getJSONArray("actions").put(RoutineOperations.delayAction(61));
    draft.getJSONArray("conditions").put(RoutineOperations.timerCondition("09:00", new HashSet<>(), PLUS3));
    check(RoutineOperations.defaultName(draft).equals("2 triggers execute 2 actions"), "counts: " + RoutineOperations.defaultName(draft));
    JSONObject longName = base(schema, "");
    longName.getJSONArray("actions").getJSONObject(0).put("name", "A very long air conditioner name indeed");
    check(RoutineOperations.defaultName(longName).length() <= 30, "fits the name limit");
  }

  // ------------------------------------------------------------------ test runs

  private static void testRunTests(JSONObject schema) throws Exception {
    JSONObject draft = base(schema, "Try me");
    draft.getJSONArray("actions").put(RoutineOperations.delayAction(5));
    draft.getJSONArray("actions").put(RoutineOperations.sceneAction("S1", "Evening", null));
    RoutineOperations.resort(draft);
    Fake[] conn = new Fake[1];
    QuecAutomationClient client = new QuecAutomationClient("test-token", url -> conn[0] = new Fake(url));
    JSONObject receipt = client.test("F", draft);
    check(conn[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/automation/test"), "test endpoint " + conn[0].getURL());
    check(conn[0].getRequestMethod().equals("POST") && conn[0].getRequestProperty("Content-Type").startsWith("application/json"), "test is a JSON POST");
    JSONObject body = new JSONObject(conn[0].body());
    check(body.keySet().equals(new HashSet<>(Arrays.asList("fid", "actions", "timeout"))), "TestRequestModel fields " + body.keySet());
    check(body.getString("fid").equals("F") && body.getLong("timeout") == 6000, "fid and 6000 ms timeout");
    check(canon(body.get("actions")).equals(canon(draft.get("actions"))), "actions sent as edited");
    check(receipt.getLong("data") == 4242, "testResultId returned");

    client.testResult(4242);
    check(
        conn[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/automation/getTestAutomation?testResultId=4242")
            && conn[0].getRequestMethod().equals("GET")
            && !conn[0].wrote,
        "result poll is a bare GET");
    rejects(() -> client.testResult(0), "Invalid test");

    // Same bar as saving: no trailing delay, no unverified codes, nothing opened.
    JSONObject trailing = base(schema, "Bad");
    trailing.getJSONArray("actions").put(RoutineOperations.delayAction(5));
    conn[0] = null;
    rejects(() -> client.test("F", trailing), "last step");
    JSONObject unverified = base(schema, "Bad");
    unverified.getJSONArray("actions").getJSONObject(0).getJSONArray("property")
        .put(new JSONObject("{\"id\":29,\"code\":\"air_conditioning_buzzer\",\"dataType\":\"BOOL\",\"value\":\"false\"}"));
    rejects(() -> client.test("F", unverified), "air_conditioning_buzzer");
    check(conn[0] == null, "nothing opened for refused tests");

    check(RoutineOperations.testOutcome(new JSONObject("{\"failCount\":0,\"successCount\":2}")) == 0, "all ok");
    check(RoutineOperations.testOutcome(new JSONObject("{\"failCount\":1,\"successCount\":1}")) == 1, "partly");
    check(RoutineOperations.testOutcome(new JSONObject("{\"failCount\":2,\"successCount\":0}")) == 2, "all failed");
    check(RoutineOperations.testOutcome(new JSONObject("{}")) == -1, "no result yet");
    check(QuecAutomationClient.TEST_TIMEOUT_MS == 6000 && QuecAutomationClient.TEST_REPEAT == 2, "official constants");

    // Scene test: POST sceneTest with the create body shape.
    JSONObject scene = SceneDraft.blank("Movie", false);
    scene.getJSONObject("sceneInfo").getJSONArray("metaDataList")
        .put(SceneDraft.device("pe12je", "dk1", "Living room", schema, settings("switch", "true", "mode", "1")));
    Fake[] sc = new Fake[1];
    QuecSceneClient scenes = new QuecSceneClient("test-token", url -> sc[0] = new Fake(url));
    scenes.test("F", scene);
    check(sc[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/sceneTest") && sc[0].getRequestMethod().equals("POST"), "sceneTest endpoint");
    JSONObject sent = new JSONObject(sc[0].body());
    check(sent.getString("fid").equals("F") && !sent.getBoolean("isCommon"), "scene test fid/isCommon");
    check(canon(sent.get("sceneInfo")).equals(canon(scene.get("sceneInfo"))), "scene test sceneInfo");
    rejects(() -> scenes.test("F", SceneDraft.blank("A name far longer than twenty", false)), "");
  }

  // ------------------------------------------------------------------ run history (read-only)

  private static void historyTests() throws Exception {
    Fake[] conn = new Fake[1];
    QuecAutomationClient client = new QuecAutomationClient("test-token", url -> conn[0] = new Fake(url));
    client.logs("F", 0);
    check(conn[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/automation/log/list?fid=F") && conn[0].getRequestMethod().equals("GET"), "first log page");
    client.logs("F", 55);
    check(conn[0].getURL().toString().endsWith("log/list?fid=F&lastLogId=55"), "next log page");
    Fake[] sc = new Fake[1];
    QuecSceneClient scenes = new QuecSceneClient("test-token", url -> sc[0] = new Fake(url));
    scenes.logs("F", 0, 20);
    check(sc[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/selectSceneLogList") && sc[0].getRequestMethod().equals("POST"), "scene log endpoint");
    check(sc[0].body().equals("fid=F&lastExecutionId=0&limit=20"), "scene log form " + sc[0].body());
    check(sc[0].getRequestProperty("Content-Type").startsWith("application/x-www-form-urlencoded"), "form body");
  }

  // ------------------------------------------------------------------ scene icons

  private static void iconTests() throws Exception {
    check(SceneDraft.ICON_COUNT == 20, "20 official icons");
    check(SceneDraft.icon(0).equals(SceneDraft.DEFAULT_ICON), "first icon is the default");
    check(SceneDraft.icon(19).equals("https://iot.elboni.net/image/quec_enboli_scene_s_20.png"), "saved icon is the selected variant");
    check(SceneDraft.iconPreview(4).equals("https://iot.elboni.net/image/quec_enboli_scene_5.png"), "preview variant");
    rejects(() -> SceneDraft.icon(20), "Unknown scene icon");
    JSONObject scene = SceneDraft.blank("Sleep", true, 6);
    check(
        canon(scene).equals(canon(new JSONObject("{\"isCommon\":true,\"sceneInfo\":{\"name\":\"Sleep\",\"icon\":\"https://iot.elboni.net/image/quec_enboli_scene_s_7.png\",\"metaDataList\":[]}}"))),
        "blank scene with icon " + scene);
  }

  // ------------------------------------------------------------------ pipeline: test-run checks, edited active hours

  private static JSONObject backup(JSONObject automation, JSONObject scene) throws Exception {
    JSONArray autos = new JSONArray(), scenes = new JSONArray();
    if (automation != null)
      autos.put(
          new JSONObject()
              .put("id", "777")
              .put("complete", true)
              .put("summary", new JSONObject().put("name", automation.optString("name")).put("status", true))
              .put("response", new JSONObject().put("code", 200).put("data", automation)));
    if (scene != null)
      scenes.put(
          new JSONObject()
              .put("id", scene.getJSONObject("sceneInfo").optString("sceneId"))
              .put("complete", true)
              .put("response", new JSONObject().put("code", 200).put("data", scene)));
    return new JSONObject()
        .put("complete", true)
        .put(
            "scopes",
            new JSONArray()
                .put(
                    new JSONObject()
                        .put("fid", "F")
                        .put("automations", new JSONObject().put("details", autos))
                        .put("scenes", new JSONObject().put("details", scenes))));
  }

  private static RoutineOperations ops(List<JSONObject> backups, String tsl, List<String> log) {
    RoutineOperations.AutomationWrites writes =
        new RoutineOperations.AutomationWrites() {
          public JSONObject create(String fid, JSONObject d) { log.add("send:create"); return new JSONObject().put("code", 200).put("data", "777"); }
          public JSONObject edit(String fid, String id, JSONObject d) { log.add("send:edit"); return new JSONObject().put("code", 200); }
          public JSONObject status(String fid, String id, boolean on) { log.add("send:status"); return new JSONObject().put("code", 200); }
          public JSONObject delete(String fid, String id) { log.add("send:delete"); return new JSONObject().put("code", 200); }
        };
    RoutineOperations.SceneWrites scenes =
        new RoutineOperations.SceneWrites() {
          public JSONObject create(String fid, JSONObject d) { log.add("send:scene"); return new JSONObject(); }
          public JSONObject edit(String fid, String id, JSONObject d) { log.add("send:scene"); return new JSONObject(); }
          public JSONObject delete(String fid, String id) { log.add("send:scene"); return new JSONObject(); }
          public JSONObject execute(String fid, String id) { log.add("send:scene"); return new JSONObject(); }
        };
    return new RoutineOperations(
        () -> { log.add("backup"); return backups.remove(0); },
        pk -> new JSONObject(tsl),
        writes,
        scenes,
        (purpose, data) -> log.add("save:" + purpose));
  }

  private static void pipelineTests(JSONObject schema) throws Exception {
    String tsl = new JSONObject().put("data", schema).toString();
    JSONObject scene = SceneDraft.blank("Evening", false);
    scene.getJSONObject("sceneInfo").put("sceneId", "S1");
    scene.getJSONObject("sceneInfo").getJSONArray("metaDataList").put(SceneDraft.device("pe12je", "dk1", "AC", schema, settings("switch", "false")));
    JSONObject draft = base(schema, "Try");
    draft.getJSONArray("actions").put(RoutineOperations.sceneAction("S1", "Evening", null));
    RoutineOperations.resort(draft);

    // Valid: backup read, nothing sent or saved.
    List<String> log = new java.util.ArrayList<>();
    ops(new java.util.ArrayList<>(Arrays.asList(backup(null, scene))), tsl, log).checkBeforeTest("F", draft);
    check(log.toString().equals("[backup]"), "test pre-check reads only " + log);
    // Missing scene → NotSent; the test request is never built.
    log.clear();
    try {
      ops(new java.util.ArrayList<>(Arrays.asList(backup(null, null))), tsl, log).checkBeforeTest("F", draft);
      throw new AssertionError("expected NotSent");
    } catch (RoutineOperations.NotSentException e) {
      check(e.getMessage().contains("no longer exists") && log.toString().equals("[backup]"), "missing scene refused " + e.getMessage());
    }
    // A scene carrying an unverified reset (in_control) → NotSent.
    JSONObject official = new JSONObject(scene.toString());
    official.getJSONObject("sceneInfo").getJSONArray("metaDataList").getJSONObject(0).getJSONArray("actionList")
        .put(new JSONObject().put("id", 30).put("code", "in_control").put("dataType", "BOOL").put("value", "false"));
    try {
      ops(new java.util.ArrayList<>(Arrays.asList(backup(null, official))), tsl, new java.util.ArrayList<>()).checkBeforeTest("F", draft);
      throw new AssertionError("expected NotSent");
    } catch (RoutineOperations.NotSentException e) {
      check(e.getMessage().contains("in_control"), "unverified scene refused " + e.getMessage());
    }
    // Trailing delay → NotSent before any read.
    JSONObject trailing = new JSONObject(draft.toString());
    trailing.getJSONArray("actions").put(RoutineOperations.delayAction(5));
    log.clear();
    try {
      ops(new java.util.ArrayList<>(), tsl, log).checkBeforeTest("F", trailing);
      throw new AssertionError("expected NotSent");
    } catch (RoutineOperations.NotSentException e) {
      check(log.isEmpty(), "nothing read for a trailing delay");
    }

    // Edit active hours of a rule stored with "+03:00": the spelling is kept and the edit verifies.
    JSONObject stored = base(schema, "Stored");
    stored.put("automationId", 777).put("precondition", new JSONObject("{\"effectTimeType\":2,\"effectDateType\":0,\"effectDate\":\"\",\"location\":\"\",\"timeZone\":\"+03:00\",\"startTime\":\"\"}"));
    RoutineOperations.resort(stored);
    JSONObject first = backup(stored, null);
    JSONObject baseline = first.getJSONArray("scopes").getJSONObject(0).getJSONObject("automations").getJSONArray("details").getJSONObject(0);
    JSONObject edited = new JSONObject(stored.toString());
    edited.put("precondition", RoutineOperations.precondition(2, null, null, 1, "3", null, "+03:00"));
    edited.getJSONArray("conditions").getJSONObject(0).getJSONObject("timer").put("dayOfWeek", "3").put("type", 2);
    check(edited.getJSONObject("precondition").getString("timeZone").equals("+03:00"), "stored offset spelling kept");
    Map<String, JSONObject> schemas = new java.util.HashMap<>();
    schemas.put("pe12je", schema);
    RoutineOperations.validateDraft(edited, schemas, stored, false);
    log.clear();
    RoutineOperations.Outcome o =
        ops(new java.util.ArrayList<>(Arrays.asList(first, backup(new JSONObject(edited.toString()), null))), tsl, log).perform("F", baseline, edited, "edit");
    check(o.confirmed && log.stream().filter(x -> x.startsWith("send:")).count() == 1, "edited active hours verified " + log);
    // Duplicating a rule whose untouched precondition has a blank startTime is not blocked.
    JSONObject copy = new JSONObject(stored.toString());
    copy.remove("automationId");
    RoutineOperations.validateDraft(copy, schemas, stored, true);
    check(true, "blank startTime tolerated");
    // groupRows also accepts a bare data array.
    check(QuecAutomationClient.groupRows(new JSONObject("{\"data\":[{\"productKey\":\"p\",\"gdid\":\"g\"}]}")).size() == 1, "data[] envelope");
  }

  // ------------------------------------------------------------------ favourites (common scenes), icon edit

  private static void favouriteTests(JSONObject schema) throws Exception {
    Fake[] sc = new Fake[1];
    QuecSceneClient scenes = new QuecSceneClient("test-token", url -> sc[0] = new Fake(url));
    scenes.favourite("F", Arrays.asList("S1"), true);
    check(sc[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/batchAddCommonScene") && sc[0].getRequestMethod().equals("POST"), "add endpoint");
    check(sc[0].getRequestProperty("Content-Type").startsWith("application/json"), "add is JSON");
    check(canon(new JSONObject(sc[0].body())).equals(canon(new JSONObject("{\"fid\":\"F\",\"sceneIdList\":[\"S1\"]}"))), "add body " + sc[0].body());
    scenes.favourite("F", Arrays.asList("S1"), false);
    check(sc[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/batchDeleteCommonScene"), "delete endpoint");
    check(canon(new JSONObject(sc[0].body())).equals(canon(new JSONObject("{\"fid\":\"F\",\"sceneIdList\":[\"S1\"]}"))), "delete body");
    rejects(() -> scenes.favourite("F", java.util.Collections.emptyList(), true), "Choose a scene");
    scenes.commonScenes("F 1", 1, 10);
    check(
        sc[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/selectCommonSceneList?fid=F+1&page=1&pageSize=10")
            && sc[0].getRequestMethod().equals("GET")
            && !sc[0].wrote,
        "common list is the home page's GET " + sc[0].getURL());

    // Pipeline: backup → before → one request → receipt → re-read; confirmed only with successList + isCommon.
    String tsl = new JSONObject().put("data", schema).toString();
    JSONObject scene = SceneDraft.blank("Evening", false);
    scene.getJSONObject("sceneInfo").put("sceneId", "S1");
    scene.getJSONObject("sceneInfo").getJSONArray("metaDataList").put(SceneDraft.device("pe12je", "dk1", "AC", schema, settings("switch", "false")));
    JSONObject first = backup(null, scene);
    JSONObject baseline = first.getJSONArray("scopes").getJSONObject(0).getJSONObject("scenes").getJSONArray("details").getJSONObject(0);
    JSONObject starred = new JSONObject(scene.toString()).put("isCommon", true);
    for (String receipt : new String[] {"{\"code\":200,\"data\":{\"successList\":[{\"sceneId\":\"S1\"}],\"failList\":[]}}", "{\"code\":200,\"data\":{\"successList\":[],\"failList\":[{\"sceneId\":\"S1\"}]}}"}) {
      List<String> log = new java.util.ArrayList<>();
      List<JSONObject> backups = new java.util.ArrayList<>(Arrays.asList(first, backup(null, starred)));
      RoutineOperations o =
          new RoutineOperations(
              () -> { log.add("backup"); return backups.remove(0); },
              pk -> new JSONObject(tsl),
              null,
              new RoutineOperations.SceneWrites() {
                public JSONObject create(String f, JSONObject d) { throw new AssertionError(); }
                public JSONObject edit(String f, String id, JSONObject d) { throw new AssertionError(); }
                public JSONObject delete(String f, String id) { throw new AssertionError(); }
                public JSONObject execute(String f, String id) { throw new AssertionError(); }
                public JSONObject favourite(String f, String id, boolean on) {
                  log.add("send:" + id + "=" + on);
                  return new JSONObject(receipt);
                }
              },
              (purpose, data) -> log.add("save:" + purpose));
      RoutineOperations.Outcome out = o.performFavourite("F", baseline, true);
      boolean succeeded = receipt.contains("successList\":[{");
      check(out.confirmed == succeeded, "favourite confirmed only when listed and re-read: " + receipt);
      check(log.toString().equals("[backup, save:before-favourite, send:S1=true, save:receipt-favourite, backup, save:after-favourite]"), "favourite order " + log);
    }
    // Changed since inspection → nothing sent.
    List<String> log = new java.util.ArrayList<>();
    JSONObject renamed = new JSONObject(scene.toString());
    renamed.getJSONObject("sceneInfo").put("name", "Other");
    List<JSONObject> backups = new java.util.ArrayList<>(Arrays.asList(backup(null, renamed)));
    try {
      new RoutineOperations(() -> backups.remove(0), pk -> new JSONObject(tsl), null,
              new RoutineOperations.SceneWrites() {
                public JSONObject create(String f, JSONObject d) { throw new AssertionError(); }
                public JSONObject edit(String f, String id, JSONObject d) { throw new AssertionError(); }
                public JSONObject delete(String f, String id) { throw new AssertionError(); }
                public JSONObject execute(String f, String id) { throw new AssertionError(); }
                public JSONObject favourite(String f, String id, boolean on) { log.add("send"); return new JSONObject(); }
              },
              (purpose, data) -> {})
          .performFavourite("F", baseline, true);
      throw new AssertionError("expected NotSent");
    } catch (RoutineOperations.NotSentException e) {
      check(log.isEmpty() && e.getMessage().contains("changed"), "stale scene not starred");
    }

    // Icon change on an existing scene: sceneEdit {fid, isCommon, sceneInfo} with only the icon changed.
    Fake[] ed = new Fake[1];
    QuecSceneClient editor = new QuecSceneClient("test-token", url -> ed[0] = new Fake(url));
    JSONObject edited = new JSONObject(scene.toString());
    edited.getJSONObject("sceneInfo").put("icon", SceneDraft.icon(9)).put("vendorOpaque", 7);
    editor.edit("F", "S1", edited);
    JSONObject sent = new JSONObject(ed[0].body());
    check(ed[0].getURL().toString().endsWith("/enduserapi/sceneEdit"), "sceneEdit endpoint");
    check(sent.getJSONObject("sceneInfo").getString("icon").equals("https://iot.elboni.net/image/quec_enboli_scene_s_10.png"), "new icon sent");
    JSONObject expected = new JSONObject(edited.toString()).put("fid", "F");
    expected.getJSONObject("sceneInfo").put("sceneId", "S1");
    check(canon(sent).equals(canon(expected)), "every other field preserved " + sent);
  }
}
