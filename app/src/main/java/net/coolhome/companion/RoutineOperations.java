package net.coolhome.companion;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * UI-free cloud routine mutations. Logic is lifted unchanged from the 0.4 AutomationActivity:
 * every change takes a fresh complete backup, verifies the target still matches what the user
 * reviewed (fingerprint), persists a private before-state backup, sends exactly once, then re-reads
 * the cloud configuration to verify. No automatic retries.
 */
public final class RoutineOperations {
  /** Persists private before/receipt/after snapshots. Must throw if the write fails. */
  public interface BackupSink {
    void save(String purpose, JSONObject data) throws IOException;
  }

  public interface Backups {
    JSONObject backupAll() throws IOException;
  }

  public interface Schemas {
    JSONObject tsl(String productKey) throws IOException;
  }

  public interface AutomationWrites {
    JSONObject create(String fid, JSONObject draft) throws IOException;

    JSONObject edit(String fid, String automationId, JSONObject draft) throws IOException;

    JSONObject status(String fid, String automationId, boolean enabled) throws IOException;

    JSONObject delete(String fid, String automationId) throws IOException;
  }

  public interface SceneWrites {
    JSONObject create(String fid, JSONObject draft) throws IOException;

    JSONObject edit(String fid, String sceneId, JSONObject draft) throws IOException;

    JSONObject delete(String fid, String sceneId) throws IOException;

    JSONObject execute(String fid, String sceneId) throws IOException;
  }

  /** Thrown when a change stopped before anything was sent to the cloud. */
  public static final class NotSentException extends IOException {
    public NotSentException(Throwable cause) {
      super(cause.getMessage() == null ? "Request failed" : cause.getMessage(), cause);
    }
  }

  private interface Step<T> {
    T run() throws Exception;
  }

  /** Runs the pre-submission phase; any failure there provably sent nothing. */
  private static <T> T beforeSend(Step<T> step) throws NotSentException {
    try {
      return step.run();
    } catch (NotSentException e) {
      throw e;
    } catch (Exception e) {
      throw new NotSentException(e);
    }
  }

  public static final class Outcome {
    public final boolean confirmed;
    public final JSONObject after;
    public final int failCount;

    Outcome(boolean confirmed, JSONObject after, int failCount) {
      this.confirmed = confirmed;
      this.after = after;
      this.failCount = failCount;
    }
  }

  private final Backups backups;
  private final Schemas schemas;
  private final AutomationWrites writes;
  private final SceneWrites sceneWrites;
  private final BackupSink sink;

  public RoutineOperations(
      Backups backups,
      Schemas schemas,
      AutomationWrites writes,
      SceneWrites sceneWrites,
      BackupSink sink) {
    this.backups = backups;
    this.schemas = schemas;
    this.writes = writes;
    this.sceneWrites = sceneWrites;
    this.sink = sink;
  }

  // ---------------------------------------------------------------- automations

