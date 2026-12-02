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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
      Hero(s, controller, accent, preview) { preview = it }
      Spacer(Modifier.height(4.dp))
      StatusLine(s)
      Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        ModeSection(s, controller, accent)
        FanSection(s, controller, accent)
        FeatureGrid(s, controller, accent)
        AirflowSection(s, controller, accent)
        Column {
          Group {
            ListRow("Schedules", subtitle = "Turn on, off or change settings at set times", icon = Icons.Rounded.Schedule, onClick = onSchedules)
            GroupDivider()
            ListRow("Name", subtitle = name, icon = Icons.Rounded.Edit, onClick = { renaming = true })
            GroupDivider()
            ListRow("About this AC", subtitle = "What this model reports and supports", icon = Icons.Rounded.Info, onClick = { showInfo = true })
          }
        }
      }
    }
  }
  if (showInfo) CapabilitiesSheet(s, onDismiss = { showInfo = false })
  if (renaming) RenameSheet(name, onRename, onDismiss = { renaming = false })
}

@Composable
private fun TopBar(name: String, link: Link, power: Boolean?, accent: Color, s: AcState, controller: Ac, onBack: () -> Unit, onRename: () -> Unit) {
  Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
    Column(Modifier.weight(1f).padding(horizontal = 14.dp).pressable(haptic = false, onClick = onRename)) {
      Text(name, style = Type.headline, color = Coolhome.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Spacer(Modifier.height(3.dp))
      LinkBadge(link)
    }
    PowerButton(power, s.supported("switch"), s.pending("switch") != null, accent) { controller.toggle("switch") }
  }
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
private fun Hero(s: AcState, controller: Ac, accent: Color, preview: Double?, setPreview: (Double?) -> Unit) {
  val haptics = LocalHapticFeedback.current
  val confirmedTarget = s.target
  val requested = s.desiredTarget
  val shown = requested ?: confirmedTarget ?: (s.shown("temp_set") as? Number)?.toDouble()
  val interactive = s.supported("temp_set")
  val sending = requested != null || s.pending("temp_set") != null
  val power = s.power
  val caption =
    when {
      preview != null -> "Release to set"
      sending -> "Sending to your AC…"
      confirmedTarget == null && shown != null -> if (s.link == Link.Paused || s.link == Link.Connecting) "Last known setting" else "Waiting for the AC"
      confirmedTarget == null -> "Waiting for the AC"
      power == false -> "Off"
      else ->
        when (s.value("mode")?.toString()) {
          "1" -> "Cooling to"
          "2" -> "Heating to"
          "3" -> "Drying · target"
          "4" -> "Fan only · target"
          "0" -> "Auto · target"
          else -> "Target"
        }
    }
  Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
    Box(Modifier.widthIn(max = 360.dp), contentAlignment = Alignment.Center) {
      Dial(
        value = shown,
        confirmed = confirmedTarget != null && requested == null,
        accent = if (power == false) Coolhome.colors.inkFaint else accent,
        interactive = interactive,
        caption = caption,
        onPreview = setPreview,
        onCommit = { t -> controller.setTarget(t) },
      )
      // Controls sit in the open bottom of the arc.
      Row(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth(0.66f).padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        StepButton(Icons.Rounded.Remove, "Lower temperature", interactive && (shown ?: 0.0) > 16.0) {
          haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
          controller.step(-0.5)
        }
        RoomReading(s)
        StepButton(Icons.Rounded.Add, "Raise temperature", interactive && (shown ?: 99.0) < 31.0) {
          haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
          controller.step(0.5)
        }
      }
    }
  }
}

