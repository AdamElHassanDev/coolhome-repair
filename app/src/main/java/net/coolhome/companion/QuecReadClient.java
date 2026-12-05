package net.coolhome.companion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Read-only vendor-cloud inspection. A successful response is NOT a device acknowledgement. Use on
 * a worker thread; close on logout/cancellation. Tokens come from a {@link TokenSource}.
 * Endpoint/parameter evidence: docs/capabilities-research.md.
 */
public final class QuecReadClient implements AutoCloseable {
  private static final String HOST = "https://iot-api.elboni.net";
  private static final String BIND = "/v2/binding/enduserapi/";
  private static final String CEP = "/v2/cep/enduserapi/";
  private static final int MAX_BYTES = 2 * 1024 * 1024;
  private static final Set<String> PATHS =
      new HashSet<>(
          Arrays.asList(
              BIND + "userDeviceList",
              BIND + "productTSL",
              BIND + "deviceInfo",
              CEP + "automation/list",
              CEP + "automation/detail",
              CEP + "selectSceneList",
              CEP + "selectSceneDetail",
              "/v2/family/enduserapi/getFamilyList",
              BIND + "getDeviceBusinessAttributes",
              CEP + "getCronJobList",
              CEP + "getCronJobInfo",
              "/v2/enduser/enduserapi/userInfo"));
  private final Set<HttpsURLConnection> active = new HashSet<>();

  interface ConnectionFactory {
    HttpsURLConnection open(URL url) throws IOException;
  }

  private final ConnectionFactory connections;
  private TokenSource tokens;
  private long cancellationGeneration;

  public QuecReadClient(String accessToken) {
    this(TokenSource.fixed(accessToken));
  }

  public QuecReadClient(TokenSource tokens) {
    this(tokens, url -> (HttpsURLConnection) url.openConnection());
  }

  QuecReadClient(String accessToken, ConnectionFactory connections) {
    this(TokenSource.fixed(accessToken), connections);
  }

  QuecReadClient(TokenSource tokens, ConnectionFactory connections) {
    if (connections == null) throw new IllegalArgumentException("Connection factory required");
    if (tokens == null) throw new IllegalArgumentException("A valid account access token is required");
    this.connections = connections;
    this.tokens = tokens;
  }

  public JSONObject userInfo() throws IOException {
    return get("/v2/enduser/enduserapi/userInfo", new LinkedHashMap<>());
  }

  public JSONObject families(int page) throws IOException {
    return get("/v2/family/enduserapi/getFamilyList", page(page));
  }

  public JSONObject attributes(String pk, String dk) throws IOException {
    Map<String, String> q = query("pk", id(pk));
    q.put("dk", id(dk));
    return get(BIND + "getDeviceBusinessAttributes", q);
  }

  public JSONObject schedules(String pk, String dk, int type, int page) throws IOException {
    Map<String, String> q = page(page);
    q.put("pk", id(pk));
    q.put("dk", id(dk));
    q.put("type", Integer.toString(type));
    return get(CEP + "getCronJobList", q);
  }

  public JSONObject schedule(String ruleId) throws IOException {
    return get(CEP + "getCronJobInfo", query("ruleId", id(ruleId)));
  }

  public JSONObject devices(int page) throws IOException {
    Map<String, String> query = page(page);
    query.put("isAssociation", "false");
    query.put("secondItemCode", "");
    return get(BIND + "userDeviceList", query);
  }

  public JSONObject tsl(String pk) throws IOException {
    return get(BIND + "productTSL", query("pk", id(pk)));
  }

  public JSONObject device(String pk, String dk) throws IOException {
    Map<String, String> query = query("pk", id(pk));
    query.put("dk", id(dk));
    return get(BIND + "deviceInfo", query);
  }

  public JSONObject automations(int page) throws IOException {
    return automations(null, page);
  }

  public JSONObject automations(String fid, int page) throws IOException {
    Map<String, String> query = page(page);
    family(query, fid);
    return get(CEP + "automation/list", query);
  }

  public JSONObject automation(String automationId) throws IOException {
    return automation(null, automationId);
  }

  public JSONObject automation(String fid, String automationId) throws IOException {
    if (automationId == null || !automationId.matches("[0-9]{1,19}"))
      throw new IllegalArgumentException("Invalid automation ID");
    try {
      Long.parseLong(automationId);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid automation ID");
    }
    Map<String, String> query = query("automationId", automationId);
    family(query, fid);
    return get(CEP + "automation/detail", query);
  }

  public JSONObject scenes(int page) throws IOException {
    return scenes(null, page);
  }

  public JSONObject scenes(String fid, int page) throws IOException {
    Map<String, String> query = page(page);
    family(query, fid);
    return get(CEP + "selectSceneList", query);
  }

  public JSONObject scene(String fid, String sceneId) throws IOException {
    Map<String, String> query = query("sceneId", id(sceneId));
    family(query, fid);
    return get(CEP + "selectSceneDetail", query);
  }

