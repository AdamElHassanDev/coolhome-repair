package net.coolhome.companion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Submit only standard reversible property settings; result is a CLOUD ACK, never AC confirmation.
 * Broker must first verify this model's capability and confirmed operating prerequisites. No
 * automatic retries and no offline cloud command caching. Call on a worker thread.
 */
public final class QuecControlClient implements AutoCloseable {
  private static final String ENDPOINT =
      "https://iot-api.elboni.net/v2/binding/enduserapi/batchControlDevice";
  private static final int MAX_RESPONSE = 256 * 1024;
  private static final Set<String> BOOL =
      new HashSet<>(
          Arrays.asList(
              "switch",
              "eco",
              "strong_wind_switch",
              "silent_wind_switch",
              "sleep",
              "display",
              // Official panel More sheet (pe12je) and the beep it writes on power-off.
              "health",
              "dry",
              "cleaning",
              "sterilize",
              "air_conditioning_buzzer",
              "diy_sleep_switch",
              // Aux heat (More sheet, Heat mode only).
              "heat",
              // Other schema switches, enabled only after the AC reports them.
              "child_lock",
              "3d_air",
              "new_trend",
              "in_control",
              "wind_region",
              "voice_switch",
              "rwarea_rl_sweep",
              "rwarea_ud_sweep",
              "lwarea_rl_sweep",
              "lwarea_ud_sweep"));
  private static final Set<String> ENUM =
      new HashSet<>(
          Arrays.asList(
              "mode",
              "fan_speed",
              "fan_type",
              "horizontal",
              // Official panel More sheet unit toggle (module 1308): 0 °C, 1 °F.
              "temp_unit",
              // Schema settings, enabled only after the AC reports them.
              "temp_display_mode",
              "sound_source_location",
              "rwzone_set",
              "lwzone_set",
              "fresh_air_damper_setting"));
  private final Set<HttpsURLConnection> active = new HashSet<>();
  private TokenSource tokens;

  interface ConnectionFactory {
    HttpsURLConnection open(URL url) throws IOException;
  }

  private final ConnectionFactory connections;

  public QuecControlClient(String token) {
    this(source(token), url -> (HttpsURLConnection) url.openConnection());
  }

  public QuecControlClient(TokenSource tokens) {
    this(tokens, url -> (HttpsURLConnection) url.openConnection());
  }

  QuecControlClient(String token, ConnectionFactory connections) {
    this(source(token), connections);
  }

  QuecControlClient(TokenSource tokens, ConnectionFactory connections) {
    if (tokens == null) throw new IllegalArgumentException("Valid account session required");
    this.tokens = tokens;
    this.connections = connections;
  }

  private static TokenSource source(String token) {
    try {
      return TokenSource.fixed(token);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Valid account session required");
    }
  }

  public JSONObject submit(String pk, String dk, String code, Object nativeValue)
      throws IOException {
    return submitProperties(pk, dk, java.util.Collections.singletonMap(code, nativeValue));
  }

  /**
   * One cloud submission for a coherent group; the server does not guarantee a hardware
   * transaction. Every field still requires independent reported-state confirmation by the broker.
   */
  public JSONObject submitProperties(
      String pk, String dk, java.util.Map<String, Object> nativeValues) throws IOException {
    return submitProperties(pk, dk, nativeValues, null);
  }

