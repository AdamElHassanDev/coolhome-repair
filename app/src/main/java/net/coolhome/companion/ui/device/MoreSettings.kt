package net.coolhome.companion.ui.device

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.coolhome.companion.DeviceRepository
import net.coolhome.companion.ModelProfile
import net.coolhome.companion.PanelBodies
import net.coolhome.companion.data.Ac
import net.coolhome.companion.data.AcState
import net.coolhome.companion.data.RoutinesStore
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.Spinner
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

// Everything a model offers beyond the pe12je panel's own screens: alarms, countdown, energy and
// the official universal panel's generic controls (quec-universal-panel module 1177).

/** Alarm banner: raised members of the AC's fault STRUCT, named from the TSL. Tap for details. */
@Composable
fun FaultBanner(s: AcState, modifier: Modifier = Modifier, onOpen: (() -> Unit)? = null) {
  val faults = s.faults
  if (faults.isEmpty()) return
  val danger = Coolhome.colors.danger
  // A report older than a few minutes is labelled with its time rather than shown as current.
  val at = s.faultsAtMs
  val old = at > 0 && System.currentTimeMillis() - at > 5 * 60_000
  val text =
    (if (old) "AC alarm (reported ${dateTime(at)}): " else "AC alarm: ") +
      if (faults.size == 1) faults[0] else "${faults[0]} and ${faults.size - 1} more"
  Row(
    modifier
      .fillMaxWidth()
      .clip(Radii.control)
      .background(danger.copy(alpha = if (Coolhome.colors.dark) 0.18f else 0.1f))
      .then(if (onOpen != null) Modifier.pressable(role = Role.Button) { onOpen() } else Modifier)
      .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Icon(Icons.Rounded.Warning, null, tint = danger, modifier = Modifier.size(18.dp))
    Text(text, style = Type.captionStrong, color = Coolhome.colors.ink, modifier = Modifier.weight(1f))
    if (onOpen != null) Text("Details", style = Type.captionStrong, color = danger)
  }
}

/** Raised alarms now, plus the AC's alarm history (official AlarmFaultPage: messages of type 2). */
@Composable
fun FaultSheet(s: AcState, controller: Ac, onDismiss: () -> Unit) {
  var history by remember { mutableStateOf<List<PanelBodies.FaultRecord>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var loading by remember { mutableStateOf(true) }
  LaunchedEffect(controller.id) {
    try {
      history = withContext(Dispatchers.IO) { controller.faultHistory(1) }
    } catch (e: Exception) {
      error = "Couldn't load the alarm history: ${e.message ?: "no connection"}"
    }
    loading = false
  }
  Sheet(onDismiss, title = "Alarms", subtitle = "What the AC reports as faults, and its alarm history in Coolhome.") {
    SectionLabel("Now")
    Group {
      val faults = s.faults
      if (faults.isEmpty()) ListRow("No alarms raised", subtitle = "The AC's last fault report is clear.", chevron = false)
      faults.forEachIndexed { i, f ->
        if (i > 0) GroupDivider(16.dp)
        ListRow(f, subtitle = if (s.faultsAtMs > 0) "Reported ${dateTime(s.faultsAtMs)}" else null, chevron = false)
      }
    }
    Spacer(Modifier.height(24.dp))
    SectionLabel("History")
    when {
      loading -> Spinner(Modifier.padding(16.dp))
      error != null -> Text(error!!, style = Type.caption, color = Coolhome.colors.inkSoft)
      history == null -> Text("Alarm history isn't available here.", style = Type.caption, color = Coolhome.colors.inkSoft)
      history!!.isEmpty() -> Text("No alarms recorded.", style = Type.caption, color = Coolhome.colors.inkSoft)
      else ->
        Group {
          history!!.forEachIndexed { i, r ->
            if (i > 0) GroupDivider(16.dp)
            val detail = r.content.takeIf { it.isNotBlank() && it != r.title }
            ListRow(
              r.title,
              subtitle = listOfNotNull(if (r.timeMs > 0) dateTime(r.timeMs) else null, detail).joinToString(" · ").ifBlank { null },
              chevron = false,
            )
          }
        }
    }
    Spacer(Modifier.height(16.dp))
  }
}

/**
 * The TSL countdown (FLOAT hours, 0–48 step 0.5): "Turn off in…" while on, "Turn on in…" while
 * off; 0 cancels. Shown only when this AC reports it. The on/off meaning is inferred: no official
 * AC panel drives this property.
 */
@Composable
fun CountdownSection(s: AcState, controller: Ac, accent: Color) {
  val p = s.profile?.properties?.get(DeviceRepository.COUNTDOWN) ?: return
  val current = (s.value(p.code) ?: s.shown(p.code)) as? Number ?: return
  val on = s.power == true
  val step = p.step ?: 0.5
  val min = p.minimum ?: 0.0
  val max = p.maximum ?: 48.0
  val pending = (s.pending(p.code)?.desiredValue as? Number)?.toDouble()
  val enabled = s.supported(p.code) && pending == null
  val hours = current.toDouble()
  val flags =
    DeviceRepository.COUNTDOWN_FLAGS.filter { s.value(it) == true }.map {
      if (it.endsWith("close")) "an off countdown set on the remote" else "an on countdown set on the remote"
    }
  Column {
    SectionLabel("Countdown")
    Group {
      ListRow(
        if (on) "Turn off in…" else "Turn on in…",
        subtitle =
          (if (hours > 0) "${PanelBodies.countdownText(hours)} left" else "Not set") +
            (if (flags.isNotEmpty()) " · The AC reports ${flags.joinToString(" and ")}" else ""),
        icon = Icons.Rounded.Timer,
        iconTint = accent,
        chevron = false,
        trailing = {
          if (pending != null) CircularProgressIndicator(Modifier.size(18.dp), color = accent, strokeWidth = 2.dp)
          if (hours > 0)
            Text(
              "Cancel",
              style = Type.captionStrong,
              color = accent,
              modifier = Modifier.padding(start = 10.dp).pressable(enabled = enabled, role = Role.Button) { controller.send(p.code, 0.0) },
            )
        },
      )
      GroupDivider(16.dp)
      Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        listOf(0.5, 1.0, 2.0, 4.0, 8.0, 12.0).filter { it in min..max && Math.abs((it - min) / step - Math.rint((it - min) / step)) < 1e-6 }.forEach { h ->
          Chip(PanelBodies.countdownText(h), selected = Math.abs(h - hours) < 1e-6, pending = pending == h, enabled = enabled, accent = accent) {
            controller.send(p.code, h)
          }
        }
      }
    }
  }
}

