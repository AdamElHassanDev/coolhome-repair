package net.coolhome.companion.ui.routines

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.OffsetDateTime
import kotlinx.coroutines.launch
import net.coolhome.companion.AutomationActionPolicy
import net.coolhome.companion.RoutineOperations
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.RoutineResult
import net.coolhome.companion.data.RoutinesStore
import net.coolhome.companion.data.dayLabel
import net.coolhome.companion.data.zoneLabel
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.ConfirmSheet
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.MessageSheet
import net.coolhome.companion.ui.components.Pill
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type
import org.json.JSONObject

private class TimerField(val timer: JSONObject, time: String, days: Set<Int>, zone: String) {
  var time by mutableStateOf(time)
  var days by mutableStateOf(days)
  var zone by mutableStateOf(zone)
}

private class AutomationForm(
  val draft: JSONObject,
  val original: JSONObject,
  val schemas: Map<String, JSONObject>,
  val timers: List<TimerField>,
  val otherTriggers: Int,
  val sections: List<Pair<String, List<PropField>>>,
  val hours: ActiveHours,
) {
  var name by mutableStateOf(draft.optString("name"))

  /** Writes the form into [draft], mirroring the 0.4 editor bindings exactly. */
  fun apply() {
    val n = name.trim()
    if (n.isEmpty() || n.length > 30) throw IllegalArgumentException("Enter a name of 1–30 characters")
    draft.put("name", n)
    // Active hours: an untouched precondition is sent back exactly as read.
    val zone = timers.firstOrNull()?.zone?.let { runCatching { RoutineOperations.offset(it) }.getOrNull() } ?: OffsetDateTime.now().offset
    hours.build(zone)?.let { draft.put("precondition", it) }
    for (t in timers) {
      val d = t.days.sorted().joinToString(",")
      if (!t.time.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))) throw IllegalArgumentException("Time must be HH:mm")
      RoutineOperations.offset(t.zone)
      t.timer.put("time", t.time).put("dayOfWeek", d).put("timeZone", t.zone).put("type", if (d.isEmpty()) 0 else if (d == "1,2,3,4,5,6,7") 1 else 2)
    }
    for ((_, fields) in sections) for (f in fields) {
      when (f) {
        is PropField.Choice -> f.property.put("value", f.value.value).put("subName", f.options.first { it.first == f.value.value }.second)
        is PropField.Number -> {
          val v = f.value.value.trim()
          RoutineOperations.validValue(f.spec, v)
          if (f.code == "temp_set") {
            val x = v.toDouble()
            val fahrenheit = f.unit == "F"
            if (x < (if (fahrenheit) 61.0 else 16.0) || x > (if (fahrenheit) 88.0 else 31.0)) throw IllegalArgumentException("Target temperature is outside the panel's supported range")
          }
          f.property.put("value", v).put("subName", v + " " + f.property.optString("unit", ""))
        }
        is PropField.Retained -> {}
      }
    }
  }
}

