package net.coolhome.companion;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/** Deterministic integration tests: no live credentials, network or AC operations. */
public final class AutomationOfflineTest {
  private static int checks;

  private static void check(boolean condition, String message) {
    checks++;
    if (!condition) throw new AssertionError(message);
  }

  interface Work {
    void run() throws Exception;
  }

  private static void io(Work action, String fragment) throws Exception {
    try {
      action.run();
      throw new AssertionError("Expected IOException");
    } catch (IOException expected) {
      check(expected.getMessage().contains(fragment), expected.getMessage());
    }
  }

  private static JSONObject object(String json) throws Exception {
    return new JSONObject(json);
  }

  private static JSONObject envelope(JSONObject data) throws JSONException {
    return new JSONObject().put("code", 200).put("data", data);
  }

  private static JSONObject page(int page, int total, JSONArray rows) throws JSONException {
    return envelope(
        new JSONObject()
            .put("list", rows)
            .put("total", total)
            .put("pageNum", page)
            .put("pageSize", 1)
            .put("pages", total)
            .put("hasNextPage", page < total)
            .put("isLastPage", page >= total));
  }

  private static final class Source implements AutomationRepository.Source {
    int autoCalls;
    boolean drift, missingDetail, repeatPage, failFamilies;
    int families;

    public JSONObject families(int p) throws IOException {
      families++;
      try {
        if (failFamilies) throw new IOException("Family unavailable");
        return page(
            p,
            1,
            new JSONArray()
                .put(new JSONObject().put("fid", "home").put("familyName", "Test home")));
      } catch (JSONException e) {
        throw new IOException(e);
      }
    }

    public JSONObject automations(String fid, int p) throws IOException {
      check("home".equals(fid), "Rules must retain family scope");
      autoCalls++;
      try {
        return page(
            repeatPage && p == 2 ? 1 : p,
            2,
            new JSONArray()
                .put(
                    new JSONObject()
                        .put("automationId", p)
                        .put("name", drift && autoCalls > 2 ? "Changed" : "Rule " + p)
                        .put("status", true)
                        .put("opaque", new JSONObject().put("retain", p))));
      } catch (JSONException e) {
        throw new IOException(e);
      }
    }

    public JSONObject automation(String fid, String id) throws IOException {
      try {
        if (missingDetail && id.equals("2")) throw new IOException("Missing detail");
        return envelope(
            new JSONObject()
                .put("automationId", Long.parseLong(id))
                .put("name", "Rule " + id)
                .put("actions", new JSONArray())
                .put(
                    "vendorOpaque",
                    new JSONObject().put("deep", new JSONArray().put("unchanged"))));
      } catch (JSONException e) {
        throw new IOException(e);
      }
    }

    public JSONObject scenes(String fid, int p) throws IOException {
      try {
        return page(p, 0, new JSONArray());
      } catch (JSONException e) {
        throw new IOException(e);
      }
    }

    public JSONObject scene(String fid, String id) throws IOException {
      throw new AssertionError("No scenes in fixture");
    }
  }

  private static JSONObject rules(JSONObject backup) throws Exception {
    return backup.getJSONArray("scopes").getJSONObject(0).getJSONObject("automations");
  }

