package net.coolhome.companion.ui.device

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import net.coolhome.companion.QuecDeviceClient
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/** Rename an AC. The new name is what Coolhome stores, so the Philips app shows it too. */
@Composable
fun RenameSheet(current: String, onRename: suspend (String) -> AppGraph.RenameResult, onDismiss: () -> Unit) {
  var field by remember { mutableStateOf(TextFieldValue(current, TextRange(0, current.length))) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var unconfirmed by remember { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val focus = remember { FocusRequester() }
  val trimmed = field.text.trim()
  val canSave = !busy && trimmed.isNotEmpty() && trimmed != current

  fun save() {
    if (!canSave) return
    busy = true
    error = null
    scope.launch {
      when (val r = onRename(trimmed)) {
        AppGraph.RenameResult.Done -> onDismiss()
        is AppGraph.RenameResult.Failed -> error = r.message
        is AppGraph.RenameResult.Unconfirmed -> unconfirmed = r.message
      }
      busy = false
    }
  }

  Sheet(onDismiss = { if (!busy) onDismiss() }, title = "Rename AC", subtitle = "Shown everywhere this AC appears, including for people you share it with.", dismissible = !busy) {
    val done = unconfirmed
    if (done != null) {
      Banner(done, Coolhome.colors.warn)
      Spacer(Modifier.height(20.dp))
      PrimaryButton("OK", onDismiss)
      return@Sheet
    }
    OutlinedTextField(
      field,
      { if (it.text.codePointCount(0, it.text.length) <= QuecDeviceClient.MAX_NAME) { field = it; error = null } },
      singleLine = true,
      enabled = !busy,
      shape = Radii.control,
      textStyle = Type.headline,
      placeholder = { Text("Living room", style = Type.headline, color = Coolhome.colors.inkFaint) },
      isError = error != null,
      supportingText = {
        Text(error ?: "${trimmed.length}/${QuecDeviceClient.MAX_NAME}", style = Type.caption, color = if (error != null) Coolhome.colors.danger else Coolhome.colors.inkFaint)
      },
      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { save() }),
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
      modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
    Spacer(Modifier.height(16.dp))
    PrimaryButton("Save name", ::save, enabled = canSave || busy, busy = busy)
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
  LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
