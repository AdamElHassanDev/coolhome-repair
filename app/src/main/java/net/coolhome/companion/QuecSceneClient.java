package net.coolhome.companion;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/**
 * Separate scene adapter. Execution is an explicit operation, never part of configuration
 * reads/writes. Call only after a concrete user confirmation and durable backup. Never retries: a
 * failed request may already have changed a cloud rule.
 */
public final class QuecSceneClient implements AutoCloseable {
  private static final String HOST = "https://iot-api.elboni.net/v2/cep/enduserapi/";
  private final Set<HttpsURLConnection> active = new HashSet<>();
  private TokenSource tokens;

  interface ConnectionFactory {
    HttpsURLConnection open(URL url) throws IOException;
  }

  private final ConnectionFactory factory;

  public QuecSceneClient(String token) {
    this(source(token), url -> (HttpsURLConnection) url.openConnection());
  }

  public QuecSceneClient(TokenSource tokens) {
    this(tokens, url -> (HttpsURLConnection) url.openConnection());
  }

  QuecSceneClient(String token, ConnectionFactory factory) {
    this(source(token), factory);
  }

  QuecSceneClient(TokenSource tokens, ConnectionFactory factory) {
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
      JSONObject body = new JSONObject(draft.toString());
      body.put("fid", id(fid));
      JSONObject info = body.getJSONObject("sceneInfo");
      SceneDraft.validateName(info.getString("name"));
      info.remove("sceneId");
      info.remove("id");
      info.remove("executeResult");
      return send("sceneCreate", "POST", "", body.toString(), true);
    } catch (JSONException e) {
      throw new IOException("Invalid scene draft", e);
    }
  }

  public JSONObject edit(String fid, String sceneId, JSONObject draft) throws IOException {
    try {
      JSONObject body = new JSONObject(draft.toString());
      body.put("fid", id(fid));
      SceneDraft.validateName(body.getJSONObject("sceneInfo").getString("name"));
      body.getJSONObject("sceneInfo").put("sceneId", id(sceneId));
      return send("sceneEdit", "POST", "", body.toString(), true);
    } catch (JSONException e) {
      throw new IOException("Invalid scene draft", e);
    }
  }

  public JSONObject delete(String fid, String sceneId) throws IOException {
    return send(
        "sceneDelete",
        "DELETE",
        "fid=" + encode(id(fid)) + "&sceneId=" + encode(id(sceneId)),
        null,
        false);
  }

  /** Explicit user-confirmed request. A successful response is not confirmed physical execution. */
  public JSONObject execute(String fid, String sceneId) throws IOException {
    return send(
        "sceneExecute",
        "POST",
        "",
        "fid=" + encode(id(fid)) + "&sceneId=" + encode(id(sceneId)),
        false);
  }

  /**
   * Official batchAddCommonScene / batchDeleteCommonScene (SceneRepository:322-372): POST JSON
   * {fid, sceneIdList}. The scene editor sends one id (CreateSceneViewModel:423-480). data is
   * {successList, failList}.
   */
  public JSONObject favourite(String fid, List<String> sceneIds, boolean on) throws IOException {
    if (sceneIds == null || sceneIds.isEmpty()) throw new IllegalArgumentException("Choose a scene");
    try {
      JSONArray ids = new JSONArray();
      for (String sceneId : sceneIds) ids.put(id(sceneId));
      JSONObject body = new JSONObject().put("fid", id(fid)).put("sceneIdList", ids);
      return send(on ? "batchAddCommonScene" : "batchDeleteCommonScene", "POST", "", body.toString(), true);
    } catch (JSONException e) {
      throw new IOException("Invalid request", e);
    }
  }

  /**
   * Read-only: favourite scenes of a home, as the official home page loads them (SceneRepo
   * getCommonSceneData(1, 10) → GET selectCommonSceneList?fid=&page=&pageSize=;
   * PhilipschSceneServiceImp:47, SceneRepository:177-185).
   */
  public JSONObject commonScenes(String fid, int page, int pageSize) throws IOException {
    if (page < 1 || pageSize < 1 || pageSize > 100) throw new IllegalArgumentException("Invalid page");
    return send(
        "selectCommonSceneList",
        "GET",
        "fid=" + encode(id(fid)) + "&page=" + page + "&pageSize=" + pageSize,
        null,
        false);
  }

  /**
   * Runs a scene draft once on the devices without saving it (official executeTestScene,
   * SceneRepository:221-237: POST sceneTest, JSON {fid, isCommon, sceneInfo}). The caller must have
   * validated the draft (SceneDraft.validate) and confirmed with the user. Never retried.
   */
  public JSONObject test(String fid, JSONObject draft) throws IOException {
    try {
      JSONObject body = new JSONObject();
      body.put("fid", id(fid));
      body.put("isCommon", draft.optBoolean("isCommon"));
      JSONObject info = new JSONObject(draft.getJSONObject("sceneInfo").toString());
      SceneDraft.validateName(info.getString("name"));
      body.put("sceneInfo", info);
      return send("sceneTest", "POST", "", body.toString(), true);
    } catch (JSONException e) {
      throw new IOException("Invalid scene draft", e);
    }
  }

  /**
   * Read-only run history: POST form selectSceneLogList {fid, lastExecutionId, limit}
   * (SceneRepository:251-259). Rows: {sceneId, sceneName, executionId, executionTime,
   * executionResult}.
   */
  public JSONObject logs(String fid, long lastExecutionId, int limit) throws IOException {
    if (limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid limit");
    return send(
        "selectSceneLogList",
        "POST",
        "",
        "fid=" + encode(id(fid)) + "&lastExecutionId=" + Math.max(0, lastExecutionId) + "&limit=" + limit,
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

  private static String encode(String value) throws IOException {
    return URLEncoder.encode(value, "UTF-8");
  }

  private JSONObject send(String endpoint, String method, String query, String body, boolean json)
      throws IOException {
    if (!Arrays.asList(
                "sceneCreate",
                "sceneEdit",
                "sceneDelete",
                "sceneExecute",
                "sceneTest",
                "selectSceneLogList",
                "batchAddCommonScene",
                "batchDeleteCommonScene",
                "selectCommonSceneList")
            .contains(endpoint)
        || !method.equals(
            endpoint.equals("sceneDelete")
                ? "DELETE"
                : endpoint.equals("selectCommonSceneList") ? "GET" : "POST"))
      throw new IOException("Operation not allowed");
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
        factory.open(new URL(HOST + endpoint + (query.isEmpty() ? "" : "?" + query)));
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