  private static void repositoryTests() throws Exception {
    Source source = new Source();
    JSONObject backup = new AutomationRepository(source).backupAll();
    check(backup.getBoolean("complete"), "Complete two-page backup");
    check(!backup.getBoolean("atomicSnapshot"), "Never claim transactional snapshot");
    check(source.autoCalls == 4, "Both pages reread for consistency");
    check(source.families == 2, "Family membership verified");
    check(rules(backup).getJSONArray("details").length() == 2, "Every listed detail retained");
    check(
        rules(backup)
            .getJSONArray("details")
            .getJSONObject(0)
            .getJSONObject("response")
            .getJSONObject("data")
            .getJSONObject("vendorOpaque")
            .getJSONArray("deep")
            .getString(0)
            .equals("unchanged"),
        "Unknown nested detail field retained");
    Source drift = new Source();
    drift.drift = true;
    JSONObject changed = new AutomationRepository(drift).backupAll();
    check(!changed.getBoolean("complete"), "Changing rule names invalidate backup");
    check(rules(changed).getString("error").contains("changed"), "Concurrent change explained");
    Source missing = new Source();
    missing.missingDetail = true;
    JSONObject partial = new AutomationRepository(missing).backupAll();
    check(!partial.getBoolean("complete"), "Missing detail blocks complete status");
    check(rules(partial).getJSONArray("details").length() == 2, "Partial evidence retained");
    check(
        !rules(partial).getJSONArray("details").getJSONObject(1).getBoolean("complete"),
        "Individual detail failure marked");
    Source repeated = new Source();
    repeated.repeatPage = true;
    JSONObject stale = new AutomationRepository(repeated).backupAll();
    check(!stale.getBoolean("complete"), "Wrong page index rejected");
    check(
        rules(stale).getJSONArray("pages").length() == 2, "Malformed pagination evidence retained");
    Source unavailable = new Source();
    unavailable.failFamilies = true;
    JSONObject denied = new AutomationRepository(unavailable).backupAll();
    check(
        !denied.getBoolean("complete"), "Family failures cannot appear as empty successful backup");
    check(unavailable.autoCalls == 0, "No guessed personal fallback after family failure");
    Thread.currentThread().interrupt();
    try {
      io(() -> new AutomationRepository(new Source()).backupAll(), "cancelled");
    } finally {
      Thread.interrupted();
    }
    Source statusFlip = new Source();
    JSONObject one = new JSONObject().put("z", 1).put("a", new JSONObject().put("b", true));
    JSONObject two = new JSONObject().put("a", new JSONObject().put("b", true)).put("z", 1);
    check(
        AutomationRepository.canonical(one).equals(AutomationRepository.canonical(two)),
        "JSON key order does not cause false stale reports");
  }

  private static final class Fake extends HttpsURLConnection {
    int status = 200;
    String response = "{\"code\":200,\"data\":42}";
    boolean disconnected;
    ByteArrayOutputStream out = new ByteArrayOutputStream();

    Fake(URL url) {
      super(url);
    }

    @Override
    public OutputStream getOutputStream() {
      return out;
    }

    @Override
    public int getResponseCode() {
      return status;
    }

    @Override
    public InputStream getInputStream() {
      return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void disconnect() {
      disconnected = true;
    }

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
  }

