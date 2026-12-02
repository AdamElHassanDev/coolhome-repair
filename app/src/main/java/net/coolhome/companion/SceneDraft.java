package net.coolhome.companion;

import java.math.BigDecimal;
import java.util.*;
import org.json.*;

/**
 * APK-model based conversion of verified device-property actions to a manual scene. Triggers are
 * intentionally not transferred. Delays, groups, and nested scenes are rejected.
 */
public final class SceneDraft {
  private SceneDraft() {}

  public static JSONObject fromAutomation(JSONObject rule, Map<String, JSONObject> schemas)
      throws JSONException {
    JSONArray actions = rule.getJSONArray("actions"), metadata = new JSONArray();
    Set<String> devices = new HashSet<>();
    Object icon = rule.opt("icon");
    if (actions.length() == 0) throw new IllegalArgumentException("The template has no actions");
    for (int i = 0; i < actions.length(); i++) {
      JSONObject source = actions.getJSONObject(i);
      if (source.optInt("type", -1) != 2)
        throw new IllegalArgumentException(
            "Only ordinary device-property actions can be copied to a scene; delays, groups and"
                + " nested scenes are not converted");
      String pk = source.getString("productKey"), dk = source.getString("deviceKey");
      if (!devices.add(pk + "/" + dk))
        throw new IllegalArgumentException(
            "Repeated actions on the same device require manual review; no order is assumed");
      JSONObject schema = schemas.get(pk);
      if (schema == null)
        throw new IllegalArgumentException("Device capability schema is unavailable");
      JSONArray properties = source.getJSONArray("property"), values = new JSONArray();
      for (int p = 0; p < properties.length(); p++) {
        JSONObject property = properties.getJSONObject(p);
        if (!AutomationActionPolicy.stable(property.optString("code")))
          throw new IllegalArgumentException(
              "This action is not verified for stable controls: " + property.optString("code"));
        JSONObject definition = property(schema, property.getString("code"));
        if (definition == null || !"RW".equals(definition.optString("subType")))
          throw new IllegalArgumentException("Action is not verified as writable");
        if (definition.getInt("id") != property.getInt("id")
            || !definition.getString("dataType").equals(property.getString("dataType")))
          throw new IllegalArgumentException("Action schema identity mismatch");
        JSONObject action = new JSONObject();
        for (String key : new String[] {"id", "code", "dataType", "type", "subType", "name"})
          if (definition.has(key)) action.put(key, definition.get(key));
        action.put("value", typedValue(definition, property.getString("value")));
        if (property.has("unit")) action.put("unit", property.get("unit"));
        if (property.has("subName")) action.put("subName", property.get("subName"));
        values.put(action);
      }
      JSONObject device =
          new JSONObject()
              .put("productKey", pk)
              .put("deviceKey", dk)
              .put("deviceName", source.optString("name", "Air conditioner"))
              .put("deviceType", 1)
              .put("actionList", values);
      if (source.has("icon")) device.put("logoImage", source.get("icon"));
      for (int p = 0; p < values.length(); p++) {
        JSONObject value = values.getJSONObject(p);
        if ("temp_unit".equals(value.optString("code")))
          device.put("tempUnit", String.valueOf(value.get("value")));
      }
      if ((icon == null || icon == JSONObject.NULL) && source.has("icon"))
        icon = source.get("icon");
      metadata.put(device);
    }
    // Use the automation's own name; scenes live in their own list, so no prefix is needed.
    String sceneName = rule.optString("name", "").trim();
    if (sceneName.isEmpty()) sceneName = "Preferred settings";
    if (sceneName.length() > 20) {
      String cut = sceneName.substring(0, 20);
      int space = cut.lastIndexOf(' ');
      sceneName = (space >= 8 ? cut.substring(0, space) : cut).trim();
      if (Character.isHighSurrogate(sceneName.charAt(sceneName.length() - 1)))
        sceneName = sceneName.substring(0, sceneName.length() - 1);
    }
    JSONObject info = new JSONObject().put("name", sceneName).put("metaDataList", metadata);
    if (icon != null) info.put("icon", icon);
    JSONObject scene = new JSONObject().put("isCommon", false).put("sceneInfo", info);
    validate(scene, schemas);
    return scene;
  }

  public static void validateName(String name) {
    if (name == null || name.trim().isEmpty() || name.trim().length() > 20)
      throw new IllegalArgumentException("Scene name must contain 1–20 characters");
  }

  public static JSONObject property(JSONObject schema, String code) {
    JSONArray definitions = schema == null ? null : schema.optJSONArray("properties");
    if (definitions != null)
      for (int i = 0; i < definitions.length(); i++) {
        JSONObject item = definitions.optJSONObject(i);
        if (item != null && code.equals(item.optString("code"))) return item;
      }
    return null;
  }

