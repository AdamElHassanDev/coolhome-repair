package net.coolhome.companion.ui.routines

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.launch
import net.coolhome.companion.AutomationActionPolicy
import net.coolhome.companion.RoutineOperations
import net.coolhome.companion.SceneDraft
import net.coolhome.companion.data.AcState
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Device
import net.coolhome.companion.data.DeviceGroup
import net.coolhome.companion.data.delayLabel
import net.coolhome.companion.data.RoutineResult
import net.coolhome.companion.data.RoutinesStore
import net.coolhome.companion.data.dayLabel
import net.coolhome.companion.data.formatTemp
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.ConfirmSheet
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.MessageSheet
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type
import org.json.JSONObject

// ------------------------------------------------------------------------------------------------
// AC settings for one device (shared by new scenes and "set the AC" automation actions)

/** Optional settings, in display order. Power, mode and temperature are handled separately. */
private val EXTRA_CODES = listOf("fan_speed", "strong_wind_switch", "silent_wind_switch", "eco", "sleep", "fan_type", "horizontal", "display")

/** [resets]: automation steps, where the official resets fill sleep and fan_type when left unset. */
class AcSettings(val device: Device, val schema: JSONObject, val resets: Boolean = false) {
  var power by mutableStateOf("true")
  var mode by mutableStateOf<String?>(if (options("mode")?.any { it.first == "1" } == true) "1" else null)
  var setTemp by mutableStateOf(true)
  var temp by mutableStateOf("24")
  var unit by mutableStateOf("0")
  val extras = mutableStateMapOf<String, String?>()

  /** Vendor options for a stable, writable property, or null when this model lacks it. */
  fun options(code: String): List<Pair<String, String>>? {
    if (!AutomationActionPolicy.stable(code)) return null
    val spec = RoutineOperations.findProperty(schema, code) ?: return null
    if (spec.optString("subType") != "RW") return null
    val list = spec.optJSONArray("specs") ?: return null
    return (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { it.optString("value") to (AcState.friendly(code, it.optString("value")) ?: it.optString("name")) }
  }

  val hasTemp: Boolean
    get() = RoutineOperations.findProperty(schema, "temp_set")?.optString("subType") == "RW"

  /** Temperature applies with the AC on in cool, heat or dry, or with the mode left as is. */
  val tempAllowed: Boolean
    get() = power == "true" && hasTemp && (mode == null || mode in setOf("1", "2", "3"))

  fun extraAllowed(code: String): Boolean =
    power == "true" &&
      when (code) {
        "fan_speed", "strong_wind_switch", "silent_wind_switch" -> mode != "3"
        else -> true
      }

  fun extraOptions(code: String): List<Pair<String, String>>? =
    options(code)?.let { list -> if (code == "fan_speed" && mode == "4") list.filter { it.first != "0" } else list }

  /** code → vendor value, before AutomationActionPolicy.acSettings applies the dependency rules. */
  fun settings(): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    out["switch"] = power
    if (power != "true") return out
    mode?.let { out["mode"] = it }
    if (setTemp && tempAllowed) {
      out["temp_set"] = temp
      out["temp_unit"] = unit
    }
    for (code in EXTRA_CODES) {
      val v = extras[code] ?: continue
      if (extraAllowed(code) && extraOptions(code)?.any { it.first == v } == true) out[code] = v
    }
    return out
  }

  fun changeUnit(u: String) {
    if (u == unit) return
    // The panel's own tables (module 935 cTofMap / fTocMap via PanelBodies), not a formula:
    // e.g. 16 and 16.5 °C → 61 °F, 87 °F → 31 °C.
    val t = temp.toDoubleOrNull() ?: if (unit == "1") 75.0 else 24.0
    val converted = net.coolhome.companion.PanelBodies.inUnit(t, u)
    temp = if (u == "1") formatTemp(converted.coerceIn(61.0, 88.0)) else formatTemp(converted.coerceIn(16.0, 31.0))
    unit = u
  }

  /** Like the official editors, keep the AC's own temperature unit (Celsius when it isn't known). */
  fun adoptDeviceUnit() {
    if (runCatching { AppGraph.controller(device)?.state?.value?.fahrenheit }.getOrNull() == true) changeUnit("1")
  }

  fun stepTemp(dir: Int) {
    val f = unit == "1"
    val step = if (f) BigDecimal.ONE else BigDecimal("0.5")
    val min = BigDecimal(if (f) "61" else "16")
    val max = BigDecimal(if (f) "88" else "31")
    var next = (temp.toBigDecimalOrNull() ?: min).add(step.multiply(BigDecimal(dir)))
    if (next < min) next = min
    if (next > max) next = max
    temp = formatTemp(next.toDouble())
  }
}

