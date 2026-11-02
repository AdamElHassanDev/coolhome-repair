package net.coolhome.companion;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Read-only enumeration and configuration backup. Invoke on a worker thread. Unknown JSON fields
 * are preserved. No method creates, enables, executes, edits or deletes rules.
 */
public final class AutomationRepository {
  private static final int MAX_PAGES = 200;
  private static final int MAX_ITEMS = 5000;
  private static final int MAX_BACKUP_BYTES = 20 * 1024 * 1024;

  public interface Source {
    JSONObject families(int page) throws IOException;

    JSONObject automations(String fid, int page) throws IOException;

    JSONObject automation(String fid, String id) throws IOException;

    JSONObject scenes(String fid, int page) throws IOException;

    JSONObject scene(String fid, String id) throws IOException;
  }

  private interface PageReader {
    JSONObject read(int page) throws IOException;
  }

  private final Source source;

  public AutomationRepository(Source source) {
    if (source == null) throw new IllegalArgumentException("Source required");
    this.source = source;
  }

  public AutomationRepository(QuecReadClient client) {
    this(
        new Source() {
          public JSONObject families(int page) throws IOException {
            return client.families(page);
          }

          public JSONObject automations(String fid, int page) throws IOException {
            return client.automations(fid, page);
          }

          public JSONObject automation(String fid, String id) throws IOException {
            return client.automation(fid, id);
          }

          public JSONObject scenes(String fid, int page) throws IOException {
            return client.scenes(fid, page);
          }

          public JSONObject scene(String fid, String id) throws IOException {
            return client.scene(fid, id);
          }
        });
  }

  /**
   * All accessible family contexts; personal context is used only when family list is empty. A
   * complete result means all pages/details were obtained and listings stayed stable during
   * verification. Vendor APIs do not provide transactional snapshots, so atomicSnapshot is false.
   */
  public JSONObject backupAll() throws IOException {
    try {
      JSONObject backup = new JSONObject();
      backup.put("formatVersion", 1).put("startedAtEpochMs", System.currentTimeMillis());
      backup.put("complete", false).put("atomicSnapshot", false);
      backup.put(
          "coverage",
          "Every family returned by authorized family discovery; personal context if no families");
      JSONObject families = section();
      backup.put("families", families);
      JSONArray scopes = new JSONArray();
      backup.put("scopes", scopes);
      List<JSONObject> familyRows;
      try {
        familyRows = enumerate(page -> source.families(page), families.getJSONArray("pages"));
      } catch (IOException failure) {
        fail(families, failure);
        return finish(backup, false);
      }
      Set<String> seen = new HashSet<>();
      for (JSONObject row : familyRows) {
        String fid = identifier(row, "fid");
        if (!seen.add(fid)) {
          fail(families, new IOException("Duplicate family identifier; retry discovery"));
          return finish(backup, false);
        }
      }
      families.put("complete", true);
      if (familyRows.isEmpty())
        familyRows.add(
            new JSONObject().put("fid", JSONObject.NULL).put("familyName", "Personal account"));
      boolean complete = true;
      for (JSONObject family : familyRows) {
        cancelled();
        String fid = family.isNull("fid") ? null : identifier(family, "fid");
        JSONObject scope =
            new JSONObject()
                .put("fid", fid == null ? JSONObject.NULL : fid)
                .put("family", cloneJson(family));
        scopes.put(scope);
        JSONObject rules = inspectRules(fid, false);
        scope.put("automations", rules);
        JSONObject scenes = inspectRules(fid, true);
        scope.put("scenes", scenes);
        complete &= rules.getBoolean("complete") && scenes.getBoolean("complete");
        sizeCheck(backup);
      }
      // Verify family scope membership did not change during the backup.
      JSONArray verification = new JSONArray();
      families.put("verificationPages", verification);
      try {
        List<JSONObject> rows = enumerate(page -> source.families(page), verification);
        Set<String> actual = new HashSet<>();
        for (JSONObject row : rows) actual.add(identifier(row, "fid"));
        if (!actual.equals(seen))
          throw new IOException("Family membership changed during backup; retry");
      } catch (IOException failure) {
        fail(families, failure);
        complete = false;
      }
      return finish(backup, complete);
    } catch (JSONException failure) {
      throw new IOException("Invalid backup data structure", failure);
    }
  }

