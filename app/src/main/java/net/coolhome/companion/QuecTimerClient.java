package net.coolhome.companion;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Device timers (timed power-on/off), exactly as the official product panel pe12je v2.0.5 does
 * them (modules 965/1408/963): cron-job endpoints with groupId "eblds", JSON bodies, local
 * "HH:mm:00" times, and an action list of TSL property settings. Use on a worker thread.
 */
public final class QuecTimerClient implements AutoCloseable {
  static final String HOST = "https://iot-api.elboni.net";
  static final String BASE = "/v2/cep/enduserapi/";
  /** The panel always files its timers under this group and lists only this group. */
  public static final String GROUP = "eblds";

  public static final String ONCE = "once", DAILY = "day-repeat", CUSTOM = "custom-repeat";
  private static final Set<String> TYPES = new HashSet<>(Arrays.asList(ONCE, DAILY, CUSTOM));

  private final QuecPaas paas;

  public QuecTimerClient(TokenSource tokens) {
    this.paas = new QuecPaas(tokens);
  }

  QuecTimerClient(TokenSource tokens, QuecPaas.Transport transport) {
    this.paas = new QuecPaas(tokens, transport);
  }

  /** Timers on this AC (the panel's list: groupId eblds, up to 100). Safe to retry. */
  public JSONArray list(String pk, String dk) throws IOException {
    String url =
        HOST
            + BASE
            + "v2/getCronJobList?pk="
            + enc(id(pk))
            + "&dk="
            + enc(id(dk))
            + "&groupId="
            + GROUP
            + "&pageSize=100";
    JSONObject r = paas.call("GET", url, null, true, "timer");
    Object data = r.opt("data");
    if (data instanceof JSONObject) {
      JSONArray list = ((JSONObject) data).optJSONArray("list");
      return list == null ? new JSONArray() : list;
    }
    if (data instanceof JSONArray) return (JSONArray) data;
    return new JSONArray();
  }

  /** Adds a timer. Returns the cloud reply; confirm by listing again. */
  public JSONObject add(JSONObject timer) throws IOException {
    JSONObject body = checked(timer, false);
    return paas.call("POST", HOST + BASE + "v2/addCornJob", body.toString(), false, "timer");
  }

  /** Replaces a timer (also used to enable/disable, as the panel does). */
  public JSONObject update(JSONObject timer) throws IOException {
    JSONObject body = checked(timer, true);
    return paas.call("PUT", HOST + BASE + "v2/setCronJob", body.toString(), false, "timer");
  }

  /** Deletes timers. Like the official SDK, the JSON goes in both the body and ?json=. */
  public JSONObject delete(List<String> ruleIds) throws IOException {
    if (ruleIds == null || ruleIds.isEmpty() || ruleIds.size() > 100)
      throw new IllegalArgumentException("Choose timers to delete");
    JSONArray ids = new JSONArray();
    for (String r : ruleIds) ids.put(id(r));
    String json;
    try {
      json = new JSONObject().put("ruleIdList", ids).toString();
    } catch (JSONException e) {
      throw new IOException("Timer request could not be encoded");
    }
    return paas.call("DELETE", HOST + BASE + "batchDeleteCronJob?json=" + enc(json), json, false, "timer");
  }

  /** Validates and normalises a timer body to the panel's shape. */
  static JSONObject checked(JSONObject t, boolean needsRuleId) throws IOException {
    try {
      JSONObject b = new JSONObject();
      if (needsRuleId) b.put("ruleId", id(t.optString("ruleId")));
      b.put("pk", id(t.optString("pk")));
      b.put("dk", id(t.optString("dk")));
      String type = t.optString("type");
      if (!TYPES.contains(type)) throw new IllegalArgumentException("Choose how often it repeats");
      b.put("type", type);
      String days = CUSTOM.equals(type) ? t.optString("dayOfWeek", "") : "";
      if (CUSTOM.equals(type) && !days.matches("[1-7](,[1-7]){0,6}"))
        throw new IllegalArgumentException("Choose at least one day");
      b.put("dayOfWeek", days);
      b.put("groupId", GROUP);
      b.put("enabled", t.optBoolean("enabled", true));
      JSONArray timers = t.optJSONArray("timers");
      if (timers == null || timers.length() != 1)
        throw new IllegalArgumentException("A timer needs one time");
      JSONObject one = timers.getJSONObject(0);
      String time = one.optString("time");
      if (!time.matches("([01][0-9]|2[0-3]):[0-5][0-9]:00"))
        throw new IllegalArgumentException("Choose a time");
      JSONArray action = new JSONArray(one.optString("action", "[]"));
      if (action.length() == 0 || action.length() > 12)
        throw new IllegalArgumentException("Choose what the timer does");
      for (int i = 0; i < action.length(); i++) {
        JSONObject a = action.getJSONObject(i);
        if (!a.optString("modelCode").matches("[a-z0-9_]{1,64}")
            || !"PROPERTY".equals(a.optString("modelType"))
            || !(a.opt("value") instanceof String))
          throw new IllegalArgumentException("Invalid timer action");
      }
      b.put(
          "timers",
          new JSONArray().put(new JSONObject().put("time", time).put("action", action.toString())));
      return b;
    } catch (JSONException e) {
      throw new IOException("Timer could not be encoded");
    }
  }

  // ---- Action builders (module 1408 generateDetailValue / handleWindSpeed) ----

  /** One action item: {modelCode, modelName, modelType:"PROPERTY", dataType, unit:"", value}. */
  public static JSONObject item(String code, String name, String dataType, String value) {
    try {
      return new JSONObject()
          .put("modelCode", code)
          .put("modelName", name == null ? code : name)
          .put("modelType", "PROPERTY")
          .put("dataType", dataType)
          .put("unit", "")
          .put("value", value);
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }

  static String enc(String v) throws IOException {
    return URLEncoder.encode(v, "UTF-8");
  }

  static String id(String v) {
    if (v == null || v.isEmpty() || v.length() > 256 || v.contains("\n") || v.contains("\r"))
      throw new IllegalArgumentException("Invalid identifier");
    return v;
  }

  /** "HH:mm:00" for minutes after midnight (the panel's parseMinValueToTimeParams). */
  public static String time(int minutes) {
    if (minutes < 0 || minutes > 1439) throw new IllegalArgumentException("Invalid time");
    return String.format(Locale.ROOT, "%02d:%02d:00", minutes / 60, minutes % 60);
  }

  @Override
  public void close() {
    paas.close();
  }
}
