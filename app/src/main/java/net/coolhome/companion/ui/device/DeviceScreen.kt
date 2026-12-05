package net.coolhome.companion.ui.device

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import net.coolhome.companion.data.AppGraph
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.EnergySavingsLeaf
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import net.coolhome.companion.data.Ac
import net.coolhome.companion.data.AcState
import net.coolhome.companion.data.Link
import net.coolhome.companion.data.formatTemp
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.LinkBadge
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.RoundIconButton
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.theme.Climates
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

fun modeIcon(mode: String?): ImageVector =
  when (mode) {
    "1" -> Icons.Rounded.AcUnit
    "2" -> Icons.Rounded.WbSunny
    "3" -> Icons.Rounded.WaterDrop
    "4" -> Icons.Rounded.Air
    "0" -> Icons.Rounded.Autorenew
    else -> Icons.Rounded.Thermostat
  }

fun clock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

/** "14:05" today, "yesterday 14:05", otherwise "3 Dec 14:05". */
fun stamp(ms: Long): String {
  val day = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
  val today = java.time.LocalDate.now()
  return when (day) {
    today -> clock(ms)
    today.minusDays(1) -> "yesterday " + clock(ms)
    else -> SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(ms))
  }
}

@Composable
fun DeviceScreen(controller: Ac, name: String, onBack: () -> Unit, onSchedules: () -> Unit, onRename: suspend (String) -> net.coolhome.companion.data.AppGraph.RenameResult) {
  val s by controller.state.collectAsStateWithLifecycle()
  var preview by remember { mutableStateOf<Double?>(null) }
  var showInfo by remember { mutableStateOf(false) }
  var showTimers by remember { mutableStateOf(false) }
  var showCurves by remember { mutableStateOf(false) }
  var showManage by remember { mutableStateOf(false) }
  var showFaults by remember { mutableStateOf(false) }
  val devices by AppGraph.devices.collectAsStateWithLifecycle()
  val device = devices.devices.firstOrNull { it.id == controller.id }
  val curves by AppGraph.sleepCurves.collectAsStateWithLifecycle()
  val running = curves[controller.id]?.firstOrNull { it.enabled }
  val scope = rememberCoroutineScope()
  var notice by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) { AppGraph.notices.collect { notice = it } }
  notice?.let { net.coolhome.companion.ui.components.MessageSheet("Sleep curve", it) { notice = null } }
  // Set once this screen's own curve read has returned (initPower must not act on a stale cache).
  var curvesFresh by remember { mutableStateOf(false) }
  // The panel re-reads the curve list every minute while a curve runs.
  LaunchedEffect(device?.id, running != null) {
    if (device == null) return@LaunchedEffect
    while (true) {
      AppGraph.loadSleepCurves(device).onSuccess { curvesFresh = true }
      if (AppGraph.sleepCurves.value[device.id]?.any { it.enabled } != true) break
      kotlinx.coroutines.delay(60_000)
    }
  }
  // Status line "Timer: on at 07:30" (panel 1269): re-read every minute while a timer is on.
  LaunchedEffect(device?.id, showTimers) {
    if (device == null || showTimers) return@LaunchedEffect
    while (true) {
      AppGraph.loadTimerCache(device)
      if (AppGraph.timerCache.value[device.id]?.any { it.enabled } != true) break
      kotlinx.coroutines.delay(60_000)
    }
  }
  // Panel 1299 initPower: opening the AC while it is off ends a curve still marked as running.
  var initPowerChecked by remember { mutableStateOf(false) }
  LaunchedEffect(s.power, curvesFresh) {
    val p = s.power ?: return@LaunchedEffect
    if (initPowerChecked || device == null || !curvesFresh) return@LaunchedEffect
    initPowerChecked = true
    if (!p && running != null)
      when (val r = AppGraph.stopSleepCurves(device, controller)) {
        is AppGraph.ChangeResult.Failed -> notice = "The AC is off, but its sleep curve couldn't be turned off: ${r.message}"
        else -> {}
      }
  }
  LaunchedEffect(controller.id) { controller.refresh() }
  val gate = rememberCurveGate(controller, device, running) { notice = it }
  var renaming by remember { mutableStateOf(false) }
  val colors = Coolhome.colors
  val power = s.power ?: (s.shown("switch") as? Boolean)
  val mode = (s.value("mode") ?: s.shown("mode"))?.toString()
  val climate = Climates.forMode(mode, power)
  val accent by animateColorAsState(climate.accent, tween(500), label = "accent")
  val glow by animateColorAsState(if (colors.dark) climate.glowDark else climate.glowLight, tween(700), label = "glow")

  Box(Modifier.fillMaxSize().background(colors.page)) {
    Box(Modifier.fillMaxWidth().height(560.dp).background(Brush.verticalGradient(listOf(glow, colors.page))))
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 32.dp)) {
      TopBar(name, s.link, power, accent, s, controller, onBack) { renaming = true }
      Hero(s, controller, accent, preview, gate) { preview = it }
      ActivityLine(s, controller.id, running)
      StatusLine(s) { controller.refresh() }
      FaultBanner(s, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { showFaults = true }
      if (running != null && device != null)
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(Radii.control).background(colors.surface).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
          Icon(Icons.Rounded.Bedtime, null, tint = accent)
          Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text("Sleep curve “${running.name}” is running", style = Type.bodyStrong, color = colors.ink)
            Text("Changing temperature, mode or fan yourself stops it.", style = Type.caption, color = colors.inkSoft)
          }
          Text("Stop", style = Type.bodyStrong, color = accent, modifier = Modifier.pressable {
            scope.launch {
              when (val r = AppGraph.stopSleepCurves(device, controller)) {
                is AppGraph.ChangeResult.Failed -> notice = r.message
                is AppGraph.ChangeResult.Unconfirmed -> notice = r.message
                else -> {}
              }
            }
          })
        }
      Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        // Everyday controls first, then scheduling, then upkeep, readings and device info.
        ModeSection(s, controller, accent, gate)
        FanSection(s, controller, accent, gate)
        AirflowSection(s, controller, accent)
        FeatureGrid(s, controller, accent, gate, running != null) { showCurves = true }
        CountdownSection(s, controller, accent)
        Column {
          SectionLabel("Timers & schedules")
          Group {
            ListRow("Timers", subtitle = "Turn this AC on or off at set times", icon = Icons.Rounded.Timer, onClick = { showTimers = true }, enabled = device != null)
            GroupDivider()
            ListRow("Sleep curves", subtitle = running?.let { "Running: ${it.name}" } ?: "Set the temperature hour by hour through the night", icon = Icons.Rounded.Bedtime, onClick = { showCurves = true }, enabled = device != null)
            GroupDivider()
            ListRow("Automations", subtitle = "Change any setting at set times, even only if it's already on", icon = Icons.Rounded.Schedule, onClick = onSchedules)
          }
        }
        CareSection(s, controller, accent)
        ExtraSection(s, controller, accent)
        MoreSettingsSection(s, controller, accent)
        EnergySection(s, accent)
        Column {
          SectionLabel("This AC")
          Group {
            ListRow("Alarms", subtitle = if (s.faults.isEmpty()) "Faults the AC reports, and their history" else "${s.faults.size} raised now", icon = Icons.Rounded.ErrorOutline, onClick = { showFaults = true })
            GroupDivider()
            ListRow("Name", subtitle = name, icon = Icons.Rounded.Edit, onClick = { renaming = true })
            GroupDivider()
            ListRow("Sharing, room & alerts", subtitle = "Share it, move it to a room, offline alerts, or remove it", icon = Icons.Rounded.Tune, onClick = { showManage = true }, enabled = device != null)
            GroupDivider()
            ListRow("About this AC", subtitle = "What this model reports and supports", icon = Icons.Rounded.Info, onClick = { showInfo = true })
          }
        }
      }
    }
  }
  if (showInfo) CapabilitiesSheet(s, controller.id, onDismiss = { showInfo = false })
  if (showFaults) FaultSheet(s, controller, onDismiss = { showFaults = false })
  if (showManage && device != null) net.coolhome.companion.ui.household.DeviceManageSheet(device, onDismiss = { showManage = false }, onRemoved = { showManage = false; onBack() })
  if (showTimers && device != null) TimersSheet(device, s, onDismiss = { showTimers = false })
  if (showCurves && device != null) SleepCurvesSheet(device, s, controller, onDismiss = { showCurves = false })
  if (renaming) RenameSheet(name, onRename, onDismiss = { renaming = false })
}

