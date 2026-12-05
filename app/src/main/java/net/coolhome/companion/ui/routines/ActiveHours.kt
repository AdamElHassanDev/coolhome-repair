package net.coolhome.companion.ui.routines

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.ZoneOffset
import net.coolhome.companion.RoutineOperations
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type
import org.json.JSONObject

private val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val HHMM = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")

/**
 * Editor state for an automation's active hours (official "Effective time": QuecAutomationPreconditionModel).
 * An existing precondition is kept byte-for-byte until the user changes something here.
 * [homeLocation] is the home's "lng,lat"; without it daytime and night are not offered, as in the
 * official app (EffectTimeActivity:88).
 */
class ActiveHours(private val original: JSONObject?, private val homeLocation: String?) {
  private var touched by mutableStateOf(false)
  private val existingLocation = original?.optString("location")?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
  val location: String? = existingLocation ?: homeLocation

  var timeType by mutableStateOf(original?.optInt("effectTimeType", RoutineOperations.EFFECT_ALL_DAY) ?: RoutineOperations.EFFECT_ALL_DAY)
    private set
  var start by mutableStateOf(original?.optString("startTime")?.takeIf { it.matches(HHMM) } ?: "08:00")
    private set
  var end by mutableStateOf(original?.optString("endTime")?.takeIf { it.matches(HHMM) } ?: "22:00")
    private set
  var dateType by mutableStateOf(original?.optInt("effectDateType", RoutineOperations.DATES_EVERY_DAY) ?: RoutineOperations.DATES_EVERY_DAY)
    private set
  private val date0 = original?.optString("effectDate")?.trim().orEmpty()
  var weekday by mutableStateOf(if (dateType == RoutineOperations.DATES_WEEKLY) date0.toIntOrNull()?.takeIf { it in 1..7 } ?: 6 else 6)
    private set
  var monthDay by mutableStateOf(if (dateType == RoutineOperations.DATES_MONTHLY) date0.toIntOrNull()?.takeIf { it in 1..31 } ?: 1 else 1)
    private set
  var from by mutableStateOf(if (dateType == RoutineOperations.DATES_PERIOD) date0.substringBefore(" - ", "06/01") else "06/01")
    private set
  var to by mutableStateOf(if (dateType == RoutineOperations.DATES_PERIOD) date0.substringAfter(" - ", "09/30") else "09/30")
    private set

  fun changeTime(t: Int) { timeType = t; touched = true }
  fun changeStart(t: String) { start = t; touched = true }
  fun changeEnd(t: String) { end = t; touched = true }
  fun changeDates(t: Int) { dateType = t; touched = true }
  fun changeWeekday(d: Int) { weekday = d; touched = true }
  fun stepMonthDay(dir: Int) { monthDay = (monthDay + dir).coerceIn(1, 31); touched = true }
  fun changeFrom(v: String) { from = v; touched = true }
  fun changeTo(v: String) { to = v; touched = true }

  /** True when the rule would run at any time on any day. */
  val isDefault: Boolean
    get() = timeType == RoutineOperations.EFFECT_ALL_DAY && dateType == RoutineOperations.DATES_EVERY_DAY

  /**
   * The precondition to send: the original unchanged when untouched, otherwise a fresh one in the
   * official shape. [zone] is used for new ones; an existing rule keeps its own offset.
   */
  fun build(zone: ZoneOffset): JSONObject? {
    if (!touched) return original?.let { JSONObject(it.toString()) }
    // An existing rule keeps its stored offset spelling ("+03:00"); new ones use the official "GMT+03:00".
    val z = original?.optString("timeZone")?.takeIf { runCatching { RoutineOperations.offset(it) }.isSuccess } ?: RoutineOperations.officialZone(zone)
    val date =
      when (dateType) {
        RoutineOperations.DATES_WEEKLY -> weekday.toString()
        RoutineOperations.DATES_MONTHLY -> monthDay.toString()
        RoutineOperations.DATES_PERIOD -> "${from.trim()} - ${to.trim()}"
        else -> ""
      }
    val p = RoutineOperations.precondition(timeType, start, end, dateType, date, location, z)
    // Keep the region label the official app stored when the location itself is unchanged.
    val region = original?.optString("regionName")?.takeIf { it.isNotBlank() && it != "null" }
    if (region != null && existingLocation != null && p.optString("location") == existingLocation) p.put("regionName", region)
    return p
  }

