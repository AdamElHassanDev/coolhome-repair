package net.coolhome.companion;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Offline checks for the routine mutation pipeline extracted from the 0.4 activity: backup first,
 * fingerprint guard, exactly one send, readback verification, and "nothing sent" classification.
 */
public final class RoutineOperationsOfflineTest {
  private static int checks;

  private static void check(boolean condition, String message) {
    checks++;
    if (!condition) throw new AssertionError(message);
  }

  private static JSONObject rule(String name, String temp) throws Exception {
    return new JSONObject()
        .put("automationId", 11)
        .put("name", name)
        .put(
            "conditions",
            new JSONArray()
                .put(
                    new JSONObject()
                        .put(
                            "timer",
                            new JSONObject()
                                .put("time", "08:00")
                                .put("dayOfWeek", "1,2,3,4,5,6,7")
                                .put("timeZone", "+03:00")
                                .put("type", 1))))
        .put(
            "actions",
            new JSONArray()
                .put(
                    new JSONObject()
                        .put("type", 2)
                        .put("productKey", "pe12je")
                        .put("deviceKey", "dk")
                        .put(
                            "property",
                            new JSONArray()
                                .put(new JSONObject().put("code", "temp_set").put("value", temp)))));
  }

  private static JSONObject backup(boolean complete, boolean status, JSONObject ruleData)
      throws Exception {
    JSONArray autos = new JSONArray();
    if (ruleData != null)
      autos.put(
          new JSONObject()
              .put("id", "11")
              .put("complete", true)
              .put("summary", new JSONObject().put("name", ruleData.optString("name")).put("status", status))
              .put("response", new JSONObject().put("data", ruleData)));
    JSONObject scene =
        new JSONObject()
            .put("sceneInfo", new JSONObject().put("name", "Evening").put(
                        "metaDataList",
                        new JSONArray()
                            .put(
                                new JSONObject()
                                    .put("deviceType", 1)
                                    .put("productKey", "pe12je")
                                    .put("deviceKey", "dk")
                                    .put(
                                        "actionList",
                                        new JSONArray()
                                            .put(
                                                new JSONObject()
                                                    .put("id", 2)
                                                    .put("code", "temp_set")
                                                    .put("dataType", "FLOAT")
                                                    .put("value", "24.0"))))));
    JSONArray scenes =
        new JSONArray()
            .put(new JSONObject().put("id", "S1").put("response", new JSONObject().put("data", scene)));
    return new JSONObject()
        .put("complete", complete)
        .put(
            "scopes",
            new JSONArray()
                .put(
                    new JSONObject()
                        .put("fid", "F")
                        .put("automations", new JSONObject().put("details", autos))
                        .put("scenes", new JSONObject().put("details", scenes))));
  }

  /** Scripted world: successive backupAll() results and a log of every write. */
  private static final class World
      implements RoutineOperations.Backups,
          RoutineOperations.AutomationWrites,
          RoutineOperations.SceneWrites,
          RoutineOperations.BackupSink,
          RoutineOperations.Schemas {
    static String TSL;
    final List<JSONObject> backups = new ArrayList<>();
    final List<String> log = new ArrayList<>();
    boolean failWrite;
    int execFailCount;

    public JSONObject backupAll() {
      log.add("backup");
      return backups.remove(0);
    }

    public void save(String purpose, JSONObject data) {
      log.add("save:" + purpose);
    }

    public JSONObject tsl(String pk) throws IOException {
      return new JSONObject(TSL);
    }

    private JSONObject write(String what) throws IOException {
      log.add("send:" + what);
      if (failWrite) throw new IOException("socket reset");
      return new JSONObject().put("code", 200).put("data", new JSONObject().put("failCount", execFailCount));
    }

    public JSONObject create(String fid, JSONObject draft) throws IOException {
      return write("create");
    }

    public JSONObject edit(String fid, String id, JSONObject draft) throws IOException {
      return write("edit");
    }

    public JSONObject status(String fid, String id, boolean enabled) throws IOException {
      return write(enabled ? "enable" : "disable");
    }

    public JSONObject delete(String fid, String id) throws IOException {
      return write("delete");
    }

    public JSONObject execute(String fid, String id) throws IOException {
      return write("execute");
    }

    RoutineOperations ops() {
      return new RoutineOperations(this, this, this, this, this);
    }

    long sends() {
      return log.stream().filter(s -> s.startsWith("send:")).count();
    }
  }

  private static void session(String token) throws Exception {
    Field f = SessionHolder.class.getDeclaredField("accessToken");
    f.setAccessible(true);
    f.set(null, token);
  }

  private static JSONObject entry(JSONObject backup) throws Exception {
    return RoutineOperations.find(backup, "F", "11");
  }

  public static void main(String[] args) throws Exception {
    World.TSL =
        new String(
            java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("app/src/debug/assets/demo-tsl.json")),
            java.nio.charset.StandardCharsets.UTF_8);
    session("test-token");
    JSONObject original = rule("Morning", "19.0");