@Composable
private fun RoomReading(s: AcState) {
  val room = s.room
  val shownRoom = room ?: (s.shown("room_temp") as? Number)?.toDouble()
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
private fun StatusLine(s: AcState) {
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
      failure != null -> (failure.error ?: "The AC didn't confirm the last change.") to Coolhome.colors.danger
      pendingCount > 1 -> "Applying $pendingCount settings…" to Coolhome.colors.inkSoft
      pendingCount == 1 || s.targetQueued -> "Waiting for the AC to confirm…" to Coolhome.colors.inkSoft
      s.link == Link.NoNetwork -> "Your phone is offline. Showing the last confirmed state." to Coolhome.colors.inkSoft
      s.link == Link.CloudDown -> "Can't reach Coolhome right now. Retrying…" to Coolhome.colors.inkSoft
      s.link == Link.AcOffline -> "The AC is offline. Check its power and Wi-Fi." to Coolhome.colors.inkSoft
      s.link == Link.Awaiting -> "Connected. Waiting for the AC to report…" to Coolhome.colors.inkSoft
      s.lastConfirmedAtMs > 0 && s.live -> "Confirmed by the AC ${ago(now, s.lastConfirmedAtMs)}" to Coolhome.colors.inkFaint
      s.lastKnown != null -> "Last confirmed at ${clock(s.lastKnown.atMs)}" to Coolhome.colors.inkFaint
      else -> "" to Coolhome.colors.inkFaint
    }
  Box(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
    if (failure != null)
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.ErrorOutline, null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = Type.caption, color = color, textAlign = TextAlign.Center, maxLines = 2)
      }
    else Text(text, style = Type.caption, color = color, textAlign = TextAlign.Center, maxLines = 2)
  }
}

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
private fun ModeSection(s: AcState, controller: Ac, accent: Color) {
  val opts = s.options("mode").ifEmpty { listOf("0" to "Auto", "1" to "Cool", "2" to "Heat", "3" to "Dry", "4" to "Fan") }
  Column {
    SectionLabel("Mode")
    Segmented(
      options = opts.map { (k, _) -> Seg(k, AcState.friendly("mode", k) ?: s.label("mode", k), modeIcon(k)) },
      selected = s.value("mode")?.toString() ?: s.shown("mode")?.toString(),
      confirmed = s.isConfirmed("mode"),
      pending = s.pending("mode")?.desiredValue?.toString(),
      enabled = s.supported("mode"),
      accentFor = { if (s.power == false) Climates.Off.accent else Climates.forMode(it, true).accent },
      onSelect = { controller.send("mode", it) },
    )
  }
}

@Composable
private fun FanSection(s: AcState, controller: Ac, accent: Color) {
  val mode = s.value("mode")?.toString()
  val eco = s.value("eco") == true
  val locked = mode == "3" || eco
  val opts = s.options("fan_speed").ifEmpty { listOf("0" to "Auto", "1" to "Low", "3" to "Medium", "5" to "High") }
  Column {
    SectionLabel("Fan speed", trailing = { if (locked && s.controllable) Text(if (eco) "Automatic in Eco" else "Automatic in Dry", style = Type.caption, color = Coolhome.colors.inkFaint) })
    Segmented(
      options = opts.map { (k, _) -> Seg(k, AcState.friendly("fan_speed", k) ?: s.label("fan_speed", k), null, bars = fanBars(k)) },
      selected = s.value("fan_speed")?.toString() ?: s.shown("fan_speed")?.toString(),
      confirmed = s.isConfirmed("fan_speed"),
      pending = s.pending("fan_speed")?.desiredValue?.toString(),
      enabled = s.supported("fan_speed") && !locked,
      accentFor = { accent },
      onSelect = { controller.send("fan_speed", it) },
    )
  }
}

private fun fanBars(k: String) =
  when (k) {
    "1" -> 1
    "3" -> 2
    "5" -> 3
    else -> 0
  }

private data class Feature(val code: String, val title: String, val icon: ImageVector, val hint: String)

