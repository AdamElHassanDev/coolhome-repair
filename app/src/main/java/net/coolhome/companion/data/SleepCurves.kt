package net.coolhome.companion.data

import androidx.compose.runtime.Immutable
import kotlin.math.roundToInt
import net.coolhome.companion.ModelProfile
import org.json.JSONArray
import org.json.JSONObject

/** A row in the sleep-curve list. */
@Immutable
data class SleepCurveInfo(val id: String, val name: String, val hours: Int, val enabled: Boolean, val rawId: Any = id) {
  companion object {
    fun parse(o: JSONObject): SleepCurveInfo? {
      val raw = o.opt("id")?.takeIf { it is Number || (it is String && it.isNotEmpty()) } ?: return null
      return SleepCurveInfo(raw.toString(), o.optString("name", "Sleep curve"), o.optInt("sleepTime", 8), o.optInt("status", 0) == 1, raw)
    }
  }
}

/**
 * A full sleep curve: one target temperature (°C, whole degrees) for each hour from falling asleep
 * (point 0) to waking (point [hours]), plus the mode, fan and what happens at the end.
 */
@Immutable
data class SleepCurve(
  val id: String?,
  val name: String,
  /** "1" Cool or "2" Heat (the only modes the panel offers). */
  val mode: String,
  val hours: Int,
  /** "0" auto … "5" high, or "90" Turbo / "91" Quiet. */
  val fan: String,
  /** True: keep running when it ends; false: turn the AC off. */
  val keepRunning: Boolean,
  val temps: List<Int>,
  /** The id exactly as the cloud sent it (number or string). */
  val rawId: Any? = id,
) {
  companion object {
    const val MIN = 16
    const val MAX = 31

    /** The panel's new-curve defaults: Cool, auto fan, 8 h, keep running, 26 °C throughout. */
    fun blank(name: String = "") = SleepCurve(null, name, "1", 8, "0", true, List(9) { 26 })

    fun parse(id: String, o: JSONObject, unit: String, rawId: Any = id): SleepCurve? {
      val details = o.optJSONArray("details") ?: return null
      val nodes = (0 until details.length()).mapNotNull { i ->
        details.optJSONObject(i)?.let { d -> runCatching { values(JSONArray(d.optString("jsonValue", "[]"))) }.getOrNull() }
      }
      if (nodes.isEmpty()) return null
      val last = nodes.last()
      val fan =
        when {
          last["strong_wind_switch"] == "true" -> "90"
          last["silent_wind_switch"] == "true" -> "91"
          else -> last["fan_speed"] ?: "0"
        }
      val temps = nodes.map { n -> toCelsius(n["temp_set"]?.toDoubleOrNull() ?: 26.0, n["temp_unit"] ?: unit).coerceIn(MIN, MAX) }
      return SleepCurve(
        id = id,
        name = o.optString("name"),
        mode = o.optString("mode", "1").takeIf { it == "1" || it == "2" } ?: "1",
        hours = (temps.size - 1).coerceIn(6, 12),
        fan = fan,
        keepRunning = last["switch"] != "false",
        temps = temps,
        rawId = rawId,
      )
    }

    /** temp_set values of the cloud's suggestion (getDefault), in °C. */
    fun suggestedTemps(o: JSONObject, unit: String): List<Int> {
      val details = o.optJSONArray("details") ?: return emptyList()
      return (0 until details.length()).mapNotNull { i ->
        val n = runCatching { values(JSONArray(details.optJSONObject(i)?.optString("jsonValue", "[]") ?: "[]")) }.getOrNull()
        n?.get("temp_set")?.toDoubleOrNull()?.let { toCelsius(it, n["temp_unit"] ?: unit).coerceIn(MIN, MAX) }
      }
    }

    private fun values(a: JSONArray): Map<String, String> {
      val v = HashMap<String, String>()
      for (i in 0 until a.length()) a.optJSONObject(i)?.let { v[it.optString("modelCode")] = it.opt("value")?.toString().orEmpty() }
      return v
    }

    /**
     * Module 1718 getCTemp: fTocMap[t], else t (a °C value passes through). The node's unit is not
     * needed: the panel's °C and °F ranges never overlap.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun toCelsius(t: Double, unit: String) = net.coolhome.companion.PanelBodies.celsiusOf(t).roundToInt()

    /** A whole-°C point in [unit] for display, via the panel's cTofMap (module 1721 tooltip/axis). */
    fun shownIn(c: Int, unit: String): Int = net.coolhome.companion.PanelBodies.inUnit(c.toDouble(), unit).roundToInt()
  }

  /** Keeps the points list matching [hours]; the panel resets every point to 26 when hours change. */
  fun withHours(h: Int) = copy(hours = h, temps = List(h + 1) { 26 })

  /**
   * The panel's save/update body (module 1719): one node per hour (delayTime = hour). Each node sets
   * temp_set (in the AC's unit), mode, temp_unit, beep off, eco off and the fan; the last node also
   * sets switch (keep running / turn off) and, if Dry is on now, dry=false.
   */
  fun toRequest(pk: String, dk: String, profile: ModelProfile?, unit: String, dryOn: Boolean): JSONObject {
    val details = net.coolhome.companion.PanelBodies.curveDetails(profile, temps, mode, fan, keepRunning, unit, dryOn)
    val body =
      JSONObject()
        .put("productKey", pk)
        .put("deviceKey", dk)
        .put("name", name.trim())
        .put("mode", mode)
        .put("sleepTime", hours)
        .put("windSpeed", fan)
        .put("details", details)
    if (id != null) body.put("id", rawId ?: id)
    return body
  }
}
