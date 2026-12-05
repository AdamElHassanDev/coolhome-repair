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

    /** Official batchAddCommonScene / batchDeleteCommonScene with one id (CreateSceneViewModel:423-480). */
    default JSONObject favourite(String fid, String sceneId, boolean on) throws IOException {
      throw new IOException("Favourites are not supported here");
    }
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

  /**
   * operation: create | edit | enable | disable | delete. baseline is the reviewed entry; for create
   * it is the duplicated source rule, or null for a rule built from scratch.
   */
  public Outcome perform(String fid, JSONObject baseline, JSONObject draft, String operation)
      throws Exception {
    final boolean fresh = baseline == null;
    final String id =
        beforeSend(
            () -> {
              if (fresh && !operation.equals("create"))
                throw new IOException("Choose an automation first");
              return fresh ? null : baseline.getString("id");
            });
    final JSONObject[] pre =
        beforeSend(
            () -> {
              if (fid == null)
                throw new IOException("This cloud interface requires a family context.");
              if (!SessionHolder.hasSession()) throw new IOException("Session expired");
              JSONObject before = backups.backupAll();
              if (!before.optBoolean("complete"))
                throw new IOException("Fresh backup is incomplete; no change was sent");
              JSONObject current = fresh ? null : find(before, fid, id);
              if (!fresh && (current == null || !fingerprint(current).equals(fingerprint(baseline))))
                throw new IOException(
                    "This automation changed since inspection; refresh and review it again. No"
                        + " change sent.");
              if (operation.equals("create")) checkSceneActions(before, fid, draft);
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
    JSONObject actual = target == null ? null : find(after, fid, target);
    if (operation.equals("delete")) verified &= actual == null;
    else if (actual == null) verified = false;
    else if (operation.equals("enable") || operation.equals("disable"))
      verified &= actual.getJSONObject("summary").optBoolean("status") == operation.equals("enable");
    else {
      JSONObject observed = actual.getJSONObject("response").getJSONObject("data");
      if (fresh) verified &= sameMeaning(draft, observed);
      else {
        JSONObject old =
            operation.equals("create")
                ? new JSONObject()
                : current.getJSONObject("response").getJSONObject("data");
        verified &= changedValuesMatch(old, draft, observed);
      }
    }
    return new Outcome(verified, after, 0);
  }

  /**
   * Before a test run (POST automation/test actuates the devices): a fresh complete backup, then the
   * same checks as creating the rule, including that every "run a scene" step points at a scene of
   * this home that passes the run checks. Nothing is saved. Failures are NotSentException.
   */
  public void checkBeforeTest(String fid, JSONObject draft) throws NotSentException {
    beforeSend(
        () -> {
          if (fid == null) throw new IOException("This cloud interface requires a family context.");
          if (!SessionHolder.hasSession()) throw new IOException("Session expired");
          AutomationActionPolicy.validateAutomationActions(draft, null, true);
          JSONObject before = backups.backupAll();
          if (!before.optBoolean("complete"))
            throw new IOException("Fresh backup is incomplete; no change was sent");
          checkSceneActions(before, fid, draft);
          return null;
        });
  }

  /** A "run scene" action may only point at a scene of the same home that passes the run checks. */
  private void checkSceneActions(JSONObject snapshot, String fid, JSONObject draft)
      throws Exception {
    JSONArray actions = draft == null ? null : draft.optJSONArray("actions");
    if (actions == null) return;
    for (int i = 0; i < actions.length(); i++) {
      JSONObject action = actions.getJSONObject(i);
      if (action.optInt("type", -1) != 4) continue;
      JSONObject scene = findScene(snapshot, fid, action.optString("sceneId"));
      JSONObject data =
          scene == null ? null : scene.optJSONObject("response") == null ? null : scene.getJSONObject("response").optJSONObject("data");
      if (data == null)
        throw new IOException("A scene used by this automation no longer exists. Refresh and choose again.");
      Map<String, JSONObject> safe = new java.util.HashMap<>();
      JSONArray devices = data.getJSONObject("sceneInfo").getJSONArray("metaDataList");
      for (int k = 0; k < devices.length(); k++) {
        String pk = devices.getJSONObject(k).getString("productKey");
        if (!safe.containsKey(pk)) safe.put(pk, schemas.tsl(pk).getJSONObject("data"));
      }
      SceneDraft.validate(data, safe);
    }
  }

  // ---------------------------------------------------------------- scenes

  /**
   * operation: create (baseline = source automation entry, or null for a scene built from scratch) |
   * edit | delete.
   */
  public Outcome performScene(String fid, JSONObject baseline, JSONObject draft, String operation)
      throws Exception {
    final boolean creating = operation.equals("create");
    final boolean fresh = baseline == null;
    final String id =
        beforeSend(
            () -> {
              if (fresh && !creating) throw new IOException("Choose a scene first");
              return fresh ? null : baseline.getString("id");
            });
    JSONObject current =
        beforeSend(
            () -> {
              if (fid == null) throw new IOException("Scene management requires a family context.");
              if (!SessionHolder.hasSession()) throw new IOException("Session expired");
              JSONObject before = backups.backupAll();
              if (!before.optBoolean("complete"))
                throw new IOException("Fresh backup incomplete; no change sent");
              JSONObject found = null;
              if (!fresh) {
                found = creating ? find(before, fid, id) : findScene(before, fid, id);
                if (found == null
                    || !(creating
                        ? fingerprint(found).equals(fingerprint(baseline))
                        : sceneFingerprint(found).equals(sceneFingerprint(baseline))))
                  throw new IOException(
                      "Source configuration changed; refresh and review again. No change sent.");
              }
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
    JSONObject actual = target == null ? null : findScene(after, fid, target);
    if (operation.equals("delete")) verified &= actual == null;
    else if (actual == null) verified = false;
    else if (fresh)
      verified &= SceneDraft.sameMeaning(draft, actual.getJSONObject("response").getJSONObject("data"));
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

  /**
   * Marks a saved scene as a favourite ("common") scene or removes it, as the official scene editor
   * does immediately on the star (CreateSceneActivity:203-213 → addCommon / removeCommon). Same
   * pipeline as other changes: fresh complete backup, fingerprint guard, durable before-backup, one
   * request, receipt, re-read. Confirmed only when the receipt lists the id as succeeded and the
   * re-read scene's isCommon matches.
   */
  public Outcome performFavourite(String fid, JSONObject baseline, boolean on) throws Exception {
    final String id = beforeSend(() -> baseline.getString("id"));
    beforeSend(
        () -> {
          if (fid == null) throw new IOException("This cloud interface requires a family context.");
          if (!SessionHolder.hasSession()) throw new IOException("Session expired");
          JSONObject fresh = backups.backupAll();
          if (!fresh.optBoolean("complete"))
            throw new IOException("Fresh backup is incomplete; no change was sent");
          JSONObject current = findScene(fresh, fid, id);
          if (current == null || !sceneFingerprint(current).equals(sceneFingerprint(baseline)))
            throw new IOException(
                "This scene changed since inspection; refresh and review it again. No change sent.");
          sink.save("before-favourite", fresh);
          if (Thread.currentThread().isInterrupted())
            throw new IOException("Cancelled before submission");
          return fresh;
        });
    JSONObject receipt = sceneWrites.favourite(fid, id, on);
    sink.save("receipt-favourite", receipt);
    boolean listed = false;
    JSONObject data = receipt.optJSONObject("data");
    JSONArray ok = data == null ? null : data.optJSONArray("successList");
    for (int i = 0; ok != null && i < ok.length(); i++) {
      Object row = ok.opt(i);
      String rowId = row instanceof JSONObject ? ((JSONObject) row).optString("sceneId") : String.valueOf(row);
      if (id.equals(rowId)) listed = true;
    }
    JSONObject after = backups.backupAll();
    sink.save("after-favourite", after);
    JSONObject actual = findScene(after, fid, id);
    boolean verified =
        after.optBoolean("complete")
            && listed
            && actual != null
            && actual.getJSONObject("response").getJSONObject("data").optBoolean("isCommon") == on;
    return new Outcome(verified, after, 0);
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

  // ---------------------------------------------------------------- drafts from scratch
  // Shapes follow the official V1.2.5 editor: AutoEditViewModel.getEmptyDefaultAuto (new model),
  // TimerUtils.getTimerModel (timer), actionAddNewDone / actionsUpdateWithSceneIds (actions),
  // conditionAddNewDone (device condition) and SaveAutoModel (POST automation/save, Gson without
  // nulls). Rows carry no "id"; sort starts at 1.

  /** Official AutoConstants.SatisfyType: 1 = any trigger, 2 = all conditions. */
  public static final int MATCH_ANY = 1, MATCH_ALL = 2;

  /** The official client's offset spelling (QuecTimeZoneUtil.getTimeZoneInfo): "GMT+03:00". */
  public static String officialZone(java.time.ZoneOffset offset) {
    int minutes = offset.getTotalSeconds() / 60;
    return String.format(
        java.util.Locale.US,
        "GMT%s%02d:%02d",
        minutes < 0 ? "-" : "+",
        Math.abs(minutes) / 60,
        Math.abs(minutes) % 60);
  }

  /** Accepts "+03:00", "GMT+03:00", "UTC+03:00", "GMT" and "Z". */
  public static java.time.ZoneOffset offset(String zone) {
    if (zone == null) throw new IllegalArgumentException("Missing time zone");
    String z = zone.trim();
    if (z.startsWith("GMT") || z.startsWith("UTC")) z = z.substring(3);
    if (z.isEmpty()) return java.time.ZoneOffset.UTC;
    try {
      return java.time.ZoneOffset.of(z);
    } catch (java.time.DateTimeException e) {
      throw new IllegalArgumentException("Invalid time zone " + zone);
    }
  }

  public static JSONObject newAutomation(String name, int match, java.time.ZoneOffset zone)
      throws JSONException {
    if (match != MATCH_ANY && match != MATCH_ALL) throw new IllegalArgumentException("Invalid match");
    return new JSONObject()
        .put("name", name == null ? "" : name.trim())
        .put("nameType", 2)
        .put("conditionType", match)
        .put(
            "precondition",
            new JSONObject()
                .put("effectTimeType", 2)
                .put("effectDateType", 0)
                .put("effectDate", "")
                .put("location", "")
                .put("timeZone", officialZone(zone)))
        .put("conditions", new JSONArray())
        .put("actions", new JSONArray());
  }

  /** days: subset of 1..7 (1 = Monday); empty = once. */
  public static JSONObject timerCondition(String time, Set<Integer> days, java.time.ZoneOffset zone)
      throws JSONException {
    if (time == null || !time.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
      throw new IllegalArgumentException("Time must be HH:mm");
    java.util.TreeSet<Integer> sorted = new java.util.TreeSet<>(days);
    StringBuilder list = new StringBuilder();
    for (int d : sorted) {
      if (d < 1 || d > 7) throw new IllegalArgumentException("Invalid weekday");
      if (list.length() > 0) list.append(',');
      list.append(d);
    }
    String dayOfWeek = list.toString();
    int type = dayOfWeek.isEmpty() ? 0 : dayOfWeek.equals("1,2,3,4,5,6,7") ? 1 : 2;
    return new JSONObject()
        .put("type", 1)
        .put(
            "timer",
            new JSONObject()
                .put("type", type)
                .put("time", time)
                .put("dayOfWeek", dayOfWeek)
                .put("timeZone", officialZone(zone)))
        .put("tempUnitValue", "0");
  }

  /**
   * "Set the AC" action (type 2). settings go through AutomationActionPolicy.acSettings and every
   * value is checked against the product TSL. Values are strings, as in AutoProductTSLModel.
   */
  public static JSONObject deviceAction(
      String pk, String dk, String deviceName, JSONObject schema, Map<String, String> settings)
      throws Exception {
    return deviceAction(2, pk, dk, deviceName, schema, settings, false);
  }

  /**
   * "Set a device group" action (type 3, ActionType.GROUP_PROPERTY). The official device list marks
   * a row with a gdid as a group and sends productKey + deviceKey = gdid
   * (PhilipschSceneDeviceListFragment:156-159; AutoEditViewModel:1313). Same rules as one AC.
   */
  public static JSONObject groupAction(
      String pk, String gdid, String groupName, JSONObject schema, Map<String, String> settings)
      throws Exception {
    return deviceAction(3, pk, gdid, groupName, schema, settings, true);
  }

  /**
   * [type] 2 (one device) or 3 (group). With [officialResets] the stable part of the official
   * dialog's appended resets is added (AutomationActionPolicy.withOfficialResets) where this model
   * has the property and accepts the value.
   */
  public static JSONObject deviceAction(
      int type,
      String pk,
      String dk,
      String deviceName,
      JSONObject schema,
      Map<String, String> settings,
      boolean officialResets)
      throws Exception {
    if (type != 2 && type != 3) throw new IllegalArgumentException("Invalid action type");
    if (pk == null || pk.isEmpty() || dk == null || dk.isEmpty())
      throw new IllegalArgumentException(type == 3 ? "Choose a device group" : "Choose an air conditioner");
    if (schema == null) throw new IllegalArgumentException("Device capability schema is unavailable");
    Map<String, String> values = AutomationActionPolicy.acSettings(settings);
    if (officialResets) {
      Map<String, String> withResets = AutomationActionPolicy.withOfficialResets(values);
      for (Map.Entry<String, String> e : withResets.entrySet()) {
        if (values.containsKey(e.getKey())) continue;
        JSONObject spec = findProperty(schema, e.getKey());
        if (spec == null || !"RW".equals(spec.optString("subType"))) continue;
        try {
          validValue(spec, e.getValue());
        } catch (Exception ignored) {
          continue;
        }
        values.put(e.getKey(), e.getValue());
      }
    }
    String unit = values.containsKey("temp_unit") ? values.get("temp_unit") : "0";
    JSONArray properties = new JSONArray();
    for (Map.Entry<String, String> e : values.entrySet()) {
      JSONObject spec = findProperty(schema, e.getKey());
      if (spec == null || !"RW".equals(spec.optString("subType")))
        throw new IllegalArgumentException("This AC doesn't support " + e.getKey());
      validValue(spec, e.getValue());
      if (e.getKey().equals("temp_set")) {
        // Official getAutoProperty: 16–31 °C in 0.5 steps, 61–88 °F in whole degrees.
        BigDecimal t = new BigDecimal(e.getValue());
        boolean f = "1".equals(unit);
        if (t.compareTo(new BigDecimal(f ? "61" : "16")) < 0
            || t.compareTo(new BigDecimal(f ? "88" : "31")) > 0
            || (f && t.stripTrailingZeros().scale() > 0))
          throw new IllegalArgumentException("Temperature outside the supported panel range");
      }
      JSONObject property =
          new JSONObject()
              .put("id", spec.getInt("id"))
              .put("code", e.getKey())
              .put("name", spec.optString("name", e.getKey()))
              .put("dataType", spec.getString("dataType"))
              .put("value", e.getValue());
      String label = SceneDraft.optionName(spec, e.getValue());
      if (e.getKey().equals("temp_set")) {
        String u = "1".equals(unit) ? "°F" : "°C";
        property.put("unit", u).put("subName", e.getValue() + u);
      } else if (label != null) property.put("subName", label);
      properties.put(property);
    }
    return new JSONObject()
        .put("type", type)
        .put("productKey", pk)
        .put("deviceKey", dk)
        .put("name", deviceName == null || deviceName.trim().isEmpty() ? (type == 3 ? "Device group" : "Air conditioner") : deviceName.trim())
        .put("property", properties)
        .put("tempUnitValue", unit);
  }

  /**
   * Delay step (type 1). Official: new QuecAutomationActionModel(1, …, delayTime, sort) with
   * tempUnitValue left at its "0" default (AutoEditViewModel:1334); seconds, 1..3599 (DelayPop).
   */
  public static JSONObject delayAction(int seconds) throws JSONException {
    if (seconds < 1 || seconds > AutomationActionPolicy.MAX_DELAY_SECONDS)
      throw new IllegalArgumentException("A delay must be between 1 second and 59 minutes 59 seconds");
    return new JSONObject().put("type", 1).put("delayTime", seconds).put("tempUnitValue", "0");
  }

  // ---------------------------------------------------------------- active hours (precondition)
  // QuecAutomationPreconditionModel; EffectTimeActivity / SelectDateDialog / EffectTimeUtil.

  /** Official AutoConstants.EffectTimeType. */
  public static final int EFFECT_DAYTIME = 0, EFFECT_NIGHT = 1, EFFECT_ALL_DAY = 2, EFFECT_WINDOW = 3;

  /** Official AutoConstants.EffectDateType. */
  public static final int DATES_EVERY_DAY = 0, DATES_WEEKLY = 1, DATES_MONTHLY = 2, DATES_PERIOD = 3;

  /**
   * Builds a precondition. Daytime/night need the home's coordinates ("lng,lat", the family's
   * familyCoordinates; EffectTimeActivity:60, :88); otherwise location stays "" as in the official
   * default model. start/end ("HH:mm") only for a custom window; they are dropped otherwise
   * (EffectTimeActivity:101-104). effectDate: "" every day, "1".."7" weekly (1 = Monday),
   * "1".."31" monthly, "MM/dd - MM/dd" for a date range (SelectWeekDialog:108, SelectDayDialog,
   * SelectPeriodDialog:280). regionName (a reverse-geocoded city) is not sent.
   */
  public static JSONObject precondition(
      int timeType,
      String start,
      String end,
      int dateType,
      String date,
      String location,
      java.time.ZoneOffset zone)
      throws JSONException {
    return precondition(timeType, start, end, dateType, date, location, officialZone(zone));
  }

  /** As above with the offset spelled as given (an edited rule keeps its stored spelling). */
  public static JSONObject precondition(
      int timeType,
      String start,
      String end,
      int dateType,
      String date,
      String location,
      String zone)
      throws JSONException {
    offset(zone);
    JSONObject p =
        new JSONObject()
            .put("effectTimeType", timeType)
            .put("effectDateType", dateType)
            .put("effectDate", dateType == DATES_EVERY_DAY || date == null ? "" : date.trim())
            .put(
                "location",
                (timeType == EFFECT_DAYTIME || timeType == EFFECT_NIGHT) && location != null
                    ? location.trim()
                    : "")
            .put("timeZone", zone.trim());
    if (timeType == EFFECT_WINDOW) p.put("startTime", start).put("endTime", end);
    validatePrecondition(p, new JSONArray());
    return p;
  }

  private static int minutes(String hhmm) {
    if (hhmm == null || !hhmm.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
      throw new IllegalArgumentException("Times must be HH:mm");
    return Integer.parseInt(hhmm.substring(0, 2)) * 60 + Integer.parseInt(hhmm.substring(3));
  }

  /** True for a missing or all-default precondition (all day, every day). */
  public static boolean isDefaultPrecondition(JSONObject p) {
    return p == null
        || (p.optInt("effectTimeType", EFFECT_ALL_DAY) == EFFECT_ALL_DAY
            && p.optInt("effectDateType", DATES_EVERY_DAY) == DATES_EVERY_DAY);
  }

  /**
   * Official checks: daytime/night need a location (EffectTimeActivity:88); a custom window needs
   * both times (:90-97); time triggers must fall inside it, an overnight window (start after end)
   * wrapping midnight (EffectTimeUtil.validateTime / validateTimeOut; AutoEditViewModel:1684 warns
   * -4 when adding such a timer); with "weekly" every weekday-timer must include that day
   * (validateTimeWeek). A date range must not end before it starts (SelectPeriodDialog:273).
   */
  public static void validatePrecondition(JSONObject p, JSONArray conditions) {
    if (p == null) return;
    int timeType = p.optInt("effectTimeType", -1), dateType = p.optInt("effectDateType", -1);
    if (timeType < 0 || timeType > 3) throw new IllegalArgumentException("Invalid active hours");
    if (dateType < 0 || dateType > 3) throw new IllegalArgumentException("Invalid active days");
    if (timeType == EFFECT_DAYTIME || timeType == EFFECT_NIGHT) {
      String loc = p.optString("location", "").trim();
      if (!loc.matches("-?[0-9]{1,3}(\\.[0-9]+)?,\\s*-?[0-9]{1,3}(\\.[0-9]+)?"))
        throw new IllegalArgumentException(
            "Daytime and night need the home's location. Set it in the home's settings, or pick a time window.");
    }
    Integer start = null, end = null;
    if (timeType == EFFECT_WINDOW) {
      start = minutes(p.isNull("startTime") ? null : p.optString("startTime"));
      end = minutes(p.isNull("endTime") ? null : p.optString("endTime"));
    } else if (!p.optString("startTime", "").trim().isEmpty() && !p.isNull("startTime")
        || !p.optString("endTime", "").trim().isEmpty() && !p.isNull("endTime"))
      throw new IllegalArgumentException("Start and end times belong to a custom window only");
    String date = p.optString("effectDate", "");
    switch (dateType) {
      case DATES_WEEKLY:
        if (!date.matches("[1-7]")) throw new IllegalArgumentException("Pick a weekday");
        break;
      case DATES_MONTHLY:
        if (!date.matches("[1-9]|[12][0-9]|3[01]")) throw new IllegalArgumentException("Pick a day of the month");
        break;
      case DATES_PERIOD:
        java.util.regex.Matcher m =
            java.util.regex.Pattern.compile("(\\d{2})/(\\d{2}) - (\\d{2})/(\\d{2})").matcher(date);
        if (!m.matches()) throw new IllegalArgumentException("Dates must be MM/dd - MM/dd");
        int m1 = Integer.parseInt(m.group(1)), d1 = Integer.parseInt(m.group(2));
        int m2 = Integer.parseInt(m.group(3)), d2 = Integer.parseInt(m.group(4));
        if (m1 < 1 || m1 > 12 || m2 < 1 || m2 > 12 || d1 < 1 || d1 > 31 || d2 < 1 || d2 > 31)
          throw new IllegalArgumentException("Invalid date");
        if (m2 < m1 || (m2 == m1 && d2 < d1))
          throw new IllegalArgumentException("The end date must not be before the start date");
        break;
      default:
        break;
    }
    offset(p.optString("timeZone", "GMT"));
    if (conditions == null) return;
    for (int i = 0; i < conditions.length(); i++) {
      JSONObject timer = conditions.optJSONObject(i) == null ? null : conditions.optJSONObject(i).optJSONObject("timer");
      if (timer == null || timer.isNull("time")) continue;
      if (start != null) {
        int t = minutes(timer.optString("time"));
        boolean inside = start > end ? !(t < start && t > end) : t >= start && t <= end;
        if (!inside)
          throw new IllegalArgumentException(
              "The time " + timer.optString("time") + " is outside the active hours. Change one of them.");
      }
      if (dateType == DATES_WEEKLY && timer.optInt("type") == 2
          && !Arrays.asList(timer.optString("dayOfWeek").split(",")).contains(date))
        throw new IllegalArgumentException(
            "A time trigger doesn't repeat on the active weekday. Change one of them.");
    }
  }

  // ---------------------------------------------------------------- default name, test run

  /**
   * Name used when the user leaves it blank (nameType 1). Mirrors AutoUtils.getDefaultName: the only
   * trigger or "N triggers", "execute", the only step or "N actions" (strings quec_auto_condition_num,
   * quec_exe, quec_auto_task_num); trimmed to the 30-character name limit.
   */
  public static String defaultName(JSONObject draft) {
    JSONArray c = draft.optJSONArray("conditions"), a = draft.optJSONArray("actions");
    String when = "", then = "";
    if (c != null && c.length() > 1) when = c.length() + " triggers";
    else if (c != null && c.length() == 1) {
      JSONObject row = c.optJSONObject(0);
      JSONObject timer = row == null ? null : row.optJSONObject("timer");
      if (timer != null) when = timer.optString("time");
      else if (row != null) {
        JSONObject p = row.optJSONArray("property") == null ? null : row.optJSONArray("property").optJSONObject(0);
        when = p == null ? row.optString("name") : p.optString("name") + " " + p.optString("subName", p.optString("value"));
      }
    }
    if (a != null && a.length() > 1) then = a.length() + " actions";
    else if (a != null && a.length() == 1) {
      JSONObject row = a.optJSONObject(0);
      if (row != null && row.optInt("type") == 1) {
        int sec = row.optInt("delayTime");
        then = (sec / 60) + " minutes and " + (sec % 60) + " seconds later";
      } else if (row != null) then = row.optString("name");
    }
    String name = (when.trim() + " execute " + then.trim()).trim().replaceAll("\\s+", " ");
    return name.length() > 30 ? name.substring(0, 30).trim() : name;
  }

  /**
   * TestAutomationResultModel → 0 all succeeded, 1 partly, 2 all failed, -1 unknown (no result yet).
   * Official mapping: AutoEditViewModel:917-918.
   */
  public static int testOutcome(JSONObject result) {
    if (result == null || !result.has("failCount") || !result.has("successCount")) return -1;
    if (result.optInt("failCount", -1) == 0) return 0;
    return result.optInt("successCount", -1) == 0 ? 2 : 1;
  }

  /** "Run a scene" action (type 4, ActionType.EXEC_SCENE). */
  public static JSONObject sceneAction(String sceneId, String sceneName, String icon)
      throws JSONException {
    if (sceneId == null || sceneId.trim().isEmpty()) throw new IllegalArgumentException("Choose a scene");
    JSONObject action = new JSONObject().put("type", 4).put("sceneId", sceneId).put("name", sceneName);
    if (icon != null && !icon.isEmpty()) action.put("icon", icon);
    return action;
  }

  /**
   * Device-state condition (type 0). [ability] is one row of the product's published condition
   * ability (GET automation/ability/published?type=1); only those properties are offered.
   */
  public static JSONObject deviceCondition(
      String pk, String dk, String deviceName, JSONObject ability, String compare, String value)
      throws Exception {
    if (pk == null || pk.isEmpty() || dk == null || dk.isEmpty())
      throw new IllegalArgumentException("Choose an air conditioner");
    if (!AutomationActionPolicy.COMPARE.contains(compare))
      throw new IllegalArgumentException("Invalid comparison");
    String type = ability.getString("dataType");
    boolean numeric = type.equals("INT") || type.equals("FLOAT") || type.equals("DOUBLE");
    // BOOL/ENUM: official pickers send "==" only; "!=" is the engine's CompareType.NOT_EQUAL.
    if (!numeric && !compare.equals("==") && !compare.equals("!="))
      throw new IllegalArgumentException(
          "Only \"is\" or \"is not\" can be used for " + ability.optString("name"));
    if (!numeric && !type.equals("BOOL") && !type.equals("ENUM"))
      throw new IllegalArgumentException("This condition type isn't supported yet");
    validValue(ability, value);
    JSONObject property =
        new JSONObject()
            .put("id", ability.getInt("id"))
            .put("code", ability.getString("code"))
            .put("name", ability.optString("name", ability.getString("code")))
            .put("dataType", type)
            .put("compare", compare)
            .put("value", value);
    String label = SceneDraft.optionName(ability, value);
    JSONObject bounds = ability.optJSONObject("specs");
    if (numeric && bounds != null && !bounds.optString("unit").isEmpty())
      property.put("unit", bounds.optString("unit"));
    property.put("subName", label != null ? label : compare + value);
    return new JSONObject()
        .put("type", 0)
        .put("productKey", pk)
        .put("deviceKey", dk)
        .put("name", deviceName == null || deviceName.trim().isEmpty() ? "Air conditioner" : deviceName.trim())
        .put("property", new JSONArray().put(property))
        .put("tempUnitValue", "0");
  }

  /** True when this AC's step leaves power alone ("only if it's already on"): no switch is sent. */
  public static boolean keepsPower(JSONObject draft, String pk, String dk) {
    JSONObject a = acAction(draft, pk, dk);
    return a != null && powerValue(a) == null;
  }

  /** True when the step can be made "only if it's already on": it turns the AC on or leaves power alone. */
  public static boolean canKeepPower(JSONObject draft, String pk, String dk) {
    JSONObject a = acAction(draft, pk, dk);
    return a != null && !"false".equals(powerValue(a));
  }

  private static JSONObject acAction(JSONObject draft, String pk, String dk) {
    JSONArray actions = draft.optJSONArray("actions");
    if (actions != null)
      for (int i = 0; i < actions.length(); i++) {
        JSONObject a = actions.optJSONObject(i);
        if (a != null && a.optInt("type") == 2 && pk.equals(a.optString("productKey")) && dk.equals(a.optString("deviceKey"))) return a;
      }
    return null;
  }

  private static String powerValue(JSONObject action) {
    JSONArray p = action.optJSONArray("property");
    if (p != null)
      for (int i = 0; i < p.length(); i++) {
        JSONObject r = p.optJSONObject(i);
        if (r != null && "switch".equals(r.optString("code"))) return r.optString("value");
      }
    return null;
  }

  /**
   * "Only if it's already on" for an existing step: [keep] removes its "turn on" so the AC's power
   * is left alone (an AC that's off stores the settings and stays off); otherwise "turn on" is put
   * back first in the step (the caller then sets it to on or off).
   */
  public static void setKeepPower(JSONObject draft, String pk, String dk, boolean keep, JSONObject schema) throws Exception {
    JSONArray actions = draft.getJSONArray("actions");
    for (int i = 0; i < actions.length(); i++) {
      JSONObject a = actions.getJSONObject(i);
      if (a.optInt("type") != 2 || !pk.equals(a.optString("productKey")) || !dk.equals(a.optString("deviceKey"))) continue;
      String power = powerValue(a);
      JSONArray props = a.getJSONArray("property");
      if (keep && power != null) {
        JSONArray kept = new JSONArray();
        for (int k = 0; k < props.length(); k++)
          if (!"switch".equals(props.getJSONObject(k).optString("code"))) kept.put(props.get(k));
        if (kept.length() == 0) throw new IllegalArgumentException("Choose at least one setting to change");
        a.put("property", kept);
      } else if (!keep && power == null) {
        JSONObject on = deviceAction(pk, dk, a.optString("name"), schema, java.util.Collections.singletonMap("switch", "true")).getJSONArray("property").getJSONObject(0);
        JSONArray withOn = new JSONArray().put(on);
        for (int k = 0; k < props.length(); k++) withOn.put(props.get(k));
        a.put("property", withOn);
      }
    }
  }

  /** Numbers conditions and actions 1..n in list order (official SORT_START = 1). */
  public static JSONObject resort(JSONObject draft) throws JSONException {
    for (String key : new String[] {"conditions", "actions"}) {
      JSONArray rows = draft.getJSONArray(key);
      for (int i = 0; i < rows.length(); i++) rows.getJSONObject(i).put("sort", i + 1);
    }
    return draft;
  }

  /**
   * Readback check for a rule built from scratch. The cloud may add ids, reorder keys, normalise
   * numbers or spell the offset differently, so compare meaning rather than JSON.
   */
  public static boolean sameMeaning(JSONObject draft, JSONObject observed) throws JSONException {
    if (observed == null) return false;
    if (!draft.optString("name").trim().equals(observed.optString("name").trim())) return false;
    if (observed.has("conditionType")
        && draft.optInt("conditionType") != observed.optInt("conditionType")) return false;
    JSONArray dc = sorted(draft.getJSONArray("conditions")),
        oc = sorted(observed.optJSONArray("conditions"));
    JSONArray da = sorted(draft.getJSONArray("actions")), oa = sorted(observed.optJSONArray("actions"));
    if (oc == null || oa == null || dc.length() != oc.length() || da.length() != oa.length())
      return false;
    for (int i = 0; i < dc.length(); i++) {
      JSONObject d = dc.getJSONObject(i), o = oc.getJSONObject(i);
      if (d.optInt("type", -1) != o.optInt("type", -2)) return false;
      JSONObject dt = d.optJSONObject("timer");
      if (dt != null) {
        JSONObject ot = o.optJSONObject("timer");
        if (ot == null
            || !dt.optString("time").equals(ot.optString("time"))
            || !dayList(dt.optString("dayOfWeek")).equals(dayList(ot.optString("dayOfWeek")))
            || dt.optInt("type") != ot.optInt("type", dt.optInt("type"))) return false;
        try {
          if (!offset(dt.optString("timeZone")).equals(offset(ot.optString("timeZone"))))
            return false;
        } catch (IllegalArgumentException e) {
          return false;
        }
      } else if (!sameDeviceRow(d, o, true)) return false;
    }
    for (int i = 0; i < da.length(); i++) {
      JSONObject d = da.getJSONObject(i), o = oa.getJSONObject(i);
      if (d.optInt("type", -1) != o.optInt("type", -2)) return false;
      if (d.optInt("type") == 4) {
        if (!d.optString("sceneId").equals(o.optString("sceneId"))) return false;
      } else if (d.optInt("type") == 1) {
        if (!SceneDraft.sameValue(d.opt("delayTime"), o.opt("delayTime"))) return false;
      } else if (!sameDeviceRow(d, o, false)) return false;
    }
    return samePrecondition(draft.optJSONObject("precondition"), observed.optJSONObject("precondition"));
  }

  /** Meaning of active hours: types, dates, the window and (for daytime/night) the location. */
  static boolean samePrecondition(JSONObject d, JSONObject o) {
    if (o == null) return isDefaultPrecondition(d);
    if (d == null) return isDefaultPrecondition(o);
    int time = d.optInt("effectTimeType", EFFECT_ALL_DAY), date = d.optInt("effectDateType", DATES_EVERY_DAY);
    if (time != o.optInt("effectTimeType", EFFECT_ALL_DAY) || date != o.optInt("effectDateType", DATES_EVERY_DAY))
      return false;
    if (date != DATES_EVERY_DAY
        && !d.optString("effectDate").trim().equals(o.optString("effectDate").trim())) return false;
    if (time == EFFECT_WINDOW
        && (!d.optString("startTime").equals(o.optString("startTime"))
            || !d.optString("endTime").equals(o.optString("endTime")))) return false;
    if (time == EFFECT_DAYTIME || time == EFFECT_NIGHT) {
      String[] a = d.optString("location").split(","), b = o.optString("location").split(",");
      if (a.length != 2 || b.length != 2) return false;
      for (int k = 0; k < 2; k++)
        if (!SceneDraft.sameValue(a[k].trim(), b[k].trim())) return false;
    }
    return true;
  }

  private static boolean sameDeviceRow(JSONObject d, JSONObject o, boolean compare)
      throws JSONException {
    if (!d.optString("productKey").equals(o.optString("productKey"))
        || !d.optString("deviceKey").equals(o.optString("deviceKey"))) return false;
    JSONArray dp = d.optJSONArray("property"), op = o.optJSONArray("property");
    if (dp == null || op == null) return false;
    for (int k = 0; k < dp.length(); k++) {
      JSONObject want = dp.getJSONObject(k), got = null;
      for (int n = 0; n < op.length(); n++)
        if (want.optString("code").equals(op.getJSONObject(n).optString("code")))
          got = op.getJSONObject(n);
      if (got == null || !SceneDraft.sameValue(want.opt("value"), got.opt("value"))) return false;
      if (compare && !want.optString("compare").equals(got.optString("compare"))) return false;
    }
    return true;
  }

  private static Set<String> dayList(String days) {
    Set<String> out = new java.util.TreeSet<>();
    for (String d : days.split(",")) if (!d.trim().isEmpty()) out.add(d.trim());
    return out;
  }

  private static JSONArray sorted(JSONArray rows) throws JSONException {
    if (rows == null) return null;
    java.util.List<JSONObject> list = new java.util.ArrayList<>();
    for (int i = 0; i < rows.length(); i++) list.add(rows.getJSONObject(i));
    boolean all = true;
    for (JSONObject row : list) all &= row.has("sort");
    if (all) list.sort(java.util.Comparator.comparingInt(r -> r.optInt("sort")));
    return new JSONArray(list);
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
    int timers = 0;
    for (int i = 0; i < conditions.length(); i++) {
      JSONObject condition = conditions.getJSONObject(i);
      JSONObject timer = condition.optJSONObject("timer");
      if (timer != null) timers++;
      if (creating && timer == null && !copiedUnchanged(original, condition)) {
        // Device-state condition: official ConditionType.DEVICE_PROPERTY (0) with comparisons.
        JSONArray rows = condition.optJSONArray("property");
        if (condition.optInt("type", -1) != 0 || rows == null || rows.length() == 0)
          throw new IllegalArgumentException("Choose what the condition checks");
        for (int k = 0; k < rows.length(); k++) {
          JSONObject row = rows.getJSONObject(k);
          if (!AutomationActionPolicy.COMPARE.contains(row.optString("compare"))
              || row.optString("code").isEmpty()
              || row.optString("value").isEmpty())
            throw new IllegalArgumentException("Incomplete device condition");
        }
      }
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
        offset(timer.getString("timeZone"));
      }
    }
    // Official isAddTimerEnabled: "all conditions" allows one time trigger at most.
    if (draft.optInt("conditionType", MATCH_ANY) == MATCH_ALL && timers > 1)
      throw new IllegalArgumentException("When all conditions must match, use only one time");
    // Active hours: checked when new or changed; an untouched existing one is preserved as is.
    JSONObject pre = draft.optJSONObject("precondition");
    JSONObject oldPre = original == null ? null : original.optJSONObject("precondition");
    if (pre != null && (creating || oldPre == null || !equivalent(pre, oldPre)))
      validatePrecondition(pre, conditions);
    for (int i = 0; i < actions.length(); i++) {
      JSONObject action = actions.getJSONObject(i);
      if (creating
          && (AutomationActionPolicy.isSceneAction(action)
              || AutomationActionPolicy.isDelayAction(action))) continue;
      if (creating && !AutomationActionPolicy.isPropertyAction(action))
        throw new IllegalArgumentException(
            "New rules may only use verified AC settings, delays or a saved scene");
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

  /** True when a duplicated rule keeps one of the source rule's conditions as is (row id aside). */
  private static boolean copiedUnchanged(JSONObject original, JSONObject condition)
      throws JSONException {
    JSONArray rows = original == null ? null : original.optJSONArray("conditions");
    if (rows == null) return false;
    JSONObject mine = new JSONObject(condition.toString());
    mine.remove("id");
    for (int i = 0; i < rows.length(); i++) {
      JSONObject row = new JSONObject(rows.getJSONObject(i).toString());
      row.remove("id");
      if (equivalent(row, mine)) return true;
    }
    return false;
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