  public static Object typedValue(JSONObject definition, String value) throws JSONException {
    JSONArray options = definition.optJSONArray("specs");
    if (options != null) {
      boolean allowed = false;
      for (int i = 0; i < options.length(); i++)
        if (value.equals(options.getJSONObject(i).optString("value"))) allowed = true;
      if (!allowed)
        throw new IllegalArgumentException("Unsupported value for " + definition.optString("name"));
    }
    String type = definition.getString("dataType");
    if (type.equals("BOOL")) {
      if (!value.equals("true") && !value.equals("false"))
        throw new IllegalArgumentException("Invalid boolean value");
      return Boolean.valueOf(value);
    }
    if (type.equals("ENUM")) return Long.parseLong(value);
    if (type.equals("INT") || type.equals("FLOAT") || type.equals("DOUBLE")) {
      JSONObject specs = definition.getJSONObject("specs");
      BigDecimal number = new BigDecimal(value),
          min = new BigDecimal(specs.getString("min")),
          max = new BigDecimal(specs.getString("max")),
          step = new BigDecimal(specs.getString("step"));
      if (number.compareTo(min) < 0
          || number.compareTo(max) > 0
          || step.signum() <= 0
          || number.subtract(min).remainder(step).signum() != 0)
        throw new IllegalArgumentException("Value outside supported range or step");
      if (type.equals("INT")) return number.longValueExact();
      double result = number.doubleValue();
      if (!Double.isFinite(result)) throw new IllegalArgumentException("Invalid numeric value");
      return result;
    }
    throw new IllegalArgumentException("This scene editor does not convert " + type + " values");
  }

  public static void validate(JSONObject scene, Map<String, JSONObject> schemas)
      throws JSONException {
    validate(scene, schemas, null);
  }

  public static void validate(
      JSONObject scene, Map<String, JSONObject> schemas, JSONObject original) throws JSONException {
    JSONObject info = scene.getJSONObject("sceneInfo");
    String name = info.getString("name").trim();
    validateName(name);
    JSONArray metadata = info.getJSONArray("metaDataList");
    if (metadata.length() == 0) throw new IllegalArgumentException("Scene needs device actions");
    Set<String> devices = new HashSet<>();
    for (int i = 0; i < metadata.length(); i++) {
      JSONObject device = metadata.getJSONObject(i);
      if (device.optInt("deviceType", -1) != 1)
        throw new IllegalArgumentException(
            "Group scenes are preserved but their action editing is not verified");
      String pk = device.getString("productKey"), dk = device.getString("deviceKey");
      if (!devices.add(pk + "/" + dk)) throw new IllegalArgumentException("Repeated scene device");
      JSONObject schema = schemas.get(pk);
      JSONArray actions = device.getJSONArray("actionList");
      Set<String> codes = new HashSet<>();
      if (actions.length() == 0) throw new IllegalArgumentException("Device action list is empty");
      String unit = "0";
      for (int p = 0; p < actions.length(); p++) {
        JSONObject action = actions.getJSONObject(p);
        if ("temp_unit".equals(action.optString("code")))
          unit = String.valueOf(action.get("value"));
      }
      for (int p = 0; p < actions.length(); p++) {
        JSONObject action = actions.getJSONObject(p);
        String code = action.getString("code");
        if (!AutomationActionPolicy.stable(code)) {
          JSONObject old = originalProperty(original, pk, dk, code);
          if (old != null
              && AutomationRepository.canonical(old).equals(AutomationRepository.canonical(action)))
            continue;
          throw new IllegalArgumentException(
              "Unverified maintenance or experimental scene action is blocked: " + code);
        }
        if (!codes.add(code)) throw new IllegalArgumentException("Duplicate scene property");
        JSONObject definition = property(schema, code);
        if (definition == null
            || !"RW".equals(definition.optString("subType"))
            || definition.getInt("id") != action.getInt("id")
            || !definition.getString("dataType").equals(action.getString("dataType")))
          throw new IllegalArgumentException("Unverified scene property: " + code);
        typedValue(definition, String.valueOf(action.get("value")));
        if (code.equals("temp_set")) {
          double value = Double.parseDouble(String.valueOf(action.get("value")));
          boolean fahrenheit = unit.equals("1");
          if (value < (fahrenheit ? 61 : 16) || value > (fahrenheit ? 88 : 31))
            throw new IllegalArgumentException("Scene target is outside supported panel range");
        }
      }
    }
  }

  private static JSONObject originalProperty(JSONObject scene, String pk, String dk, String code)
      throws JSONException {
    if (scene == null) return null;
    JSONObject info = scene.optJSONObject("sceneInfo");
    JSONArray devices = info == null ? null : info.optJSONArray("metaDataList");
    if (devices == null) return null;
    for (int i = 0; i < devices.length(); i++) {
      JSONObject device = devices.getJSONObject(i);
      if (!pk.equals(device.optString("productKey")) || !dk.equals(device.optString("deviceKey")))
        continue;
      JSONArray properties = device.optJSONArray("actionList");
      if (properties != null)
        for (int k = 0; k < properties.length(); k++) {
          JSONObject p = properties.getJSONObject(k);
          if (code.equals(p.optString("code"))) return p;
        }
    }
    return null;
  }
}