/**
 * The panel's sleep-curve guard (modules 1330/1373): a manual change while a curve runs first asks,
 * then turns the curve off in the cloud, and only then sends the change.
 */
@Composable
private fun rememberCurveGate(controller: Ac, device: net.coolhome.companion.data.Device?, running: net.coolhome.companion.data.SleepCurveInfo?, onProblem: (String) -> Unit): (() -> Unit) -> Unit {
  var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
  val scope = rememberCoroutineScope()
  pending?.let { action ->
    net.coolhome.companion.ui.components.ConfirmSheet(
      "Turn off the sleep curve?",
      "This will turn off the running sleep curve “${running?.name ?: ""}”.",
      "Continue",
      onConfirm = {
        pending = null
        scope.launch {
          val r = device?.let { AppGraph.stopSleepCurves(it, controller) }
          if (r is AppGraph.ChangeResult.Failed) onProblem("The sleep curve couldn't be turned off, so nothing was changed: ${r.message}")
          else action()
        }
      },
      onDismiss = { pending = null },
    )
  }
  return { action -> if (running != null && device != null) pending = action else action() }
}

/**
 * The panel's line under the room temperature (module 1269), in its order: self-clean,
 * sterilising, the running sleep curve, then the next timer.
 */
fun activityText(s: AcState, deviceId: String, running: net.coolhome.companion.data.SleepCurveInfo?): String? {
  if (!s.controllable) return null
  if (s.value("cleaning") == true) return "Self-cleaning · about 35 min"
  if (s.value("sterilize") == true) return "57 °C sterilising · about 35 min"
  if (running != null) return "${running.name} is on"
  val t = AppGraph.nextTimer(deviceId) ?: return null
  return "Timer: ${if (t.powerOn) "on" else "off"} at ${t.timeText}"
}

@Composable
private fun ActivityLine(s: AcState, deviceId: String, running: net.coolhome.companion.data.SleepCurveInfo?) {
  val timers by AppGraph.timerCache.collectAsStateWithLifecycle()
  val text = remember(s, running, timers) { activityText(s, deviceId, running) }
  Box(Modifier.fillMaxWidth().height(24.dp).padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
    if (text != null) Text(text, style = Type.captionStrong, color = Coolhome.colors.inkSoft, textAlign = TextAlign.Center)
  }
}

@Composable
private fun TopBar(name: String, link: Link, power: Boolean?, accent: Color, s: AcState, controller: Ac, onBack: () -> Unit, onRename: () -> Unit) {
  Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
    Column(Modifier.weight(1f).padding(horizontal = 14.dp).pressable(haptic = false, onClick = onRename)) {
      Text(name, style = Type.headline, color = Coolhome.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Spacer(Modifier.height(3.dp))
      LinkBadge(link)
    }
    val confirmPower = rememberPowerToggle(s, controller)
    PowerButton(power, s.supported("switch"), s.pending("switch") != null, accent) { confirmPower() }
  }
}

/**
 * Power toggle with the official panel's prompt: switching on during self-clean or sterilising
 * asks first, because it stops the cycle.
 */