private fun buildForm(draft: JSONObject, original: JSONObject, schemas: Map<String, JSONObject>, homeLocation: String?): AutomationForm {
  val timers = ArrayList<TimerField>()
  var other = 0
  val conditions = draft.getJSONArray("conditions")
  for (i in 0 until conditions.length()) {
    val timer = conditions.getJSONObject(i).optJSONObject("timer")
    if (timer == null) {
      other++
      continue
    }
    val days = timer.optString("dayOfWeek").split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.toSet()
    timers += TimerField(timer, timer.optString("time"), days, timer.optString("timeZone"))
  }
  val sections = ArrayList<Pair<String, List<PropField>>>()
  val actions = draft.getJSONArray("actions")
  for (i in 0 until actions.length()) {
    val action = actions.getJSONObject(i)
    val title = action.optString("name", "Action ${i + 1}")
    val properties = action.optJSONArray("property")
    if (properties == null) {
      sections += title to listOf(PropField.Retained("Action", "A delay or scene step. It's kept as is."))
      continue
    }
    val schema = schemas[action.optString("productKey")]
    val unit = if (RoutineOperations.temperatureUnit(action) == "1") "F" else "C"
    val fields = ArrayList<PropField>()
    for (p in 0 until properties.length()) {
      val property = properties.getJSONObject(p)
      val code = property.optString("code")
      val label = RoutinesStore.settingName(code, property.optString("name", code))
      val spec = RoutineOperations.findProperty(schema, code)
      if (code == "temp_unit") continue
      if (spec == null || spec.optString("subType") != "RW" || !AutomationActionPolicy.stable(code)) {
        fields += PropField.Retained(label, RoutinesStore.settingValue(code, property) + " · kept as is")
        continue
      }
      val options = spec.optJSONArray("specs")
      if (options != null) {
        val opts = (0 until options.length()).map { k -> options.getJSONObject(k).let { it.optString("value") to it.optString("name") } }
        val current = property.optString("value")
        if (opts.none { it.first == current }) fields += PropField.Retained(label, "Unknown value · kept as is")
        else fields += PropField.Choice(label, property, code, opts, mutableStateOf(current), spec)
      } else if (spec.optJSONObject("specs") != null) {
        val f = numberField(label, property, code, spec, property.optString("value"), if (code == "temp_set") unit else "", code == "temp_set")
        fields += f ?: PropField.Retained(label, property.optString("value") + " · kept as is")
      } else fields += PropField.Retained(label, property.optString("value") + " · kept as is")
    }
    sections += title to fields.sortedBy { fieldOrder(it.label) }
  }
  return AutomationForm(draft, original, schemas, timers, other, sections, ActiveHours(draft.optJSONObject("precondition"), homeLocation))
}