  private static Map<String, String> query(String key, String value) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put(key, value);
    return query;
  }

  private static Map<String, String> page(int page) {
    if (page < 1 || page > 100000) throw new IllegalArgumentException("Page must be positive");
    Map<String, String> query = query("page", Integer.toString(page));
    query.put("pageSize", "50");
    return query;
  }

  private static void family(Map<String, String> query, String fid) {
    if (fid != null && !fid.isEmpty()) query.put("fid", id(fid));
  }

  private static String id(String value) {
    if (value == null
        || value.isEmpty()
        || value.length() > 256
        || value.indexOf('\n') >= 0
        || value.indexOf('\r') >= 0) throw new IllegalArgumentException("Invalid identifier");
    return value;
  }

  /**
   * Reads are safe to repeat, so like the official app's interceptor an expired-token reply (5032)
   * renews the session and retries once with the new token.
   */
  private JSONObject get(String path, Map<String, String> query) throws IOException {
    TokenSource source;
    synchronized (this) {
      source = tokens;
    }
    if (source == null) throw new IOException("Session closed");
    String auth = source.current();
    for (int attempt = 0; ; attempt++) {
      if (auth == null) throw new TokenSource.SessionExpiredException(false);
      TokenSource.validate(auth);
      JSONObject json = getOnce(path, query, auth.trim());
      int session = TokenSource.sessionCode(json);
      if (session == 0) return checked(json);
      if (session == TokenSource.INVALID) {
        source.invalidated(auth);
        throw new TokenSource.SessionExpiredException(false);
      }
      if (attempt > 0) throw new TokenSource.SessionExpiredException(false);
      String next;
      try {
        next = source.renew(auth);
      } catch (IOException e) {
        throw TokenSource.SessionExpiredException.renewalFailed();
      }
      if (next == null || next.equals(auth)) throw new TokenSource.SessionExpiredException(false);
      auth = next;
    }
  }

  private static JSONObject checked(JSONObject json) throws IOException {
    Object code = json.opt("code");
    if (!(code instanceof Number) || ((Number) code).doubleValue() != 200.0)
      throw new IOException("Vendor cloud rejected request or returned an invalid envelope");
    if (!json.has("data")) throw new IOException("Vendor response is missing data");
    return json;
  }

  private JSONObject getOnce(String path, Map<String, String> query, String token)
      throws IOException {
    if (!PATHS.contains(path)) throw new IOException("Endpoint is not allowed");
    StringBuilder url = new StringBuilder(HOST).append(path).append('?');
    for (Map.Entry<String, String> entry : query.entrySet()) {
      url.append(URLEncoder.encode(entry.getKey(), "UTF-8"))
          .append('=')
          .append(URLEncoder.encode(entry.getValue(), "UTF-8"))
          .append('&');
    }
    HttpsURLConnection connection = connections.open(new URL(url.toString()));
    final long requestGeneration;
    synchronized (this) {
      if (Thread.currentThread().isInterrupted()) {
        connection.disconnect();
        throw new IOException("Request cancelled");
      }
      requestGeneration = cancellationGeneration;
      if (tokens == null) {
        connection.disconnect();
        throw new IOException("Session closed");
      }
      connection.setRequestProperty("Authorization", token);
      active.add(connection);
    }
    try {
      connection.setRequestMethod("GET");
      connection.setConnectTimeout(10000);
      connection.setReadTimeout(15000);
      connection.setInstanceFollowRedirects(false);
      connection.setUseCaches(false);
      connection.setRequestProperty("Accept", "application/json");
      connection.setRequestProperty("Cache-Control", "no-cache");
      int status = connection.getResponseCode();
      synchronized (this) {
        checkSession(requestGeneration);
      }
      if (status < 200 || status > 299) {
        JSONObject envelope = TokenSource.errorEnvelope(connection);
        if (TokenSource.sessionCode(envelope) != 0) return envelope;
        if (status == 401 || status == 403)
          throw new IOException("Account authorization expired or access denied");
        throw new IOException("Vendor cloud HTTP " + status);
      }
      if (connection.getContentLengthLong() > MAX_BYTES)
        throw new IOException("Vendor response exceeds size limit");
      byte[] buffer = new byte[8192];
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      try (InputStream stream = connection.getInputStream()) {
        int count;
        while ((count = stream.read(buffer)) != -1) {
          synchronized (this) {
            checkSession(requestGeneration);
          }
          if (body.size() + count > MAX_BYTES)
            throw new IOException("Vendor response exceeds size limit");
          body.write(buffer, 0, count);
        }
      }
      JSONObject json = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
      synchronized (this) {
        checkSession(requestGeneration);
      }
      return json;
    } catch (JSONException e) {
      throw new IOException("Vendor returned malformed JSON");
    } finally {
      synchronized (this) {
        active.remove(connection);
      }
      connection.disconnect();
    }
  }

  private void checkSession(long requestGeneration) throws IOException {
    if (tokens == null) throw new IOException("Session closed");
    if (requestGeneration != cancellationGeneration || Thread.currentThread().isInterrupted())
      throw new IOException("Request cancelled");
  }

  public synchronized void cancelRequests() {
    cancellationGeneration++;
    for (HttpsURLConnection connection : active) connection.disconnect();
    active.clear();
  }

  @Override
  public synchronized void close() {
    tokens = null;
    cancellationGeneration++;
    for (HttpsURLConnection connection : active) connection.disconnect();
    active.clear();
  }
}
