package net.coolhome.companion.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onDismiss: () -> Unit, title: String? = null, subtitle: String? = null, dismissible: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
  val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { dismissible })
  ModalBottomSheet(
    onDismissRequest = { if (dismissible) onDismiss() },
    sheetState = state,
    shape = Radii.sheet,
    containerColor = Coolhome.colors.page,
    dragHandle = {
      Box(Modifier.padding(top = 10.dp, bottom = 6.dp).width(38.dp).height(5.dp).clip(Radii.pill).background(Coolhome.colors.inkFaint.copy(alpha = 0.4f)))
    },
  ) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
      if (title != null) {
        Spacer(Modifier.height(6.dp))
        Text(title, style = Type.title, color = Coolhome.colors.ink)
      }
      if (subtitle != null) {
        Spacer(Modifier.height(6.dp))
        Text(subtitle, style = Type.body, color = Coolhome.colors.inkSoft)
      }
      if (title != null || subtitle != null) Spacer(Modifier.height(20.dp))
      content()
    }
  }
}

/** Confirmation for actions that change the AC or cloud routines. */
@Composable
fun ConfirmSheet(
  title: String,
  body: String,
  confirm: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  destructive: Boolean = false,
  busy: Boolean = false,
  details: (@Composable ColumnScope.() -> Unit)? = null,
) {
  Sheet(onDismiss = onDismiss, title = title, subtitle = body, dismissible = !busy) {
    if (details != null) {
      details()
      Spacer(Modifier.height(20.dp))
    }
    PrimaryButton(confirm, onConfirm, color = if (destructive) Coolhome.colors.danger else Coolhome.colors.brand, busy = busy)
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
}

@Composable
fun MessageSheet(title: String, body: String, onDismiss: () -> Unit) {
  Sheet(onDismiss = onDismiss, title = title, subtitle = body) {
    PrimaryButton("OK", onDismiss)
  }
}

@Composable
fun Spinner(modifier: Modifier = Modifier) =
  Box(modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
    androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp), color = Coolhome.colors.brand, strokeWidth = 2.5.dp)
  }
