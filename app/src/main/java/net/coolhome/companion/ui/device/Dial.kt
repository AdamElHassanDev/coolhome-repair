package net.coolhome.companion.ui.device

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import net.coolhome.companion.data.formatTemp
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

private const val START = 135f
private const val SWEEP = 270f
const val MIN_T = 16.0
const val MAX_T = 31.0

/** The dial's set-point grid: 16–31 step 0.5 °C or 61–88 step 1 °F (official panel module 933). */
data class DialRange(val min: Double = MIN_T, val max: Double = MAX_T, val step: Double = 0.5) {
  fun fraction(t: Double) = ((t - min) / (max - min)).toFloat().coerceIn(0f, 1f)

  fun snap(t: Double) = (Math.round(t / step) * step).coerceIn(min, max)
}

/**
 * The thermostat. [value] is what to show (requested or confirmed); [interactive] gates dragging.
 * [onPreview] fires while dragging, [onCommit] once on release.
 */
@Composable
fun Dial(
  value: Double?,
  confirmed: Boolean,
  accent: Color,
  interactive: Boolean,
  caption: String,
  onPreview: (Double?) -> Unit,
  onCommit: (Double) -> Unit,
  modifier: Modifier = Modifier,
  range: DialRange = DialRange(),
  unitSymbol: String = "°",
) {
  val fraction = range::fraction
  val snap = range::snap
  val colors = Coolhome.colors
  val haptics = LocalHapticFeedback.current
  val density = LocalDensity.current
  val anim = remember { Animatable(value?.let(fraction) ?: 0f) }
  var dragging by remember { mutableStateOf(false) }
  val latestValue by rememberUpdatedState(value)
  LaunchedEffect(value, dragging, range) {
    if (!dragging && value != null) anim.animateTo(fraction(value), spring(Spring.DampingRatioLowBouncy, Spring.StiffnessLow))
  }
  var preview by remember { mutableStateOf<Double?>(null) }
  val commit by rememberUpdatedState(onCommit)
  val emitPreview by rememberUpdatedState(onPreview)
  val canDrag by rememberUpdatedState(interactive)

  BoxWithConstraints(
    modifier
      .fillMaxWidth()
      .aspectRatio(1f)
      .semantics {
        contentDescription = "Target temperature" + (value?.let { " ${formatTemp(it)} degrees" } ?: " unavailable")
        if (value != null) progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), range.min.toFloat()..range.max.toFloat(), ((range.max - range.min) / range.step).toInt() - 1)
        if (interactive) setProgress { v -> commit(snap(v.toDouble())); true }
      }
      .pointerInput(range) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          val c = Offset(size.width / 2f, size.height / 2f)
          val radius = size.width / 2f - with(density) { 26.dp.toPx() }
          val reach = with(density) { 44.dp.toPx() }
          val d = hypot(down.position.x - c.x, down.position.y - c.y)
          if (!canDrag || latestValue == null || kotlin.math.abs(d - radius) > reach) return@awaitEachGesture
          down.consume()
          dragging = true
          fun at(p: Offset): Double {
            var deg = Math.toDegrees(atan2((p.y - c.y).toDouble(), (p.x - c.x).toDouble())).toFloat()
            var rel = (deg - START + 720f) % 360f
            if (rel > SWEEP) rel = if (rel > SWEEP + (360f - SWEEP) / 2f) 0f else SWEEP
            return snap(range.min + (rel / SWEEP) * (range.max - range.min))
          }
          var current = at(down.position)
          var last = latestValue
          preview = current
          emitPreview(current)
          if (current != last) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
          last = current
          try {
            while (true) {
              val event = awaitPointerEvent()
              val change = event.changes.firstOrNull { it.id == down.id } ?: break
              if (!change.pressed) break
              if (change.positionChange() != Offset.Zero) change.consume()
              current = at(change.position)
              if (current != last) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                last = current
                preview = current
                emitPreview(current)
              }
            }
          } finally {
            dragging = false
            preview = null
            emitPreview(null)
          }
          commit(current)
        }
      }
  ) {
    val w = maxWidth.value
    val shownValue = preview ?: value
    val f = preview?.let(fraction) ?: anim.value
    Canvas(Modifier.fillMaxSize()) {
      val stroke = 16.dp.toPx()
      val inset = 26.dp.toPx()
      val r = size.minDimension / 2f - inset
      val c = center
      val arcTopLeft = Offset(c.x - r, c.y - r)
      val arcSize = Size(r * 2, r * 2)
      // Ticks
      val ticks = 30
      for (i in 0..ticks) {
        val a = Math.toRadians((START + SWEEP * i / ticks).toDouble())
        val major = i % 5 == 0
        val r1 = r - stroke - 10.dp.toPx()
        val r2 = r1 - (if (major) 9.dp else 5.dp).toPx()
        val on = i.toFloat() / ticks <= f + 0.001f && shownValue != null
        drawLine(
          color = if (on) accent.copy(alpha = 0.55f) else colors.inkFaint.copy(alpha = 0.28f),
          start = Offset(c.x + r1 * cos(a).toFloat(), c.y + r1 * sin(a).toFloat()),
          end = Offset(c.x + r2 * cos(a).toFloat(), c.y + r2 * sin(a).toFloat()),
          strokeWidth = (if (major) 2.dp else 1.5.dp).toPx(),
          cap = StrokeCap.Round,
        )
      }
      // Track
      drawArc(colors.sunken, START, SWEEP, false, arcTopLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
      if (shownValue != null) {
        val sweep = (SWEEP * f).coerceAtLeast(0.5f)
        val brush =
          Brush.sweepGradient(
            0f to accent.copy(alpha = 0.35f),
            (sweep / 360f) to accent,
            1f to accent.copy(alpha = 0.35f),
            center = c,
          )
        rotate(START, c) {
          drawArc(brush, 0f, sweep, false, arcTopLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round), alpha = if (confirmed || preview != null) 1f else 0.45f)
        }
        // Knob
        val a = Math.toRadians((START + SWEEP * f).toDouble())
        val k = Offset(c.x + r * cos(a).toFloat(), c.y + r * sin(a).toFloat())
        drawCircle(Color.Black.copy(alpha = 0.12f), radius = stroke * 0.95f, center = k + Offset(0f, 2.dp.toPx()))
        drawCircle(Color.White, radius = stroke * 0.9f, center = k)
        drawCircle(accent, radius = stroke * 0.38f, center = k, alpha = if (interactive) 1f else 0.4f)
      }
    }
    Column(Modifier.fillMaxSize().padding(bottom = (w * 0.1f).dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
      val number = shownValue?.let(::formatTemp) ?: "––"
      Text(caption, style = Type.captionStrong, color = colors.inkSoft, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 56.dp))
      Row(verticalAlignment = Alignment.Top) {
        Text(
          number,
          style = Type.numeral.copy(fontSize = (w * 0.26f).coerceIn(64f, 100f).sp, lineHeight = (w * 0.28f).coerceIn(68f, 106f).sp),
          color = if (confirmed || preview != null) colors.ink else colors.inkFaint,
        )
        Text(unitSymbol, style = Type.numeral.copy(fontSize = 40.sp, lineHeight = 52.sp), color = if (confirmed || preview != null) colors.ink else colors.inkFaint, modifier = Modifier.padding(top = 10.dp))
      }
    }
  }
}

@Suppress("unused")
private fun Double.roundHalf() = (this * 2).roundToInt() / 2.0
