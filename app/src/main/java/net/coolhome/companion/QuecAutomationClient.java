package net.coolhome.companion;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/**
 * Separate cloud-write adapter. Call only after a concrete user confirmation and durable backup.
 * Never retries: a failed request may already have changed a cloud rule.
 */
public final class QuecAutomationClient implements AutoCloseable {
  private static final String ROOT = "https://iot-api.elboni.net";
  private static final String HOST = ROOT + "/v2/cep/enduserapi/automation/";

  /** Family device list with groups shown (official FamilyListRepository.getFamilyDeviceList). */
  private static final String FAMILY_DEVICES = "/v2/family/enduserapi/getFamilyDeviceList";

  /** endpoint → the only HTTP method it may use. Paths starting with "/" are host-relative. */
  private static final Map<String, String> ALLOWED = new HashMap<>();

  static {
    ALLOWED.put("save", "POST");
    ALLOWED.put("edit", "POST");
    ALLOWED.put("status", "POST");
    ALLOWED.put("del", "DELETE");
    ALLOWED.put("test", "POST");
    ALLOWED.put("ability/published", "GET");
    ALLOWED.put("getTestAutomation", "GET");
    ALLOWED.put("log/list", "GET");
    ALLOWED.put(FAMILY_DEVICES, "GET");
  }
  private final Set<HttpsURLConnection> active = new HashSet<>();
  private TokenSource tokens;

  interface ConnectionFactory {
    HttpsURLConnection open(URL url) throws IOException;
  }

  private final ConnectionFactory factory;

  public QuecAutomationClient(String token) {
    this(source(token), url -> (HttpsURLConnection) url.openConnection());
  }

  public QuecAutomationClient(TokenSource tokens) {
    this(tokens, url -> (HttpsURLConnection) url.openConnection());
  }

  QuecAutomationClient(String token, ConnectionFactory factory) {
    this(source(token), factory);
  }

  QuecAutomationClient(TokenSource tokens, ConnectionFactory factory) {
    if (tokens == null) throw new IllegalArgumentException("Invalid account session");
    this.tokens = tokens;
    this.factory = factory;
  }

  private static TokenSource source(String token) {
    try {
      return TokenSource.fixed(token);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Invalid account session");
    }
  }

  public JSONObject create(String fid, JSONObject draft) throws IOException {
    try {
      AutomationActionPolicy.validateAutomationActions(draft, null, true);
      JSONObject body = new JSONObject(draft.toString());
      body.put("fid", id(fid));
      body.remove("automationId");
      stripRowIdentities(body.optJSONArray("actions"));
      stripRowIdentities(body.optJSONArray("conditions"));
      return send("save", "POST", "", body.toString(), true);
    } catch (JSONException e) {
      throw new IOException("Invalid draft", e);
    }
  }

  /** Only row identities are removed. Nested property.id values identify TSL controls. */
  private static void stripRowIdentities(JSONArray rows) throws JSONException {
    if (rows == null) return;
    for (int i = 0; i < rows.length(); i++) rows.getJSONObject(i).remove("id");
  }

  public JSONObject edit(String fid, String automationId, JSONObject draft) throws IOException {
    try {
      JSONObject body = new JSONObject(draft.toString());
      body.put("fid", id(fid));
      body.put("automationId", numericId(automationId));
      return send("edit", "POST", "", body.toString(), true);
    } catch (JSONException e) {
      throw new IOException("Invalid draft", e);
    }
  }

  public JSONObject status(String fid, String automationId, boolean enabled) throws IOException {
    String query = "fid=" + encode(id(fid));
    String body = "automationId=" + numericId(automationId) + "&status=" + enabled;
    return send("status", "POST", query, body, false);
  }

  /**
   * Read-only: which properties of a product the automation engine accepts as conditions (type 1)
   * or actions (type 2). Official IAutomationApi.getPublishedDeviceProperty, GET
   * automation/ability/published?productKey=&type=; data.conditions / data.actions hold TSL rows.
   */
  public JSONObject ability(String productKey, int type) throws IOException {
    if (type != 1 && type != 2) throw new IllegalArgumentException("Invalid ability type");
    return send(
        "ability/published",
        "GET",
        "productKey=" + encode(id(productKey)) + "&type=" + type,
        null,
        false);
  }