/**
 * Live energy readings the AC reports (power use, power, running time). No official usage chart
 * exists for this AC: the cloud's chart endpoint is never called by its panels, so its parameters
 * are unknown and no history is shown.
 */
@Composable
fun EnergySection(s: AcState, accent: Color) {
  val p = s.profile ?: return
  // A model that doesn't meter energy reports 0 forever; zeros are not shown as readings.
  val rows = AcState.ENERGY.mapNotNull { code ->
    p.properties[code]?.let { prop -> (s.value(code) ?: s.shown(code))?.takeIf { (it as? Number)?.toDouble() != 0.0 }?.let { prop to it } }
  }
  if (rows.isEmpty()) return
  Column {
    SectionLabel("Energy")
    Group {
      rows.forEachIndexed { i, (prop, v) ->
        if (i > 0) GroupDivider(16.dp)
        ListRow(
          settingLabel(prop),
          subtitle = readingText(prop, v) + if (s.isConfirmed(prop.code)) "" else " · last known",
          icon = Icons.Rounded.Bolt,
          iconTint = accent,
          chevron = false,
        )
      }
    }
  }
}

/**
 * "More settings": every other property this model declares and this AC reports, laid out like
 * the official universal panel — BOOL as a switch, ENUM as choices, INT/FLOAT as a stepper within
 * the TSL min/max/step — followed by read-only values and structured reports.
 */
@Composable
fun MoreSettingsSection(s: AcState, controller: Ac, accent: Color) {
  val controls = s.genericControls
  val readings = s.genericReadings
  val structs = s.otherStructs
  if (controls.isEmpty() && readings.isEmpty() && structs.isEmpty()) return
  val on = s.power == true
  Column {
    SectionLabel("More settings")
    Group {
      var row = 0
      controls.forEach { p ->
        if (row++ > 0) GroupDivider(16.dp)
        // Panel rule (1330/1308): with the AC off only a few settings stay usable.
        val enabled = s.supported(p.code) && on && s.pending(p.code) == null
        when (p.dataType) {
          "BOOL" -> BoolRow(p, s, controller, accent, enabled)
          "ENUM" -> EnumRow(p, s, controller, accent, enabled)
          else -> NumberRow(p, s, controller, accent, enabled)
        }
      }
      readings.forEach { p ->
        if (row++ > 0) GroupDivider(16.dp)
        ListRow(settingLabel(p), subtitle = readingText(p, s.value(p.code)) + " · read only", chevron = false)
      }
      structs.forEach { o ->
        val p = s.profile?.properties?.get(o.code) ?: return@forEach
        if (row++ > 0) GroupDivider(16.dp)
        val members = (o.value as? Map<*, *>).orEmpty()
        ListRow(
          settingLabel(p),
          subtitle = members.entries.joinToString("\n") { (k, v) ->
            val f = p.field(k.toString())
            (f?.name ?: k.toString()) + ": " + (f?.display(v) ?: v.toString())
          } + "\nRead only",
          chevron = false,
        )
      }
    }
    if (controls.isNotEmpty() && !on)
      Text("Turn the AC on to change these.", style = Type.caption, color = Coolhome.colors.inkSoft, modifier = Modifier.padding(start = 8.dp, top = 6.dp))
  }
}