@Composable
fun rememberPowerToggle(s: AcState, controller: Ac): () -> Unit {
  var ask by remember { mutableStateOf<String?>(null) }
  var askOff by remember { mutableStateOf<String?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  problem?.let { net.coolhome.companion.ui.components.MessageSheet("Sleep curve", it) { problem = null } }
  val curves by AppGraph.sleepCurves.collectAsStateWithLifecycle()
  askOff?.let { curve ->
    net.coolhome.companion.ui.components.ConfirmSheet(
      "Turn the AC off?",
      "Turning off also stops the sleep curve “$curve”.",
      "Turn off",
      onConfirm = {
        askOff = null
        scope.launch {
          val r = AppGraph.devices.value.devices.firstOrNull { it.id == controller.id }?.let { AppGraph.stopSleepCurves(it, controller) }
          // The AC still turns off (that's what was asked); say if the curve may still be scheduled.
          controller.toggle("switch")
          if (r is AppGraph.ChangeResult.Failed) problem = "The AC was turned off, but the curve couldn't be stopped: ${r.message}"
          else if (r is AppGraph.ChangeResult.Unconfirmed) problem = r.message
        }
      },
      onDismiss = { askOff = null },
    )
  }
  ask?.let { cycle ->
    net.coolhome.companion.ui.components.ConfirmSheet(
      "Turn on and stop $cycle?",
      "$cycle is running (it takes about 35 minutes). Turning the AC on stops it.",
      "Turn on",
      onConfirm = {
        ask = null
        controller.toggle("switch")
      },
      onDismiss = { ask = null },
    )
  }
  return {
    val on = (s.value("switch") ?: s.shown("switch")) == true
    val curve = curves[controller.id]?.firstOrNull { it.enabled }
    val cycle =
      when {
        on && curve != null -> null
        on -> null
        s.value("cleaning") == true -> "Self-clean"
        s.value("sterilize") == true -> "57 °C sterilising"
        else -> null
      }
    if (on && curve != null) askOff = curve.name else if (cycle != null) ask = cycle else controller.toggle("switch")
  }
}

/** The official panel's "More" switches: Health and Dry while on; self-clean cycles while off. */
@Composable
private fun CareSection(s: AcState, controller: Ac, accent: Color) {
  val p = s.profile ?: return
  val codes = listOf("health", "dry", "heat", "cleaning", "sterilize").filter { p.properties[it]?.controlEnabled == true }
  val unitControl = p.properties["temp_unit"]?.controlEnabled == true
  if (codes.isEmpty() && !unitControl) return
  val on = (s.value("switch") ?: s.shown("switch")) == true
  val mode = (s.value("mode") ?: s.shown("mode"))?.toString()
  fun isOn(code: String) = (s.value(code) ?: s.shown(code)) == true
  var confirm by remember { mutableStateOf<Pair<String, String>?>(null) }
  val features =
    codes.map {
      when (it) {
        "health" -> Feature(it, "Health", Icons.Rounded.HealthAndSafety, if (on) "Freshens the air" else "Turn the AC on")
        "dry" -> Feature(it, "Coil dry", Icons.Rounded.WaterDrop, if (on && (mode == "1" || mode == "3")) "Stops damp smells" else "Cool or Dry mode")
        "heat" -> Feature(it, "Aux heat", Icons.Rounded.WbSunny, if (on && mode == "2") "Extra heater boost" else "Heat mode only")
        "cleaning" -> Feature(it, "Self-clean", Icons.Rounded.CleaningServices, if (on) "Turn the AC off first" else "Cleans the coil · ~35 min")
        else -> Feature(it, "57 °C sterilise", Icons.Rounded.LocalFireDepartment, if (on) "Turn the AC off first" else "Kills germs · ~35 min")
      }
    }
  Column {
    HelpLabel("Care & cleaning", CARE_HELP)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      features.chunked(2).forEach { row ->
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          row.forEach { f ->
            val blocked =
              when (f.code) {
                // Panel 1308: Health, Dry and Aux heat need the AC on; Dry Cool/Dry, Aux heat Heat.
                "health" -> !on
                "dry" -> !on || !(mode == "1" || mode == "3")
                "heat" -> !on || mode != "2"
                else -> on && !isOn(f.code)
              }
            FeatureTile(
              f,
              on = isOn(f.code),
              confirmed = s.isConfirmed(f.code),
              pending = s.pending(f.code) != null,
              enabled = s.supported(f.code) && !blocked,
              accent = accent,
              modifier = Modifier.weight(1f),
            ) {
              val turningOn = !isOn(f.code)
              val clash =
                if (!turningOn) null
                else
                  when (f.code) {
                    "cleaning" -> listOf("sterilize" to "57 °C sterilising", "health" to "Health").firstOrNull { isOn(it.first) }?.second
                    "sterilize" -> listOf("cleaning" to "Self-clean", "health" to "Health").firstOrNull { isOn(it.first) }?.second
                    "health" -> listOf("cleaning" to "Self-clean", "sterilize" to "57 °C sterilising").firstOrNull { isOn(it.first) }?.second
                    else -> null
                  }
              if (clash != null) confirm = f.code to "Turning on ${f.title} switches $clash off."
              else controller.toggle(f.code)
            }
          }
          if (row.size == 1) Spacer(Modifier.weight(1f))
        }
      }
    }
    if (unitControl) {
      if (codes.isNotEmpty()) Spacer(Modifier.height(10.dp))
      TemperatureUnitRow(s, controller, accent)
    }
    if (codes.isNotEmpty() && !codes.all { s.isConfirmed(it) })
      Text(
        "Your AC doesn't always report them back, so a tile stays muted until it confirms.",
        style = Type.caption,
        color = Coolhome.colors.inkFaint,
        modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp),
      )
  }
  confirm?.let { (code, body) ->
    net.coolhome.companion.ui.components.ConfirmSheet(
      "Turn on ${features.first { it.code == code }.title}?",
      body,
      "Turn on",
      onConfirm = {
        confirm = null
        controller.toggle(code)
      },
      onDismiss = { confirm = null },
    )
  }
}

/**
 * The More sheet's °C/°F toggle (module 1308): usable whenever the AC is online, even when off. The
 * app sends the unit and the target re-expressed through the panel's table, then waits for the AC
 * to echo the new unit before showing it as set.
 */
@Composable
private fun TemperatureUnitRow(s: AcState, controller: Ac, accent: Color) {
  Column(Modifier.fillMaxWidth().clip(Radii.control).background(Coolhome.colors.surface).padding(horizontal = 14.dp, vertical = 12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(Icons.Rounded.Thermostat, null, tint = accent, modifier = Modifier.size(22.dp))
      Spacer(Modifier.width(10.dp))
      Column(Modifier.weight(1f)) {
        Text("Temperature unit", style = Type.bodyStrong, color = Coolhome.colors.ink)
        Text(
          when {
            s.pending("temp_unit") != null -> "Waiting for the AC to confirm…"
            s.value("temp_unit") == null -> "Waiting for the AC to report its unit"
            else -> "Shown on the AC and in the app"
          },
          style = Type.caption,
          color = Coolhome.colors.inkSoft,
        )
      }
    }
    Spacer(Modifier.height(10.dp))
    Segmented(
      options = listOf(Seg("0", "°C", null), Seg("1", "°F", null)),
      selected = s.value("temp_unit")?.toString() ?: s.shown("temp_unit")?.toString(),
      confirmed = s.isConfirmed("temp_unit"),
      pending = s.pending("temp_unit")?.desiredValue?.toString(),
      enabled = s.supported("temp_unit"),
      accentFor = { accent },
      onSelect = { controller.send("temp_unit", it) },
    )
  }
}

