package net.coolhome.companion;

import java.io.IOException;
import java.net.URLEncoder;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Sleep curves, as the official product panel pe12je v2.0.5 drives them (modules 1300/1299/1719):
 * a named, hour-by-hour temperature plan the Coolhome cloud plays back. Use on a worker thread.
 */
public final class QuecSleepClient implements AutoCloseable {
  static final String BASE = QuecPaas.HOST + "/v2/cep/enduserapi/app-sleep-curve/";
  /** The panel hides "add" at five curves. */
  public static final int MAX_CURVES = 5;

  public static final int ENABLED = 1, DISABLED = 0;

  private final QuecPaas paas;

  public QuecSleepClient(TokenSource tokens) {
    this.paas = new QuecPaas(tokens);
  }

  QuecSleepClient(TokenSource tokens, QuecPaas.Transport transport) {
    this.paas = new QuecPaas(tokens, transport);
  }

  /** {id, name, sleepTime, status} for each curve on this AC. */
  public JSONArray list(String pk, String dk) throws IOException {
    JSONObject r =
        paas.call(
            "GET",
            BASE + "list?deviceKey=" + enc(id(dk)) + "&productKey=" + enc(id(pk)),
            null,
            true,
            "sleep curve");
    Object data = r.opt("data");
    if (data instanceof JSONArray) return (JSONArray) data;
    if (data instanceof JSONObject) {
      JSONArray list = ((JSONObject) data).optJSONArray("list");
      if (list != null) return list;
    }
    return new JSONArray();
  }

  /** One curve with its hourly nodes: {name, mode, sleepTime, details:[{jsonValue}]}. */
  public JSONObject get(Object curveId) throws IOException {
    JSONObject r = paas.call("GET", BASE + "get?id=" + enc(id(String.valueOf(curveId))), null, true, "sleep curve");
    JSONObject data = r.optJSONObject("data");
    if (data == null) throw new IOException("Coolhome didn't return that sleep curve");
    return data;
  }

  /** The cloud's suggested curve for a mode ("1" cool / "2" heat) and length in hours. */
  public JSONObject suggested(String mode, int hours) throws IOException {
    checkMode(mode);
    checkHours(hours);
    JSONObject r =
        paas.call(
            "GET", BASE + "getDefault?mode=" + mode + "&sleepTime=" + hours, null, true, "sleep curve");
    JSONObject data = r.optJSONObject("data");
    if (data == null) throw new IOException("Coolhome has no suggestion for that");
    return data;
  }

  public JSONObject save(JSONObject curve) throws IOException {
    return paas.call("POST", BASE + "save", checked(curve, false).toString(), false, "sleep curve");
  }

  public JSONObject update(JSONObject curve) throws IOException {
    return paas.call("POST", BASE + "update", checked(curve, true).toString(), false, "sleep curve");
  }

  public JSONObject setEnabled(Object curveId, boolean enabled) throws IOException {
    try {
      String body =
          new JSONObject().put("id", rawId(curveId)).put("status", enabled ? ENABLED : DISABLED).toString();
      return paas.call("POST", BASE + "enable", body, false, "sleep curve");
    } catch (JSONException e) {
      throw new IOException("Sleep curve request could not be encoded");
    }
  }

  public JSONObject delete(Object curveId) throws IOException {
    try {
      return paas.call(
          "POST", BASE + "delete", new JSONObject().put("id", rawId(curveId)).toString(), false, "sleep curve");
    } catch (JSONException e) {
      throw new IOException("Sleep curve request could not be encoded");
    }
  }

  /** Validates the save/update body (module 1719 function H). */
  static JSONObject checked(JSONObject c, boolean needsId) throws IOException {
    try {
      JSONObject b = new JSONObject();
      if (needsId) b.put("id", rawId(c.opt("id")));
      b.put("productKey", id(c.optString("productKey")));
      b.put("deviceKey", id(c.optString("deviceKey")));
      String name = c.optString("name").trim();
      if (name.isEmpty() || name.length() > 20)
        throw new IllegalArgumentException("Give the curve a name (up to 20 characters)");
      b.put("name", name);
      String mode = c.optString("mode");
      checkMode(mode);
      b.put("mode", mode);
      int hours = c.optInt("sleepTime", -1);
      checkHours(hours);
      b.put("sleepTime", hours);
      String wind = c.optString("windSpeed");
      if (!wind.matches("[0-9]{1,2}")) throw new IllegalArgumentException("Choose a fan speed");
      b.put("windSpeed", wind);
      JSONArray details = c.optJSONArray("details");
      if (details == null || details.length() != hours + 1)
        throw new IllegalArgumentException("The curve needs one point per hour");
      JSONArray out = new JSONArray();
      for (int i = 0; i < details.length(); i++) {
        JSONObject d = details.getJSONObject(i);
        JSONArray node = new JSONArray(d.getString("jsonValue"));
        if (node.length() == 0 || node.length() > 12)
          throw new IllegalArgumentException("Invalid curve point");
        for (int k = 0; k < node.length(); k++) {
          JSONObject a = node.getJSONObject(k);
          if (!a.optString("modelCode").matches("[a-z0-9_]{1,64}")
              || !"PROPERTY".equals(a.optString("modelType"))
              || !(a.opt("value") instanceof String))
            throw new IllegalArgumentException("Invalid curve point");
        }
        out.put(new JSONObject().put("delayTime", i).put("jsonValue", node.toString()));
      }
      b.put("details", out);
      return b;
    } catch (JSONException e) {
      throw new IOException("Sleep curve could not be encoded");
    }
  }

  private static void checkMode(String mode) {
    if (!"1".equals(mode) && !"2".equals(mode))
      throw new IllegalArgumentException("Sleep curves run in Cool or Heat");
  }

  private static void checkHours(int hours) {
    if (hours < 6 || hours > 12) throw new IllegalArgumentException("Choose 6 to 12 hours");
  }

  /** Curve ids go back exactly as the list returned them (number or string). */
  static Object rawId(Object v) {
    if (v instanceof Number) return v;
    if (v instanceof String) return id((String) v);
    throw new IllegalArgumentException("Invalid identifier");
  }

  static String enc(String v) throws IOException {
    return URLEncoder.encode(v, "UTF-8");
  }

  static String id(String v) {
    if (v == null || v.isEmpty() || v.length() > 256 || v.contains("\n") || v.contains("\r"))
      throw new IllegalArgumentException("Invalid identifier");
    return v;
  }

  @Override
  public void close() {
    paas.close();
  }
}