  private static void mutationTests() throws Exception {
    final Fake[] opened = new Fake[1];
    final int[] count = {0};
    QuecAutomationClient client =
        new QuecAutomationClient(
            "test-token-never-live",
            url -> {
              count[0]++;
              return opened[0] = new Fake(url);
            });
    JSONObject draft =
        object(
            "{\"automationId\":1,\"name\":\"New"
                + " name\",\"vendorOpaque\":{\"keep\":true},\"actions\":[{\"type\":2,\"productKey\":\"product\",\"deviceKey\":\"device\",\"property\":[{\"id\":1,\"code\":\"switch\",\"value\":\"true\"}]}]}");
    client.edit("home", "1", draft);
    Fake connection = opened[0];
    check(
        connection.getURL().getHost().equals("iot-api.elboni.net"), "Writes use fixed vendor host");
    check(connection.getURL().getProtocol().equals("https"), "TLS only");
    check(connection.getRequestMethod().equals("POST"), "Edit uses POST");
    check(connection.getURL().getPath().endsWith("/automation/edit"), "Verified edit path");
    JSONObject sent = new JSONObject(connection.out.toString("UTF-8"));
    check(sent.getString("fid").equals("home"), "Scope sent");
    check(sent.getJSONObject("vendorOpaque").getBoolean("keep"), "Unknown fields preserved");
    check(
        connection.getRequestProperty("Authorization").equals("test-token-never-live"),
        "Original raw authorization convention");
    check(!connection.getInstanceFollowRedirects(), "Redirect forwarding disabled");
    check(connection.disconnected, "Connection released");
    client.create("home", draft);
    check(
        !new JSONObject(opened[0].out.toString("UTF-8")).has("automationId"),
        "Create does not edit template ID");
    check(draft.getLong("automationId") == 1, "Input draft is not mutated");
    JSONObject cloneSource =
        object(
            "{\"automationId\":99,\"actions\":[{\"id\":700,\"type\":2,\"opaque\":\"keep\",\"property\":[{\"id\":2,\"code\":\"temp_set\",\"value\":\"24\"}]}],\"conditions\":[{\"id\":800,\"type\":1,\"timer\":{\"time\":\"18:00\"},\"property\":[{\"id\":3,\"code\":\"temp_current\"}]}]}");
    String originalClone = cloneSource.toString();
    client.create("home", cloneSource);
    JSONObject created = new JSONObject(opened[0].out.toString("UTF-8"));
    check(!created.has("automationId"), "Clone creation strips source rule identity");
    check(
        !created.getJSONArray("actions").getJSONObject(0).has("id"),
        "Clone creation strips source action row identity");
    check(
        !created.getJSONArray("conditions").getJSONObject(0).has("id"),
        "Clone creation strips source condition row identity");
    check(
        created
                .getJSONArray("actions")
                .getJSONObject(0)
                .getJSONArray("property")
                .getJSONObject(0)
                .getInt("id")
            == 2,
        "Create retains action TSL property identifier");
    check(
        created
                .getJSONArray("conditions")
                .getJSONObject(0)
                .getJSONArray("property")
                .getJSONObject(0)
                .getInt("id")
            == 3,
        "Create retains condition TSL property identifier");
    check(
        created.getJSONArray("actions").getJSONObject(0).getString("opaque").equals("keep"),
        "Create retains opaque action configuration");
    check(
        cloneSource.toString().equals(originalClone),
        "Clone creation does not modify original configuration");
    client.edit("home", "99", cloneSource);
    JSONObject edited = new JSONObject(opened[0].out.toString("UTF-8"));
    check(
        edited.getJSONArray("actions").getJSONObject(0).getInt("id") == 700,
        "Edit retains existing action row identity");
    check(
        edited.getJSONArray("conditions").getJSONObject(0).getInt("id") == 800,
        "Edit retains existing condition row identity");
    check(
        edited
                .getJSONArray("actions")
                .getJSONObject(0)
                .getJSONArray("property")
                .getJSONObject(0)
                .getInt("id")
            == 2,
        "Edit retains nested TSL identity");
    client.status("home", "1", false);
    check(opened[0].getURL().getQuery().equals("fid=home"), "Status family passed in query");
    check(
        opened[0].out.toString("UTF-8").equals("automationId=1&status=false"),
        "Status URL-encoded form");
    client.delete("home", "1");
    check(opened[0].getRequestMethod().equals("DELETE"), "Deletion uses DELETE");
    check(opened[0].out.size() == 0, "Delete has no invented payload");
    client.close();
    io(() -> client.status("home", "1", true), "Session closed");
    final int[] failures = {0};
    try (QuecAutomationClient rejected =
        new QuecAutomationClient(
            "test",
            url -> {
              failures[0]++;
              Fake f = new Fake(url);
              f.status = 500;
              return f;
            })) {
      io(() -> rejected.status("home", "1", false), "Outcome unknown");
      check(failures[0] == 1, "Ambiguous mutation is never retried");
    }
    try {
      new QuecAutomationClient("test\r\nHeader: bad");
      throw new AssertionError("Header injection accepted");
    } catch (IllegalArgumentException expected) {
      check(true, "Header injection rejected");
    }
  }