/** Any further switch in the model's schema that this AC itself has reported (e.g. child lock). */
@Composable
private fun ExtraSection(s: AcState, controller: Ac, accent: Color) {
  val p = s.profile ?: return
  val custom = p.properties.values.filter { it.controlEnabled && net.coolhome.companion.DeviceRepository.isCustomSwitch(it) }.map { it.code }.sorted()
  val extras =
    net.coolhome.companion.DeviceRepository.EXTRA_BOOL.filter { p.properties[it]?.controlEnabled == true && s.value(it) != null }.sorted() + custom
  val choices =
    net.coolhome.companion.DeviceRepository.EXTRA_ENUM.filter { p.properties[it]?.controlEnabled == true && s.value(it) != null }.sorted()
  if (extras.isEmpty() && choices.isEmpty()) return
  Column {
    SectionLabel("Extra controls")
    if (choices.isNotEmpty()) {
      Group {
        choices.forEachIndexed { i, code ->
          if (i > 0) GroupDivider(16.dp)
          AirflowRow(extraName(code, p.properties[code]?.name ?: code), Icons.Rounded.Tune, code, s, controller, accent, enabledHere = s.power == true)
        }
      }
      Spacer(Modifier.height(10.dp))
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      extras.map { Feature(it, extraName(it, p.properties[it]?.name ?: it), Icons.Rounded.Tune, if (it in custom) "AC on only" else "Reported by your AC") }.chunked(2).forEach { row ->
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          row.forEach { f ->
            FeatureTile(
              f,
              on = (s.value(f.code) ?: s.shown(f.code)) == true,
              confirmed = s.isConfirmed(f.code),
              pending = s.pending(f.code) != null,
              // Panel: these need the AC on; the repository refuses them while it is off.
              enabled = s.supported(f.code) && s.power == true,
              accent = accent,
              modifier = Modifier.weight(1f),
            ) { controller.toggle(f.code) }
          }
          if (row.size == 1) Spacer(Modifier.weight(1f))
        }
      }
    }
  }
}

private fun extraName(code: String, fallback: String) =
  when (code) {
    "child_lock" -> "Child lock"
    "3d_air" -> "3D air"
    "new_trend" -> "Fresh air"
    "in_control" -> "Smart control"
    "wind_region" -> "Wind zones"
    "voice_switch" -> "Voice control"
    "temp_display_mode" -> "Display shows"
    "sound_source_location" -> "Voice airflow"
    "rwzone_set" -> "Right zone fan"
    "lwzone_set" -> "Left zone fan"
    "fresh_air_damper_setting" -> "Fresh-air fan"
    else -> fallback
  }

@Composable
private fun PowerButton(on: Boolean?, enabled: Boolean, pending: Boolean, accent: Color, onClick: () -> Unit) {
  val bg by animateColorAsState(if (on == true) accent else Coolhome.colors.surfaceRaised, tween(350), label = "pw")
  val fg by animateColorAsState(if (on == true) Color.White else Coolhome.colors.ink, tween(350), label = "pwf")
  Box(
    Modifier.size(52.dp)
      .shadow(if (on == true) 14.dp else 6.dp, CircleShape, ambientColor = accent.copy(alpha = 0.5f), spotColor = if (on == true) accent else Color(0x33000000))
      .clip(CircleShape)
      .background(bg)
      .semantics {
        contentDescription = "Power"
        stateDescription = when (on) { true -> "On"; false -> "Off"; null -> "Unknown" }
      }
      .pressable(enabled = enabled && !pending, role = Role.Switch, onClick = onClick)
      .alpha(if (enabled || pending) 1f else 0.5f),
    contentAlignment = Alignment.Center,
  ) {
    if (pending) CircularProgressIndicator(Modifier.size(22.dp), color = fg, strokeWidth = 2.5.dp)
    else Icon(Icons.Rounded.PowerSettingsNew, null, tint = fg, modifier = Modifier.size(26.dp))
  }
}

@Composable
private fun Hero(s: AcState, controller: Ac, accent: Color, preview: Double?, gate: (() -> Unit) -> Unit, setPreview: (Double?) -> Unit) {
  val haptics = LocalHapticFeedback.current
  val power = s.power ?: (s.shown("switch") as? Boolean)
  if (power == false) {
    OffHero(s)
    return
  }
  val confirmedTarget = s.target
  val requested = s.desiredTarget
  val mode = s.value("mode")?.toString()
  val eco = s.value("eco") == true
  // Module 1373: no target in Auto/Fan or with Eco on; Fan mode shows "--".
  val modeLocked = mode == "0" || mode == "4"
  val shown = if (mode == "4") null else requested ?: s.shownTarget
  val interactive = s.supported("temp_set") && s.power == true && !modeLocked && !eco
  val sending = requested != null || s.pending("temp_set") != null
  val caption =
    when {
      preview != null -> "Release to set"
      sending -> "Sending to your AC…"
      confirmedTarget == null && shown != null -> if (s.link == Link.Paused || s.link == Link.Connecting) "Last known setting" else "Waiting for the AC"
      confirmedTarget == null && mode != "4" -> "Waiting for the AC"
      modeLocked -> (if (mode == "0") "Auto" else "Fan only") + " · temperature can't be set in this mode"
      eco -> "Eco · temperature can't be set in Eco"
      else ->
        when (mode) {
          "1" -> "Cooling to"
          "2" -> "Heating to"
          "3" -> "Drying · target"
          else -> "Target"
        }
    }
  Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
    Box(Modifier.widthIn(max = 360.dp), contentAlignment = Alignment.Center) {
      Dial(
        value = shown,
        confirmed = confirmedTarget != null && requested == null,
        accent = accent,
        interactive = interactive,
        caption = caption,
        onPreview = setPreview,
        onCommit = { t -> gate { controller.setTarget(t) } },
        range = DialRange(s.targetMin, s.targetMax, s.targetStep),
      )
      // Controls sit in the open bottom of the arc.
      Row(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth(0.66f).padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        StepButton(Icons.Rounded.Remove, "Lower temperature", interactive && (shown ?: 0.0) > s.targetMin) {
          haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
          gate { controller.stepDown() }
        }
        RoomReading(s)
        StepButton(Icons.Rounded.Add, "Raise temperature", interactive && (shown ?: 999.0) < s.targetMax) {
          haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
          gate { controller.stepUp() }
        }
      }
    }
  }
  ActiveIcons(s, accent)
}

