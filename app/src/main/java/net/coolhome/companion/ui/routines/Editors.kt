package net.coolhome.companion.ui.routines

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.RoundIconButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type
import org.json.JSONObject

/** One editable or retained device property in a routine draft. */
sealed interface PropField {
  val label: String

  data class Choice(
    override val label: String,
    val property: JSONObject,
    val code: String,
    val options: List<Pair<String, String>>,
    val value: MutableState<String>,
    val spec: JSONObject? = null,
  ) : PropField

  data class Number(
    override val label: String,
    val property: JSONObject,
    val code: String,
    val spec: JSONObject,
    val min: BigDecimal,
    val max: BigDecimal,
    val step: BigDecimal,
    val unit: String,
    val value: MutableState<String>,
  ) : PropField

  data class Retained(override val label: String, val text: String) : PropField
}

fun numberField(label: String, property: JSONObject, code: String, spec: JSONObject, current: String, unit: String, clampTemp: Boolean): PropField? {
  val bounds = spec.optJSONObject("specs") ?: return null
  return try {
    var min = BigDecimal(bounds.getString("min"))
    var max = BigDecimal(bounds.getString("max"))
    val step = BigDecimal(bounds.getString("step"))
    if (clampTemp) {
      // Panel range enforced by validation: 16–31 °C (61–88 °F).
      val f = unit == "F"
      min = min.max(BigDecimal(if (f) "61" else "16"))
      max = max.min(BigDecimal(if (f) "88" else "31"))
    }
    PropField.Number(label, property, code, spec, min, max, step, unit, mutableStateOf(current))
  } catch (_: Exception) {
    null
  }
}

/** Steps [raw] by [dir] steps, staying on the min + k·step grid and keeping the original's scale. */
fun stepNumber(f: PropField.Number, dir: Int): String {
  val cur = f.value.value.toBigDecimalOrNull() ?: f.min
  var next = cur.add(f.step.multiply(BigDecimal(dir)))
  if (next < f.min) next = f.min
  if (next > f.max) next = f.max
  val k = next.subtract(f.min).divide(f.step, 0, java.math.RoundingMode.HALF_UP)
  next = f.min.add(f.step.multiply(k))
  val scale = maxOf(f.value.value.substringAfter('.', "").length.takeIf { f.value.value.contains('.') } ?: 0, f.step.stripTrailingZeros().scale().coerceAtLeast(0))
  return next.setScale(scale, java.math.RoundingMode.HALF_UP).toPlainString()
}

@Composable
fun EditorScaffold(
  title: String,
  onBack: () -> Unit,
  primary: String,
  onPrimary: () -> Unit,
  busy: Boolean,
  onAdvanced: (() -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  Box(Modifier.fillMaxSize().background(Coolhome.colors.page)) {
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
      Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
        Text(title, style = Type.headline, color = Coolhome.colors.ink, modifier = Modifier.weight(1f).padding(horizontal = 14.dp))
        if (onAdvanced != null) RoundIconButton(Icons.Rounded.Code, "Edit as JSON", onAdvanced)
      }
      Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), content = content)
      Box(Modifier.fillMaxWidth().background(Coolhome.colors.page).navigationBarsPadding().padding(16.dp)) {
        PrimaryButton(primary, onPrimary, busy = busy)
      }
    }
  }
}

@Composable
fun FieldLabel(text: String) = Text(text, style = Type.captionStrong, color = Coolhome.colors.inkSoft, modifier = Modifier.padding(start = 6.dp, bottom = 8.dp, top = 22.dp))

@Composable
fun NameField(value: String, max: Int, onChange: (String) -> Unit) {
  OutlinedTextField(
    value,
    { if (it.length <= max) onChange(it) },
    singleLine = true,
    shape = Radii.control,
    textStyle = Type.headline,
    supportingText = { Text("${value.length}/$max", style = Type.caption, color = Coolhome.colors.inkFaint) },
    colors =
      OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Coolhome.colors.brand,
        unfocusedBorderColor = Color.Transparent,
        focusedContainerColor = Coolhome.colors.surface,
        unfocusedContainerColor = Coolhome.colors.surface,
        cursorColor = Coolhome.colors.brand,
      ),
    modifier = Modifier.fillMaxWidth(),
  )
}

@Composable
fun ChoiceRow(f: PropField.Choice, enabled: Boolean = true) {
  Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    f.options.forEach { (value, label) ->
      val sel = f.value.value == value
      val bg by animateColorAsState(if (sel) Coolhome.colors.brand else Coolhome.colors.surface, tween(200), label = "c")
      Box(
        Modifier.height(42.dp).clip(Radii.pill).background(bg).semantics { stateDescription = if (sel) "Selected" else "" }.pressable(enabled = enabled, role = Role.RadioButton) { f.value.value = value }.padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(net.coolhome.companion.data.AcState.friendly(f.code, value) ?: label, style = Type.captionStrong, color = if (sel) Color.White else Coolhome.colors.ink)
      }
    }
  }
}