  /**
   * As above, validated against this AC's verified model instead of the built-in list: every
   * field must be a writable, verified, non-denied TSL property and its value must fit its spec
   * ({@link ModelProfile#validateWire}). Without a spec, only the built-in list is accepted.
   */
  public JSONObject submitProperties(
      String pk, String dk, java.util.Map<String, Object> nativeValues, ModelProfile spec)
      throws IOException {
    final TokenSource source;
    synchronized (this) {
      if (tokens == null) throw new IOException("Session closed");
      source = tokens;
    }
    final String authorization = source.current();
    if (authorization == null) throw new TokenSource.SessionExpiredException(false);
    TokenSource.validate(authorization);
    JSONObject payload = compoundPayload(pk, dk, nativeValues, spec);
    byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
    HttpsURLConnection c = connections.open(new URL(ENDPOINT));
    synchronized (this) {
      if (tokens == null) {
        c.disconnect();
        throw new IOException("Session closed");
      }
      active.add(c);
    }
    try {
      c.setInstanceFollowRedirects(false);
      c.setConnectTimeout(15000);
      c.setReadTimeout(15000);
      c.setUseCaches(false);
      c.setRequestMethod("POST");
      c.setDoOutput(true);
      c.setRequestProperty("Authorization", authorization);
      c.setRequestProperty("X-Q-Language", "EN");
      c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
      c.setRequestProperty("Accept", "application/json");
      c.setFixedLengthStreamingMode(body.length);
      try (java.io.OutputStream out = c.getOutputStream()) {
        out.write(body);
      }
      int http = c.getResponseCode();
      if (http < 200 || http >= 300) {
        int session = TokenSource.sessionCode(TokenSource.errorEnvelope(c));
        if (session != 0) throw TokenSource.rejectedWrite(source, authorization, session);
        throw new IOException("Control submission returned HTTP " + http);
      }
      if (c.getContentLengthLong() > MAX_RESPONSE)
        throw new IOException("Control response is too large");
      String response;
      try (InputStream in = c.getInputStream();
          ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) != -1) {
          synchronized (this) {
            if (tokens == null) throw new IOException("Session closed");
          }
          if (out.size() + n > MAX_RESPONSE) throw new IOException("Control response is too large");
          out.write(buffer, 0, n);
        }
        response = new String(out.toByteArray(), StandardCharsets.UTF_8);
      }
      synchronized (this) {
        if (tokens == null) throw new IOException("Session closed");
      }
      try {
        JSONObject ack = new JSONObject(response);
        int session = TokenSource.sessionCode(ack);
        if (session != 0) throw TokenSource.rejectedWrite(source, authorization, session);
        int result = ack.optInt("code", -1);
        if (result != 200)
          throw new IOException("Control submission rejected (code " + result + ")");
        validateAcknowledgement(ack, pk, dk);
        return ack;
      } catch (org.json.JSONException e) {
        throw new IOException("Invalid control response");
      }
    } finally {
      Arrays.fill(body, (byte) 0);
      c.disconnect();
      synchronized (this) {
        active.remove(c);
      }
    }
  }

  /**
   * Outer HTTP/application success is insufficient: this one requested AC must be accepted. This
   * checks cloud submission only. Hardware state still requires separate reported feedback.
   */
  static void validateAcknowledgement(JSONObject ack, String pk, String dk) throws IOException {
    JSONObject data = ack.optJSONObject("data");
    JSONArray successes = data == null ? null : data.optJSONArray("successList");
    JSONArray failures = data == null ? null : data.optJSONArray("failureList");
    if (successes == null || failures == null)
      throw new IOException("Control outcome unknown: incomplete device acknowledgement");
    if (failures.length() != 0)
      throw new IOException("Control submission rejected by the device gateway");
    if (successes.length() != 1)
      throw new IOException("Control outcome unknown: ambiguous device acknowledgement");
    JSONObject accepted = successes.optJSONObject(0);
    JSONObject device = accepted == null ? null : accepted.optJSONObject("data");
    if (device == null
        || !(device.opt("productKey") instanceof String)
        || !(device.opt("deviceKey") instanceof String)
        || !pk.equals(device.optString("productKey"))
        || !dk.equals(device.optString("deviceKey")))
      throw new IOException("Control outcome unknown: acknowledgement did not identify this AC");
  }

  static JSONObject payload(String pk, String dk, String code, Object value) throws IOException {
    return compoundPayload(pk, dk, java.util.Collections.singletonMap(code, value));
  }

  static JSONObject compoundPayload(String pk, String dk, java.util.Map<String, Object> values)
      throws IOException {
    return compoundPayload(pk, dk, values, null);
  }

  static JSONObject compoundPayload(
      String pk, String dk, java.util.Map<String, Object> values, ModelProfile spec)
      throws IOException {
    id(pk);
    id(dk);
    if (values == null || values.isEmpty() || values.size() > 12)
      throw new IllegalArgumentException("One to twelve verified settings required");
    java.util.Map<String, Object> copy = new java.util.LinkedHashMap<>(values);
    JSONArray settings = new JSONArray();
    try {
      // °F set-points are accepted only beside temp_unit=1, as the panel always sends them.
      Object unit = copy.get("temp_unit");
      boolean fahrenheit = unit instanceof Number && ((Number) unit).doubleValue() == 1;
      for (java.util.Map.Entry<String, Object> field : copy.entrySet()) {
        if (spec != null) spec.validateWire(field.getKey(), field.getValue(), copy);
        else validate(field.getKey(), field.getValue(), fahrenheit);
        settings.put(new JSONObject().put(field.getKey(), field.getValue()));
      }
      JSONObject device =
          new JSONObject()
              .put("productKey", pk)
              .put("deviceKey", dk)
              .put("gatewayDeviceKey", "")
              .put("gatewayProductKey", "");
      return new JSONObject()
          .put("data", settings.toString())
          .put("deviceList", new JSONArray().put(device))
          .put("type", 2)
          .put("isCache", 2)
          .put("isCover", 2)
          .put("dataFormat", 2);
    } catch (org.json.JSONException e) {
      throw new IOException("Control payload could not be encoded");
    }
  }

  private static void validate(String code, Object value, boolean fahrenheit) {
    if (BOOL.contains(code) || isCustomSwitch(code)) {
      if (!(value instanceof Boolean))
        throw new IllegalArgumentException("Boolean setting requires a Boolean value");
    } else if (ENUM.contains(code)) {
      if (!(value instanceof Number))
        throw new IllegalArgumentException("Enum setting requires a numeric value");
      double d = ((Number) value).doubleValue();
      if (Double.isNaN(d) || Double.isInfinite(d) || d != Math.rint(d))
        throw new IllegalArgumentException("Invalid enum value");
      int v = (int) d;
      boolean valid =
          "mode".equals(code)
              ? v >= 0 && v <= 4
              : "fan_speed".equals(code)
                  ? v == 0 || v == 1 || v == 3 || v == 5
                  : "fan_type".equals(code)
                      ? v == 0 || v == 1 || v == 2 || v == 9 || v == 10
                      : "temp_unit".equals(code) ? v == 0 || v == 1 : v >= 0 && v <= 3;
      if (!valid) throw new IllegalArgumentException("Setting is outside verified values");
    } else if ("temp_set".equals(code)) {
      if (!(value instanceof Number))
        throw new IllegalArgumentException("Temperature requires a numeric value");
      double n = ((Number) value).doubleValue();
      if (fahrenheit) {
        if (Double.isNaN(n) || Double.isInfinite(n) || n < 61 || n > 88 || n != Math.rint(n))
          throw new IllegalArgumentException(
              "Only verified whole Fahrenheit settings from 61 to 88 are allowed");
      } else if (Double.isNaN(n)
          || Double.isInfinite(n)
          || n < 16
          || n > 31
          || n * 2 != Math.rint(n * 2))
        throw new IllegalArgumentException(
            "Only verified Celsius half-degree settings from 16 to 31 are allowed");
    } else throw new IllegalArgumentException("This setting is not enabled for control");
  }

  /** The panel's custom More switches: any read-write BOOL whose code ends in "_more" (module 804). */
  static boolean isCustomSwitch(String code) {
    return code != null && code.endsWith("_more") && code.matches("[A-Za-z0-9_]{1,128}");
  }

  private static void id(String v) {
    if (v == null
        || v.isEmpty()
        || v.length() > 256
        || v.indexOf('\n') >= 0
        || v.indexOf('\r') >= 0)
      throw new IllegalArgumentException("Valid device identifier required");
  }

  public synchronized void cancelRequests() {
    for (HttpsURLConnection c : active) c.disconnect();
    active.clear();
  }

  @Override
  public synchronized void close() {
    tokens = null;
    for (HttpsURLConnection c : active) c.disconnect();
    active.clear();
  }
}