/**
 * Panel 1268: with the AC off the dial is replaced: the running cycle's icon (self-clean, else
 * sterilise, else Health) or "powered off".
 */
@Composable
private fun OffHero(s: AcState) {
  val colors = Coolhome.colors
  Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
    Column(Modifier.widthIn(max = 360.dp).fillMaxWidth().height(300.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
      Text("Off", style = Type.numeral.copy(fontSize = androidx.compose.ui.unit.TextUnit(72f, androidx.compose.ui.unit.TextUnitType.Sp)), color = if (s.power == false) colors.ink else colors.inkFaint)
      val cycles = listOfNotNull(
        when {
          s.value("cleaning") == true -> Icons.Rounded.CleaningServices to "Self-clean running"
          s.value("sterilize") == true -> Icons.Rounded.LocalFireDepartment to "57 °C sterilising"
          s.value("health") == true -> Icons.Rounded.HealthAndSafety to "Health on"
          else -> null
        }
      )
      if (cycles.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
          cycles.forEach { (icon, label) ->
            Icon(icon, null, tint = colors.inkSoft, modifier = Modifier.size(26.dp))
            Text(label, style = Type.captionStrong, color = colors.inkSoft)
          }
        }
      }
      Spacer(Modifier.height(20.dp))
      RoomReading(s)
    }
  }
}

/** Panel 1268: the switches that are on, as a row of icons under the dial. */
@Composable
private fun ActiveIcons(s: AcState, accent: Color) {
  val on = listOfNotNull(
    (Icons.Rounded.HealthAndSafety to "Health on").takeIf { s.value("health") == true },
    (Icons.Rounded.Lightbulb to "Display light on").takeIf { s.value("display") == true },
    // Module 1373: Dry, else Aux heat.
    if (s.value("dry") == true) Icons.Rounded.WaterDrop to "Dry on"
    else (Icons.Rounded.WbSunny to "Aux heat on").takeIf { s.value("heat") == true },
  )
  if (on.isEmpty()) return
  Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)) {
    on.forEach { (icon, label) -> Icon(icon, label, tint = accent, modifier = Modifier.size(20.dp)) }
  }
}

@Composable
private fun RoomReading(s: AcState) {
  val room = s.room
  val shownRoom = s.shownRoom
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text("Room", style = Type.caption, color = Coolhome.colors.inkSoft)
    Text(
      shownRoom?.let { formatTemp(it) + "°" } ?: "––",
      style = Type.numeralSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(26f, androidx.compose.ui.unit.TextUnitType.Sp)),
      color = if (room != null) Coolhome.colors.ink else Coolhome.colors.inkFaint,
    )
  }
}

@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
  Box(
    Modifier.size(56.dp)
      .shadow(if (Coolhome.colors.dark) 0.dp else 8.dp, CircleShape, ambientColor = Color(0x22000000), spotColor = Color(0x22000000))
      .clip(CircleShape)
      .background(Coolhome.colors.surfaceRaised)
      .semantics { contentDescription = description }
      .pressable(enabled = enabled, haptic = false, onClick = onClick)
      .alpha(if (enabled) 1f else 0.4f),
    contentAlignment = Alignment.Center,
  ) {
    Icon(icon, null, tint = Coolhome.colors.ink, modifier = Modifier.size(26.dp))
  }
}

/** One line of truthful status: what is pending, what failed, or when the AC last confirmed. */
@Composable
private fun StatusLine(s: AcState, onRetry: () -> Unit) {
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  androidx.compose.runtime.LaunchedEffect(Unit) {
    while (true) {
      delay(15_000)
      now = System.currentTimeMillis()
    }
  }
  val failure = s.lastFailure
  val pendingCount = s.snapshot?.commands?.count { it.isPending } ?: 0
  val (text, color) =
    when {
      failure != null && failure.status == net.coolhome.core.StateStore.CommandStatus.TIMED_OUT ->
        "The AC didn't confirm the ${net.coolhome.companion.data.RoutinesStore.settingName(failure.field, failure.field).lowercase()} change. It may not support that option." to Coolhome.colors.warn
      failure != null -> (failure.error ?: "The AC didn't confirm the last change.") to Coolhome.colors.danger
      pendingCount > 1 -> "Applying $pendingCount settings…" to Coolhome.colors.inkSoft
      pendingCount == 1 || s.targetQueued -> "Waiting for the AC to confirm…" to Coolhome.colors.inkSoft
      s.message.startsWith("Session expired") -> "Your session expired. Sign in again from Account." to Coolhome.colors.danger
      s.link == Link.NoNetwork -> "Your phone is offline${lastText(s)}." to Coolhome.colors.inkSoft
      s.link == Link.Connecting || (s.link == Link.Paused && s.live) -> "Connecting to your AC…" to Coolhome.colors.inkSoft
      s.link == Link.CloudDown -> "Reconnecting to Coolhome…${lastText(s)}" to Coolhome.colors.inkSoft
      s.link == Link.AcOffline -> "The AC is offline. Check its power and Wi-Fi." to Coolhome.colors.inkSoft
      s.link == Link.Awaiting -> "Connected · waiting for the AC to answer…" to Coolhome.colors.inkSoft
      s.lastConfirmedAtMs > 0 && s.live -> "Confirmed by the AC ${ago(now, s.lastConfirmedAtMs)}" to Coolhome.colors.inkFaint
      s.lastKnown != null -> "Last confirmed at ${clock(s.lastKnown.atMs)}" to Coolhome.colors.inkFaint
      else -> "" to Coolhome.colors.inkFaint
    }
  // Retry is offered whenever the link isn't live; it reconnects or re-asks the AC right away.
  val retry = failure == null && pendingCount == 0 && s.link in setOf(Link.CloudDown, Link.AcOffline, Link.Awaiting)
  Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
    if (retry) {
      Text(text, style = Type.caption, color = color, textAlign = TextAlign.Center)
      Text("Retry now", style = Type.captionStrong, color = Coolhome.colors.brand, modifier = Modifier.padding(top = 2.dp).clip(Radii.pill).pressable(role = Role.Button, onClick = onRetry).padding(horizontal = 12.dp, vertical = 6.dp))
    } else if (failure != null)
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.ErrorOutline, null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = Type.caption, color = color, textAlign = TextAlign.Center, maxLines = 2)
      }
    else Text(text, style = Type.caption, color = color, textAlign = TextAlign.Center, maxLines = 2)
  }
}