  /** operation: create | edit | enable | disable | delete. baseline is the reviewed entry. */
  public Outcome perform(String fid, JSONObject baseline, JSONObject draft, String operation)
      throws Exception {
    final String id = beforeSend(() -> baseline.getString("id"));
    final JSONObject[] pre =
        beforeSend(
            () -> {
              if (fid == null)
                throw new IOException("This cloud interface requires a family context.");
              if (!SessionHolder.hasSession()) throw new IOException("Session expired");
              JSONObject before = backups.backupAll();
              if (!before.optBoolean("complete"))
                throw new IOException("Fresh backup is incomplete; no change was sent");
              JSONObject current = find(before, fid, id);
              if (current == null || !fingerprint(current).equals(fingerprint(baseline)))
                throw new IOException(
                    "This automation changed since inspection; refresh and review it again. No"
                        + " change sent.");
              sink.save("before-" + operation, before);
              if (Thread.currentThread().isInterrupted())
                throw new IOException("Cancelled before submission");
              return new JSONObject[] {before, current};
            });
    JSONObject current = pre[1];
    JSONObject receipt;
    switch (operation) {
      case "create":
        receipt = writes.create(fid, draft);
        break;
      case "edit":
        receipt = writes.edit(fid, id, draft);
        break;
      case "enable":
        receipt = writes.status(fid, id, true);
        break;
      case "disable":
        receipt = writes.status(fid, id, false);
        break;
      case "delete":
        receipt = writes.delete(fid, id);
        break;
      default:
        throw new IOException("Unknown operation");
    }
    sink.save("receipt-" + operation, receipt);
    JSONObject after = backups.backupAll();
    sink.save("after-" + operation, after);
    boolean verified = after.optBoolean("complete");
    String target = id;
    if (operation.equals("create")) {
      Object created = receipt.opt("data");
      if (created instanceof String || created instanceof Number) target = created.toString();
      else verified = false;
    }
    JSONObject actual = find(after, fid, target);
    if (operation.equals("delete")) verified &= actual == null;
    else if (actual == null) verified = false;
    else if (operation.equals("enable") || operation.equals("disable"))
      verified &= actual.getJSONObject("summary").optBoolean("status") == operation.equals("enable");
    else {
      JSONObject observed = actual.getJSONObject("response").getJSONObject("data");
      JSONObject old =
          operation.equals("create")
              ? new JSONObject()
              : current.getJSONObject("response").getJSONObject("data");
      verified &= changedValuesMatch(old, draft, observed);
    }
    return new Outcome(verified, after, 0);
  }

  // ---------------------------------------------------------------- scenes

  /** operation: create (baseline = source automation entry) | edit | delete. */
  public Outcome performScene(String fid, JSONObject baseline, JSONObject draft, String operation)
      throws Exception {
    final String id = beforeSend(() -> baseline.getString("id"));
    final boolean creating = operation.equals("create");
    JSONObject current =
        beforeSend(
            () -> {
              if (fid == null) throw new IOException("Scene management requires a family context.");
              if (!SessionHolder.hasSession()) throw new IOException("Session expired");
              JSONObject before = backups.backupAll();
              if (!before.optBoolean("complete"))
                throw new IOException("Fresh backup incomplete; no change sent");
              JSONObject found = creating ? find(before, fid, id) : findScene(before, fid, id);
              if (found == null
                  || !(creating
                      ? fingerprint(found).equals(fingerprint(baseline))
                      : sceneFingerprint(found).equals(sceneFingerprint(baseline))))
                throw new IOException(
                    "Source configuration changed; refresh and review again. No change sent.");
              sink.save("before-scene-" + operation, before);
              if (Thread.currentThread().isInterrupted())
                throw new IOException("Cancelled before submission");
              return found;
            });
    JSONObject receipt;
    if (creating) receipt = sceneWrites.create(fid, draft);
    else if (operation.equals("edit")) receipt = sceneWrites.edit(fid, id, draft);
    else if (operation.equals("delete")) receipt = sceneWrites.delete(fid, id);
    else throw new IOException("Unknown scene operation");
    sink.save("receipt-scene-" + operation, receipt);
    JSONObject after = backups.backupAll();
    sink.save("after-scene-" + operation, after);
    boolean verified = after.optBoolean("complete");
    String target = id;
    if (creating) {
      Object returned = receipt.opt("data");
      if (returned instanceof String || returned instanceof Number) target = returned.toString();
      else verified = false;
    }
    JSONObject actual = findScene(after, fid, target);
    if (operation.equals("delete")) verified &= actual == null;
    else if (actual == null) verified = false;
    else
      verified &=
          changedValuesMatch(
              creating ? new JSONObject() : current.getJSONObject("response").getJSONObject("data"),
              draft,
              actual.getJSONObject("response").getJSONObject("data"));
    return new Outcome(verified, after, 0);
  }

