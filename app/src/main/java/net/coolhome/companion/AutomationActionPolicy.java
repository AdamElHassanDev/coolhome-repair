package net.coolhome.companion;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.*;

/** Stable AC operations verified in the product panel. RW schema alone is not safety evidence. */
public final class AutomationActionPolicy {
  private static final Set<String> STABLE =
      new HashSet<>(
          Arrays.asList(
              "switch",
              "temp_set",
              "mode",
              "fan_speed",
              "fan_type",
              "horizontal",
              "eco",
              "strong_wind_switch",
              "silent_wind_switch",
              "sleep",
              "display",
              "temp_unit"));

  private AutomationActionPolicy() {}

  public static boolean stable(String code) {
    return STABLE.contains(code);
  }

  /** Official AutoConstants.ACTION_LIMIT_NUM. */
  public static final int MAX_ACTIONS = 50;

  /** Official AutoConstants.CompareType. */
  public static final List<String> COMPARE =
      Collections.unmodifiableList(Arrays.asList("==", "!=", ">", ">=", "<", "<="));

  /**
   * Comparisons the official condition pickers emit: numbers offer "<", "==" and ">"
   * (DevicePropertyNumberPop:107-119); BOOL/ENUM rows always use "==" (DevicePropertyBoolEnumPop:109).
   * The other AutoConstants.CompareType values exist in the SDK but no official screen sends them.
   */
  public static final List<String> OFFICIAL_NUMBER_COMPARE =
      Collections.unmodifiableList(Arrays.asList(">", "<", "=="));

  /**
   * Official DelayPop: a minutes wheel and a seconds wheel, each 0..59, confirm disabled at 0:00;
   * delayTime is minutes * 60 + seconds (DelayPop:57, :133, :164-176, :207).
   */
  public static final int MAX_DELAY_SECONDS = 59 * 60 + 59;

  /** Official AutoConstants.ActionType.DELAY (1): {type:1, delayTime (seconds), sort}. */
  public static boolean isDelayAction(JSONObject action) {
    if (action.optInt("type", -1) != 1
        || action.has("property")
        || action.has("productKey")
        || action.has("deviceKey")
        || action.has("sceneId")) return false;
    Object t = action.opt("delayTime");
    if (!(t instanceof Number)) return false;
    double v = ((Number) t).doubleValue();
    return v == Math.rint(v) && v >= 1 && v <= MAX_DELAY_SECONDS;
  }

  /** Device property actions: 2 = one device, 3 = a device group (AutoConstants.ActionType). */
  public static boolean isPropertyAction(JSONObject action) {
    int type = action.optInt("type", -1);
    return type == 2 || type == 3;
  }

  /** Official AutoConstants.ActionType.EXEC_SCENE: an action that runs a saved scene. */
  public static boolean isSceneAction(JSONObject action) {
    return action.optInt("type", -1) == 4
        && !action.optString("sceneId", "").trim().isEmpty()
        && !action.has("property")
        && !action.has("productKey")
        && !action.has("deviceKey")
        && !action.has("delayTime");
  }

  /**
   * AC dependency rules of the official action/scene editors (AirConditionUtils.handlePropertyValue,
   * isPropertyShow; SceneActionLogicManager): off sends power only; temperature only with power on in
   * cool, heat or dry (or with the mode left unchanged) and always together with its unit; dry drops
   * fan, turbo and quiet; fan mode drops temperature and needs a fixed fan speed. Only stable codes are
   * accepted. Values are not range-checked here (see SceneDraft.typedValue / validValue).
   */
  /** Power value meaning "leave it as it is": only change the AC if it's already on. */
  public static final String KEEP_POWER = "keep";

  public static Map<String, String> acSettings(Map<String, String> chosen) {
    Map<String, String> in = new LinkedHashMap<>();
    for (Map.Entry<String, String> e : chosen.entrySet())
      if (e.getValue() != null) in.put(e.getKey(), e.getValue().trim());
    for (String code : in.keySet())
      if (!stable(code)) throw new IllegalArgumentException("Unverified setting is blocked: " + code);
    String power = in.get("switch");
    if (power == null) throw new IllegalArgumentException("Choose whether the AC turns on or off");
    // "keep": leave power as it is. Verified live (pe12je, 2026-12-05): a temp_set sent without
    // switch to an AC that is off is stored and the AC stays off. Same rules as "on", minus switch.
    boolean keep = power.equals(KEEP_POWER);
    if (keep) {
      in.put("switch", "true");
      power = "true";
    }
    Map<String, String> out = new LinkedHashMap<>();
    if (power.equals("false")) {
      out.put("switch", "false");
      return out;
    }
    if (!power.equals("true")) throw new IllegalArgumentException("Invalid power value");
    String mode = in.get("mode");
    if ("0".equals(mode) || "4".equals(mode)) {
      in.remove("temp_set");
      in.remove("temp_unit");
    }
    if ("3".equals(mode)) {
      in.remove("fan_speed");
      in.remove("strong_wind_switch");
      in.remove("silent_wind_switch");
    }
    if ("4".equals(mode) && "0".equals(in.get("fan_speed")))
      throw new IllegalArgumentException("Fan mode needs a fixed fan speed");
    if ("true".equals(in.get("strong_wind_switch")) && "true".equals(in.get("silent_wind_switch")))
      throw new IllegalArgumentException("Turbo and Quiet can't both be on");
    if (in.containsKey("temp_set")) {
      if (!in.containsKey("temp_unit")) in.put("temp_unit", "0");
    } else in.remove("temp_unit");
    for (String code : ORDER) if (in.containsKey(code)) out.put(code, in.get(code));
    for (Map.Entry<String, String> e : in.entrySet())
      if (!out.containsKey(e.getKey())) out.put(e.getKey(), e.getValue());
    if (keep) {
      out.remove("switch");
      if (out.isEmpty()) throw new IllegalArgumentException("Choose at least one setting to change");
    }
    return out;
  }