@Composable
private fun FeatureGrid(s: AcState, controller: Ac, accent: Color) {
  val mode = s.value("mode")?.toString()
  val eco = s.value("eco") == true
  val features =
    listOf(
      Feature("eco", "Eco", Icons.Rounded.EnergySavingsLeaf, if (mode != "1" && !eco) "Cool mode only" else "27° · auto fan"),
      Feature("sleep", "Sleep", Icons.Rounded.Bedtime, "Gentle overnight"),
      Feature("strong_wind_switch", "Turbo", Icons.Rounded.Bolt, if (eco) "Off during Eco" else "Fastest cooling"),
      Feature("silent_wind_switch", "Quiet", Icons.Rounded.VolumeOff, if (eco) "Off during Eco" else "Lower fan noise"),
      Feature("display", "Display light", Icons.Rounded.Lightbulb, "Indoor unit screen"),
    ).filter { s.profile == null || s.profile.properties.containsKey(it.code) }
  Column {
    SectionLabel("Comfort")
    val rows = features.chunked(2)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      rows.forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          row.forEach { f ->
            val blocked =
              when (f.code) {
                "eco" -> mode != "1" && !eco
                "strong_wind_switch", "silent_wind_switch" -> eco && s.value(f.code) != true
                else -> false
              }
            FeatureTile(
              f,
              on = (s.value(f.code) ?: s.shown(f.code)) == true,
              confirmed = s.isConfirmed(f.code),
              pending = s.pending(f.code) != null,
              enabled = s.supported(f.code) && !blocked,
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

@Composable
private fun FeatureTile(f: Feature, on: Boolean, confirmed: Boolean, pending: Boolean, enabled: Boolean, accent: Color, modifier: Modifier, onClick: () -> Unit) {
  val bg by animateColorAsState(if (on && confirmed) accent else Coolhome.colors.surface, tween(300), label = "tile")
  val fg = if (on && confirmed) Color.White else Coolhome.colors.ink
  val sub = if (on && confirmed) Color.White.copy(alpha = 0.8f) else Coolhome.colors.inkSoft
  Row(
    modifier
      .height(76.dp)
      .clip(Radii.control)
      .background(bg)
      .semantics {
        contentDescription = f.title
        stateDescription = if (on) "On" else "Off"
      }
      .pressable(enabled = enabled && !pending, role = Role.Switch, onClick = onClick)
      .alpha(if (enabled || pending || (on && confirmed)) 1f else 0.5f)
      .padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
      if (pending) CircularProgressIndicator(Modifier.size(20.dp), color = if (on && confirmed) Color.White else accent, strokeWidth = 2.dp)
      else Icon(f.icon, null, tint = if (on && confirmed) Color.White else accent, modifier = Modifier.size(24.dp))
    }
    Spacer(Modifier.width(10.dp))
    Column(Modifier.weight(1f)) {
      Text(f.title, style = Type.bodyStrong, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(if (pending) "Sending…" else if (!confirmed && on) "Last known: on" else f.hint, style = Type.caption, color = sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

@Composable
private fun AirflowSection(s: AcState, controller: Ac, accent: Color) {
  val hasV = s.profile == null || s.profile.properties.containsKey("fan_type")
  val hasH = s.profile == null || s.profile.properties.containsKey("horizontal")
  if (!hasV && !hasH) return
  Column {
    SectionLabel("Airflow")
    Group {
      if (hasV) AirflowRow("Up and down", Icons.Rounded.SwapVert, "fan_type", s, controller, accent)
      if (hasV && hasH) GroupDivider(16.dp)
      if (hasH) AirflowRow("Left and right", Icons.Rounded.SwapHoriz, "horizontal", s, controller, accent)
    }
  }
}

@Composable
private fun AirflowRow(title: String, icon: ImageVector, code: String, s: AcState, controller: Ac, accent: Color) {
  val selected = s.value(code)?.toString() ?: s.shown(code)?.toString()
  val pending = s.pending(code)?.desiredValue?.toString()
  val enabled = s.supported(code)
  Column(Modifier.padding(vertical = 14.dp)) {
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(icon, null, tint = accent, modifier = Modifier.size(20.dp))
      Spacer(Modifier.width(8.dp))
      Text(title, style = Type.bodyStrong, color = Coolhome.colors.ink)
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      s.options(code).ifEmpty { listOf("0" to "Fixed", "1" to "Swing") }.forEach { (k, _) ->
        val isSel = selected == k && s.isConfirmed(code)
        val isPending = pending == k
        val bg by animateColorAsState(if (isSel) accent else Coolhome.colors.sunken, tween(250), label = "chip")
        Row(
          Modifier.height(38.dp)
            .clip(Radii.pill)
            .background(bg)
            .semantics { stateDescription = if (isSel) "Selected" else "" }
            .pressable(enabled = enabled && !isSel && pending == null, role = Role.RadioButton) { controller.send(code, k) }
            .alpha(if (enabled || isSel) 1f else 0.5f)
            .padding(horizontal = 16.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (isPending) {
            CircularProgressIndicator(Modifier.size(14.dp), color = accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
          }
          Text(s.label(code, k), style = Type.captionStrong, color = if (isSel) Color.White else Coolhome.colors.ink)
        }
      }
    }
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
) {
  Row(
    Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).padding(6.dp),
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
          .height(if (o.icon != null || o.bars >= 0) 68.dp else 48.dp)
          .clip(RoundedCornerShape(16.dp))
          .background(bg)
          .semantics {
            contentDescription = o.label
            stateDescription = if (isSel) "Selected" else ""
          }
          .pressable(enabled = enabled && !isSel && pending == null, role = Role.RadioButton) { onSelect(o.key) }
          .alpha(if (enabled || isSel) 1f else 0.45f),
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
        Text(o.label, style = Type.captionStrong, color = fg, maxLines = 1)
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
  Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
    for (i in 1..3) {
      Box(Modifier.width(5.dp).height((6 + i * 5).dp).clip(RoundedCornerShape(2.dp)).background(if (i <= bars) color else color.copy(alpha = 0.22f)))
    }
  }
}