@Composable
fun AutomationEditorScreen(id: String, copy: Boolean, onDone: () -> Unit) {
  // No source automation: build one from scratch.
  if (id.isEmpty()) {
    NewAutomationScreen(onDone)
    return
  }
  val store = AppGraph.routines ?: return
  val entry = remember(id) { store.state.value.automations.firstOrNull { it.id == id } }
  var form by remember { mutableStateOf<AutomationForm?>(null) }
  var loadError by remember { mutableStateOf<String?>(null) }
  var attempt by remember { mutableStateOf(0) }
  var review by remember { mutableStateOf<JSONObject?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  var result by remember { mutableStateOf<RoutineResult?>(null) }
  var busy by remember { mutableStateOf(false) }
  var json by remember { mutableStateOf(false) }
  var testing by remember { mutableStateOf<JSONObject?>(null) }
  var tested by remember { mutableStateOf<RoutineResult?>(null) }
  val scope = rememberCoroutineScope()
  val title = if (copy) "New automation" else "Edit automation"
  // "Only if it's already on", per AC this automation sets: key "pk:dk" → (name, power-condition row).
  val guardable = remember { mutableStateMapOf<String, Pair<String, JSONObject>>() }
  val guards = remember { mutableStateMapOf<String, Boolean>() }

  LaunchedEffect(attempt) {
    loadError = null
    if (entry == null || entry.detail == null || !entry.complete) {
      loadError = "This automation isn't fully loaded. Go back and refresh."
      return@LaunchedEffect
    }
    try {
      val detail = entry.detail!!
      val pks = (0 until detail.getJSONArray("actions").length()).map { detail.getJSONArray("actions").getJSONObject(it).optString("productKey") }
      val schemas = store.schemas(pks)
      val draft = if (copy) RoutineOperations.automationCopy(entry.entry) else JSONObject(detail.toString())
      form = buildForm(draft, detail, schemas, store.homeLocation(entry.fid))
      val acts = draft.getJSONArray("actions")
      for (i in 0 until acts.length()) {
        val a = acts.getJSONObject(i)
        if (a.optInt("type") != 2) continue
        val pk = a.optString("productKey"); val dk = a.optString("deviceKey")
        if (pk.isEmpty() || dk.isEmpty()) continue
        val row = runCatching { store.conditionAbility(pk) }.getOrDefault(emptyList()).firstOrNull { it.optString("code") == "switch" }
          ?: RoutineOperations.findProperty(schemas[pk], "switch")?.takeIf { it.optString("dataType") == "BOOL" && it.has("id") }
          ?: continue
        guardable["$pk:$dk"] = a.optString("name").ifBlank { "Air conditioner" } to row
        guards["$pk:$dk"] = RoutineOperations.hasPowerGuard(draft, pk, dk)
      }
    } catch (e: Exception) {
      loadError = "Couldn't load this model's settings. Check your connection and try again.\n\n${e.message ?: ""}"
    }
  }

  val f = form
  if (f == null || entry == null) {
    LoadingEditor(title, loadError, onDone) { attempt++ }
    return
  }

  fun reviewDraft(candidate: JSONObject) {
    try {
      RoutineOperations.validateDraft(candidate, f.schemas, f.original, copy)
      review = candidate
    } catch (e: Exception) {
      problem = e.message ?: "Check the settings and try again."
    }
  }

  EditorScaffold(
    title,
    onBack = onDone,
    primary = if (copy) "Review and create" else "Review changes",
    onPrimary = {
      try {
        f.apply()
        RoutineOperations.applyPowerGuards(f.draft, guardable.mapValues { it.value.first }, guards.filterValues { it }.keys.associateWith { guardable[it]!!.second })
        reviewDraft(f.draft)
      } catch (e: Exception) {
        problem = e.message ?: "Check the settings and try again."
      }
    },
    busy = busy,
    onAdvanced = {
      try {
        f.apply()
        json = true
      } catch (e: Exception) {
        problem = e.message
      }
    },
  ) {
    FieldLabel("Name")
    NameField(f.name, 30) { f.name = it }
    f.timers.forEachIndexed { i, t ->
      FieldLabel(if (f.timers.size > 1) "Time ${i + 1}" else "Time")
      TimeField(t.time) { t.time = it }
      FieldLabel("Repeat · ${dayLabel(t.days.sorted().joinToString(","))}")
      DayPicker(t.days) { t.days = it }
      ZoneRow(t.zone) { t.zone = it }
    }
    if (f.otherTriggers > 0) {
      Spacer(Modifier.height(16.dp))
      Banner("${f.otherTriggers} device or compound trigger${if (f.otherTriggers > 1) "s are" else " is"} kept unchanged.", Coolhome.colors.brand)
    }
    ActiveHoursEditor(f.hours)
    if (guardable.isNotEmpty()) {
      Spacer(Modifier.height(18.dp))
      SectionLabel("Only if it's already on")
      Group {
        guardable.entries.toList().forEachIndexed { i, (key, v) ->
          if (i > 0) net.coolhome.companion.ui.components.GroupDivider()
          val on = guards[key] == true
          ListRow(
            v.first,
            subtitle = if (on) "If it's off at that moment, nothing happens" else "Set (and switched on) every time",
            icon = Icons.Rounded.PlayArrow,
            chevron = false,
            trailing = { net.coolhome.companion.ui.components.CoolSwitch(on, { guards[key] = it }) },
          )
        }
      }
    }
    f.sections.forEach { (device, fields) ->
      Spacer(Modifier.height(18.dp))
      SectionLabel(device)
      Column(Modifier.padding(top = 0.dp)) { PropEditors(fields) }
    }
    Spacer(Modifier.height(14.dp))
    Group {
      ListRow("Test the steps now", subtitle = "Runs them once on your AC without saving", icon = Icons.Rounded.PlayArrow, enabled = !busy, onClick = {
        try {
          f.apply()
          RoutineOperations.applyPowerGuards(f.draft, guardable.mapValues { it.value.first }, guards.filterValues { it }.keys.associateWith { guardable[it]!!.second })
          RoutineOperations.validateDraft(f.draft, f.schemas, f.original, copy)
          testing = JSONObject(f.draft.toString())
        } catch (e: Exception) {
          problem = e.message ?: "Check the settings and try again."
        }
      })
    }
    Spacer(Modifier.height(20.dp))
    Text("Runs in the cloud at the set time, even if your phone is off.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(horizontal = 6.dp))
  }

  if (json)
    JsonSheet(f.draft.toString(2), { json = false }) { text ->
      try {
        val updated = JSONObject(text)
        RoutineOperations.sameTopology(f.draft, updated)
        RoutineOperations.validateDraft(updated, f.schemas, f.original, copy)
        json = false
        review = updated
        null
      } catch (e: Exception) {
        e.message ?: "Invalid JSON"
      }
    }

  review?.let { draft ->
    ConfirmSheet(
      if (copy) "Create ${draft.optString("name")}?" else "Save ${draft.optString("name")}?",
      if (copy) "Coolhome may turn it on right away, and it will control your AC at the set time." else "This changes an automation that controls your AC.",
      if (copy) "Create" else "Save",
      onConfirm = {
        busy = true
        scope.launch {
          val r = store.automation(entry.fid, entry.entry, draft, if (copy) "create" else "edit")
          busy = false
          review = null
          result = r
        }
      },
      onDismiss = { if (!busy) review = null },
      busy = busy,
      details = {
        val sched = (0 until draft.getJSONArray("conditions").length()).mapNotNull { draft.getJSONArray("conditions").getJSONObject(it).optJSONObject("timer") }
        sched.forEach { Text("${it.optString("time")} · ${dayLabel(it.optString("dayOfWeek"))} · ${zoneLabel(it.optString("timeZone"))}", style = Type.bodyStrong, color = Coolhome.colors.ink) }
        activeHoursLine(draft.optJSONObject("precondition"))?.let { Text(it, style = Type.body, color = Coolhome.colors.inkSoft) }
        Spacer(Modifier.height(12.dp))
        ActionsGroup(RoutinesStore.automationActions(draft))
        Text("A backup is saved first, the change is sent once, then checked against Coolhome.", style = Type.caption, color = Coolhome.colors.inkFaint)
      },
    )
  }
  testing?.let { draft ->
    ConfirmSheet(
      "Test these steps now?",
      "Your AC changes right away, once. Nothing is saved.",
      "Test now",
      onConfirm = {
        busy = true
        scope.launch {
          val r = store.testAutomation(entry.fid, draft)
          busy = false
          testing = null
          tested = r
        }
      },
      onDismiss = { if (!busy) testing = null },
      busy = busy,
      details = { ActionsGroup(RoutinesStore.automationActions(draft)) },
    )
  }
  tested?.let { r -> MessageSheet(r.title(), r.detail()) { tested = null } }
  problem?.let { MessageSheet("Check the settings", it) { problem = null } }
  result?.let { r ->
    when (r) {
      is RoutineResult.Done -> MessageSheet(r.title, r.detail) { result = null; onDone() }
      is RoutineResult.Failed -> MessageSheet(r.title, r.detail) { result = null }
    }
  }
}

@Composable
private fun ZoneRow(zone: String, onChange: (String) -> Unit) {
  val phoneOffset = OffsetDateTime.now().offset
  val phone = phoneOffset.id.let { if (it == "Z") "+00:00" else it }
  val same = runCatching { RoutineOperations.offset(zone) == phoneOffset }.getOrDefault(false)
  Spacer(Modifier.height(14.dp))
  Group {
    ListRow(
      "Time zone ${zoneLabel(zone)}",
      subtitle = if (!same) "Your phone is on UTC$phone. Tap to use it." else "Same as your phone",
      icon = Icons.Rounded.Public,
      chevron = false,
      // Keep the spelling the rule already uses ("GMT+03:00" for rules made here, "+03:00" otherwise).
      onClick = if (!same) ({ onChange(if (zone.trim().startsWith("GMT")) RoutineOperations.officialZone(phoneOffset) else phone) }) else null,
    )
  }
}

/** Power, mode, temperature, fan first; everything else after, in schema order. */
fun fieldOrder(label: String) = listOf("Power", "Mode", "Temperature", "Fan").indexOf(label).let { if (it < 0) 99 else it }