@Composable
private fun BoolRow(p: ModelProfile.Property, s: AcState, controller: Ac, accent: Color, enabled: Boolean) {
  val v = (s.value(p.code) ?: s.shown(p.code)) == true
  ListRow(
    settingLabel(p),
    subtitle = if (s.pending(p.code) != null) "Waiting for the AC…" else null,
    icon = Icons.Rounded.Tune,
    iconTint = accent,
    chevron = false,
    trailing = { CoolSwitch(v, { controller.send(p.code, it) }, accent, enabled) },
  )
}

@Composable
private fun EnumRow(p: ModelProfile.Property, s: AcState, controller: Ac, accent: Color, enabled: Boolean) {
  val selected = (s.value(p.code) ?: s.shown(p.code))?.toString()
  val pending = s.pending(p.code)?.desiredValue?.toString()
  Column(Modifier.padding(vertical = 12.dp)) {
    Text(settingLabel(p), style = Type.bodyStrong, color = Coolhome.colors.ink, modifier = Modifier.padding(horizontal = 16.dp))
    Spacer(Modifier.height(10.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      p.enums.forEach { (k, name) ->
        Chip(name, selected = selected == k && s.isConfirmed(p.code), pending = pending == k, enabled = enabled) { controller.send(p.code, k) }
      }
    }
  }
}

@Composable
private fun NumberRow(p: ModelProfile.Property, s: AcState, controller: Ac, accent: Color, enabled: Boolean) {
  val current = ((s.value(p.code) ?: s.shown(p.code)) as? Number)?.toDouble()
  val pending = (s.pending(p.code)?.desiredValue as? Number)?.toDouble()
  val min = p.minimum ?: return
  val max = p.maximum ?: return
  val step = p.step ?: if (p.dataType == "INT") 1.0 else 0.1
  val shown = pending ?: current
  // Universal panel subStep/addStep: one step, clamped to min..max.
  fun next(delta: Double): Double? {
    val base = shown ?: return null
    val n = (Math.round((base + delta - min) / step) * step + min).coerceIn(min, max)
    return if (Math.abs(n - base) < 1e-9) null else n
  }
  ListRow(
    settingLabel(p),
    subtitle = (shown?.let { readingText(p, it) } ?: "—") + " · ${num(min)}–${num(max)}${unitSuffix(p)}",
    icon = Icons.Rounded.Tune,
    iconTint = accent,
    chevron = false,
    trailing = {
      StepIcon(Icons.Rounded.Remove, "Decrease", enabled && next(-step) != null) { next(-step)?.let { controller.send(p.code, it) } }
      Spacer(Modifier.width(8.dp))
      StepIcon(Icons.Rounded.Add, "Increase", enabled && next(step) != null) { next(step)?.let { controller.send(p.code, it) } }
    },
  )
}

@Composable
private fun StepIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
  Icon(
    icon,
    description,
    tint = Coolhome.colors.ink,
    modifier =
      Modifier.size(36.dp)
        .clip(Radii.pill)
        .background(Coolhome.colors.sunken)
        .pressable(enabled = enabled, role = Role.Button, onClick = onClick)
        .alpha(if (enabled) 1f else 0.4f)
        .padding(8.dp),
  )
}

@Composable
private fun Chip(text: String, selected: Boolean, pending: Boolean, enabled: Boolean, accent: Color = Coolhome.colors.brand, onClick: () -> Unit) {
  Row(
    Modifier.height(36.dp)
      .clip(Radii.pill)
      .background(if (selected) accent else Coolhome.colors.sunken)
      .pressable(enabled = enabled && !selected, role = Role.RadioButton, onClick = onClick)
      .alpha(if (enabled || selected) 1f else 0.5f)
      .padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (pending) {
      CircularProgressIndicator(Modifier.size(14.dp), color = accent, strokeWidth = 2.dp)
      Spacer(Modifier.width(8.dp))
    }
    Text(text, style = Type.captionStrong, color = if (selected) Color.White else Coolhome.colors.ink)
  }
}

private fun settingLabel(p: ModelProfile.Property): String =
  when (p.code) {
    "load_power_consumption" -> "Power consumption"
    "running_time" -> "Running time"
    else -> RoutinesStore.settingName(p.code, p.name)
  }

private fun unitSuffix(p: ModelProfile.Property): String =
  p.unit.takeIf { it.isNotBlank() && it != "null" }?.let { " $it" } ?: ""

private fun readingText(p: ModelProfile.Property, v: Any?): String =
  when {
    v == null -> "—"
    v is Boolean -> if (v) "On" else "Off"
    p.enums.isNotEmpty() -> p.enums[v.toString()] ?: v.toString()
    v is Number -> num(v.toDouble()) + unitSuffix(p)
    else -> v.toString()
  }

/** Up to two decimals, trailing zeros dropped (12.34 kWh, 0.5 h, 3). */
private fun num(d: Double): String =
  java.math.BigDecimal(d).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

private fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
