package net.coolhome.companion.ui.device

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.QuecTimerClient
import net.coolhome.companion.data.AcState
import net.coolhome.companion.data.AcTimer
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Device
import net.coolhome.companion.data.formatTemp
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.ConfirmSheet
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.RoundIconButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.Spinner
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/** The official panel's timers (timed power-on/off), listed and edited on the phone. */
@Composable
fun TimersSheet(device: Device, s: AcState, onDismiss: () -> Unit) {
  val scope = rememberCoroutineScope()
  var timers by remember { mutableStateOf<List<AcTimer>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var note by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
  var editing by remember { mutableStateOf<AcTimer?>(null) }
  var deleting by remember { mutableStateOf<AcTimer?>(null) }
  var busy by remember { mutableStateOf<String?>(null) }

  suspend fun load() {
    AppGraph.timers(device).onSuccess { timers = it; error = null }.onFailure { error = it.message ?: "Couldn't load timers" }
  }
  LaunchedEffect(device.id) { load() }

  fun show(r: AppGraph.ChangeResult) {
    note =
      when (r) {
        is AppGraph.ChangeResult.Done -> r.message to true
        is AppGraph.ChangeResult.Unconfirmed -> r.message to false
        is AppGraph.ChangeResult.Failed -> r.message to false
      }
  }

  Sheet(onDismiss, title = "Timers", subtitle = "Turn ${device.name} on or off at set times. Runs in the Coolhome cloud, so the phone can be off.") {
    note?.let { (text, ok) ->
      Banner(text, if (ok) Coolhome.colors.brand else Coolhome.colors.warn)
      Spacer(Modifier.height(12.dp))
    }
    error?.let {
      Banner(it, Coolhome.colors.danger)
      Spacer(Modifier.height(12.dp))
    }
    val list = timers
    when {
      list == null && error == null -> Spinner(Modifier.padding(24.dp).align(Alignment.CenterHorizontally))
      list.isNullOrEmpty() -> EmptyState(Icons.Rounded.Schedule, "No timers", "Add one to switch the AC on before you get home, or off after you fall asleep.")
      else ->
        Group {
          list.forEachIndexed { i, t ->
            if (i > 0) GroupDivider(16.dp)
            ListRow(
              "${t.timeText} · ${t.repeatText}",
              subtitle = t.actionText(s.displayUnit),
              chevron = false,
              onClick = { editing = t },
              trailing = {
                CoolSwitch(
                  t.enabled,
                  { on ->
                    if (busy == null) {
                      busy = t.ruleId
                      scope.launch {
                        show(AppGraph.setTimerEnabled(device, t, on))
                        load()
                        busy = null
                      }
                    }
                  },
                  enabled = busy == null,
                )
              },
            )
          }
        }
    }
    Spacer(Modifier.height(16.dp))
    PrimaryButton("Add timer", { editing = AcTimer(null, 7 * 60, QuecTimerClient.DAILY, emptySet(), true, true, mode = (s.value("mode") ?: "1").toString()) })
    Spacer(Modifier.height(8.dp))
  }

  editing?.let { t ->
    TimerEditor(
      initial = t,
      others = timers.orEmpty(),
      onDelete = t.ruleId?.let { { deleting = t; editing = null } },
      onDismiss = { editing = null },
      onSave = { draft ->
        scope.launch {
          val unit = s.value("temp_unit")?.toString()
          if (unit == null || s.profile == null) {
            note = "Waiting for the AC to report its settings. Try again once it shows as connected." to false
            return@launch
          }
          busy = "save"
          val r = AppGraph.saveTimer(device, draft, s.profile, unit)
          show(r)
          if (r !is AppGraph.ChangeResult.Failed) editing = null
          load()
          busy = null
        }
      },
      busy = busy == "save",
      unit = s.displayUnit,
    )
  }
  deleting?.let { t ->
    ConfirmSheet(
      "Delete the ${t.timeText} timer?",
      "${t.repeatText} · ${t.actionText(s.displayUnit)}",
      "Delete",
      onConfirm = {
        scope.launch {
          busy = "delete"
          show(AppGraph.deleteTimer(device, t))
          deleting = null
          load()
          busy = null
        }
      },
      onDismiss = { deleting = null },
      destructive = true,
      busy = busy == "delete",
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TimerEditor(initial: AcTimer, others: List<AcTimer>, onDelete: (() -> Unit)?, onDismiss: () -> Unit, onSave: (AcTimer) -> Unit, busy: Boolean, unit: String = "0") {
  // Module 1702: the picker lists tempCList (16–31 by 0.5) or, in °F, tempFList (61–86, 88).
  val choices = if (unit == "1") net.coolhome.companion.PanelBodies.TEMP_F_LIST else net.coolhome.companion.PanelBodies.TEMP_C_LIST
  val clock = rememberTimePickerState(initial.minutes / 60, initial.minutes % 60, is24Hour = true)
  var powerOn by remember { mutableStateOf(initial.powerOn) }
  var repeat by remember { mutableStateOf(initial.repeat) }
  var days by remember { mutableStateOf(initial.days.ifEmpty { setOf(1, 2, 3, 4, 5) }) }
  var mode by remember { mutableStateOf(initial.mode) }
  var temp by remember { mutableStateOf(initial.tempIn(unit).let { t -> choices.minByOrNull { Math.abs(it - t) } ?: t }) }
  fun stepTemp(by: Int) {
    val i = choices.indexOfFirst { it >= temp }.let { if (it < 0) choices.lastIndex else it }
    temp = choices[(i + by).coerceIn(0, choices.lastIndex)]
  }
  var fan by remember { mutableStateOf(initial.fan) }
  var problem by remember { mutableStateOf<String?>(null) }

  Sheet(onDismiss, title = if (initial.ruleId == null) "Add timer" else "Edit timer", dismissible = !busy) {
    TimeInput(clock, colors = TimePickerDefaults.colors(timeSelectorSelectedContainerColor = Coolhome.colors.brand.copy(alpha = 0.15f)))
    SectionLabel("Action")
    Chips(listOf("on" to "Turn on", "off" to "Turn off"), if (powerOn) "on" else "off") { powerOn = it == "on" }
    Spacer(Modifier.height(16.dp))
    SectionLabel("Repeat")
    Chips(listOf(QuecTimerClient.ONCE to "Once", QuecTimerClient.DAILY to "Every day", QuecTimerClient.CUSTOM to "Days"), repeat) { repeat = it }
    if (repeat == QuecTimerClient.CUSTOM) {
      Spacer(Modifier.height(8.dp))
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AcTimer.DAY_NAMES.forEachIndexed { i, name ->
          val d = i + 1
          Chip(name, d in days) { days = if (d in days) days - d else days + d }
        }
      }
    }
    if (powerOn) {
      Spacer(Modifier.height(16.dp))
      SectionLabel("Mode")
      Chips(listOf("0" to "Auto", "1" to "Cool", "2" to "Heat", "3" to "Dry", "4" to "Fan"), mode) { mode = it }
      if (mode != "0" && mode != "4") {
        Spacer(Modifier.height(16.dp))
        SectionLabel("Temperature")
        Row(verticalAlignment = Alignment.CenterVertically) {
          RoundIconButton(Icons.Rounded.Remove, "Cooler", { stepTemp(-1) })
          Text("${formatTemp(temp)}${if (unit == "1") "°F" else "°"}", style = Type.headline, color = Coolhome.colors.ink, modifier = Modifier.padding(horizontal = 24.dp))
          RoundIconButton(Icons.Rounded.Add, "Warmer", { stepTemp(1) })
        }
      } else Text("Auto and Fan always start at ${formatTemp(net.coolhome.companion.PanelBodies.inUnit(25.0, unit))}°.", style = Type.caption, color = Coolhome.colors.inkSoft)
      if (mode != "3") {
        Spacer(Modifier.height(16.dp))
        SectionLabel("Fan")
        Chips(AcTimer.FANS, fan) { fan = it }
      } else Text("Dry runs the fan on low.", style = Type.caption, color = Coolhome.colors.inkSoft)
    }
    problem?.let {
      Spacer(Modifier.height(12.dp))
      Banner(it, Coolhome.colors.danger)
    }
    Spacer(Modifier.height(20.dp))
    PrimaryButton(
      "Save",
      {
        val draft =
          initial.copy(
            minutes = clock.hour * 60 + clock.minute,
            repeat = repeat,
            days = if (repeat == QuecTimerClient.CUSTOM) days else emptySet(),
            powerOn = powerOn,
            mode = mode,
            temp = temp,
            fan = fan,
          )
        problem =
          when {
            repeat == QuecTimerClient.CUSTOM && days.isEmpty() -> "Choose at least one day."
            others.any { draft.clashesWith(it) } -> "There's already a timer at ${draft.timeText}. Choose another time."
            else -> null
          }
        if (problem == null) onSave(draft)
      },
      busy = busy,
    )
    onDelete?.let {
      Spacer(Modifier.height(10.dp))
      SecondaryButton("Delete timer", it, color = Coolhome.colors.danger, enabled = !busy)
    }
    Spacer(Modifier.height(8.dp))
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Chips(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
  FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    options.forEach { (key, label) -> Chip(label, key == selected) { onSelect(key) } }
  }
}

@Composable
internal fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
  Text(
    label,
    style = Type.captionStrong,
    color = if (selected) Color.White else Coolhome.colors.ink,
    modifier =
      Modifier.clip(Radii.pill)
        .background(if (selected) Coolhome.colors.brand else Coolhome.colors.surface)
        .clickable(onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 9.dp),
  )
}