  private JSONObject inspectRules(String fid, boolean scene) throws JSONException, IOException {
    JSONObject result = section();
    JSONArray details = new JSONArray();
    result.put("details", details);
    PageReader reader = page -> scene ? source.scenes(fid, page) : source.automations(fid, page);
    try {
      List<JSONObject> rows = enumerate(reader, result.getJSONArray("pages"));
      Map<String, String> original = keyed(rows, scene);
      int detailBytes = 0;
      for (JSONObject row : rows) {
        cancelled();
        String id = ruleId(row, scene);
        JSONObject entry = new JSONObject().put("id", id).put("summary", cloneJson(row));
        details.put(entry);
        try {
          JSONObject response = scene ? source.scene(fid, id) : source.automation(fid, id);
          detailBytes +=
              response.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
          if (detailBytes > MAX_BACKUP_BYTES) throw new IOException("Backup size limit exceeded");
          entry.put("response", cloneJson(response));
          JSONObject data = data(response);
          if (!id.equals(ruleId(data, scene)))
            throw new IOException("Rule detail identifier mismatch");
          entry.put("complete", true);
        } catch (IOException failure) {
          fail(entry, failure);
        }
        if (detailBytes > MAX_BACKUP_BYTES) throw new IOException("Backup size limit exceeded");
      }
      JSONArray verificationPages = new JSONArray();
      result.put("verificationPages", verificationPages);
      Map<String, String> verified = keyed(enumerate(reader, verificationPages), scene);
      if (!original.equals(verified))
        throw new IOException("Rule listing changed during backup; retry");
      boolean complete = true;
      for (int index = 0; index < details.length(); index++)
        complete &= details.getJSONObject(index).optBoolean("complete", false);
      result.put("complete", complete).put("count", rows.size());
      if (!complete) result.put("error", "One or more rule details were unavailable");
    } catch (IOException failure) {
      fail(result, failure);
    }
    return result;
  }

  private static Map<String, String> keyed(List<JSONObject> rows, boolean scene)
      throws IOException, JSONException {
    Map<String, String> result = new LinkedHashMap<>();
    for (JSONObject row : rows) {
      String id = ruleId(row, scene);
      if (result.put(id, canonical(row)) != null)
        throw new IOException("Duplicate rule identifier; retry backup");
    }
    return result;
  }

  /** Raw accepted response envelopes are retained before pagination validation. */
  private static List<JSONObject> enumerate(PageReader reader, JSONArray pages) throws IOException {
    List<JSONObject> result = new ArrayList<>();
    Long total = null;
    try {
      for (int page = 1; page <= MAX_PAGES; page++) {
        cancelled();
        JSONObject response = reader.read(page);
        pages.put(cloneJson(response));
        JSONObject data = data(response);
        Long responsePage = integer(data, data.has("pageNum") ? "pageNum" : "page");
        if (responsePage != null && responsePage != page)
          throw new IOException("Unexpected page number; backup incomplete");
        Long declaredTotal = integer(data, "total");
        if (declaredTotal != null) {
          if (total != null && !total.equals(declaredTotal))
            throw new IOException("Item total changed during pagination");
          total = declaredTotal;
          if (total > MAX_ITEMS) throw new IOException("Backup item limit exceeded");
        }
        JSONArray list = data.optJSONArray("list");
        if (list == null) {
          if (total != null && total == 0) list = new JSONArray();
          else throw new IOException("Missing rule or family list; backup incomplete");
        }
        for (int index = 0; index < list.length(); index++) {
          JSONObject row = list.optJSONObject(index);
          if (row == null) throw new IOException("Malformed list entry");
          result.add(cloneJson(row));
          if (result.size() > MAX_ITEMS) throw new IOException("Backup item limit exceeded");
        }
        Boolean next = flag(data, "hasNextPage");
        Boolean last = flag(data, "isLastPage");
        Long count = integer(data, "pages");
        if (next != null && last != null && next == last)
          throw new IOException("Contradictory pagination flags");
        Boolean pageNext = count == null ? null : page < count;
        if (next != null && pageNext != null && !next.equals(pageNext))
          throw new IOException("Contradictory page count");
        if (next == null) next = last == null ? pageNext : !last;
        if (next == null && total != null) next = result.size() < total;
        if (next == null)
          next = list.length() != 0; // Do not assume a short page is the final page.
        if (!next) {
          if (total != null && result.size() != total)
            throw new IOException("Listed item count does not match total");
          return result;
        }
        if (list.length() == 0) throw new IOException("Empty intermediate page; backup incomplete");
        if (pages.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
            > MAX_BACKUP_BYTES) throw new IOException("Backup size limit exceeded");
      }
      throw new IOException("Backup page limit exceeded");
    } catch (JSONException failure) {
      throw new IOException("Malformed pagination response", failure);
    }
  }