@Composable
fun AcSettingsEditor(s: AcSettings) {
  FieldLabel("Power")
  Pills(listOf<Pair<String?, String>>("true" to "Turn on", "false" to "Turn off"), s.power) { s.power = it ?: "true" }
  if (s.power != "true") {
    Spacer(Modifier.height(8.dp))
    Text("Only the power is sent; other settings stay as they are.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(start = 6.dp))
    return
  }
  s.options("mode")?.let { opts ->
    FieldLabel("Mode")
    Pills(listOf<Pair<String?, String>>(null to "Leave as is") + opts, s.mode) { s.mode = it }
  }
  if (s.tempAllowed) {
    FieldLabel("Temperature")
    Group {
      ListRow("Set the temperature", icon = Icons.Rounded.Thermostat, chevron = false, trailing = { CoolSwitch(s.setTemp, { s.setTemp = it }) })
    }
    if (s.setTemp) {
      Spacer(Modifier.height(10.dp))
      Row(Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundStep(Icons.Rounded.Remove, "Lower temperature") { s.stepTemp(-1) }
        Text("${s.temp}°${if (s.unit == "1") "F" else "C"}", style = Type.numeralSmall, color = Coolhome.colors.ink, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
        RoundStep(Icons.Rounded.Add, "Raise temperature") { s.stepTemp(1) }
      }
      Spacer(Modifier.height(8.dp))
      Pills(listOf<Pair<String?, String>>("0" to "°C", "1" to "°F"), s.unit) { it?.let(s::changeUnit) }
    }
  }
  for (code in EXTRA_CODES) {
    if (!s.extraAllowed(code)) continue
    val opts = s.extraOptions(code) ?: continue
    FieldLabel(RoutinesStore.settingName(code, code))
    // In automations the unset choice is not "as is": the official resets send sleep off / fan_type 0.
    val unset = if (s.resets && s.power == "true" && (code == "sleep" || code == "fan_type")) "Off (default)" else "Leave as is"
    Pills(listOf<Pair<String?, String>>(null to unset) + opts.filter { !(s.resets && unset != "Leave as is" && it.first == (if (code == "sleep") "false" else "0")) }, s.extras[code]) { s.extras[code] = it }
  }
}

@Composable
internal fun RoundStep(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
  Box(Modifier.size(48.dp).clip(CircleShape).background(Coolhome.colors.sunken).semantics { contentDescription = description }.pressable(onClick = onClick), contentAlignment = Alignment.Center) {
    Icon(icon, null, tint = Coolhome.colors.ink)
  }
}

@Composable
fun Pills(options: List<Pair<String?, String>>, selected: String?, onSelect: (String?) -> Unit) {
  Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    options.forEach { (value, label) ->
      val sel = selected == value
      val bg by animateColorAsState(if (sel) Coolhome.colors.brand else Coolhome.colors.surface, tween(200), label = "p")
      Box(
        Modifier.height(42.dp).clip(Radii.pill).background(bg).semantics { stateDescription = if (sel) "Selected" else "" }.pressable(role = Role.RadioButton) { onSelect(value) }.padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(label, style = Type.captionStrong, color = if (sel) Color.White else Coolhome.colors.ink)
      }
    }
  }
}

// ------------------------------------------------------------------------------------------------
// Shared pickers

@Composable
private fun DevicePicker(devices: List<Device>, title: String, onDismiss: () -> Unit, onPick: (Device) -> Unit) {
  Sheet(onDismiss, title = title) {
    if (devices.isEmpty()) Banner("No air conditioners are on this account yet. Add one from Home, then come back.", Coolhome.colors.warn)
    else
      Group {
        devices.forEachIndexed { i, d ->
          if (i > 0) GroupDivider()
          ListRow(d.name, subtitle = d.product.takeIf { it.isNotBlank() }, icon = Icons.Rounded.AcUnit, onClick = { onPick(d) })
        }
      }
  }
}

@Composable
private fun HomeRow(homes: List<Pair<String, String>>, fid: String, onChange: (String) -> Unit) {
  if (homes.size < 2) return
  FieldLabel("Home")
  Pills(homes.map { it.first as String? to it.second }, fid) { it?.let(onChange) }
}

private fun phoneOffset(): ZoneOffset = OffsetDateTime.now().offset

private fun offsetLabel(z: ZoneOffset) = "UTC" + (if (z.id == "Z") "+00:00" else z.id)

// ------------------------------------------------------------------------------------------------
// New scene from scratch

@Composable
fun NewSceneScreen(onDone: () -> Unit) {
  val store = AppGraph.routines ?: return
  val homes = remember { store.homes() }
  val ready = remember { store.state.value.complete }
  var fid by remember { mutableStateOf(homes.firstOrNull()?.first) }
  var name by remember { mutableStateOf("") }
  var favourite by remember { mutableStateOf(false) }
  var icon by remember { mutableStateOf(0) }
  var testing by remember { mutableStateOf<JSONObject?>(null) }
  var tested by remember { mutableStateOf<RoutineResult?>(null) }
  val devices = remember { mutableStateListOf<AcSettings>() }
  var picking by remember { mutableStateOf(false) }
  var loading by remember { mutableStateOf(false) }
  var review by remember { mutableStateOf<JSONObject?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  var result by remember { mutableStateOf<RoutineResult?>(null) }
  var busy by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()

  if (!ready || fid == null) {
    LoadingEditor("New scene", if (!ready) "Routines are still loading. Go back, pull down to refresh, then try again." else "Routines are saved to a home, and this account doesn't have one yet. Add one in Account › Homes & rooms, then try again.", onDone)
    return
  }

  fun build(): JSONObject {
    if (devices.isEmpty()) throw IllegalArgumentException("Add at least one air conditioner")
    val draft = SceneDraft.blank(name, favourite, icon)
    val list = draft.getJSONObject("sceneInfo").getJSONArray("metaDataList")
    devices.forEach { list.put(SceneDraft.device(it.device.pk, it.device.dk, it.device.name, it.schema, it.settings())) }
    SceneDraft.validate(draft, devices.associate { it.device.pk to it.schema })
    return draft
  }

  EditorScaffold(
    "New scene",
    onBack = onDone,
    primary = "Review and create",
    onPrimary = {
      try {
        review = build()
      } catch (e: Exception) {
        problem = e.message ?: "Check the scene settings."
      }
    },
    busy = busy,
  ) {
    HomeRow(homes, fid!!) { fid = it }
    FieldLabel("Name")
    NameField(name, 20) { name = it }
    Spacer(Modifier.height(12.dp))
    Group {
      ListRow("Favourite", subtitle = "Saved as a favourite (common) scene", icon = Icons.Rounded.TouchApp, chevron = false, trailing = { CoolSwitch(favourite, { favourite = it }) })
    }
    FieldLabel("Icon")
    SceneIconPicker(icon) { icon = it }
    devices.forEachIndexed { i, s ->
      Spacer(Modifier.height(22.dp))
      SectionLabel(s.device.name) { RemoveButton("Remove ${s.device.name}") { devices.removeAt(i) } }
      AcSettingsEditor(s)
    }
    Spacer(Modifier.height(22.dp))
    Group { ListRow(if (loading) "Loading…" else "Add an air conditioner", icon = Icons.Rounded.Add, enabled = !loading, onClick = { picking = true }) }
    Spacer(Modifier.height(14.dp))
    Group {
      ListRow("Test this scene now", subtitle = "Applies it once without saving", icon = Icons.Rounded.PlayArrow, enabled = devices.isNotEmpty() && !busy, onClick = {
        try {
          testing = build()
        } catch (e: Exception) {
          problem = e.message ?: "Check the scene settings."
        }
      })
    }
    Spacer(Modifier.height(20.dp))
    Text("Saving a scene never runs it. Run it from the Scenes list or from an automation.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(horizontal = 6.dp))
  }

  if (picking)
    DevicePicker(store.airConditioners().filter { d -> devices.none { it.device.pk == d.pk && it.device.dk == d.dk } }, "Add an air conditioner", { picking = false }) { d ->
      picking = false
      loading = true
      scope.launch {
        try {
          val schema = store.schemas(listOf(d.pk))[d.pk] ?: throw IllegalStateException("Couldn't load this model's settings")
          devices += AcSettings(d, schema).also { it.adoptDeviceUnit() }
        } catch (e: Exception) {
          problem = "Couldn't load this model's settings. Check your connection and try again."
        }
        loading = false
      }
    }
  review?.let { draft ->
    ConfirmSheet(
      "Create ${draft.getJSONObject("sceneInfo").optString("name")}?",
      "Nothing is sent to your AC when you save.",
      "Create",
      onConfirm = {
        busy = true
        scope.launch {
          val r = store.scene(fid, null, draft, "create")
          busy = false
          review = null
          result = r
        }
      },
      onDismiss = { if (!busy) review = null },
      busy = busy,
      details = {
        ActionsGroup(RoutinesStore.sceneActions(draft))
        Text("A backup is saved first, the scene is sent once, then checked against the cloud.", style = Type.caption, color = Coolhome.colors.inkFaint)
      },
    )
  }
  testing?.let { draft ->
    ConfirmSheet(
      "Test this scene now?",
      "These settings are sent to your AC right away, once. Nothing is saved.",
      "Test now",
      onConfirm = {
        busy = true
        scope.launch {
          val r = store.testScene(fid, draft)
          busy = false
          testing = null
          tested = r
        }
      },
      onDismiss = { if (!busy) testing = null },
      busy = busy,
      details = { ActionsGroup(RoutinesStore.sceneActions(draft)) },
    )
  }
  tested?.let { r -> MessageSheet(r.title(), r.detail()) { tested = null } }
  problem?.let { MessageSheet("Check the scene", it) { problem = null } }
  result?.let { r ->
    when (r) {
      is RoutineResult.Done -> MessageSheet(r.title, r.detail) { result = null; onDone() }
      is RoutineResult.Failed -> MessageSheet(r.title, r.detail) { result = null }
    }
  }
}

@Composable
private fun RemoveButton(description: String, onClick: () -> Unit) {
  Box(Modifier.size(40.dp).clip(CircleShape).semantics { contentDescription = description }.pressable(onClick = onClick), contentAlignment = Alignment.Center) {
    Icon(Icons.Rounded.Delete, null, tint = Coolhome.colors.danger, modifier = Modifier.size(20.dp))
  }
}

// ------------------------------------------------------------------------------------------------
// New automation from scratch

private sealed interface Trigger {
  class Time(time: String, days: Set<Int>) : Trigger {
    var time by mutableStateOf(time)
    var days by mutableStateOf(days)
  }

  class DeviceState(val device: Device, val rows: List<JSONObject>) : Trigger {
    var code by mutableStateOf(rows.firstOrNull()?.optString("code"))
    var compare by mutableStateOf(">")
    var value by mutableStateOf<String?>(null)

    val row: JSONObject?
      get() = rows.firstOrNull { it.optString("code") == code }

    val numeric: Boolean
      get() = row?.optString("dataType") in setOf("INT", "FLOAT", "DOUBLE")

    fun select(c: String) {
      code = c
      val r = row ?: return
      compare = if (numeric) ">" else "=="
      value =
        if (numeric) {
          val b = r.optJSONObject("specs")!!
          val min = BigDecimal(b.optString("min", "0"))
          val max = BigDecimal(b.optString("max", "0"))
          // A sensible starting point for temperatures; otherwise the lowest value.
          val start = if (c == "room_temp" || c == "temp_set") BigDecimal("28") else min
          start.max(min).min(max).stripTrailingZeros().toPlainString()
        } else r.optJSONArray("specs")?.optJSONObject(0)?.optString("value")
    }

    fun step(dir: Int) {
      val b = row?.optJSONObject("specs") ?: return
      val min = BigDecimal(b.optString("min"))
      val max = BigDecimal(b.optString("max"))
      val raw = BigDecimal(b.optString("step"))
      // Coarser steps for fine-grained sensors (0.1 °C) keep the stepper usable; still on the TSL grid.
      val step = if (raw < BigDecimal("0.5") && BigDecimal("0.5").remainder(raw).signum() == 0) BigDecimal("0.5") else raw
      var next = (value?.toBigDecimalOrNull() ?: min).add(step.multiply(BigDecimal(dir)))
      if (next < min) next = min
      if (next > max) next = max
      value = next.stripTrailingZeros().toPlainString()
    }

    fun unitLabel(): String = row?.optJSONObject("specs")?.optString("unit")?.substringBefore(" (")?.trim().orEmpty()
  }
}

private sealed interface Step {
  class SetAc(val settings: AcSettings, val powerRow: JSONObject? = null) : Step {
    /** Run this step only when the AC is already on (adds "power is on" and makes every condition required). */
    var onlyIfOn by mutableStateOf(false)
  }

  class SetGroup(val group: DeviceGroup, val settings: AcSettings) : Step

  class Delay(seconds: Int) : Step {
    var seconds by mutableStateOf(seconds)
  }

  class RunScene(val sceneId: String, val name: String, val icon: String?) : Step
}

/** Set by the "Only if it's already on" shortcut before opening a new automation. */
object NewAutomationTemplate {
  var onlyIfOn = false
}

@Composable
fun NewAutomationScreen(onDone: () -> Unit) {
  val guardedStart = remember { NewAutomationTemplate.onlyIfOn.also { NewAutomationTemplate.onlyIfOn = false } }
  val store = AppGraph.routines ?: return
  val homes = remember { store.homes() }
  val ready = remember { store.state.value.complete }
  var fid by remember { mutableStateOf(homes.firstOrNull()?.first) }
  var name by remember { mutableStateOf("") }
  var match by remember { mutableStateOf(RoutineOperations.MATCH_ANY) }
  val triggers = remember { mutableStateListOf<Trigger>(Trigger.Time(if (guardedStart) "18:00" else "08:00", (1..7).toSet())) }
  val steps = remember { mutableStateListOf<Step>() }
  var picker by remember { mutableStateOf<String?>(if (guardedStart) "action" else null) } // "condition" | "action" | "scene"
  var loading by remember { mutableStateOf(false) }
  var review by remember { mutableStateOf<JSONObject?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  var result by remember { mutableStateOf<RoutineResult?>(null) }
  var busy by remember { mutableStateOf(false) }
  val zone = remember { phoneOffset() }
  val scope = rememberCoroutineScope()
  var testing by remember { mutableStateOf<JSONObject?>(null) }
  var tested by remember { mutableStateOf<RoutineResult?>(null) }
  var groups by remember { mutableStateOf<List<DeviceGroup>>(emptyList()) }
  val hours = remember(fid) { ActiveHours(null, fid?.let { store.homeLocation(it) }) }
  LaunchedEffect(fid) { fid?.let { f -> groups = store.groups(f).getOrDefault(emptyList()) } }

  if (!ready || fid == null) {
    LoadingEditor("New automation", if (!ready) "Routines are still loading. Go back, pull down to refresh, then try again." else "Routines are saved to a home, and this account doesn't have one yet. Add one in Account › Homes & rooms, then try again.", onDone)
    return
  }
  val scenes = store.state.value.scenes.filter { it.fid == fid && it.data != null }

  fun build(): Pair<JSONObject, Map<String, JSONObject>> {
    if (triggers.isEmpty()) throw IllegalArgumentException("Add a time or a condition")
    if (steps.isEmpty()) throw IllegalArgumentException("Add something for the automation to do")
    val guarded = steps.filterIsInstance<Step.SetAc>().filter { it.onlyIfOn }
    if (guarded.isNotEmpty()) {
      if (triggers.count { it is Trigger.Time } > 1)
        throw IllegalArgumentException("\"Only if it's already on\" works with one time. Make a separate automation for each time.")
      if (triggers.size > 1 && match == RoutineOperations.MATCH_ANY)
        throw IllegalArgumentException("\"Only if it's already on\" needs \"All of these are true\" under Run when.")
    }
    // Power checks make the rule "at this time, if the AC is on": every condition must hold.
    val effectiveMatch = if (guarded.isNotEmpty()) RoutineOperations.MATCH_ALL else if (triggers.size > 1) match else RoutineOperations.MATCH_ANY
    val draft = RoutineOperations.newAutomation(name, effectiveMatch, zone)
    val conditions = draft.getJSONArray("conditions")
    for (g in guarded.distinctBy { it.settings.device.id }) {
      val row = g.powerRow ?: throw IllegalArgumentException("${g.settings.device.name} can't be checked for power, so \"Only if it's already on\" isn't available for it.")
      conditions.put(RoutineOperations.deviceCondition(g.settings.device.pk, g.settings.device.dk, g.settings.device.name, row, "==", "true"))
    }
    val schemas = HashMap<String, JSONObject>()
    for (t in triggers)
      when (t) {
        is Trigger.Time -> conditions.put(RoutineOperations.timerCondition(t.time, t.days, zone))
        is Trigger.DeviceState -> {
          val row = t.row ?: throw IllegalArgumentException("Choose what to check on ${t.device.name}")
          conditions.put(RoutineOperations.deviceCondition(t.device.pk, t.device.dk, t.device.name, row, t.compare, t.value ?: ""))
        }
      }
    val actions = draft.getJSONArray("actions")
    for (s in steps)
      when (s) {
        is Step.SetAc -> {
          schemas[s.settings.device.pk] = s.settings.schema
          actions.put(RoutineOperations.deviceAction(2, s.settings.device.pk, s.settings.device.dk, s.settings.device.name, s.settings.schema, s.settings.settings(), true))
        }
        is Step.RunScene -> actions.put(RoutineOperations.sceneAction(s.sceneId, s.name, s.icon))
        is Step.SetGroup -> {
          schemas[s.group.pk] = s.settings.schema
          actions.put(RoutineOperations.groupAction(s.group.pk, s.group.gdid, s.group.name, s.settings.schema, s.settings.settings()))
        }
        is Step.Delay -> actions.put(RoutineOperations.delayAction(s.seconds))
      }
    hours.build(zone)?.let { draft.put("precondition", it) }
    // Official: a blank name becomes the generated one with nameType 1 (AutoEditViewModel:180-190).
    if (name.isBlank()) draft.put("name", RoutineOperations.defaultName(draft)).put("nameType", 1)
    RoutineOperations.resort(draft)
    RoutineOperations.validateDraft(draft, schemas, null, true)
    return draft to schemas
  }

  EditorScaffold(
    "New automation",
    onBack = onDone,
    primary = "Review and create",
    onPrimary = {
      try {
        review = build().first
      } catch (e: Exception) {
        problem = e.message ?: "Check the settings and try again."
      }
    },
    busy = busy,
  ) {
    HomeRow(homes, fid!!) { fid = it; steps.removeAll { s -> s is Step.RunScene || s is Step.SetGroup } }
    FieldLabel("Name")
    NameField(name, 30) { name = it }
    Text("Leave it blank to name it after what it does.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(start = 6.dp, top = 6.dp))

    Spacer(Modifier.height(24.dp))
    SectionLabel("When")
    triggers.forEachIndexed { i, t ->
      if (i > 0) Spacer(Modifier.height(18.dp))
      when (t) {
        is Trigger.Time -> {
          SectionLabel("At a time") { RemoveButton("Remove this time") { triggers.removeAt(i) } }
          TimeField(t.time) { t.time = it }
          FieldLabel("Repeat · ${dayLabel(t.days.sorted().joinToString(","))}")
          DayPicker(t.days) { t.days = it }
        }
        is Trigger.DeviceState -> DeviceTriggerEditor(t) { triggers.removeAt(i) }
      }
    }
    if (triggers.size > 1) {
      FieldLabel("Run when")
      Pills(listOf<Pair<String?, String>>(RoutineOperations.MATCH_ANY.toString() to "Any of these happens", RoutineOperations.MATCH_ALL.toString() to "All of these are true"), match.toString()) { it?.toIntOrNull()?.let { m -> match = m } }
    }
    Spacer(Modifier.height(14.dp))
    Group {
      ListRow("Add a time", icon = Icons.Rounded.Schedule, onClick = { triggers += Trigger.Time("08:00", (1..7).toSet()) })
      GroupDivider()
      ListRow(if (loading) "Loading…" else "Add an AC condition", subtitle = "For example, when the room gets warmer than 28°", icon = Icons.Rounded.Thermostat, enabled = !loading, onClick = { picker = "condition" })
    }
    if (triggers.any { it is Trigger.Time }) {
      Spacer(Modifier.height(8.dp))
      Text("Times use ${offsetLabel(zone)}, your phone's current offset.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(horizontal = 6.dp))
    }
    ActiveHoursEditor(hours)

    Spacer(Modifier.height(28.dp))
    SectionLabel("Do")
    steps.forEachIndexed { i, s ->
      if (i > 0) Spacer(Modifier.height(18.dp))
      when (s) {
        is Step.SetAc -> {
          SectionLabel(s.settings.device.name) { RemoveButton("Remove ${s.settings.device.name}") { steps.removeAt(i) } }
          if (s.powerRow != null) {
            Group {
              ListRow(
                "Only if it's already on",
                subtitle = if (s.onlyIfOn) "If ${s.settings.device.name} is off at that moment, nothing happens" else "Off: the AC is set (and switched on) every time",
                icon = Icons.Rounded.Thermostat,
                chevron = false,
                trailing = { net.coolhome.companion.ui.components.CoolSwitch(s.onlyIfOn, { on -> s.onlyIfOn = on; if (on) s.settings.power = "true" }) },
              )
            }
            Spacer(Modifier.height(10.dp))
          }
          if (s.onlyIfOn) Text("It's already on, so only the changes below are made.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(start = 6.dp, bottom = 6.dp))
          AcSettingsEditor(s.settings)
        }
        is Step.RunScene -> Group { ListRow("Run scene: ${s.name}", icon = Icons.Rounded.TouchApp, chevron = false, trailing = { RemoveButton("Remove ${s.name}") { steps.removeAt(i) } }) }
        is Step.SetGroup -> {
          SectionLabel("${s.group.name} (group)") { RemoveButton("Remove ${s.group.name}") { steps.removeAt(i) } }
          AcSettingsEditor(s.settings)
        }
        is Step.Delay -> DelayEditor(s) { steps.removeAt(i) }
      }
    }
    if (steps.lastOrNull() is Step.Delay) {
      Spacer(Modifier.height(8.dp))
      Banner("A wait can't be the last step. Add something after it.", Coolhome.colors.warn)
    }
    Spacer(Modifier.height(14.dp))
    Group {
      ListRow(if (loading) "Loading…" else "Set an air conditioner", icon = Icons.Rounded.AcUnit, enabled = !loading && steps.size < AutomationActionPolicy.MAX_ACTIONS, onClick = { picker = "action" })
      GroupDivider()
      ListRow("Run a scene", subtitle = if (scenes.isEmpty()) "No scenes in this home yet" else null, icon = Icons.Rounded.TouchApp, enabled = scenes.isNotEmpty() && steps.size < AutomationActionPolicy.MAX_ACTIONS, onClick = { picker = "scene" })
      GroupDivider()
      ListRow("Wait", subtitle = "Pause before the next step (up to 59 min 59 s)", icon = Icons.Rounded.HourglassEmpty, enabled = steps.isNotEmpty() && steps.size < AutomationActionPolicy.MAX_ACTIONS, onClick = { steps += Step.Delay(60) })
      if (groups.isNotEmpty()) {
        GroupDivider()
        ListRow(if (loading) "Loading…" else "Set a device group", icon = Icons.Rounded.AcUnit, enabled = !loading && steps.size < AutomationActionPolicy.MAX_ACTIONS, onClick = { picker = "group" })
      }
    }
    Spacer(Modifier.height(14.dp))
    Group {
      ListRow("Test the steps now", subtitle = "Runs them once on your AC without saving", icon = Icons.Rounded.PlayArrow, enabled = steps.isNotEmpty() && !busy, onClick = {
        try {
          testing = build().first
        } catch (e: Exception) {
          problem = e.message ?: "Check the settings and try again."
        }
      })
    }
    Spacer(Modifier.height(20.dp))
    Text("Runs in the cloud, so your phone doesn't need to be on.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(horizontal = 6.dp))
  }

  when (picker) {
    "action" ->
      DevicePicker(store.airConditioners(), "Set an air conditioner", { picker = null }) { d ->
        picker = null
        loading = true
        scope.launch {
          try {
            val schema = store.schemas(listOf(d.pk))[d.pk] ?: throw IllegalStateException()
            // The power check uses the cloud's published condition for "switch", or the model's own switch property.
            val powerRow = runCatching { store.conditionAbility(d.pk) }.getOrDefault(emptyList()).firstOrNull { it.optString("code") == "switch" }
              ?: RoutineOperations.findProperty(schema, "switch")?.takeIf { it.optString("dataType") == "BOOL" && it.has("id") }
            steps += Step.SetAc(AcSettings(d, schema, resets = true).also { it.adoptDeviceUnit() }, powerRow).also { st ->
              if (guardedStart && powerRow != null && steps.none { it is Step.SetAc }) st.onlyIfOn = true
            }
          } catch (e: Exception) {
            problem = "Couldn't load this model's settings. Check your connection and try again."
          }
          loading = false
        }
      }
    "condition" ->
      DevicePicker(store.airConditioners(), "Add an AC condition", { picker = null }) { d ->
        picker = null
        loading = true
        scope.launch {
          try {
            val rows = store.conditionAbility(d.pk)
            if (rows.isEmpty()) problem = "The cloud doesn't offer any conditions for this model, so it can only be used with times."
            else triggers += Trigger.DeviceState(d, rows).also { it.select(rows.first().optString("code")) }
          } catch (e: Exception) {
            problem = "Couldn't load the conditions for this model. Check your connection and try again."
          }
          loading = false
        }
      }
    "group" ->
      Sheet({ picker = null }, title = "Set a device group") {
        Group {
          groups.forEachIndexed { i, g ->
            if (i > 0) GroupDivider()
            ListRow(g.name, icon = Icons.Rounded.AcUnit, onClick = {
              picker = null
              loading = true
              scope.launch {
                try {
                  val schema = store.schemas(listOf(g.pk))[g.pk] ?: throw IllegalStateException()
                  steps += Step.SetGroup(g, AcSettings(Device(g.pk, g.gdid, g.name, "Device group", null), schema, resets = true))
                } catch (e: Exception) {
                  problem = "Couldn't load this group's settings. Check your connection and try again."
                }
                loading = false
              }
            })
          }
        }
      }
    "scene" ->
      Sheet({ picker = null }, title = "Run a scene") {
        Group {
          scenes.forEachIndexed { i, sc ->
            if (i > 0) GroupDivider()
            ListRow(sc.name, subtitle = summary(sc.actions), icon = Icons.Rounded.TouchApp, onClick = {
              picker = null
              if (steps.none { it is Step.RunScene && it.sceneId == sc.id })
                scope.launch {
                  // Same bar as running a scene by hand: every setting must be one this app has verified.
                  try {
                    val data = sc.data ?: throw IllegalArgumentException("This scene didn't load fully. Refresh and try again.")
                    val list = data.getJSONObject("sceneInfo").getJSONArray("metaDataList")
                    SceneDraft.validate(data, store.schemas((0 until list.length()).map { list.getJSONObject(it).optString("productKey") }))
                    steps += Step.RunScene(sc.id, sc.name, data.optJSONObject("sceneInfo")?.optString("icon")?.takeIf { it.isNotBlank() })
                  } catch (e: Exception) {
                    problem = "${sc.name} can't be used here: ${e.message ?: "it couldn't be checked"}. Scenes created in this app can always be used."
                  }
                }
            })
          }
        }
      }
  }

  review?.let { draft ->
    ConfirmSheet(
      "Create ${draft.optString("name")}?",
      "Once it's on, it controls your AC automatically. Check its switch in the list afterwards; you can turn it off or delete it at any time.",
      "Create",
      onConfirm = {
        busy = true
        scope.launch {
          val r = store.automation(fid, null, draft, "create")
          busy = false
          review = null
          result = r
        }
      },
      onDismiss = { if (!busy) review = null },
      busy = busy,
      details = {
        triggerLines(draft).forEach { Text(it, style = Type.bodyStrong, color = Coolhome.colors.ink) }
        activeHoursLine(draft.optJSONObject("precondition"))?.let { Text(it, style = Type.body, color = Coolhome.colors.inkSoft) }
        Spacer(Modifier.height(12.dp))
        ActionsGroup(RoutinesStore.automationActions(draft))
        Text("Turning an AC on also sends sleep off and airflow style off, unless you chose them. A backup is saved first, the automation is sent once, then checked against the cloud.", style = Type.caption, color = Coolhome.colors.inkFaint)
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
          val r = store.testAutomation(fid, draft)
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
  problem?.let { MessageSheet("Check the automation", it) { problem = null } }
  tested?.let { r -> MessageSheet(r.title(), r.detail()) { tested = null } }
  result?.let { r ->
    when (r) {
      is RoutineResult.Done -> MessageSheet(r.title, r.detail) { result = null; onDone() }
      is RoutineResult.Failed -> MessageSheet(r.title, r.detail) { result = null }
    }
  }
}

@Composable
private fun DelayEditor(s: Step.Delay, onRemove: () -> Unit) {
  SectionLabel(delayLabel(s.seconds)) { RemoveButton("Remove this wait") { onRemove() } }
  Row(Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
    RoundStep(Icons.Rounded.Remove, "Shorter") { s.seconds = (if (s.seconds > 60) s.seconds - 30 else s.seconds - 5).coerceAtLeast(5) }
    Text("${s.seconds / 60}:${"%02d".format(s.seconds % 60)}", style = Type.numeralSmall, color = Coolhome.colors.ink, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
    RoundStep(Icons.Rounded.Add, "Longer") { s.seconds = (if (s.seconds >= 60) s.seconds + 30 else s.seconds + 5).coerceAtMost(AutomationActionPolicy.MAX_DELAY_SECONDS) }
  }
}

@Composable
private fun DeviceTriggerEditor(t: Trigger.DeviceState, onRemove: () -> Unit) {
  SectionLabel("When ${t.device.name}…") { RemoveButton("Remove this condition") { onRemove() } }
  Pills(t.rows.map { it.optString("code") as String? to RoutinesStore.settingName(it.optString("code"), it.optString("name", it.optString("code"))) }, t.code) { it?.let(t::select) }
  val row = t.row ?: return
  if (t.numeric) {
    FieldLabel("Is")
    // The official picker offers above / below / exactly; "is not" is the engine's NOT_EQUAL.
    Pills(listOf<Pair<String?, String>>(">" to "Above", "<" to "Below", "==" to "Exactly", "!=" to "Not"), t.compare) { it?.let { c -> t.compare = c } }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
      RoundStep(Icons.Rounded.Remove, "Lower") { t.step(-1) }
      Text("${t.value ?: "–"}${t.unitLabel().let { if (it.isEmpty()) "" else " $it" }}", style = Type.numeralSmall, color = Coolhome.colors.ink, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
      RoundStep(Icons.Rounded.Add, "Raise") { t.step(1) }
    }
  } else {
    Spacer(Modifier.height(10.dp))
    Pills(listOf<Pair<String?, String>>("==" to "Is", "!=" to "Is not"), t.compare) { it?.let { c -> t.compare = c } }
    Spacer(Modifier.height(10.dp))
    val options = row.optJSONArray("specs")
    val list = (0 until (options?.length() ?: 0)).mapNotNull { options?.optJSONObject(it) }.map { it.optString("value") as String? to (AcState.friendly(t.code ?: "", it.optString("value")) ?: it.optString("name")) }
    Pills(list, t.value) { t.value = it }
  }
}

/** Human-readable trigger lines for the review sheet. */
private fun triggerLines(draft: JSONObject): List<String> {
  val c = draft.optJSONArray("conditions") ?: return emptyList()
  val lines =
    (0 until c.length()).mapNotNull { c.optJSONObject(it) }.map { row ->
      val timer = row.optJSONObject("timer")
      if (timer != null) "${timer.optString("time")} · ${dayLabel(timer.optString("dayOfWeek"))}"
      else {
        val p = row.optJSONArray("property")?.optJSONObject(0)
        val words = mapOf(">" to "above", "<" to "below", ">=" to "at least", "<=" to "at most", "==" to "is", "!=" to "is not")
        "${row.optString("name")}: ${RoutinesStore.settingName(p?.optString("code") ?: "", p?.optString("name") ?: "")} ${words[p?.optString("compare")] ?: ""} ${p?.optString("subName")?.takeIf { s -> s.isNotBlank() && !s.startsWith(p.optString("compare")) } ?: p?.optString("value")}"
      }
    }
  if (lines.size < 2) return lines
  return listOf(if (draft.optInt("conditionType") == RoutineOperations.MATCH_ALL) "When all of these are true:" else "When any of these happens:") + lines
}

internal fun RoutineResult.title() = when (this) { is RoutineResult.Done -> title; is RoutineResult.Failed -> title }

internal fun RoutineResult.detail() = when (this) { is RoutineResult.Done -> detail; is RoutineResult.Failed -> detail }
