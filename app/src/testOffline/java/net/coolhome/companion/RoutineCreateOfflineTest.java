package net.coolhome.companion;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pins the request bodies of scenes and automations built from scratch (no template) against the
 * official app V1.2.5 shapes, the AC dependency rules, and the template-less create pipeline
 * (backup → single send → semantic readback). The readback fixtures are synthetic: they model a
 * server that adds ids and reformats values, not a captured response.
 */
public final class RoutineCreateOfflineTest {
  private static int checks;
  private static final ZoneOffset PLUS3 = ZoneOffset.ofHours(3);

  private static void check(boolean condition, String message) {
    checks++;
    if (!condition) throw new AssertionError(message);
  }

  private static void rejects(Runnable work, String fragment) {
    try {
      work.run();
      throw new AssertionError("expected rejection containing: " + fragment);
    } catch (IllegalArgumentException e) {
      check(e.getMessage() != null && e.getMessage().contains(fragment), "message: " + e.getMessage());
    } catch (RuntimeException e) {
      if (e.getCause() instanceof IllegalArgumentException
          && e.getCause().getMessage().contains(fragment)) {
        checks++;
        return;
      }
      throw e;
    }
  }

  private interface Work {
    void run() throws Exception;
  }

  private static Runnable wrap(Work w) {
    return () -> {
      try {
        w.run();
      } catch (RuntimeException e) {
        throw e;
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    };
  }

  private static String canon(Object o) throws Exception {
    return AutomationRepository.canonical(o);
  }

  private static Map<String, String> settings(String... pairs) {
    Map<String, String> m = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
    return m;
  }

  // ------------------------------------------------------------------ fake HTTPS

  private static final class Fake extends HttpsURLConnection {
    String response = "{\"code\":200,\"data\":\"777\"}";
    final ByteArrayOutputStream out = new ByteArrayOutputStream();

    Fake(URL url) {
      super(url);
    }

    @Override
    public OutputStream getOutputStream() {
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

  // ------------------------------------------------------------------ scripted pipeline world

  private static final class World
      implements RoutineOperations.Backups,
          RoutineOperations.AutomationWrites,
          RoutineOperations.SceneWrites,
          RoutineOperations.BackupSink,
          RoutineOperations.Schemas {
    final List<JSONObject> backups = new ArrayList<>();
    final List<String> log = new ArrayList<>();
    JSONObject sent;

    public JSONObject backupAll() {
      log.add("backup");
      return backups.remove(0);
    }

    public void save(String purpose, JSONObject data) {
      log.add("save:" + purpose);
    }

    public JSONObject tsl(String pk) throws IOException {
      try {
        return new JSONObject(TSL);
      } catch (Exception e) {
        throw new IOException(e);
      }
    }

    private JSONObject write(String what, JSONObject draft) throws IOException {
      log.add("send:" + what);
      sent = draft;
      try {
        return new JSONObject().put("code", 200).put("data", "777");
      } catch (Exception e) {
        throw new IOException(e);
      }
    }

    public JSONObject create(String fid, JSONObject draft) throws IOException {
      return write("create", draft);
    }

    public JSONObject edit(String fid, String id, JSONObject draft) throws IOException {
      return write("edit", draft);
    }

    public JSONObject status(String fid, String id, boolean enabled) throws IOException {
      return write("status", null);
    }

    public JSONObject delete(String fid, String id) throws IOException {
      return write("delete", null);
    }

    public JSONObject execute(String fid, String id) throws IOException {
      return write("execute", null);
    }

    RoutineOperations ops() {
      return new RoutineOperations(this, this, this, this, this);
    }

    long sends() {
      return log.stream().filter(s -> s.startsWith("send:")).count();
    }
  }

  private static String TSL;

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
              .put("id", scene.getJSONObject("sceneInfo").optString("sceneId", "777"))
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

  // ------------------------------------------------------------------ tests

  public static void main(String[] args) throws Exception {
    TSL =
        new String(
            java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("app/src/debug/assets/demo-tsl.json")),
            StandardCharsets.UTF_8);
    JSONObject schema = new JSONObject(TSL).getJSONObject("data");
    Map<String, JSONObject> schemas = new java.util.HashMap<>();
    schemas.put("pe12je", schema);
    SessionHolder.overrideForTest(true, "test-token");

    zoneTests();
    acRuleTests();
    automationBodyTests(schema, schemas);
    sceneBodyTests(schema, schemas);
    pipelineTests(schema, schemas);
    System.out.println("RoutineCreateOfflineTest passed " + checks + " checks");
  }

  private static void zoneTests() {
    check(RoutineOperations.officialZone(PLUS3).equals("GMT+03:00"), "official zone spelling");
    check(RoutineOperations.officialZone(ZoneOffset.ofHoursMinutes(-3, -30)).equals("GMT-03:30"), "negative half hour");
    check(RoutineOperations.officialZone(ZoneOffset.UTC).equals("GMT+00:00"), "utc");
    for (String z : new String[] {"+03:00", "GMT+03:00", "UTC+03:00"})
      check(RoutineOperations.offset(z).equals(PLUS3), "parses " + z);
    check(RoutineOperations.offset("GMT").equals(ZoneOffset.UTC), "bare GMT");
    rejects(() -> RoutineOperations.offset("Mars/Base"), "Invalid time zone");
  }

  private static void acRuleTests() {
    check(
        AutomationActionPolicy.acSettings(settings("switch", "false", "mode", "1", "temp_set", "24")).toString().equals("{switch=false}"),
        "off sends power only");
    check(
        AutomationActionPolicy.acSettings(settings("switch", "true", "mode", "3", "temp_set", "24", "fan_speed", "3", "strong_wind_switch", "true"))
            .toString()
            .equals("{switch=true, mode=3, temp_set=24, temp_unit=0}"),
        "dry drops fan/turbo, temperature carries its unit");
    check(
        AutomationActionPolicy.acSettings(settings("switch", "true", "mode", "4", "temp_set", "24", "fan_speed", "1")).toString().equals("{switch=true, mode=4, fan_speed=1}"),
        "fan mode drops temperature");
    check(
        AutomationActionPolicy.acSettings(settings("switch", "true", "mode", "0", "temp_set", "24")).toString().equals("{switch=true, mode=0}"),
        "auto drops temperature");
    rejects(() -> AutomationActionPolicy.acSettings(settings("switch", "true", "mode", "4", "fan_speed", "0")), "fixed fan speed");
    rejects(() -> AutomationActionPolicy.acSettings(settings("mode", "1")), "on or off");
    rejects(() -> AutomationActionPolicy.acSettings(settings("switch", "true", "in_control", "false")), "Unverified");
    rejects(() -> AutomationActionPolicy.acSettings(settings("switch", "true", "diy_sleep_switch", "false")), "Unverified");
    rejects(
        () -> AutomationActionPolicy.acSettings(settings("switch", "true", "strong_wind_switch", "true", "silent_wind_switch", "true")),
        "both be on");
  }

  private static JSONObject sampleAutomation(JSONObject schema) throws Exception {
    JSONObject draft = RoutineOperations.newAutomation(" Weekday cool ", RoutineOperations.MATCH_ANY, PLUS3);
    draft.getJSONArray("conditions").put(RoutineOperations.timerCondition("07:30", new HashSet<>(Arrays.asList(5, 1, 2, 3, 4)), PLUS3));
    draft
        .getJSONArray("actions")
        .put(RoutineOperations.deviceAction("pe12je", "dk1", "Living room", schema, settings("switch", "true", "mode", "1", "temp_set", "24.5", "fan_speed", "3")));
    return RoutineOperations.resort(draft);
  }

  private static void automationBodyTests(JSONObject schema, Map<String, JSONObject> schemas) throws Exception {
    JSONObject draft = sampleAutomation(schema);
    RoutineOperations.validateDraft(draft, schemas, null, true);
    Fake[] conn = new Fake[1];
    QuecAutomationClient client = new QuecAutomationClient("test-token", url -> conn[0] = new Fake(url));
    client.create("F", draft);
    check(conn[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/automation/save"), "save endpoint " + conn[0].getURL());
    check(conn[0].getRequestMethod().equals("POST"), "POST");
    JSONObject expected =
        new JSONObject(
            "{\"fid\":\"F\",\"name\":\"Weekday cool\",\"nameType\":2,\"conditionType\":1,"
                + "\"precondition\":{\"effectTimeType\":2,\"effectDateType\":0,\"effectDate\":\"\",\"location\":\"\",\"timeZone\":\"GMT+03:00\"},"
                + "\"conditions\":[{\"type\":1,\"sort\":1,\"tempUnitValue\":\"0\",\"timer\":{\"type\":2,\"time\":\"07:30\",\"dayOfWeek\":\"1,2,3,4,5\",\"timeZone\":\"GMT+03:00\"}}],"
                + "\"actions\":[{\"type\":2,\"sort\":1,\"productKey\":\"pe12je\",\"deviceKey\":\"dk1\",\"name\":\"Living room\",\"tempUnitValue\":\"0\",\"property\":["
                + "{\"id\":1,\"code\":\"switch\",\"name\":\"Switch\",\"dataType\":\"BOOL\",\"value\":\"true\",\"subName\":\"On\"},"
                + "{\"id\":4,\"code\":\"mode\",\"name\":\"Mode\",\"dataType\":\"ENUM\",\"value\":\"1\",\"subName\":\"Cool\"},"
                + "{\"id\":2,\"code\":\"temp_set\",\"name\":\"Temperature Setting\",\"dataType\":\"FLOAT\",\"value\":\"24.5\",\"unit\":\"°C\",\"subName\":\"24.5°C\"},"
                + "{\"id\":19,\"code\":\"temp_unit\",\"name\":\"Temperature Scale Unit\",\"dataType\":\"ENUM\",\"value\":\"0\",\"subName\":\"Unit\"},"
                + "{\"id\":5,\"code\":\"fan_speed\",\"name\":\"Wind Speed\",\"dataType\":\"ENUM\",\"value\":\"3\",\"subName\":\"Medium\"}]}]}");
    check(canon(new JSONObject(conn[0].body())).equals(canon(expected)), "automation/save body\n" + conn[0].body());
    check(conn[0].getRequestProperty("Content-Type").startsWith("application/json"), "json body");

    // "Only if it's already on": at 18:00, AND power is on → set 24 °C (all-of, one time).
    JSONObject guarded = RoutineOperations.newAutomation("Evening 24", RoutineOperations.MATCH_ALL, PLUS3);
    guarded.getJSONArray("conditions").put(RoutineOperations.timerCondition("18:00", new HashSet<>(Arrays.asList(1, 2, 3, 4, 5, 6, 7)), PLUS3));
    JSONObject powerOn = RoutineOperations.deviceCondition("pe12je", "dk1", "Living room", SceneDraft.property(schema, "switch"), "==", "true");
    guarded.getJSONArray("conditions").put(powerOn);
    guarded.getJSONArray("actions").put(RoutineOperations.deviceAction("pe12je", "dk1", "Living room", schema, settings("switch", "true", "temp_set", "24", "temp_unit", "0")));
    RoutineOperations.resort(guarded);
    RoutineOperations.validateDraft(guarded, schemas, null, true);
    check(guarded.getInt("conditionType") == RoutineOperations.MATCH_ALL, "guarded rule is all-of");
    JSONObject pp = powerOn.getJSONArray("property").getJSONObject(0);
    check(powerOn.getInt("type") == 0 && pp.getString("code").equals("switch") && pp.getString("compare").equals("==") && pp.getString("value").equals("true"), "power-is-on condition " + powerOn);

    // Editing an existing rule: add the guard, keep the time, re-apply is idempotent, remove restores any-of.
    JSONObject existing = RoutineOperations.newAutomation("Evening", RoutineOperations.MATCH_ANY, PLUS3);
    existing.getJSONArray("conditions").put(RoutineOperations.timerCondition("18:00", new HashSet<>(Arrays.asList(1, 2, 3)), PLUS3));
    existing.getJSONArray("actions").put(RoutineOperations.deviceAction("pe12je", "dk1", "Living room", schema, settings("switch", "true", "temp_set", "24", "temp_unit", "0")));
    Map<String, String> names = new HashMap<>();
    names.put("pe12je:dk1", "Living room");
    Map<String, JSONObject> guardRows = new HashMap<>();
    guardRows.put("pe12je:dk1", SceneDraft.property(schema, "switch"));
    RoutineOperations.applyPowerGuards(existing, names, guardRows);
    RoutineOperations.applyPowerGuards(existing, names, guardRows);
    check(existing.getInt("conditionType") == RoutineOperations.MATCH_ALL && existing.getJSONArray("conditions").length() == 2, "guard added once " + existing);
    check(RoutineOperations.hasPowerGuard(existing, "pe12je", "dk1") && existing.getJSONArray("conditions").getJSONObject(0).has("timer"), "time kept first");
    RoutineOperations.validateDraft(existing, schemas, null, false);
    RoutineOperations.applyPowerGuards(existing, names, new HashMap<>());
    check(existing.getInt("conditionType") == RoutineOperations.MATCH_ANY && existing.getJSONArray("conditions").length() == 1 && !RoutineOperations.hasPowerGuard(existing, "pe12je", "dk1"), "guard removed");
    JSONObject twoTimes = new JSONObject(existing.toString());
    twoTimes.getJSONArray("conditions").put(RoutineOperations.timerCondition("20:00", new HashSet<>(), PLUS3));
    rejects(wrap(() -> RoutineOperations.applyPowerGuards(twoTimes, names, guardRows)), "one time");
    JSONObject anyOf = new JSONObject(existing.toString());
    anyOf.getJSONArray("conditions").put(RoutineOperations.deviceCondition("pe12je", "dk1", "Living room", roomTemp0(schema), ">", "28"));
    rejects(wrap(() -> RoutineOperations.applyPowerGuards(anyOf, names, guardRows)), "any of");

    // Run-a-scene action and a device-state condition, any-of.
    JSONObject roomTemp = SceneDraft.property(schema, "room_temp");
    JSONObject mixed = RoutineOperations.newAutomation("Hot room", RoutineOperations.MATCH_ANY, PLUS3);
    mixed.getJSONArray("conditions").put(RoutineOperations.deviceCondition("pe12je", "dk1", "Living room", roomTemp, ">", "28"));
    mixed.getJSONArray("conditions").put(RoutineOperations.timerCondition("18:00", new HashSet<>(), PLUS3));
    mixed.getJSONArray("actions").put(RoutineOperations.sceneAction("S9", "Evening", null));
    mixed.getJSONArray("actions").put(RoutineOperations.deviceAction("pe12je", "dk1", "Living room", schema, settings("switch", "false")));
    RoutineOperations.resort(mixed);
    RoutineOperations.validateDraft(mixed, schemas, null, true);
    client.create("F", mixed);
    JSONObject sent = new JSONObject(conn[0].body());
    check(
        canon(sent.getJSONArray("conditions").get(0))
            .equals(
                canon(
                    new JSONObject(
                        "{\"type\":0,\"sort\":1,\"productKey\":\"pe12je\",\"deviceKey\":\"dk1\",\"name\":\"Living room\",\"tempUnitValue\":\"0\",\"property\":[{\"id\":3,\"code\":\"room_temp\",\"name\":\"Indoor Temp\",\"dataType\":\"FLOAT\",\"compare\":\">\",\"value\":\"28\",\"unit\":\"℃ (Celsius)\",\"subName\":\">28\"}]}"))),
        "device condition shape " + sent.getJSONArray("conditions").get(0));
    check(
        canon(sent.getJSONArray("conditions").getJSONObject(1).getJSONObject("timer"))
            .equals(canon(new JSONObject("{\"type\":0,\"time\":\"18:00\",\"dayOfWeek\":\"\",\"timeZone\":\"GMT+03:00\"}"))),
        "once timer");
    check(
        canon(sent.getJSONArray("actions").get(0)).equals(canon(new JSONObject("{\"type\":4,\"sort\":1,\"sceneId\":\"S9\",\"name\":\"Evening\"}"))),
        "scene action shape " + sent.getJSONArray("actions").get(0));
    check(sent.getJSONArray("actions").getJSONObject(1).getJSONArray("property").length() == 1, "off action has power only");
    check(!conn[0].body().contains("null"), "no nulls (official Gson omits them)");

    // Condition ability lookup: read-only GET, official query names (IAutomationApi.getPublishedDeviceProperty).
    Fake[] read = new Fake[1];
    QuecAutomationClient reader =
        new QuecAutomationClient(
            "test-token",
            url -> {
              read[0] = new Fake(url);
              read[0].response = "{\"code\":200,\"data\":{\"conditions\":[" + roomTemp + "]}}";
              return read[0];
            });
    JSONObject ability = reader.ability("pe12je", 1);
    check(
        read[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/automation/ability/published?productKey=pe12je&type=1"),
        "ability url " + read[0].getURL());
    check(read[0].getRequestMethod().equals("GET") && read[0].out.size() == 0, "ability is a bodiless GET");
    JSONArray rows = QuecAutomationClient.abilityRows(ability, 1);
    check(rows != null && rows.length() == 1 && rows.getJSONObject(0).getString("code").equals("room_temp"), "condition rows parsed");
    check(QuecAutomationClient.abilityRows(ability, 2) == null, "no action rows published");
    rejects(wrap(() -> reader.ability("pe12je", 3)), "Invalid ability type");
    rejects(wrap(() -> reader.ability("pe12je\r\nX: y", 1)), "identifier");

    // Validation of drafts built from scratch.
    JSONObject twoTimersAll = new JSONObject(mixed.toString()).put("conditionType", RoutineOperations.MATCH_ALL);
    twoTimersAll.getJSONArray("conditions").put(RoutineOperations.timerCondition("19:00", new HashSet<>(), PLUS3));
    rejects(wrap(() -> RoutineOperations.validateDraft(twoTimersAll, schemas, null, true)), "only one time");
    JSONObject delay = sampleAutomation(schema);
    delay.getJSONArray("actions").put(new JSONObject().put("type", 1).put("delayTime", 30).put("sort", 2));
    rejects(wrap(() -> RoutineOperations.validateDraft(delay, schemas, null, true)), "last step");
    JSONObject unnamed = sampleAutomation(schema).put("name", " ");
    rejects(wrap(() -> RoutineOperations.validateDraft(unnamed, schemas, null, true)), "name");
    rejects(wrap(() -> RoutineOperations.deviceAction("pe12je", "dk1", "AC", schema, settings("switch", "true", "temp_set", "32"))), "panel range");
    rejects(wrap(() -> RoutineOperations.deviceAction("pe12je", "dk1", "AC", schema, settings("switch", "true", "temp_set", "70.5", "temp_unit", "1"))), "panel range");
    check(
        RoutineOperations.deviceAction("pe12je", "dk1", "AC", schema, settings("switch", "true", "temp_set", "75", "temp_unit", "1")).getString("tempUnitValue").equals("1"),
        "fahrenheit action carries its unit");
    rejects(wrap(() -> RoutineOperations.deviceAction("pe12je", "dk1", "AC", schema, settings("switch", "true", "mode", "9"))), "Unsupported value");
    rejects(wrap(() -> RoutineOperations.deviceCondition("pe12je", "dk1", "AC", roomTemp, ">", "200")), "range");
    rejects(wrap(() -> RoutineOperations.deviceCondition("pe12je", "dk1", "AC", SceneDraft.property(schema, "switch"), ">", "true")), "Only");
    rejects(wrap(() -> RoutineOperations.timerCondition("7:30", new HashSet<>(), PLUS3)), "HH:mm");
    JSONObject tooMany = sampleAutomation(schema);
    for (int i = 0; i < 50; i++) tooMany.getJSONArray("actions").put(RoutineOperations.sceneAction("S" + i, "x", null));
    rejects(wrap(() -> AutomationActionPolicy.validateAutomationActions(tooMany, null, true)), "at most 50");
    // Scene actions with extra device fields are not "run a scene".
    JSONObject odd = sampleAutomation(schema);
    odd.getJSONArray("actions").put(new JSONObject().put("type", 4).put("sceneId", "S").put("productKey", "pe12je"));
    rejects(wrap(() -> AutomationActionPolicy.validateAutomationActions(odd, null, true)), "Unverified action structure");
  }

  private static void sceneBodyTests(JSONObject schema, Map<String, JSONObject> schemas) throws Exception {
    JSONObject scene = SceneDraft.blank("Movie night", true);
    scene
        .getJSONObject("sceneInfo")
        .getJSONArray("metaDataList")
        .put(SceneDraft.device("pe12je", "dk1", "Living room", schema, settings("switch", "true", "mode", "2", "temp_set", "22", "silent_wind_switch", "true")));
    SceneDraft.validate(scene, schemas);
    Fake[] conn = new Fake[1];
    QuecSceneClient client = new QuecSceneClient("test-token", url -> conn[0] = new Fake(url));
    client.create("F", scene);
    check(conn[0].getURL().toString().equals("https://iot-api.elboni.net/v2/cep/enduserapi/sceneCreate"), "sceneCreate endpoint");
    check(conn[0].getRequestMethod().equals("POST"), "POST");
    JSONObject expected =
        new JSONObject(
            "{\"fid\":\"F\",\"isCommon\":true,\"sceneInfo\":{\"name\":\"Movie night\",\"icon\":\"https://iot.elboni.net/image/quec_enboli_scene_s_1.png\",\"metaDataList\":[{"
                + "\"productKey\":\"pe12je\",\"deviceKey\":\"dk1\",\"deviceName\":\"Living room\",\"deviceType\":1,\"tempUnit\":\"0\",\"actionList\":["
                + "{\"id\":1,\"code\":\"switch\",\"dataType\":\"BOOL\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"name\":\"Switch\",\"value\":true,\"subName\":\"On\"},"
                + "{\"id\":4,\"code\":\"mode\",\"dataType\":\"ENUM\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"name\":\"Mode\",\"value\":2,\"subName\":\"Heat\"},"
                + "{\"id\":2,\"code\":\"temp_set\",\"dataType\":\"FLOAT\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"name\":\"Temperature Setting\",\"value\":22,\"unit\":\"°C\",\"subName\":\"22\"},"
                + "{\"id\":19,\"code\":\"temp_unit\",\"dataType\":\"ENUM\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"name\":\"Temperature Scale Unit\",\"value\":0,\"unit\":\"\",\"subName\":\"\"},"
                + "{\"id\":7,\"code\":\"silent_wind_switch\",\"dataType\":\"BOOL\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"name\":\"Quiet\",\"value\":true,\"subName\":\"On\"}]}]}}");
    check(canon(new JSONObject(conn[0].body())).equals(canon(expected)), "sceneCreate body\n" + conn[0].body());
    rejects(wrap(() -> SceneDraft.blank("", false)), "1–20");
    rejects(wrap(() -> SceneDraft.blank("A name that is far too long", false)), "1–20");
    rejects(wrap(() -> SceneDraft.validate(SceneDraft.blank("Empty", false), schemas)), "needs device actions");
    rejects(wrap(() -> SceneDraft.device("pe12je", "dk1", "AC", schema, settings("switch", "true", "cleaning", "true"))), "Unverified");
  }

  private static void pipelineTests(JSONObject schema, Map<String, JSONObject> schemas) throws Exception {
    // 1. Automation from scratch: backup → before → one send → receipt → backup → after; the server
    //    echo differs in form (ids, "+03:00", numeric values, extra keys) but not meaning.
    {
      World w = new World();
      JSONObject draft = sampleAutomation(schema);
      JSONObject echo = new JSONObject(draft.toString()).put("automationId", 777).put("fid", "F").put("status", true);
      JSONObject timer = echo.getJSONArray("conditions").getJSONObject(0).put("id", 5).getJSONObject("timer");
      timer.put("timeZone", "+03:00").put("dayOfWeek", "5,4,3,2,1");
      JSONObject action = echo.getJSONArray("actions").getJSONObject(0).put("id", 6);
      action.getJSONArray("property").getJSONObject(2).put("value", 24.50).remove("subName");
      w.backups.add(backup(null, null));
      w.backups.add(backup(echo, null));
      RoutineOperations.Outcome o = w.ops().perform("F", null, draft, "create");
      check(o.confirmed, "fresh create verified semantically");
      check(
          w.log.toString().equals("[backup, save:before-create, send:create, save:receipt-create, backup, save:after-create]"),
          "order " + w.log);
    }
    // 2. Readback that differs in meaning → not confirmed, no retry.
    {
      World w = new World();
      JSONObject draft = sampleAutomation(schema);
      JSONObject echo = new JSONObject(draft.toString());
      echo.getJSONArray("conditions").getJSONObject(0).getJSONObject("timer").put("time", "08:30");
      w.backups.add(backup(null, null));
      w.backups.add(backup(echo, null));
      check(!w.ops().perform("F", null, draft, "create").confirmed && w.sends() == 1, "time mismatch not confirmed");
    }
    // 3. Only create may run without a baseline; nothing is sent.
    {
      World w = new World();
      try {
        w.ops().perform("F", null, null, "delete");
        throw new AssertionError("expected NotSent");
      } catch (RoutineOperations.NotSentException e) {
        check(w.log.isEmpty(), "nothing read or sent");
      }
    }
    // 4. Run-a-scene action must point at an existing, valid scene of the same home.
    {
      World w = new World();
      JSONObject draft = sampleAutomation(schema);
      draft.getJSONArray("actions").put(RoutineOperations.sceneAction("S404", "Gone", null));
      RoutineOperations.resort(draft);
      w.backups.add(backup(null, null));
      try {
        w.ops().perform("F", null, draft, "create");
        throw new AssertionError("expected NotSent");
      } catch (RoutineOperations.NotSentException e) {
        check(e.getMessage().contains("no longer exists") && w.sends() == 0, e.getMessage());
      }
      JSONObject scene = SceneDraft.blank("Evening", false);
      scene.getJSONObject("sceneInfo").put("sceneId", "S404");
      scene.getJSONObject("sceneInfo").getJSONArray("metaDataList").put(SceneDraft.device("pe12je", "dk1", "AC", schema, settings("switch", "false")));
      World ok = new World();
      ok.backups.add(backup(null, scene));
      ok.backups.add(backup(new JSONObject(draft.toString()), scene));
      check(ok.ops().perform("F", null, draft, "create").confirmed && ok.sends() == 1, "scene action accepted when the scene exists");
      // Scenes saved by the official app append unverified resets such as in_control: refused, nothing sent.
      JSONObject official = new JSONObject(scene.toString());
      official
          .getJSONObject("sceneInfo")
          .getJSONArray("metaDataList")
          .getJSONObject(0)
          .getJSONArray("actionList")
          .put(new JSONObject().put("id", 30).put("code", "in_control").put("dataType", "BOOL").put("value", "false"));
      World blocked = new World();
      blocked.backups.add(backup(null, official));
      try {
        blocked.ops().perform("F", null, draft, "create");
        throw new AssertionError("expected NotSent");
      } catch (RoutineOperations.NotSentException e) {
        check(e.getMessage().contains("in_control") && blocked.sends() == 0, e.getMessage());
      }
    }
    // 5. No family context → NotSent before any backup.
    {
      World w = new World();
      try {
        w.ops().perform(null, null, sampleAutomation(schema), "create");
        throw new AssertionError("expected NotSent");
      } catch (RoutineOperations.NotSentException e) {
        check(e.getMessage().contains("family context") && w.log.isEmpty(), e.getMessage());
      }
    }
    // 6. Scene from scratch: same pipeline, semantic readback (server types values differently).
    {
      World w = new World();
      JSONObject scene = SceneDraft.blank("Movie night", false);
      scene.getJSONObject("sceneInfo").getJSONArray("metaDataList").put(SceneDraft.device("pe12je", "dk1", "AC", schema, settings("switch", "true", "temp_set", "22.5")));
      JSONObject echo = new JSONObject(scene.toString());
      echo.getJSONObject("sceneInfo").put("sceneId", "777");
      JSONArray list = echo.getJSONObject("sceneInfo").getJSONArray("metaDataList").getJSONObject(0).getJSONArray("actionList");
      for (int i = 0; i < list.length(); i++) list.getJSONObject(i).put("value", String.valueOf(list.getJSONObject(i).get("value"))).put("actionId", i);
      w.backups.add(backup(null, null));
      w.backups.add(backup(null, echo));
      check(w.ops().performScene("F", null, scene, "create").confirmed, "fresh scene verified semantically");
      check(
          w.log.toString().equals("[backup, save:before-scene-create, send:create, save:receipt-scene-create, backup, save:after-scene-create]"),
          "scene order " + w.log);
      World bad = new World();
      JSONObject wrong = new JSONObject(echo.toString());
      wrong.getJSONObject("sceneInfo").getJSONArray("metaDataList").getJSONObject(0).getJSONArray("actionList").getJSONObject(1).put("value", "23");
      bad.backups.add(backup(null, null));
      bad.backups.add(backup(null, wrong));
      check(!bad.ops().performScene("F", null, scene, "create").confirmed, "scene value mismatch not confirmed");
    }
    // 7. Existing edit path keeps accepting the stored "+03:00" spelling.
    {
      JSONObject draft = sampleAutomation(schema);
      draft.getJSONArray("conditions").getJSONObject(0).getJSONObject("timer").put("timeZone", "+03:00");
      RoutineOperations.validateDraft(draft, schemas, null, true);
      check(true, "both offset spellings validate");
    }
  }

  private static JSONObject roomTemp0(JSONObject schema) throws Exception {
    return SceneDraft.property(schema, "room_temp");
  }
}