  /**
   * Resets the official automation action dialog appends to every device action
   * (DevicePropertyDialog.getProperties, :193-212): in dry mode fan_speed=1, strong=false,
   * silent=false; always sleep=false and fan_type=0 (TSLConfig.TSL_ATTR_AIR_CONDITION_MODE_VALUE_AUTO).
   * Only the stable codes are injected, only with the power on, and never over a user's choice.
   * Excluded on purpose (unverified codes): in_control, diy_sleep_switch, wind_region,
   * air_conditioning_buzzer.
   */
  public static Map<String, String> withOfficialResets(Map<String, String> settings) {
    Map<String, String> out = new LinkedHashMap<>(settings);
    if (!"true".equals(out.get("switch"))) return out;
    if ("3".equals(out.get("mode"))) {
      out.putIfAbsent("fan_speed", "1");
      out.putIfAbsent("strong_wind_switch", "false");
      out.putIfAbsent("silent_wind_switch", "false");
    }
    out.putIfAbsent("sleep", "false");
    out.putIfAbsent("fan_type", "0");
    return out;
  }

  private static final List<String> ORDER =
      Arrays.asList(
          "switch",
          "mode",
          "temp_set",
          "temp_unit",
          "fan_speed",
          "strong_wind_switch",
          "silent_wind_switch",
          "eco",
          "sleep",
          "fan_type",
          "horizontal",
          "display");

  public static void validateAutomationActions(
      JSONObject draft, JSONObject original, boolean creating) throws JSONException {
    JSONArray actions = draft.getJSONArray("actions"),
        oldActions = original == null ? null : original.optJSONArray("actions");
    if (actions.length() == 0)
      throw new IllegalArgumentException("At least one verified device action is required");
    if (actions.length() > MAX_ACTIONS)
      throw new IllegalArgumentException("An automation can have at most " + MAX_ACTIONS + " actions");
    // Official autoSaveCheck / autoTestCheck (AutoEditViewModel:685, :960): no trailing delay.
    if (actions.getJSONObject(actions.length() - 1).optInt("type", -1) == 1)
      throw new IllegalArgumentException("A delay can't be the last step. Add a step after it or remove it.");
    for (int i = 0; i < actions.length(); i++) {
      JSONObject action = actions.getJSONObject(i),
          old = oldActions == null ? null : oldActions.optJSONObject(i);
      if (creating && (isSceneAction(action) || isDelayAction(action))) continue;
      if (creating && action.optInt("type", -1) == 1)
        throw new IllegalArgumentException(
            "A delay must be between 1 second and " + MAX_DELAY_SECONDS / 60 + " minutes 59 seconds");
      if (creating
          && action.optInt("type", -1) == 3
          && (action.optString("productKey").trim().isEmpty()
              || action.optString("deviceKey").trim().isEmpty()))
        throw new IllegalArgumentException("Group action is missing its group");
      if (!isPropertyAction(action)) {
        if (!creating
            && old != null
            && AutomationRepository.canonical(old).equals(AutomationRepository.canonical(action)))
          continue;
        throw new IllegalArgumentException(
            "Unverified action structure may only be preserved unchanged on edit");
      }
      JSONArray properties = action.getJSONArray("property");
      if (properties.length() == 0)
        throw new IllegalArgumentException("Device properties are required");
      for (int k = 0; k < properties.length(); k++) {
        JSONObject property = properties.getJSONObject(k);
        String code = property.getString("code");
        if (stable(code)) continue;
        boolean unchanged = false;
        if (!creating
            && old != null
            && action.optString("productKey").equals(old.optString("productKey"))
            && action.optString("deviceKey").equals(old.optString("deviceKey"))
            && action.optInt("type") == old.optInt("type")) {
          JSONArray prior = old.optJSONArray("property");
          if (prior != null)
            for (int n = 0; n < prior.length(); n++) {
              JSONObject item = prior.optJSONObject(n);
              if (item != null
                  && code.equals(item.optString("code"))
                  && AutomationRepository.canonical(item)
                      .equals(AutomationRepository.canonical(property))) unchanged = true;
            }
        }
        if (!unchanged)
          throw new IllegalArgumentException(
              "Unverified maintenance or experimental action is blocked: " + code);
      }
    }
  }
}