@Composable
fun NumberStepper(f: PropField.Number) {
  Row(Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
    StepCircle(Icons.Rounded.Remove, "Decrease ${f.label}") { f.value.value = stepNumber(f, -1) }
    Text(
      f.value.value + if (f.unit.isNotEmpty()) "°" else "",
      style = Type.numeralSmall,
      color = Coolhome.colors.ink,
      modifier = Modifier.weight(1f),
      textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
    StepCircle(Icons.Rounded.Add, "Increase ${f.label}") { f.value.value = stepNumber(f, 1) }
  }
}

@Composable
private fun StepCircle(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
  Box(Modifier.size(48.dp).clip(CircleShape).background(Coolhome.colors.sunken).semantics { contentDescription = description }.pressable(onClick = onClick), contentAlignment = Alignment.Center) {
    Icon(icon, null, tint = Coolhome.colors.ink)
  }
}

@Composable
fun PropEditors(fields: List<PropField>) {
  fields.forEach { f ->
    when (f) {
      is PropField.Choice -> {
        FieldLabel(f.label)
        ChoiceRow(f)
      }
      is PropField.Number -> {
        FieldLabel(f.label)
        NumberStepper(f)
      }
      is PropField.Retained -> {
        FieldLabel(f.label)
        Text(f.text, style = Type.body, color = Coolhome.colors.inkSoft, modifier = Modifier.padding(start = 6.dp))
      }
    }
  }
}

private val DAY_NAMES = listOf("M", "T", "W", "T", "F", "S", "S")
private val DAY_FULL = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

@Composable
fun DayPicker(days: Set<Int>, onChange: (Set<Int>) -> Unit) {
  Column {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      for (d in 1..7) {
        val sel = d in days
        val bg by animateColorAsState(if (sel) Coolhome.colors.brand else Coolhome.colors.surface, tween(180), label = "d")
        Box(
          Modifier.size(42.dp).clip(CircleShape).background(bg)
            .semantics {
              contentDescription = DAY_FULL[d - 1]
              stateDescription = if (sel) "Selected" else "Not selected"
            }
            .pressable(role = Role.Checkbox) { onChange(if (sel) days - d else days + d) },
          contentAlignment = Alignment.Center,
        ) {
          Text(DAY_NAMES[d - 1], style = Type.captionStrong, color = if (sel) Color.White else Coolhome.colors.ink)
        }
      }
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      listOf("Every day" to (1..7).toSet(), "Weekdays" to (1..5).toSet(), "Weekends" to setOf(6, 7), "Once" to emptySet()).forEach { (label, set) ->
        val sel = days == set
        Box(
          Modifier.clip(Radii.pill).background(if (sel) Coolhome.colors.ink else Coolhome.colors.sunken).pressable { onChange(set) }.padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
          Text(label, style = Type.micro, color = if (sel) Coolhome.colors.page else Coolhome.colors.inkSoft)
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeField(time: String, onChange: (String) -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box(
    Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).semantics { contentDescription = "Time $time" }.pressable(haptic = false) { open = true }.padding(vertical = 16.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(time, style = Type.numeral.copy(fontSize = 56.sp, lineHeight = 60.sp), color = Coolhome.colors.ink)
  }
  if (open) {
    val parts = time.split(":")
    val state = rememberTimePickerState(parts.getOrNull(0)?.toIntOrNull() ?: 8, parts.getOrNull(1)?.toIntOrNull() ?: 0, is24Hour = true)
    Sheet({ open = false }, title = "Time") {
      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        TimePicker(
          state,
          colors =
            TimePickerDefaults.colors(
              clockDialColor = Coolhome.colors.surface,
              selectorColor = Coolhome.colors.brand,
              timeSelectorSelectedContainerColor = Coolhome.colors.brand.copy(alpha = 0.15f),
              timeSelectorSelectedContentColor = Coolhome.colors.brand,
              timeSelectorUnselectedContainerColor = Coolhome.colors.surface,
            ),
        )
      }
      Spacer(Modifier.height(8.dp))
      PrimaryButton("Set time", {
        onChange("%02d:%02d".format(state.hour, state.minute))
        open = false
      })
      Spacer(Modifier.height(10.dp))
      SecondaryButton("Cancel", { open = false })
    }
  }
}

@Composable
fun JsonSheet(initial: String, onDismiss: () -> Unit, onApply: (String) -> String?) {
  var text by remember { mutableStateOf(initial) }
  var error by remember { mutableStateOf<String?>(null) }
  Sheet(onDismiss, title = "Edit as JSON", subtitle = "For advanced changes. Device identities and action types must stay the same; unknown fields are kept.") {
    OutlinedTextField(
      text,
      { text = it },
      textStyle = Type.caption.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp),
      modifier = Modifier.fillMaxWidth().height(360.dp),
      shape = Radii.control,
    )
    if (error != null) {
      Spacer(Modifier.height(10.dp))
      Text(error!!, style = Type.caption, color = Coolhome.colors.danger)
    }
    Spacer(Modifier.height(16.dp))
    PrimaryButton("Review", { error = onApply(text) })
  }
}

@Composable
fun LoadingEditor(title: String, error: String?, onBack: () -> Unit, onRetry: (() -> Unit)? = null) {
  Column(Modifier.fillMaxSize().background(Coolhome.colors.page).statusBarsPadding()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
      Text(title, style = Type.headline, color = Coolhome.colors.ink, modifier = Modifier.padding(horizontal = 14.dp))
    }
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
      if (error == null) CircularProgressIndicator(color = Coolhome.colors.brand)
      else
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Text(error, style = Type.body, color = Coolhome.colors.inkSoft, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
          if (onRetry != null) {
            Spacer(Modifier.height(20.dp))
            SecondaryButton("Try again", onRetry, Modifier.width(200.dp))
          }
        }
    }
  }
}