    // 1. Edit: backup → before-save → one send → receipt → backup → after; verified readback.
    {
      World w = new World();
      JSONObject b0 = backup(true, true, original);
      JSONObject draft = rule("Morning", "20.0");
      w.backups.add(backup(true, true, original));
      w.backups.add(backup(true, true, rule("Morning", "20.0")));
      RoutineOperations.Outcome o = w.ops().perform("F", entry(b0), draft, "edit");
      check(o.confirmed, "edit should verify");
      check(w.sends() == 1, "exactly one send");
      check(
          w.log.toString()
              .equals("[backup, save:before-edit, send:edit, save:receipt-edit, backup, save:after-edit]"),
          "order " + w.log);
    }
    // 2. Readback mismatch → not confirmed, still exactly one send, no retry.
    {
      World w = new World();
      JSONObject b0 = backup(true, true, original);
      w.backups.add(backup(true, true, original));
      w.backups.add(backup(true, true, rule("Morning", "19.0")));
      RoutineOperations.Outcome o = w.ops().perform("F", entry(b0), rule("Morning", "21.0"), "edit");
      check(!o.confirmed, "mismatch must not confirm");
      check(w.sends() == 1, "no retry on mismatch");
    }
    // 3. Changed elsewhere since review → NotSent, zero sends.
    {
      World w = new World();
      JSONObject reviewed = backup(true, true, original);
      w.backups.add(backup(true, true, rule("Morning", "25.0")));
      try {
        w.ops().perform("F", entry(reviewed), rule("Morning", "20.0"), "edit");
        throw new AssertionError("expected NotSent");
      } catch (RoutineOperations.NotSentException e) {
        check(e.getMessage().contains("changed since inspection"), e.getMessage());
      }
      check(w.sends() == 0, "nothing sent on fingerprint drift");
    }
    // 4. Incomplete fresh backup → NotSent, zero sends, no before-save.
    {
      World w = new World();
      w.backups.add(backup(false, true, original));
      try {
        w.ops().perform("F", entry(backup(true, true, original)), null, "disable");
        throw new AssertionError("expected NotSent");
      } catch (RoutineOperations.NotSentException e) {
        check(e.getMessage().contains("incomplete"), e.getMessage());
      }
      check(w.sends() == 0 && !w.log.contains("save:before-disable"), "nothing sent/saved: " + w.log);
    }
    // 5. Send failure is NOT classified as NotSent (outcome unknown).
    {
      World w = new World();
      w.failWrite = true;
      w.backups.add(backup(true, true, original));
      try {
        w.ops().perform("F", entry(backup(true, true, original)), null, "disable");
        throw new AssertionError("expected IOException");
      } catch (RoutineOperations.NotSentException e) {
        throw new AssertionError("send failure must not be NotSent");
      } catch (IOException e) {
        check(e.getMessage().contains("socket reset"), e.getMessage());
      }
      check(w.sends() == 1, "single attempt");
    }
    // 6. Disable verified by summary status; enable mismatch not confirmed.
    {
      World w = new World();
      w.backups.add(backup(true, true, original));
      w.backups.add(backup(true, false, original));
      check(w.ops().perform("F", entry(backup(true, true, original)), null, "disable").confirmed, "disable verified");
      World w2 = new World();
      w2.backups.add(backup(true, false, original));
      w2.backups.add(backup(true, false, original));
      check(!w2.ops().perform("F", entry(backup(true, false, original)), null, "enable").confirmed, "enable unverified");
    }
    // 7. Delete verified only when absent afterwards.
    {
      World w = new World();
      w.backups.add(backup(true, true, original));
      w.backups.add(backup(true, true, null));
      check(w.ops().perform("F", entry(backup(true, true, original)), null, "delete").confirmed, "delete verified");
    }
    // 8. No session → NotSent before any backup.
    {
      session(null);
      World w = new World();
      try {
        w.ops().perform("F", entry(backup(true, true, original)), null, "disable");
        throw new AssertionError("expected NotSent");
      } catch (RoutineOperations.NotSentException e) {
        check(e.getMessage().contains("Session expired"), e.getMessage());
      }
      check(w.log.isEmpty(), "no backup without session");
      session("test-token");
    }
    // 9. Scene run: one execute, never "confirmed", fail count reported.
    {
      World w = new World();
      w.execFailCount = 2;
      JSONObject b = backup(true, true, original);
      w.backups.add(backup(true, true, original));
      RoutineOperations.Outcome o = w.ops().runScene("F", RoutineOperations.findScene(b, "F", "S1"));
      check(!o.confirmed && o.failCount == 2 && w.sends() == 1, "run outcome " + w.log);
    }
    // 10. Draft copy strips identities and keeps the name within 30 characters.
    {
      JSONObject copy =
          RoutineOperations.automationCopy(entry(backup(true, true, rule("A very long automation name xx", "19.0"))));
      check(!copy.has("automationId") && copy.getString("name").length() <= 30, "copy " + copy);
    }
    System.out.println("RoutineOperationsOfflineTest passed " + checks + " checks");
  }
}