  /** Requests one cloud execution. confirmed=false always: acceptance is not device feedback. */
  public Outcome runScene(String fid, JSONObject baseline) throws Exception {
    final String id = beforeSend(() -> baseline.getString("id"));
    JSONObject before =
        beforeSend(
            () -> {
              if (fid == null) throw new IOException("Scene execution requires a family context.");
              if (!SessionHolder.hasSession()) throw new IOException("Session expired");
              JSONObject fresh = backups.backupAll();
              if (!fresh.optBoolean("complete"))
                throw new IOException("Fresh backup is incomplete; no execution request sent");
              JSONObject current = findScene(fresh, fid, id);
              if (current == null || !sceneFingerprint(current).equals(sceneFingerprint(baseline)))
                throw new IOException(
                    "Scene changed; refresh and review all actions again. No execution requested.");
              JSONObject activeScene = current.getJSONObject("response").getJSONObject("data");
              Map<String, JSONObject> safeSchemas = new java.util.HashMap<>();
              JSONArray sceneDevices =
                  activeScene.getJSONObject("sceneInfo").getJSONArray("metaDataList");
              for (int k = 0; k < sceneDevices.length(); k++) {
                String pk = sceneDevices.getJSONObject(k).getString("productKey");
                if (!safeSchemas.containsKey(pk))
                  safeSchemas.put(pk, schemas.tsl(pk).getJSONObject("data"));
              }
              SceneDraft.validate(activeScene, safeSchemas);
              sink.save("before-scene-run", fresh);
              if (Thread.currentThread().isInterrupted())
                throw new IOException("Cancelled before submission");
              return fresh;
            });
    JSONObject receipt = sceneWrites.execute(fid, id);
    sink.save("receipt-scene-run", receipt);
    JSONObject result = receipt.optJSONObject("data");
    int failures = result == null ? -1 : result.optInt("failCount", -1);
    return new Outcome(false, before, failures);
  }

  // ---------------------------------------------------------------- drafts

  /** A new automation draft copied from a complete existing rule (identities stripped). */
  public static JSONObject automationCopy(JSONObject entry) throws JSONException {
    JSONObject draft =
        new JSONObject(entry.getJSONObject("response").getJSONObject("data").toString());
    draft.remove("automationId");
    String copyName = draft.optString("name") + " copy";
    draft.put("name", copyName.length() > 30 ? copyName.substring(0, 30) : copyName);
    JSONArray actions = draft.getJSONArray("actions");
    for (int i = 0; i < actions.length(); i++) actions.getJSONObject(i).remove("id");
    JSONArray sourceConditions = draft.getJSONArray("conditions");
    for (int i = 0; i < sourceConditions.length(); i++)
      sourceConditions.getJSONObject(i).remove("id");
    return draft;
  }