  private static JSONObject data(JSONObject response) throws IOException {
    if (response == null
        || !(response.opt("code") instanceof Number)
        || ((Number) response.opt("code")).doubleValue() != 200)
      throw new IOException("Vendor rejected inspection request");
    JSONObject data = response.optJSONObject("data");
    if (data == null) throw new IOException("Missing response data object");
    return data;
  }

  private static Long integer(JSONObject object, String field) throws IOException {
    if (!object.has(field)) return null;
    Object value = object.opt(field);
    if (!(value instanceof Number)) throw new IOException("Invalid pagination number");
    double number = ((Number) value).doubleValue();
    if (!Double.isFinite(number)
        || number < 0
        || number != Math.rint(number)
        || number > Integer.MAX_VALUE) throw new IOException("Invalid pagination number");
    return ((Number) value).longValue();
  }

  private static Boolean flag(JSONObject object, String field) throws IOException {
    if (!object.has(field)) return null;
    Object value = object.opt(field);
    if (!(value instanceof Boolean)) throw new IOException("Invalid pagination flag");
    return (Boolean) value;
  }

  private static String ruleId(JSONObject row, boolean scene) throws IOException {
    if (scene) {
      JSONObject nested = row.optJSONObject("sceneInfo");
      return identifier(nested == null ? row : nested, "sceneId");
    }
    return identifier(row, "automationId");
  }

  private static String identifier(JSONObject object, String field) throws IOException {
    Object value = object.opt(field);
    if (!(value instanceof String) && !(value instanceof Number))
      throw new IOException("Missing " + field);
    String id = value.toString();
    if (id.isEmpty() || id.length() > 256) throw new IOException("Invalid " + field);
    return id;
  }

  private static JSONObject section() throws JSONException {
    return new JSONObject().put("complete", false).put("pages", new JSONArray());
  }

  private static void fail(JSONObject object, IOException failure)
      throws JSONException, IOException {
    cancelled();
    object
        .put("complete", false)
        .put("error", failure.getMessage() == null ? "Inspection failed" : failure.getMessage());
  }

  private static void cancelled() throws IOException {
    if (Thread.currentThread().isInterrupted()) throw new IOException("Backup cancelled");
  }

  private static JSONObject finish(JSONObject backup, boolean complete)
      throws JSONException, IOException {
    cancelled();
    backup.put("finishedAtEpochMs", System.currentTimeMillis()).put("complete", complete);
    sizeCheck(backup);
    return backup;
  }

  private static void sizeCheck(JSONObject backup) throws IOException {
    if (backup.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
        > MAX_BACKUP_BYTES) throw new IOException("Backup size limit exceeded");
  }

  private static JSONObject cloneJson(JSONObject object) throws JSONException {
    return new JSONObject(object.toString());
  }

  static String canonical(Object value) throws JSONException {
    if (value instanceof JSONObject) {
      JSONObject object = (JSONObject) value;
      java.util.TreeMap<String, Object> sorted = new java.util.TreeMap<>();
      java.util.Iterator<String> keys = object.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        sorted.put(key, object.get(key));
      }
      StringBuilder text = new StringBuilder("{");
      for (Map.Entry<String, Object> entry : sorted.entrySet())
        text.append(JSONObject.quote(entry.getKey()))
            .append(':')
            .append(canonical(entry.getValue()))
            .append(',');
      return text.append('}').toString();
    }
    if (value instanceof JSONArray) {
      JSONArray array = (JSONArray) value;
      StringBuilder text = new StringBuilder("[");
      for (int index = 0; index < array.length(); index++)
        text.append(canonical(array.get(index))).append(',');
      return text.append(']').toString();
    }
    String text = new JSONArray().put(value).toString();
    return text.substring(1, text.length() - 1);
  }
}