private fun lastText(s: AcState): String = s.lastKnown?.let { " · last confirmed ${clock(it.atMs)}" } ?: ""

private fun ago(now: Long, at: Long): String {
  val sec = ((now - at) / 1000).coerceAtLeast(0)
  return when {
    sec < 60 -> "just now"
    sec < 3600 -> "${sec / 60} min ago"
    else -> "at ${clock(at)}"
  }
}

// ---------------------------------------------------------------------------------- controls

@Composable
private fun ModeSection(s: AcState, controller: Ac, accent: Color, gate: (() -> Unit) -> Unit) {
  val opts = s.options("mode").ifEmpty { listOf("0" to "Auto", "1" to "Cool", "2" to "Heat", "3" to "Dry", "4" to "Fan") }
  Column {
    HelpLabel("Mode", MODE_HELP)
    Segmented(
      options = opts.map { (k, _) -> Seg(k, AcState.friendly("mode", k) ?: s.label("mode", k), modeIcon(k)) },
      selected = s.value("mode")?.toString() ?: s.shown("mode")?.toString(),
      confirmed = s.isConfirmed("mode"),
      pending = s.pending("mode")?.desiredValue?.toString(),
      enabled = s.supported("mode") && s.power == true,
      accentFor = { if (s.power == false) Climates.Off.accent else Climates.forMode(it, true).accent },
      onSelect = { gate { controller.send("mode", it) } },
    )
  }
}

@Composable
private fun FanSection(s: AcState, controller: Ac, accent: Color, gate: (() -> Unit) -> Unit) {
  val mode = s.value("mode")?.toString()
  val eco = s.value("eco") == true
  // Module 1330/1331: the fan tile is off in Dry; Eco keeps the fan automatic; Fan mode has no Auto.
  val locked = mode == "3" || eco
  val opts = s.options("fan_speed").ifEmpty { listOf("0" to "Auto", "1" to "Low", "3" to "Medium", "5" to "High") }
  Column {
    HelpLabel("Fan speed", FAN_HELP, note = if (locked && s.controllable) (if (eco) "Automatic in Eco" else "Automatic in Dry") else null)
    Segmented(
      // Panel constants (805): FAN_MID_LOW 2 and FAN_MID_HIGH 4 exist for five-speed models.
      options = opts.map { (k, _) -> Seg(k, AcState.friendly("fan_speed", k) ?: s.label("fan_speed", k), null, bars = fanBars(k, five = opts.any { it.first == "2" || it.first == "4" })) },
      selected = s.value("fan_speed")?.toString() ?: s.shown("fan_speed")?.toString(),
      confirmed = s.isConfirmed("fan_speed"),
      pending = s.pending("fan_speed")?.desiredValue?.toString(),
      enabled = s.supported("fan_speed") && !locked && s.power == true,
      accentFor = { accent },
      onSelect = { gate { controller.send("fan_speed", it) } },
      disabledKeys = if (mode == "4") setOf("0") else emptySet(),
    )
  }
}

private fun fanBars(k: String, five: Boolean = false) =
  // Five-speed glyphs are encoded as 11..15 (see FanGlyph); 0 is Auto.
  if (five) k.toIntOrNull()?.takeIf { it in 1..5 }?.plus(10) ?: 0
  else
    when (k) {
      "1" -> 1
      "3" -> 2
      "5" -> 3
      else -> 0
    }

private data class Feature(val code: String, val title: String, val icon: ImageVector, val hint: String)

@Composable
private fun FeatureGrid(s: AcState, controller: Ac, accent: Color, gate: (() -> Unit) -> Unit, curveRunning: Boolean, onCurves: () -> Unit) {
  val mode = s.value("mode")?.toString()
  val eco = s.value("eco") == true
  val on = s.power == true
  val features =
    listOf(
      Feature("eco", "Eco", Icons.Rounded.EnergySavingsLeaf, if (!on) "Turn the AC on" else if (mode != "1") "Cool mode only" else "Saves energy · ${formatTemp(s.targetShown(27.0))}°"),
      Feature("sleep", "Sleep", Icons.Rounded.Bedtime, if (curveRunning) "Sleep curve running" else if (!on) "Turn the AC on" else if (mode == "0" || mode == "4") "Not in Auto or Fan" else "Eases off overnight"),
      Feature("strong_wind_switch", "Turbo", Icons.Rounded.Bolt, if (!on) "Turn the AC on" else if (eco) "Off during Eco" else if (mode == "0") "Not in Auto" else "Full power, fastest"),
      Feature("silent_wind_switch", "Quiet", Icons.Rounded.VolumeOff, if (!on) "Turn the AC on" else if (eco) "Off during Eco" else if (mode == "0") "Not in Auto" else "Quieter, slower fan"),
      Feature("display", "Display light", Icons.Rounded.Lightbulb, "Screen on the AC"),
    ).filter { s.profile == null || s.profile.properties.containsKey(it.code) }
  Column {
    HelpLabel("Comfort", COMFORT_HELP)
    val rows = features.chunked(2)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      rows.forEach { row ->
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          row.forEach { f ->
            // Panel 1330/1331/1308: everything but the display light needs the AC on; Eco is a
            // Cool-mode tile; Turbo/Quiet are off in Auto; Sleep is off in Auto and Fan.
            val blocked =
              when (f.code) {
                "display" -> false
                "eco" -> !on || mode != "1"
                "strong_wind_switch", "silent_wind_switch" -> !on || mode == "0" || (eco && s.value(f.code) != true)
                "sleep" -> !on || mode == "0" || mode == "4"
                else -> !on
              }
            val isOn = (s.value(f.code) ?: s.shown(f.code)) == true || (f.code == "sleep" && curveRunning)
            FeatureTile(
              f,
              on = isOn,
              confirmed = s.isConfirmed(f.code) || (f.code == "sleep" && curveRunning),
              pending = s.pending(f.code) != null,
              enabled = s.supported(f.code) && !blocked,
              accent = accent,
              modifier = Modifier.weight(1f),
            ) {
              val turningOn = (s.value(f.code) ?: s.shown(f.code)) != true
              when {
                // The panel's Sleep tile opens the sleep page; with a curve running, show the curves.
                f.code == "sleep" && curveRunning -> onCurves()
                f.code in net.coolhome.companion.DeviceRepository.CURVE_STOPPERS && turningOn -> gate { controller.toggle(f.code) }
                else -> controller.toggle(f.code)
              }
            }
          }
          if (row.size == 1) Spacer(Modifier.weight(1f))
        }
      }
    }
  }
}

