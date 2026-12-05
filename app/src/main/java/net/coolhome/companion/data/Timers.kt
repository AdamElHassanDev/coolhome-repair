package net.coolhome.companion.data

import androidx.compose.runtime.Immutable
import java.util.Calendar
import net.coolhome.companion.ModelProfile
import net.coolhome.companion.QuecTimerClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * A device timer as the official panel shows it: one time, a repeat rule, and either "power off"
 * or "power on with mode, temperature and fan".
 */
@Immutable
data class AcTimer(
  val ruleId: String?,
  val minutes: Int,
  val repeat: String,
  /** 1 = Monday … 7 = Sunday, for custom repeat. */
  val days: Set<Int>,
  val enabled: Boolean,
  val powerOn: Boolean,
  /** "0" Auto, "1" Cool, "2" Heat, "3" Dry, "4" Fan. */
  val mode: String = "1",
  /**
   * temp_set exactly as written (°C or °F). Like the panel (module 1408 parseTimingForm) it is kept
   * raw and shown/sent as parseTemperature(temp, AC unit), so a picked °F value round-trips.
   */
  val temp: Double = 25.0,
  /** Fan speed "0","1","3","5", or the panel's pseudo-values "90" Turbo / "91" Quiet. */
  val fan: String = "0",
  /** The cloud's own record, kept so an enable/disable puts back exactly what was there. */
  val raw: JSONObject? = null,
) {
  val timeText: String
    get() = "%02d:%02d".format(minutes / 60, minutes % 60)

  val repeatText: String
    get() =
      when {
        repeat == QuecTimerClient.ONCE -> "Once"
        repeat == QuecTimerClient.DAILY || days.size == 7 -> "Every day"
        days == setOf(1, 2, 3, 4, 5) -> "Weekdays"
        days == setOf(6, 7) -> "Weekends"
        else -> days.sorted().joinToString(" ") { DAY_NAMES[it - 1] }
      }

  val actionText: String
    get() = actionText(null)

  /** The set-point in [unit] ("0" °C, "1" °F) via the panel's table. */
  fun tempIn(unit: String?): Double = net.coolhome.companion.PanelBodies.inUnit(temp, unit)

  fun actionText(unit: String?): String =
      if (!powerOn) "Turn off"
      else {
        val m = AcState.friendly("mode", mode) ?: "On"
        val t = if (mode == "0" || mode == "4") null else "${formatTemp(if (unit == null) temp else tempIn(unit))}°"
        val f = if (mode == "3") null else FANS.firstOrNull { it.first == fan }?.second
        "Turn on · " + listOfNotNull(m, t, f?.let { "$it fan" }).joinToString(" · ")
      }

  companion object {
    val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val FANS = listOf("0" to "Auto", "1" to "Low", "3" to "Medium", "5" to "High", "90" to "Turbo", "91" to "Quiet")

    fun parse(o: JSONObject): AcTimer? {
      val timers = o.optJSONArray("timers") ?: return null
      val first = timers.optJSONObject(0) ?: return null
      val hm = first.optString("time").split(":")
      val minutes = (hm.getOrNull(0)?.toIntOrNull() ?: return null) * 60 + (hm.getOrNull(1)?.toIntOrNull() ?: return null)
      val actions = runCatching { JSONArray(first.optString("action", "[]")) }.getOrNull() ?: return null
      val v = HashMap<String, String>()
      for (i in 0 until actions.length()) actions.optJSONObject(i)?.let { v[it.optString("modelCode")] = it.opt("value")?.toString().orEmpty() }
      val on = v["switch"] == "true"
      val fan =
        when {
          v["strong_wind_switch"] == "true" -> "90"
          v["silent_wind_switch"] == "true" -> "91"
          else -> v["fan_speed"] ?: "0"
        }
      return AcTimer(
        ruleId = o.optString("ruleId").takeIf { it.isNotEmpty() },
        minutes = minutes,
        repeat = o.optString("type", QuecTimerClient.ONCE),
        days = o.optString("dayOfWeek").split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.toSet(),
        enabled = o.optBoolean("enabled", true),
        powerOn = on,
        mode = v["mode"] ?: "1",
        // Kept as written; shown and re-sent through the panel's table in the AC's current unit.
        temp = v["temp_set"]?.toDoubleOrNull() ?: 25.0,
        fan = fan,
        raw = o,
      )
    }
  }

  /**
   * The panel's request body (module 1408). Power-on writes switch, mode, temp_set, dry=false,
   * temp_unit and fan items; power-off writes switch=false and sleep=false. Auto/Fan force 25 °C;
   * Dry forces low fan.
   */
  fun toRequest(pk: String, dk: String, profile: ModelProfile?, unit: String): JSONObject {
    val actions = net.coolhome.companion.PanelBodies.timerActions(profile, powerOn, mode, temp, fan, unit)
    val body =
      JSONObject()
        .put("pk", pk)
        .put("dk", dk)
        .put("type", repeat)
        .put("dayOfWeek", if (repeat == QuecTimerClient.CUSTOM) days.sorted().joinToString(",") else "")
        .put("groupId", QuecTimerClient.GROUP)
        .put("enabled", enabled)
        .put("timers", JSONArray().put(JSONObject().put("time", QuecTimerClient.time(minutes)).put("action", actions.toString())))
    ruleId?.let { body.put("ruleId", it) }
    return body
  }

  /** Same clash rule as the panel: same time, unless both are custom-repeat on different days. */
  fun clashesWith(other: AcTimer): Boolean {
    if (other.ruleId != null && other.ruleId == ruleId) return false
    if (other.minutes != minutes) return false
    if (repeat == QuecTimerClient.CUSTOM && other.repeat == QuecTimerClient.CUSTOM) return days.intersect(other.days).isNotEmpty()
    return true
  }

  /** Next time this timer fires, in local time (the panel computes this on the phone too). */
  fun nextRunMs(now: Calendar = Calendar.getInstance()): Long? {
    if (!enabled) return null
    for (add in 0..7) {
      val c = (now.clone() as Calendar).apply {
        add(Calendar.DAY_OF_YEAR, add)
        set(Calendar.HOUR_OF_DAY, minutes / 60)
        set(Calendar.MINUTE, minutes % 60)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }
      if (c.timeInMillis <= now.timeInMillis) continue
      val dow = ((c.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1 // Monday = 1
      if (repeat == QuecTimerClient.CUSTOM && dow !in days) continue
      return c.timeInMillis
    }
    return null
  }
}

