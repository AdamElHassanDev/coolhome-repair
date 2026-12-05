package net.coolhome.companion.ui.device

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import net.coolhome.companion.QuecSleepClient
import net.coolhome.companion.data.Ac
import net.coolhome.companion.data.AcState
import net.coolhome.companion.data.AcTimer
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Device
import net.coolhome.companion.data.SleepCurve
import net.coolhome.companion.data.SleepCurveInfo
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.ConfirmSheet
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.Spinner
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/** The official panel's sleep curves: list, turn one on, edit, delete. */
@Composable
fun SleepCurvesSheet(device: Device, s: AcState, ac: Ac, onDismiss: () -> Unit) {
  val scope = rememberCoroutineScope()
  val all by AppGraph.sleepCurves.collectAsState()
  val curves = all[device.id]
  var error by remember { mutableStateOf<String?>(null) }
  var note by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
  var editing by remember { mutableStateOf<SleepCurve?>(null) }
  var opening by remember { mutableStateOf<String?>(null) }
  var deleting by remember { mutableStateOf<SleepCurveInfo?>(null) }
  var switching by remember { mutableStateOf<SleepCurveInfo?>(null) }
  var busy by remember { mutableStateOf(false) }
  val unit = s.displayUnit

  LaunchedEffect(device.id) { AppGraph.loadSleepCurves(device).onFailure { error = it.message ?: "Couldn't load sleep curves" }.onSuccess { error = null } }

  fun show(r: AppGraph.ChangeResult) {
    note = when (r) {
      is AppGraph.ChangeResult.Done -> r.message to true
      is AppGraph.ChangeResult.Unconfirmed -> r.message to false
      is AppGraph.ChangeResult.Failed -> r.message to false
    }
  }

  fun setEnabled(c: SleepCurveInfo, on: Boolean) {
    busy = true
    scope.launch {
      show(AppGraph.setSleepCurveEnabled(device, c, on, ac))
      busy = false
    }
  }

  Sheet(onDismiss, title = "Sleep curves", subtitle = "Let the temperature follow a plan through the night, hour by hour. Coolhome's cloud runs it, so your phone can be off.") {
    note?.let { (t, ok) -> Banner(t, if (ok) Coolhome.colors.brand else Coolhome.colors.warn); Spacer(Modifier.height(12.dp)) }
    error?.let { Banner(it, Coolhome.colors.danger); Spacer(Modifier.height(12.dp)) }
    val sleepOn = (s.value("sleep") ?: s.shown("sleep")) == true
    when {
      curves == null && error == null -> Spinner(Modifier.padding(24.dp).align(Alignment.CenterHorizontally))
      curves.isNullOrEmpty() -> EmptyState(Icons.Rounded.Bedtime, "No sleep curves", "Make one to cool gently as you fall asleep and ease off before you wake.")
      else -> Group {
        curves.forEachIndexed { i, c ->
          if (i > 0) GroupDivider(16.dp)
          ListRow(
            c.name,
            subtitle = "${c.hours} hours" + if (c.enabled) " · Running" else "",
            chevron = false,
            enabled = opening == null,
            onClick = {
              opening = c.id
              scope.launch {
                AppGraph.sleepCurve(device, c, unit)
                  .onSuccess { editing = it }
                  .onFailure { note = (it.message ?: "Couldn't open that curve") to false }
                opening = null
              }
            },
            trailing = {
              CoolSwitch(c.enabled, { on ->
                val other = curves.firstOrNull { it.enabled && it.id != c.id }
                when {
                  on && other == null && sleepOn -> note = "Sleep mode is on. Turn it off first to use a curve." to false
                  on && other != null -> switching = c
                  else -> setEnabled(c, on)
                }
              }, enabled = !busy)
            },
          )
        }
      }
    }
    Spacer(Modifier.height(16.dp))
    if ((curves?.size ?: 0) < QuecSleepClient.MAX_CURVES)
      PrimaryButton("New sleep curve", { editing = SleepCurve.blank("Sleep ${(curves?.size ?: 0) + 1}") }, enabled = curves != null)
    else Text("You have the maximum of ${QuecSleepClient.MAX_CURVES} curves. Delete one to add another.", style = Type.caption, color = Coolhome.colors.inkSoft)
    Spacer(Modifier.height(8.dp))
  }

  switching?.let { c ->
    ConfirmSheet(
      "Turn on ${c.name}?",
      "Turning on this curve turns off the one that's running.",
      "Turn on",
      onConfirm = { switching = null; setEnabled(c, true) },
      onDismiss = { switching = null },
    )
  }
  editing?.let { c ->
    val running = curves?.firstOrNull { it.id == c.id }?.enabled == true
    SleepCurveEditor(
      initial = c,
      locked = running,
      unit = unit,
      busy = busy,
      onDismiss = { editing = null },
      onDelete = c.id?.let { id -> { deleting = curves?.firstOrNull { it.id == id }; editing = null } },
      onSave = save@{ draft ->
        if (s.value("temp_unit") == null || s.profile == null) {
          note = "Waiting for the AC to report its settings. Try again once it shows as connected." to false
          return@save
        }
        busy = true
        scope.launch {
          val dryOn = (s.value("dry") ?: false) == true
          val r = AppGraph.saveSleepCurve(device, draft, s.profile, unit, dryOn)
          show(r)
          if (r !is AppGraph.ChangeResult.Failed) editing = null
          busy = false
        }
      },
    )
  }
  deleting?.let { c ->
    ConfirmSheet(
      "Delete ${c.name}?",
      if (c.enabled) "It's running. Turn it off first." else "This removes the curve from Coolhome.",
      "Delete",
      onConfirm = {
        busy = true
        scope.launch {
          show(AppGraph.deleteSleepCurve(device, c))
          deleting = null
          busy = false
        }
      },
      onDismiss = { deleting = null },
      destructive = true,
      busy = busy,
    )
  }
}