  /** The rows of an ability response, or null when the product publishes none. */
  public static JSONArray abilityRows(JSONObject response, int type) {
    JSONObject data = response == null ? null : response.optJSONObject("data");
    return data == null ? null : data.optJSONArray(type == 2 ? "actions" : "conditions");
  }

  /**
   * Runs the actions once on the real devices without saving (official "Test", IAutomationApi
   * POST automation/test, body TestRequestModel {fid, actions, timeout}). Explicit user-confirmed
   * request; never retried. data is the testResultId (Long).
   */
  public JSONObject test(String fid, JSONObject draft) throws IOException {
    try {
      JSONObject body = testBody(id(fid), draft);
      return send("test", "POST", "", body.toString(), true);
    } catch (JSONException e) {
      throw new IOException("Invalid draft", e);
    }
  }

  /** Official AutoEditViewModel.autoTest: timeout 6000 ms (AutoConstants.TEST_ACTION_WAIT_MILL). */
  public static final long TEST_TIMEOUT_MS = 6000;

  /** Official AutoConstants.TEST_ACTION_REPEAT. */
  public static final int TEST_REPEAT = 2;

  /**
   * TestRequestModel(fid, actions, timeout) (AutomateServiceImpl:529; AutoEditViewModel:880 passes
   * the editor's actions and 6000). The actions run on the real devices, so they pass the same
   * policy as a new rule.
   */
  public static JSONObject testBody(String fid, JSONObject draft) throws JSONException {
    AutomationActionPolicy.validateAutomationActions(draft, null, true);
    return new JSONObject()
        .put("fid", fid)
        .put("actions", new JSONArray(draft.getJSONArray("actions").toString()))
        .put("timeout", TEST_TIMEOUT_MS);
  }

  /** Read-only: GET automation/getTestAutomation?testResultId= (TestAutomationResultModel). */
  public JSONObject testResult(long testResultId) throws IOException {
    if (testResultId <= 0) throw new IllegalArgumentException("Invalid test identifier");
    return send("getTestAutomation", "GET", "testResultId=" + testResultId, null, false);
  }

  /**
   * Read-only run history: GET automation/log/list?fid=&lastLogId= (IAutomationApi:48; first page
   * without lastLogId). Rows are AutoLogDataModel {automationId, logId, name, result, time}.
   */
  public JSONObject logs(String fid, long lastLogId) throws IOException {
    String query = "fid=" + encode(id(fid)) + (lastLogId > 0 ? "&lastLogId=" + lastLogId : "");
    return send("log/list", "GET", query, null, false);
  }

  /**
   * Read-only: the home's devices with groups shown, as the official automation device picker
   * requests them (FamilyListRepository:152-161, Gson FamilyDevice → query: deviceName "",
   * fid, isAddOwnerDevice true, isAssociation false, isGroupDeviceShow true, page, pageSize 20).
   * Rows with a gdid are device groups.
   */
  public JSONObject familyDevicesWithGroups(String fid, int page) throws IOException {
    if (page < 1) throw new IllegalArgumentException("Invalid page");
    String query =
        "deviceName=&fid="
            + encode(id(fid))
            + "&isAddOwnerDevice=true&isAssociation=false&isGroupDeviceShow=true&page="
            + page
            + "&pageSize=20";
    return send(FAMILY_DEVICES, "GET", query, null, false);
  }

  /** Device-group rows ({gdid, productKey, deviceName, …}) of a family device list response. */
  public static List<JSONObject> groupRows(JSONObject response) {
    List<JSONObject> out = new ArrayList<>();
    // Same paging envelopes the household reader accepts: data[], or data.list / rows / records.
    Object d = response == null ? null : response.opt("data");
    JSONArray list = d instanceof JSONArray ? (JSONArray) d : null;
    if (d instanceof JSONObject)
      for (String key : new String[] {"list", "rows", "records"})
        if (list == null) list = ((JSONObject) d).optJSONArray(key);
    if (list == null) return out;
    for (int i = 0; i < list.length(); i++) {
      JSONObject row = list.optJSONObject(i);
      if (row == null) continue;
      String gdid = row.isNull("gdid") ? "" : row.optString("gdid").trim();
      if (!gdid.isEmpty() && !row.optString("productKey").trim().isEmpty()) out.add(row);
    }
    return out;
  }

