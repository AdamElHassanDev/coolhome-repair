package net.coolhome.companion.ui.household

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.RoundIconButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/** A pushed screen with a back button and a title, like the routine editors. */
@Composable
internal fun SubScreen(
  title: String,
  onBack: () -> Unit,
  trailing: (@Composable () -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  androidx.activity.compose.BackHandler(onBack = onBack)
  Column(Modifier.fillMaxSize().background(Coolhome.colors.page).statusBarsPadding()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onBack)
      Text(title, style = Type.headline, color = Coolhome.colors.ink, modifier = Modifier.weight(1f).padding(horizontal = 14.dp))
      trailing?.invoke()
    }
    content()
  }
}

/** Banner colour and text for a finished write. */
@Composable
internal fun ResultBanner(result: AppGraph.ChangeResult, modifier: Modifier = Modifier) {
  val (text, color) =
    when (result) {
      is AppGraph.ChangeResult.Done -> result.message to Coolhome.colors.good
      is AppGraph.ChangeResult.Unconfirmed -> result.message to Coolhome.colors.warn
      is AppGraph.ChangeResult.Failed -> result.message to Coolhome.colors.danger
    }
  Banner(text, color, modifier)
}

@Composable
internal fun NameField(
  value: TextFieldValue,
  onValue: (TextFieldValue) -> Unit,
  max: Int,
  placeholder: String,
  error: String?,
  enabled: Boolean,
  onDone: () -> Unit,
  modifier: Modifier = Modifier,
) {
  OutlinedTextField(
    value,
    { if (it.text.codePointCount(0, it.text.length) <= max) onValue(it) },
    singleLine = true,
    enabled = enabled,
    shape = Radii.control,
    textStyle = Type.headline,
    placeholder = { Text(placeholder, style = Type.headline, color = Coolhome.colors.inkFaint) },
    isError = error != null,
    supportingText = {
      Text(error ?: "${value.text.trim().length}/$max", style = Type.caption, color = if (error != null) Coolhome.colors.danger else Coolhome.colors.inkFaint)
    },
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { onDone() }),
    colors =
      OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Coolhome.colors.brand,
        unfocusedBorderColor = Color.Transparent,
        focusedContainerColor = Coolhome.colors.surface,
        unfocusedContainerColor = Coolhome.colors.surface,
        disabledContainerColor = Coolhome.colors.surface,
        disabledBorderColor = Color.Transparent,
        cursorColor = Coolhome.colors.brand,
      ),
    modifier = modifier.fillMaxWidth(),
  )
}

/**
 * Asks for a name and runs [action] once. Done closes the sheet; Unconfirmed is shown until OK;
 * Failed stays open with the reason.
 */
@Composable
internal fun NameSheet(
  title: String,
  subtitle: String?,
  initial: String,
  max: Int,
  confirm: String,
  placeholder: String,
  action: suspend (String) -> AppGraph.ChangeResult,
  onDismiss: () -> Unit,
  onDone: (AppGraph.ChangeResult) -> Unit = {},
) {
  var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var unconfirmed by remember { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val focus = remember { FocusRequester() }
  val trimmed = field.text.trim()
  val canSave = !busy && trimmed.isNotEmpty() && trimmed != initial

  fun save() {
    if (!canSave) return
    busy = true
    error = null
    scope.launch {
      when (val r = action(trimmed)) {
        is AppGraph.ChangeResult.Done -> { onDone(r); onDismiss() }
        is AppGraph.ChangeResult.Failed -> error = r.message
        is AppGraph.ChangeResult.Unconfirmed -> { onDone(r); unconfirmed = r.message }
      }
      busy = false
    }
  }

  Sheet(onDismiss = { if (!busy) onDismiss() }, title = title, subtitle = subtitle, dismissible = !busy) {
    val u = unconfirmed
    if (u != null) {
      Banner(u, Coolhome.colors.warn)
      Spacer(Modifier.height(20.dp))
      PrimaryButton("OK", onDismiss)
      return@Sheet
    }
    NameField(field, { field = it; error = null }, max, placeholder, error, !busy, ::save, Modifier.focusRequester(focus))
    Spacer(Modifier.height(16.dp))
    PrimaryButton(confirm, ::save, enabled = canSave || busy, busy = busy)
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
  LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** A confirmation that runs [action] and shows its outcome in place. */
@Composable
internal fun ActionSheet(
  title: String,
  body: String,
  confirm: String,
  destructive: Boolean,
  action: suspend () -> AppGraph.ChangeResult,
  onDismiss: () -> Unit,
  onFinished: (AppGraph.ChangeResult) -> Unit = {},
) {
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  Sheet(onDismiss = { if (!busy) onDismiss() }, title = title, subtitle = body, dismissible = !busy) {
    val r = result
    if (r != null && r !is AppGraph.ChangeResult.Failed) {
      ResultBanner(r)
      Spacer(Modifier.height(20.dp))
      PrimaryButton("OK", onDismiss)
      return@Sheet
    }
    if (r != null) {
      ResultBanner(r)
      Spacer(Modifier.height(16.dp))
    }
    PrimaryButton(
      confirm,
      {
        busy = true
        scope.launch {
          val out = action()
          result = out
          busy = false
          onFinished(out)
        }
      },
      color = if (destructive) Coolhome.colors.danger else Coolhome.colors.brand,
      busy = busy,
    )
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
}

@Composable
internal fun LoadingBox(error: String?, onRetry: () -> Unit) {
  Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
    if (error == null) net.coolhome.companion.ui.components.Spinner()
    else
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(error, style = Type.body, color = Coolhome.colors.inkSoft, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        SecondaryButton("Try again", onRetry)
      }
  }
}

internal fun formatTime(ms: Long?): String =
  if (ms == null) "" else java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ms))