@Composable
private fun SleepCurveEditor(initial: SleepCurve, locked: Boolean, unit: String, busy: Boolean, onDismiss: () -> Unit, onDelete: (() -> Unit)?, onSave: (SleepCurve) -> Unit) {
  val scope = rememberCoroutineScope()
  var c by remember { mutableStateOf(initial) }
  var problem by remember { mutableStateOf<String?>(null) }
  var suggesting by remember { mutableStateOf(false) }

  Sheet(onDismiss, title = if (initial.id == null) "New sleep curve" else initial.name, dismissible = !busy) {
    if (locked) {
      Banner("This curve is running, so it can't be edited. Turn it off to change it.", Coolhome.colors.warn)
      Spacer(Modifier.height(12.dp))
    }
    OutlinedTextField(
      c.name,
      { if (it.length <= 20) c = c.copy(name = it) },
      singleLine = true,
      enabled = !locked && !busy,
      shape = Radii.control,
      textStyle = Type.body,
      label = { Text("Name") },
      supportingText = { Text("${c.name.trim().length}/20", style = Type.caption, color = Coolhome.colors.inkFaint) },
      colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Coolhome.colors.brand,
        unfocusedBorderColor = Color.Transparent,
        focusedContainerColor = Coolhome.colors.surface,
        unfocusedContainerColor = Coolhome.colors.surface,
        disabledContainerColor = Coolhome.colors.surface,
        disabledBorderColor = Color.Transparent,
        cursorColor = Coolhome.colors.brand,
      ),
      modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    SectionLabel("Mode")
    Chips(listOf("1" to "Cool", "2" to "Heat"), c.mode) { if (!locked) c = c.copy(mode = it) }
    Spacer(Modifier.height(16.dp))
    SectionLabel("Length")
    Chips((6..12).map { "$it" to "$it h" }, c.hours.toString()) { if (!locked) c = c.withHours(it.toInt()) }
    Spacer(Modifier.height(16.dp))
    SectionLabel("Temperature by hour", trailing = {
      if (!locked) Text(
        if (suggesting) "Asking…" else "Suggest",
        style = Type.captionStrong,
        color = Coolhome.colors.brand,
        modifier = Modifier.pointerInput(c.mode, c.hours) {
          detectTapGestures {
            if (suggesting) return@detectTapGestures
            suggesting = true
            scope.launch {
              AppGraph.suggestedCurve(c.mode, c.hours, unit)
                .onSuccess { c = c.copy(temps = it) ; problem = null }
                .onFailure { problem = it.message ?: "No suggestion available" }
              suggesting = false
            }
          }
        },
      )
    })
    CurveChart(c.temps, unit, enabled = !locked && !busy, accent = if (c.mode == "2") Color(0xFFE8833A) else Coolhome.colors.brand) { i, t ->
      c = c.copy(temps = c.temps.toMutableList().also { it[i] = t })
    }
    Text("Drag a point up or down. 0 h is when the curve starts.", style = Type.caption, color = Coolhome.colors.inkSoft)
    Spacer(Modifier.height(16.dp))
    SectionLabel("Fan")
    Chips(AcTimer.FANS, c.fan) { if (!locked) c = c.copy(fan = it) }
    Spacer(Modifier.height(16.dp))
    SectionLabel("When it ends")
    Chips(listOf("on" to "Keep running", "off" to "Turn the AC off"), if (c.keepRunning) "on" else "off") { if (!locked) c = c.copy(keepRunning = it == "on") }
    problem?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
    Spacer(Modifier.height(20.dp))
    if (!locked)
      PrimaryButton("Save", {
        problem = if (c.name.isBlank()) "Give the curve a name." else null
        if (problem == null) onSave(c)
      }, busy = busy)
    onDelete?.let {
      Spacer(Modifier.height(10.dp))
      SecondaryButton("Delete curve", it, color = Coolhome.colors.danger, enabled = !busy && !locked)
    }
    Spacer(Modifier.height(8.dp))
  }
}

