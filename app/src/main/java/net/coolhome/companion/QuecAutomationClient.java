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
  private static final String HOST = "https://iot-api.elboni.net/v2/cep/enduserapi/automation/";
  private final Set<HttpsURLConnection> active = new HashSet<>();
  private String token;

  interface ConnectionFactory {
    HttpsURLConnection open(URL url) throws IOException;
  }

  private final ConnectionFactory factory;

  public QuecAutomationClient(String token) {
    this(token, url -> (HttpsURLConnection) url.openConnection());
  }

  QuecAutomationClient(String token, ConnectionFactory factory) {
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
    if (!Arrays.asList("save", "edit", "status", "del").contains(endpoint))
      throw new IOException("Operation not allowed");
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