  private static void sceneTests() throws Exception {
    JSONObject schema =
        object(
            "{\"properties\":[{\"id\":1,\"code\":\"switch\",\"name\":\"Power\",\"dataType\":\"BOOL\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"specs\":[{\"value\":\"true\"},{\"value\":\"false\"}]},{\"id\":2,\"code\":\"temp_set\",\"name\":\"Target\",\"dataType\":\"FLOAT\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"specs\":{\"min\":\"16\",\"max\":\"88\",\"step\":\"0.5\"}},{\"id\":4,\"code\":\"mode\",\"name\":\"Mode\",\"dataType\":\"ENUM\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"specs\":[{\"value\":\"1\"},{\"value\":\"2\"}]}]}");
    java.util.Map<String, JSONObject> schemas = new java.util.HashMap<>();
    schemas.put("product", schema);
    JSONObject rule =
        object(
            "{\"automationId\":99,\"name\":\"Test"
                + " settings\",\"conditions\":[{\"timer\":{\"time\":\"18:00\"}}],\"actions\":[{\"id\":700,\"type\":2,\"productKey\":\"product\",\"deviceKey\":\"device\",\"name\":\"Test"
                + " AC\",\"property\":[{\"id\":1,\"code\":\"switch\",\"dataType\":\"BOOL\",\"value\":\"true\"},{\"id\":2,\"code\":\"temp_set\",\"dataType\":\"FLOAT\",\"value\":\"24.5\"},{\"id\":4,\"code\":\"mode\",\"dataType\":\"ENUM\",\"value\":\"1\"}]}]}");
    String original = rule.toString();
    JSONObject scene = SceneDraft.fromAutomation(rule, schemas);
    JSONObject info = scene.getJSONObject("sceneInfo");
    JSONObject device = info.getJSONArray("metaDataList").getJSONObject(0);
    JSONArray properties = device.getJSONArray("actionList");
    check(rule.toString().equals(original), "Scene conversion leaves source rule unchanged");
    check(
        !scene.has("conditions") && !info.has("conditions"),
        "Manual scene has no inherited timer or trigger");
    check(!scene.has("automationId"), "Manual scene has no automation identity");
    check(!scene.getBoolean("isCommon"), "New manual scene is not silently a favourite");
    check(device.getInt("deviceType") == 1, "Verified ordinary-device metadata mapping");
    check(
        device.getString("productKey").equals("product")
            && device.getString("deviceKey").equals("device"),
        "Scene retains authorized device identity");
    check(
        properties.getJSONObject(0).get("value") instanceof Boolean,
        "Scene boolean value typed as JSON boolean");
    check(
        properties.getJSONObject(1).get("value") instanceof Number,
        "Scene numeric value typed as JSON number");
    check(
        properties.getJSONObject(2).get("value") instanceof Number,
        "Scene enum value typed as JSON integer");
    check(
        properties.getJSONObject(0).getInt("id") == 1,
        "Scene action id is TSL property identity, not automation row ID");
    for (int unsupported : new int[] {1, 3, 4}) {
      JSONObject copy = new JSONObject(original);
      copy.getJSONArray("actions").getJSONObject(0).put("type", unsupported);
      try {
        SceneDraft.fromAutomation(copy, schemas);
        throw new AssertionError("Unsupported action converted");
      } catch (IllegalArgumentException expected) {
        check(true, "Delay/group/nested scenes rejected");
      }
    }
    JSONObject invalid = new JSONObject(original);
    invalid
        .getJSONArray("actions")
        .getJSONObject(0)
        .getJSONArray("property")
        .getJSONObject(2)
        .put("value", "999");
    try {
      SceneDraft.fromAutomation(invalid, schemas);
      throw new AssertionError("Unverified enum accepted");
    } catch (IllegalArgumentException expected) {
      check(true, "Unsupported property values rejected");
    }
    SceneDraft.validateName("12345678901234567890");
    check(true, "Backend scene name maximum20 accepted");
    try {
      SceneDraft.validateName("123456789012345678901");
      throw new AssertionError("Overlong scene name accepted");
    } catch (IllegalArgumentException expected) {
      check(true, "Backend scene name maximum20 enforced before request");
    }
    JSONObject longRule = new JSONObject(original);
    longRule.put("name", "An existing automation with a much longer name");
    JSONObject shortened = SceneDraft.fromAutomation(longRule, schemas);
    check(
        shortened.getJSONObject("sceneInfo").getString("name").length() <= 20,
        "Copied default scene name fits backend constraint");
    final Fake[] opened = new Fake[1];
    QuecSceneClient client =
        new QuecSceneClient(
            "test",
            url -> {
              Fake result = opened[0] = new Fake(url);
              result.response = "{\"code\":200,\"data\":\"new-scene\"}";
              return result;
            });
    info.put("sceneId", "source-scene").put("id", 300).put("opaque", "preserve");
    properties.getJSONObject(0).put("actionId", 1);
    String before = scene.toString();
    client.create("home", scene);
    Fake request = opened[0];
    check(
        request.getURL().getPath().endsWith("/enduserapi/sceneCreate"),
        "Verified scene create endpoint");
    check(request.getRequestMethod().equals("POST"), "Scene creation uses POST");
    check(
        request.getRequestProperty("Content-Type").startsWith("application/json"),
        "Scene map-json convention becomes raw JSON on wire");
    JSONObject sent = new JSONObject(request.out.toString("UTF-8"));
    check(sent.getString("fid").equals("home"), "Scene wrapper carries family identity");
    check(
        !sent.getJSONObject("sceneInfo").has("sceneId")
            && !sent.getJSONObject("sceneInfo").has("id"),
        "New scene strips prior scene identities");
    JSONObject first =
        sent.getJSONObject("sceneInfo")
            .getJSONArray("metaDataList")
            .getJSONObject(0)
            .getJSONArray("actionList")
            .getJSONObject(0);
    check(
        first.getInt("id") == 1 && first.getInt("actionId") == 1,
        "Nested scene property IDs remain intact");
    check(
        sent.getJSONObject("sceneInfo").getString("opaque").equals("preserve"),
        "Opaque scene fields preserved");
    check(scene.toString().equals(before), "Scene create does not mutate local source config");
    client.edit("home", "existing-scene", scene);
    sent = new JSONObject(opened[0].out.toString("UTF-8"));
    check(
        sent.getJSONObject("sceneInfo").getInt("id") == 300,
        "Edit preserves existing scene row ID");
    check(
        sent.getJSONObject("sceneInfo").getString("sceneId").equals("existing-scene"),
        "Edit uses explicitly scoped scene ID");
    client.delete("home", "new-scene");
    check(opened[0].getRequestMethod().equals("DELETE"), "Scene delete uses DELETE");
    check(
        opened[0].getURL().getQuery().equals("fid=home&sceneId=new-scene"),
        "Scene deletion scoped by returned scene and family IDs");
    check(opened[0].out.size() == 0, "Scene deletion sends no execute payload");
    check(!opened[0].getInstanceFollowRedirects(), "Scene write redirects disabled");
    client.close();
    io(() -> client.delete("home", "new-scene"), "Session closed");
    try (QuecSceneClient execution =
        new QuecSceneClient("test", url -> opened[0] = new Fake(url))) {
      execution.execute("home", "chosen-scene");
      check(
          opened[0].getURL().getPath().endsWith("/sceneExecute"),
          "Explicit execution uses verified distinct endpoint");
      check(opened[0].getRequestMethod().equals("POST"), "Explicit scene run uses POST");
      check(
          opened[0].out.toString("UTF-8").equals("fid=home&sceneId=chosen-scene"),
          "Explicit execution form contains only family and selected scene");
      check(
          opened[0]
              .getRequestProperty("Content-Type")
              .startsWith("application/x-www-form-urlencoded"),
          "Scene execution follows original SDK form transport");
    }
  }