/**
 * Hour-by-hour chart (16–31 °C, whole degrees) with draggable points, like the panel's (module 1721):
 * the grid stays in °C and, on a °F AC, its labels and points read in °F through the panel's table.
 */
@Composable
private fun CurveChart(temps: List<Int>, unit: String, enabled: Boolean, accent: Color, onChange: (Int, Int) -> Unit) {
  val measurer = rememberTextMeasurer()
  val ink = Coolhome.colors.inkSoft
  val grid = Coolhome.colors.hairline
  val current by rememberUpdatedState(temps)
  val change by rememberUpdatedState(onChange)
  var dragging by remember { mutableStateOf<Int?>(null) }
  val labelStyle = TextStyle(fontSize = 11.sp, color = ink)
  Canvas(
    Modifier.fillMaxWidth().height(220.dp).padding(vertical = 8.dp)
      .pointerInput(enabled, temps.size) {
        if (!enabled) return@pointerInput
        val left = 36.dp.toPx(); val right = 12.dp.toPx(); val top = 20.dp.toPx(); val bottom = 24.dp.toPx()
        fun index(x: Float): Int {
          val w = size.width - left - right
          return (((x - left) / w) * (current.size - 1)).roundToInt().coerceIn(0, current.size - 1)
        }
        fun temp(y: Float): Int {
          val h = size.height - top - bottom
          return (SleepCurve.MAX - ((y - top) / h) * (SleepCurve.MAX - SleepCurve.MIN)).roundToInt().coerceIn(SleepCurve.MIN, SleepCurve.MAX)
        }
        detectDragGestures(
          onDragStart = { o -> dragging = index(o.x).also { change(it, temp(o.y)) } },
          onDragEnd = { dragging = null },
          onDragCancel = { dragging = null },
        ) { pointer, _ -> dragging?.let { change(it, temp(pointer.position.y)) } }
      }
      .pointerInput(enabled, temps.size) {
        if (!enabled) return@pointerInput
        val left = 36.dp.toPx(); val right = 12.dp.toPx(); val top = 20.dp.toPx(); val bottom = 24.dp.toPx()
        detectTapGestures { o ->
          val w = size.width - left - right; val h = size.height - top - bottom
          val i = (((o.x - left) / w) * (current.size - 1)).roundToInt().coerceIn(0, current.size - 1)
          change(i, (SleepCurve.MAX - ((o.y - top) / h) * (SleepCurve.MAX - SleepCurve.MIN)).roundToInt().coerceIn(SleepCurve.MIN, SleepCurve.MAX))
        }
      },
  ) {
    val left = 36.dp.toPx(); val right = 12.dp.toPx(); val top = 20.dp.toPx(); val bottom = 24.dp.toPx()
    val w = size.width - left - right; val h = size.height - top - bottom
    fun x(i: Int) = left + w * i / (temps.size - 1).coerceAtLeast(1)
    fun y(t: Int) = top + h * (SleepCurve.MAX - t) / (SleepCurve.MAX - SleepCurve.MIN).toFloat()
    for (t in listOf(16, 20, 24, 28, 31)) {
      drawLine(grid, Offset(left, y(t)), Offset(size.width - right, y(t)), 1.dp.toPx())
      drawText(measurer, "${SleepCurve.shownIn(t, unit)}°", Offset(0f, y(t) - 8.dp.toPx()), labelStyle)
    }
    temps.indices.forEach { i ->
      if (i % (if (temps.size > 10) 2 else 1) == 0 || i == temps.lastIndex)
        drawText(measurer, "${i}h", Offset(x(i) - 8.dp.toPx(), size.height - bottom + 6.dp.toPx()), labelStyle)
    }
    val path = Path()
    temps.forEachIndexed { i, t -> if (i == 0) path.moveTo(x(i), y(t)) else path.lineTo(x(i), y(t)) }
    drawPath(path, accent, style = Stroke(3.dp.toPx()))
    temps.forEachIndexed { i, t ->
      val r = if (dragging == i) 8.dp.toPx() else 5.dp.toPx()
      drawCircle(accent, r, Offset(x(i), y(t)))
      drawCircle(Color.White, r - 2.dp.toPx(), Offset(x(i), y(t)))
      drawText(measurer, "${SleepCurve.shownIn(t, unit)}", Offset(x(i) - 6.dp.toPx(), y(t) - 20.dp.toPx()), labelStyle.copy(color = accent))
    }
  }
}