  public static void validateDraft(
      JSONObject draft, Map<String, JSONObject> schemas, JSONObject original, boolean creating)
      throws Exception {
    AutomationActionPolicy.validateAutomationActions(draft, original, creating);
    String name = draft.optString("name").trim();
    if (name.isEmpty() || name.length() > 30)
      throw new IllegalArgumentException("Enter a name of 1–30 characters");
    JSONArray conditions = draft.getJSONArray("conditions"),
        actions = draft.getJSONArray("actions");
    if (conditions.length() == 0 || actions.length() == 0)
      throw new IllegalArgumentException("At least one trigger and action is required");
    for (int i = 0; i < conditions.length(); i++) {
      JSONObject timer = conditions.getJSONObject(i).optJSONObject("timer");
      if (timer != null) {
        if (!timer.optString("time").matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
          throw new IllegalArgumentException("Invalid schedule time");
        String days = timer.optString("dayOfWeek");
        if (!days.isEmpty()
            && (!days.matches("[1-7](,[1-7])*")
                || new HashSet<>(Arrays.asList(days.split(","))).size() != days.split(",").length))
          throw new IllegalArgumentException("Invalid weekdays");
        int expectedType = days.isEmpty() ? 0 : (days.equals("1,2,3,4,5,6,7") ? 1 : 2);
        if (timer.optInt("type", -1) != expectedType)
          throw new IllegalArgumentException("Schedule repeat type must match selected weekdays");
        java.time.ZoneOffset.of(timer.getString("timeZone"));
      }
    }
    for (int i = 0; i < actions.length(); i++) {
      JSONObject action = actions.getJSONObject(i);
      if (creating && action.optInt("type", -1) != 2)
        throw new IllegalArgumentException(
            "New rules may only copy verified ordinary-device property actions");
      JSONArray properties = action.optJSONArray("property");
      if (properties == null) {
        if (!creating && equivalent(action, original.getJSONArray("actions").opt(i))) continue;
        throw new IllegalArgumentException("Unverified action structure");
      }
      JSONObject schema = schemas.get(action.optString("productKey"));
      Set<String> codes = new HashSet<>();
      for (int k = 0; k < properties.length(); k++) {
        JSONObject property = properties.getJSONObject(k);
        String code = property.getString("code");
        if (!AutomationActionPolicy.stable(code)) {
          JSONObject prior = originalActionProperty(original, i, code);
          if (!creating && prior != null && equivalent(prior, property)) continue;
          throw new IllegalArgumentException(
              "Unverified maintenance or experimental action is blocked: " + code);
        }
        if (!codes.add(code)) throw new IllegalArgumentException("Duplicate action property");
        JSONObject spec = findProperty(schema, code);
        if (spec == null
            || !"RW".equals(spec.optString("subType"))
            || spec.optInt("id") != property.optInt("id")
            || !spec.optString("dataType").equals(property.optString("dataType")))
          throw new IllegalArgumentException("Unverified action property: " + code);
        validValue(spec, property.getString("value"));
        if ("temp_set".equals(code)) {
          double value = Double.parseDouble(property.getString("value"));
          boolean fahrenheit = "1".equals(temperatureUnit(action));
          if (value < (fahrenheit ? 61 : 16) || value > (fahrenheit ? 88 : 31))
            throw new IllegalArgumentException("Temperature outside the supported panel range");
        }
      }
    }
  }

  public static void sameTopology(JSONObject original, JSONObject updated) throws Exception {
    JSONArray a = original.getJSONArray("actions"), b = updated.getJSONArray("actions");
    if (a.length() != b.length())
      throw new IllegalArgumentException("Retain the existing action structure");
    for (int i = 0; i < a.length(); i++) {
      JSONObject x = a.getJSONObject(i), y = b.getJSONObject(i);
      for (String key : new String[] {"productKey", "deviceKey", "sceneId", "type", "id"})
        if (!equivalent(x.opt(key), y.opt(key)))
          throw new IllegalArgumentException("Action identities and types must stay the same");
      JSONArray xp = x.optJSONArray("property"), yp = y.optJSONArray("property");
      if ((xp == null) != (yp == null) || xp != null && xp.length() != yp.length())
        throw new IllegalArgumentException("Retain existing properties");
      if (xp != null)
        for (int k = 0; k < xp.length(); k++)
          for (String key : new String[] {"code", "id", "dataType"})
            if (!equivalent(xp.getJSONObject(k).opt(key), yp.getJSONObject(k).opt(key)))
              throw new IllegalArgumentException("Property identities must stay the same");
    }
    if (!equivalent(original.opt("automationId"), updated.opt("automationId")))
      throw new IllegalArgumentException("Automation identity must stay the same");
  }

  public static void validValue(JSONObject schema, String value) throws Exception {
    JSONArray enums = schema.optJSONArray("specs");
    if (enums != null) {
      for (int i = 0; i < enums.length(); i++)
        if (value.equals(enums.getJSONObject(i).optString("value"))) return;
      throw new IllegalArgumentException("Unsupported value for " + schema.optString("name"));
    }
    JSONObject bounds = schema.optJSONObject("specs");
    if (bounds == null) throw new IllegalArgumentException("Unsupported value type");
    BigDecimal n = new BigDecimal(value),
        min = new BigDecimal(bounds.getString("min")),
        max = new BigDecimal(bounds.getString("max")),
        step = new BigDecimal(bounds.getString("step"));
    if (n.compareTo(min) < 0
        || n.compareTo(max) > 0
        || step.signum() <= 0
        || n.subtract(min).remainder(step).signum() != 0)
      throw new IllegalArgumentException(
          "Value outside supported range or step for " + schema.optString("name"));
  }

  // ---------------------------------------------------------------- lookup / comparison

  public static JSONObject find(JSONObject snapshot, String fid, String id) throws Exception {
    JSONArray scopes = snapshot.getJSONArray("scopes");
    for (int i = 0; i < scopes.length(); i++) {
      JSONObject scope = scopes.getJSONObject(i);
      if (!fid.equals(scope.optString("fid"))) continue;
      JSONArray rows = scope.getJSONObject("automations").getJSONArray("details");
      for (int k = 0; k < rows.length(); k++) {
        JSONObject row = rows.getJSONObject(k);
        if (id.equals(row.optString("id"))) return row;
      }
    }
    return null;
  }

  public static JSONObject findScene(JSONObject snapshot, String fid, String id) throws Exception {
    JSONArray scopes = snapshot.getJSONArray("scopes");
    for (int i = 0; i < scopes.length(); i++) {
      JSONObject scope = scopes.getJSONObject(i);
      if (!fid.equals(scope.optString("fid"))) continue;
      JSONArray entries = scope.getJSONObject("scenes").getJSONArray("details");
      for (int k = 0; k < entries.length(); k++) {
        JSONObject entry = entries.getJSONObject(k);
        if (id.equals(entry.optString("id"))) return entry;
      }
    }
    return null;
  }

  static String fingerprint(JSONObject entry) throws Exception {
    return AutomationRepository.canonical(entry.getJSONObject("response").getJSONObject("data"))
        + "|"
        + entry.getJSONObject("summary").get("status");
  }

  static String sceneFingerprint(JSONObject entry) throws Exception {
    return AutomationRepository.canonical(entry.getJSONObject("response").getJSONObject("data"));
  }

  static boolean equivalent(Object a, Object b) throws JSONException {
    if (a == null) a = JSONObject.NULL;
    if (b == null) b = JSONObject.NULL;
    return AutomationRepository.canonical(a).equals(AutomationRepository.canonical(b));
  }

  static boolean changedValuesMatch(Object old, Object desired, Object actual) throws Exception {
    if (equivalent(old, desired)) return true;
    if (desired instanceof JSONObject) {
      if (!(actual instanceof JSONObject)) return false;
      JSONObject d = (JSONObject) desired,
          a = (JSONObject) actual,
          o = old instanceof JSONObject ? (JSONObject) old : new JSONObject();
      Iterator<String> keys = d.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        if (key.equals("fid")
            || key.equals("automationId")
            || key.equals("id")
            || key.equals("subName")) continue;
        if (!changedValuesMatch(o.opt(key), d.opt(key), a.opt(key))) return false;
      }
      Iterator<String> removed = o.keys();
      while (removed.hasNext()) {
        String key = removed.next();
        if (!d.has(key) && a.has(key) && !key.equals("automationId") && !key.equals("fid"))
          return false;
      }
      return true;
    }
    if (desired instanceof JSONArray) {
      if (!(actual instanceof JSONArray)) return false;
      JSONArray d = (JSONArray) desired,
          a = (JSONArray) actual,
          o = old instanceof JSONArray ? (JSONArray) old : new JSONArray();
      if (d.length() != a.length()) return false;
      for (int i = 0; i < d.length(); i++)
        if (!changedValuesMatch(o.opt(i), d.get(i), a.get(i))) return false;
      return true;
    }
    return equivalent(desired, actual);
  }

  public static JSONObject findProperty(JSONObject schema, String code) {
    JSONArray rows = schema == null ? null : schema.optJSONArray("properties");
    if (rows != null)
      for (int i = 0; i < rows.length(); i++) {
        JSONObject p = rows.optJSONObject(i);
        if (p != null && code.equals(p.optString("code"))) return p;
      }
    return null;
  }

  public static String temperatureUnit(JSONObject action) {
    JSONArray props = action.optJSONArray("property");
    if (props != null)
      for (int i = 0; i < props.length(); i++) {
        JSONObject p = props.optJSONObject(i);
        if (p != null && "temp_unit".equals(p.optString("code"))) return p.optString("value");
      }
    return "0";
  }

  private static JSONObject originalActionProperty(JSONObject rule, int index, String code)
      throws JSONException {
    JSONArray actions = rule.optJSONArray("actions");
    JSONObject action = actions == null ? null : actions.optJSONObject(index);
    JSONArray properties = action == null ? null : action.optJSONArray("property");
    if (properties != null)
      for (int i = 0; i < properties.length(); i++) {
        JSONObject property = properties.optJSONObject(i);
        if (property != null && code.equals(property.optString("code"))) return property;
      }
    return null;
  }
}