  private static void safetyTests() throws Exception {
    for (String code :
        new String[] {
          "examination_mode", "cleaning", "sterilize", "firmware", "unknown_raw", "diy_sleep_switch"
        }) check(!AutomationActionPolicy.stable(code), "Unverified control is not stable: " + code);
    JSONObject unsafe =
        object(
            "{\"actions\":[{\"type\":2,\"productKey\":\"product\",\"deviceKey\":\"device\",\"property\":[{\"id\":55,\"code\":\"examination_mode\",\"value\":\"false\",\"opaque\":\"keep\"}]}]}");
    AutomationActionPolicy.validateAutomationActions(
        unsafe, new JSONObject(unsafe.toString()), false);
    check(true, "Legacy unknown actions can be preserved unchanged on edit");
    try {
      AutomationActionPolicy.validateAutomationActions(unsafe, null, true);
      throw new AssertionError("Unsafe cloned into new rule");
    } catch (IllegalArgumentException expected) {
      check(true, "Unsafe new rule action blocked");
    }
    JSONObject changed = new JSONObject(unsafe.toString());
    changed
        .getJSONArray("actions")
        .getJSONObject(0)
        .getJSONArray("property")
        .getJSONObject(0)
        .put("value", "true");
    try {
      AutomationActionPolicy.validateAutomationActions(changed, unsafe, false);
      throw new AssertionError("Unsafe action changed");
    } catch (IllegalArgumentException expected) {
      check(true, "Changed experimental property blocked");
    }
    JSONObject schema =
        object(
            "{\"properties\":[{\"id\":55,\"code\":\"examination_mode\",\"dataType\":\"BOOL\",\"type\":\"PROPERTY\",\"subType\":\"RW\",\"specs\":[{\"value\":\"false\"},{\"value\":\"true\"}]}]}");
    java.util.Map<String, JSONObject> schemas = new java.util.HashMap<>();
    schemas.put("product", schema);
    JSONObject source = new JSONObject(unsafe.toString());
    source.put("name", "Legacy");
    source
        .getJSONArray("actions")
        .getJSONObject(0)
        .getJSONArray("property")
        .getJSONObject(0)
        .put("dataType", "BOOL");
    try {
      SceneDraft.fromAutomation(source, schemas);
      throw new AssertionError("Generic RW used as safety evidence");
    } catch (IllegalArgumentException expected) {
      check(true, "Scene converter rejects maintenance even when RW schema advertises it");
    }
    JSONObject scene =
        object(
            "{\"sceneInfo\":{\"name\":\"Legacy\",\"metaDataList\":[{\"deviceType\":1,\"productKey\":\"product\",\"deviceKey\":\"device\",\"actionList\":[{\"id\":55,\"code\":\"examination_mode\",\"dataType\":\"BOOL\",\"value\":false}]}]}}");
    SceneDraft.validate(scene, schemas, new JSONObject(scene.toString()));
    check(true, "Existing opaque scene action can be preserved unchanged");
    try {
      SceneDraft.validate(scene, schemas);
      throw new AssertionError("Unsafe scene eligible as new/run");
    } catch (IllegalArgumentException expected) {
      check(true, "Unsafe new scene and execution validation blocked");
    }
    JSONObject modified = new JSONObject(scene.toString());
    modified
        .getJSONObject("sceneInfo")
        .getJSONArray("metaDataList")
        .getJSONObject(0)
        .getJSONArray("actionList")
        .getJSONObject(0)
        .put("value", true);
    try {
      SceneDraft.validate(modified, schemas, scene);
      throw new AssertionError("Unsafe scene action edited");
    } catch (IllegalArgumentException expected) {
      check(true, "Unsafe scene property change blocked");
    }
  }

  public static void main(String[] args) throws Exception {
    repositoryTests();
    mutationTests();
    sceneTests();
    safetyTests();
    System.out.println("Automation offline integration checks passed: " + checks);
  }
}