  fun summary(): String {
    val time =
      when (timeType) {
        RoutineOperations.EFFECT_DAYTIME -> "Daytime"
        RoutineOperations.EFFECT_NIGHT -> "At night"
        RoutineOperations.EFFECT_WINDOW -> "$start–$end"
        else -> "All day"
      }
    val days =
      when (dateType) {
        RoutineOperations.DATES_WEEKLY -> "every ${WEEKDAYS[weekday - 1]}"
        RoutineOperations.DATES_MONTHLY -> "day $monthDay of each month"
        RoutineOperations.DATES_PERIOD -> "$from to $to"
        else -> "every day"
      }
    return "$time, $days"
  }
}

/** Human text for a stored precondition (review sheets). */
fun activeHoursLine(p: JSONObject?): String? {
  if (RoutineOperations.isDefaultPrecondition(p)) return null
  return "Active: " + ActiveHours(p, null).summary()
}

@Composable
fun ActiveHoursEditor(h: ActiveHours) {
  FieldLabel("Active hours · ${h.summary()}")
  val times = ArrayList<Pair<String?, String>>()
  times += RoutineOperations.EFFECT_ALL_DAY.toString() to "All day"
  if (h.location != null) {
    times += RoutineOperations.EFFECT_DAYTIME.toString() to "Daytime"
    times += RoutineOperations.EFFECT_NIGHT.toString() to "Night"
  }
  times += RoutineOperations.EFFECT_WINDOW.toString() to "Custom"
  Pills(times, h.timeType.toString()) { it?.toIntOrNull()?.let(h::changeTime) }
  if (h.location == null)
    Text(
      "Daytime and night follow sunrise and sunset at your home. Set the home's location in Account › Homes & rooms to use them.",
      style = Type.caption,
      color = Coolhome.colors.inkFaint,
      modifier = Modifier.padding(start = 6.dp, top = 8.dp),
    )
  if (h.timeType == RoutineOperations.EFFECT_WINDOW) {
    FieldLabel("From")
    TimeField(h.start) { h.changeStart(it) }
    FieldLabel("Until")
    TimeField(h.end) { h.changeEnd(it) }
    if (h.start > h.end)
      Text("Runs overnight, past midnight.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(start = 6.dp, top = 8.dp))
  }
  FieldLabel("On")
  Pills(
    listOf<Pair<String?, String>>(
      RoutineOperations.DATES_EVERY_DAY.toString() to "Every day",
      RoutineOperations.DATES_WEEKLY.toString() to "One weekday",
      RoutineOperations.DATES_MONTHLY.toString() to "One day a month",
      RoutineOperations.DATES_PERIOD.toString() to "Between dates",
    ),
    h.dateType.toString(),
  ) { it?.toIntOrNull()?.let(h::changeDates) }
  when (h.dateType) {
    RoutineOperations.DATES_WEEKLY -> {
      Spacer(Modifier.height(10.dp))
      Pills(WEEKDAYS.mapIndexed { i, d -> (i + 1).toString() as String? to d }, h.weekday.toString()) { it?.toIntOrNull()?.let(h::changeWeekday) }
    }
    RoutineOperations.DATES_MONTHLY -> {
      Spacer(Modifier.height(10.dp))
      Row(Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundStep(Icons.Rounded.Remove, "Earlier day") { h.stepMonthDay(-1) }
        Text("Day ${h.monthDay}", style = Type.numeralSmall, color = Coolhome.colors.ink, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
        RoundStep(Icons.Rounded.Add, "Later day") { h.stepMonthDay(1) }
      }
    }
    RoutineOperations.DATES_PERIOD -> {
      FieldLabel("From (MM/dd)")
      NameField(h.from, 5) { h.changeFrom(it) }
      FieldLabel("To (MM/dd)")
      NameField(h.to, 5) { h.changeTo(it) }
      Text("Repeats every year. The end can't be before the start.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(start = 6.dp, top = 8.dp))
    }
    else -> {}
  }
}