@Composable
private fun FeatureTile(f: Feature, on: Boolean, confirmed: Boolean, pending: Boolean, enabled: Boolean, accent: Color, modifier: Modifier, onClick: () -> Unit) {
  val bg by animateColorAsState(if (on && confirmed) accent else Coolhome.colors.surface, tween(300), label = "tile")
  val fg = if (on && confirmed) Color.White else Coolhome.colors.ink
  val sub = if (on && confirmed) Color.White.copy(alpha = 0.8f) else Coolhome.colors.inkSoft
  Row(
    modifier
      .fillMaxHeight()
      .heightIn(min = 76.dp)
      .clip(Radii.control)
      .background(bg)
      .semantics {
        contentDescription = f.title
        stateDescription = if (on) "On" else "Off"
      }
      .pressable(enabled = enabled && !pending, role = Role.Switch, onClick = onClick)
      .alpha(if (enabled || pending || (on && confirmed)) 1f else 0.5f)
      .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
      if (pending) CircularProgressIndicator(Modifier.size(20.dp), color = if (on && confirmed) Color.White else accent, strokeWidth = 2.dp)
      else Icon(f.icon, null, tint = if (on && confirmed) Color.White else accent, modifier = Modifier.size(24.dp))
    }
    Spacer(Modifier.width(10.dp))
    Column(Modifier.weight(1f)) {
      Text(f.title, style = Type.bodyStrong, color = fg)
      Text(if (pending) "Sending…" else if (!confirmed && on) "Last known: on" else f.hint, style = Type.caption, color = sub)
    }
  }
}

@Composable
private fun AirflowSection(s: AcState, controller: Ac, accent: Color) {
  val hasV = s.profile == null || s.profile.properties.containsKey("fan_type")
  val hasH = s.profile == null || s.profile.properties.containsKey("horizontal")
  if (!hasV && !hasH) return
  val mode = s.value("mode")?.toString()
  val on = s.power == true
  Column {
    HelpLabel("Airflow", AIRFLOW_HELP)
    Group {
      // Both directions as the same kind of row. Soft, Up and Down follow module 1330: not in Auto
      // or Fan; Fixed and Swing always.
      if (hasV)
        AirflowRow(
          "Up and down",
          Icons.Rounded.SwapVert,
          "fan_type",
          s,
          controller,
          accent,
          enabledHere = on,
          labels = mapOf("0" to "Fixed", "1" to "Swing", "2" to "Soft", "9" to "Up", "10" to "Down"),
          chipEnabled = { it == "0" || it == "1" || (mode != "0" && mode != "4") },
          note =
            when {
              !on -> "Turn the AC on to change the airflow."
              mode == "0" || mode == "4" -> "Soft, Up and Down aren't available in Auto or Fan."
              mode == "2" -> "Tip: Down sends warm air to the floor."
              else -> "Tip: Up keeps cold air off you."
            }.takeIf { s.options("fan_type").size > 2 || !on },
        )
      if (hasV && hasH) GroupDivider(16.dp)
      if (hasH)
        AirflowRow(
          "Left and right",
          Icons.Rounded.SwapHoriz,
          "horizontal",
          s,
          controller,
          accent,
          enabledHere = on,
          labels = mapOf("0" to "Fixed", "1" to "Swing", "2" to "Left side", "3" to "Right side"),
          note = if (on && s.options("horizontal").any { it.first == "2" || it.first == "3" }) "Left side and Right side are new; the official app never used them. Check the vanes to see if your AC follows." else null,
        )
    }
  }
}

@Composable
private fun AirflowRow(
  title: String,
  icon: ImageVector,
  code: String,
  s: AcState,
  controller: Ac,
  accent: Color,
  only: Set<String>? = null,
  enabledHere: Boolean = true,
  labels: Map<String, String> = emptyMap(),
  chipEnabled: (String) -> Boolean = { true },
  note: String? = null,
) {
  val selected = s.value(code)?.toString() ?: s.shown(code)?.toString()
  val pending = s.pending(code)?.desiredValue?.toString()
  val enabled = s.changeable(code) && enabledHere
  Column(Modifier.padding(vertical = 14.dp)) {
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(icon, null, tint = accent, modifier = Modifier.size(20.dp))
      Spacer(Modifier.width(8.dp))
      Text(title, style = Type.bodyStrong, color = Coolhome.colors.ink)
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      s.options(code).ifEmpty { listOf("0" to "Fixed", "1" to "Swing") }.filter { only == null || it.first in only }.forEach { (k, _) ->
        val isSel = selected == k && s.isConfirmed(code)
        val isPending = pending == k
        val bg by animateColorAsState(if (isSel) accent else Coolhome.colors.sunken, tween(250), label = "chip")
        Row(
          Modifier.height(38.dp)
            .clip(Radii.pill)
            .background(bg)
            .semantics { stateDescription = if (isSel) "Selected" else "" }
            .pressable(enabled = enabled && chipEnabled(k) && !isSel && pending != k, role = Role.RadioButton) { controller.send(code, k) }
            .alpha(if ((enabled && chipEnabled(k)) || isSel) 1f else 0.5f)
            .padding(horizontal = 16.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (isPending) {
            CircularProgressIndicator(Modifier.size(14.dp), color = accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
          }
          Text(labels[k] ?: s.label(code, k), style = Type.captionStrong, color = if (isSel) Color.White else Coolhome.colors.ink)
        }
      }
    }
    (if (s.unrecognised(code)) "Your AC reports a setting here that the app doesn't recognise. Pick one to set it." else note)?.let { Text(it, style = Type.caption, color = Coolhome.colors.inkSoft, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) }
  }
}

// ---------------------------------------------------------------------------------- segmented

data class Seg(val key: String, val label: String, val icon: ImageVector?, val bars: Int = -1)

@Composable
fun Segmented(
  options: List<Seg>,
  selected: String?,
  confirmed: Boolean,
  pending: String?,
  enabled: Boolean,
  accentFor: (String) -> Color,
  onSelect: (String) -> Unit,
  disabledKeys: Set<String> = emptySet(),
) {
  Row(
    Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min).clip(Radii.group).background(Coolhome.colors.surface).padding(6.dp),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    options.forEach { o ->
      val isSel = o.key == selected
      val accent = accentFor(o.key)
      val solid = isSel && confirmed
      val bg by animateColorAsState(
        when {
          solid -> accent
          isSel -> accent.copy(alpha = 0.16f)
          else -> Color.Transparent
        },
        tween(280),
        label = "seg",
      )
      val fg = if (solid) Color.White else if (isSel) accent else Coolhome.colors.ink
      Column(
        Modifier.weight(1f)
          .fillMaxHeight()
          .heightIn(min = if (o.icon != null || o.bars >= 0) 68.dp else 48.dp)
          .padding(vertical = 6.dp)
          .clip(RoundedCornerShape(16.dp))
          .background(bg)
          .semantics {
            contentDescription = o.label
            stateDescription = if (isSel) "Selected" else ""
          }
          .pressable(enabled = enabled && !isSel && pending != o.key && o.key !in disabledKeys, role = Role.RadioButton) { onSelect(o.key) }
          .alpha(if ((enabled && o.key !in disabledKeys) || isSel) 1f else 0.45f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
          when {
            pending == o.key -> CircularProgressIndicator(Modifier.size(18.dp), color = accent, strokeWidth = 2.dp)
            o.icon != null -> Icon(o.icon, null, tint = if (solid) Color.White else if (isSel) accent else Coolhome.colors.inkSoft, modifier = Modifier.size(22.dp))
            o.bars >= 0 -> FanGlyph(o.bars, if (solid) Color.White else if (isSel) accent else Coolhome.colors.inkSoft)
          }
        }
        Spacer(Modifier.height(4.dp))
        Text(o.label, style = Type.captionStrong, color = fg, textAlign = TextAlign.Center)
      }
    }
  }
}

