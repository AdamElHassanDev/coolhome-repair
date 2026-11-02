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
  private String token;

  interface ConnectionFactory {
    HttpsURLConnection open(URL url) throws IOException;
  }

  private final ConnectionFactory factory;

  public QuecSceneClient(String token) {
    this(token, url -> (HttpsURLConnection) url.openConnection());
  }

  QuecSceneClient(String token, ConnectionFactory factory) {
    if (token == null
        || token.trim().isEmpty()
        || token.length() > 16384
        || token.contains("\r")
        || token.contains("\n")) throw new IllegalArgumentException("Invalid account session");
    this.token = token;
    this.factory = factory;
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
    if (!Arrays.asList("sceneCreate", "sceneEdit", "sceneDelete", "sceneExecute")
        .contains(endpoint)) throw new IOException("Operation not allowed");
    if (Thread.currentThread().isInterrupted())
      throw new IOException("Operation cancelled before submission");
    HttpsURLConnection c =
        factory.open(new URL(HOST + endpoint + (query.isEmpty() ? "" : "?" + query)));
    synchronized (this) {
      if (token == null) {
        c.disconnect();
        throw new IOException("Session closed");
      }
      active.add(c);
      c.setRequestProperty("Authorization", token);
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
      Object code = response.opt("code");
      if (!(code instanceof Number) || ((Number) code).doubleValue() != 200)
        throw new IOException("Cloud rejected the change; refresh to check current configuration");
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
    token = null;
    for (HttpsURLConnection c : active) c.disconnect();
    active.clear();
  }
}