  public JSONObject delete(String fid, String automationId) throws IOException {
    return send(
        "del",
        "DELETE",
        "fid=" + encode(id(fid)) + "&automationId=" + numericId(automationId),
        null,
        false);
  }

  private static String id(String value) {
    if (value == null
        || value.isEmpty()
        || value.length() > 256
        || value.contains("\r")
        || value.contains("\n")) throw new IllegalArgumentException("Missing family identifier");
    return value;
  }

  private static long numericId(String value) {
    if (value == null || !value.matches("[0-9]{1,19}"))
      throw new IllegalArgumentException("Invalid automation identifier");
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid automation identifier");
    }
  }

  private static String encode(String value) throws IOException {
    return URLEncoder.encode(value, "UTF-8");
  }

  private JSONObject send(String endpoint, String method, String query, String body, boolean json)
      throws IOException {
    if (!method.equals(ALLOWED.get(endpoint))) throw new IOException("Operation not allowed");
    if (Thread.currentThread().isInterrupted())
      throw new IOException("Operation cancelled before submission");
    final TokenSource source;
    synchronized (this) {
      if (tokens == null) throw new IOException("Session closed");
      source = tokens;
    }
    final String auth = source.current();
    if (auth == null) throw new TokenSource.SessionExpiredException(false);
    TokenSource.validate(auth);
    HttpsURLConnection c =
        factory.open(
            new URL(
                (endpoint.startsWith("/") ? ROOT : HOST)
                    + endpoint
                    + (query.isEmpty() ? "" : "?" + query)));
    synchronized (this) {
      if (tokens == null) {
        c.disconnect();
        throw new IOException("Session closed");
      }
      active.add(c);
      c.setRequestProperty("Authorization", auth);
    }
    try {
      c.setRequestMethod(method);
      c.setInstanceFollowRedirects(false);
      c.setConnectTimeout(10000);
      c.setReadTimeout(15000);
      c.setUseCaches(false);
      c.setRequestProperty("Accept", "application/json");
      if (body != null) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 1024 * 1024) throw new IOException("Draft exceeds size limit");
        c.setDoOutput(true);
        c.setRequestProperty(
            "Content-Type",
            json
                ? "application/json; charset=UTF-8"
                : "application/x-www-form-urlencoded; charset=UTF-8");
        c.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = c.getOutputStream()) {
          out.write(bytes);
        }
      }
      int status = c.getResponseCode();
      if (status < 200 || status > 299) {
        int session = TokenSource.sessionCode(TokenSource.errorEnvelope(c));
        if (session != 0) throw TokenSource.rejectedWrite(source, auth, session);
      }
      if (status < 200 || status > 299)
        throw new IOException(
            "Cloud HTTP " + status + ". Outcome unknown; refresh before retrying.");
      if (c.getContentLengthLong() > 2 * 1024 * 1024)
        throw new IOException("Response exceeds size limit; outcome unknown");
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (InputStream in = c.getInputStream()) {
        byte[] block = new byte[8192];
        int n;
        while ((n = in.read(block)) != -1) {
          if (bytes.size() + n > 2 * 1024 * 1024)
            throw new IOException("Response exceeds size limit; outcome unknown");
          bytes.write(block, 0, n);
        }
      }
      JSONObject response = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
      int session = TokenSource.sessionCode(response);
      if (session != 0) throw TokenSource.rejectedWrite(source, auth, session);
      Object code = response.opt("code");
      if (!(code instanceof Number) || ((Number) code).doubleValue() != 200)
        throw new IOException(
            "Coolhome refused it (code "
                + code
                + (response.optString("msg").isEmpty() ? "" : ": " + response.optString("msg").replaceAll("[\\r\\n]", " ").trim())
                + "). Refresh to check the current configuration.");
      return response;
    } catch (JSONException e) {
      throw new IOException("Invalid cloud response. Outcome unknown; refresh before retrying.");
    } finally {
      synchronized (this) {
        active.remove(c);
      }
      c.disconnect();
    }
  }

  @Override
  public synchronized void close() {
    tokens = null;
    for (HttpsURLConnection c : active) c.disconnect();
    active.clear();
  }
}
