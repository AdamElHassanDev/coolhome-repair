package net.coolhome.companion;

import java.util.Arrays;
import java.util.HashSet;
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

  public static void validateAutomationActions(
      JSONObject draft, JSONObject original, boolean creating) throws JSONException {
    JSONArray actions = draft.getJSONArray("actions"),
        oldActions = original == null ? null : original.optJSONArray("actions");
    if (actions.length() == 0)
      throw new IllegalArgumentException("At least one verified device action is required");
    for (int i = 0; i < actions.length(); i++) {
      JSONObject action = actions.getJSONObject(i),
          old = oldActions == null ? null : oldActions.optJSONObject(i);
      if (action.optInt("type", -1) != 2) {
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