/** Rising bars for fan speed; 0 bars = "A" for automatic. */
@Composable
private fun FanGlyph(bars: Int, color: Color) {
  if (bars == 0) {
    Text("A", style = Type.bodyStrong, color = color)
    return
  }
  val levels = if (bars > 10) 5 else 3
  val lit = if (bars > 10) bars - 10 else bars
  Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(if (levels == 5) 2.dp else 3.dp)) {
    for (i in 1..levels) {
      Box(Modifier.width(if (levels == 5) 3.dp else 5.dp).height((6 + i * 15 / levels).dp).clip(RoundedCornerShape(2.dp)).background(if (i <= lit) color else color.copy(alpha = 0.22f)))
    }
  }
}

/** Section label with an ⓘ that explains every control in the section in plain words. */
@Composable
private fun HelpLabel(title: String, help: List<Pair<String, String>>, note: String? = null) {
  var open by remember { mutableStateOf(false) }
  SectionLabel(title, trailing = {
    note?.let { Text(it, style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(end = 6.dp)) }
    Box(
      Modifier.size(32.dp).clip(Radii.pill).semantics { contentDescription = "What do the $title controls do?" }.pressable(role = Role.Button) { open = true },
      contentAlignment = Alignment.Center,
    ) {
      Icon(Icons.Rounded.Info, null, tint = Coolhome.colors.inkFaint, modifier = Modifier.size(18.dp))
    }
  })
  if (open)
    net.coolhome.companion.ui.components.Sheet({ open = false }, title = title) {
      help.forEach { (name, body) ->
        Text(name, style = Type.bodyStrong, color = Coolhome.colors.ink)
        Text(body, style = Type.body, color = Coolhome.colors.inkSoft, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp))
      }
    }
}

private val MODE_HELP =
  listOf(
    "Auto" to "The AC decides whether to cool or heat to reach the temperature you set.",
    "Cool" to "Cools the room down to the set temperature.",
    "Heat" to "Warms the room up to the set temperature.",
    "Dry" to "Takes humidity out of the air with light cooling. The fan runs on its own.",
    "Fan" to "Just moves air around. No cooling or heating, so there's no temperature to set.",
  )

private val FAN_HELP =
  listOf(
    "Auto" to "Runs faster when the room is far from your temperature and slows down as it gets close. Not available in Fan mode.",
    "Low · Medium · High" to "A fixed fan speed. Higher moves more air and is louder.",
    "Locked?" to "In Dry mode and in Eco the AC picks the fan speed itself.",
  )

private val AIRFLOW_HELP =
  listOf(
    "Up and down" to "Fixed keeps the vane where it is. Swing sweeps up and down. Up aims the air at the ceiling (best when cooling, so cold air doesn't hit you). Down aims it at the floor (best when heating). Soft is a gentler, indirect airflow.",
    "Left and right" to "Fixed keeps the vanes where they are. Swing sweeps the whole width. Left side and Right side sweep over just part of the width.",
    "Why no exact angle?" to "Coolhome doesn't expose the vane position at all, so the app can't read or set an exact angle.",
  )

private val COMFORT_HELP =
  listOf(
    "Eco" to "Saves energy in Cool mode: holds 27 °C with an automatic fan. Turbo and Quiet switch off.",
    "Sleep" to "Changes the temperature gradually overnight so you don't get too cold or warm while you sleep. For full control, use a sleep curve.",
    "Turbo" to "Runs at full power to reach your temperature as fast as possible. Louder. Not in Auto.",
    "Quiet" to "Keeps the fan quiet. The room cools or heats more slowly. Not in Auto.",
    "Display light" to "Turns the temperature display on the AC itself on or off. Works even when the AC is off.",
  )

private val CARE_HELP =
  listOf(
    "Health" to "The AC's air-freshening function. Needs the AC on.",
    "Coil dry" to "Dries the inside of the AC so it doesn't get damp and start to smell. Cool or Dry mode.",
    "Aux heat" to "An extra electric heater to warm up faster in Heat mode.",
    "Self-clean" to "Cleans dust off the coil inside the AC. Starts with the AC off and takes about 35 minutes.",
    "57 °C sterilise" to "Heats the coil to 57 °C to kill germs. Starts with the AC off and takes about 35 minutes.",
    "Temperature unit" to "°C or °F, on the AC's display and in the app.",
  )
