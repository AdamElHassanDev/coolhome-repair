package net.coolhome.companion.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import net.coolhome.companion.data.AcState
import net.coolhome.companion.data.RoutinesStore
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.Pill
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CapabilitiesSheet(s: AcState, onDismiss: () -> Unit) {
  Sheet(onDismiss, title = "About this AC", subtitle = "Controls appear only when this model declares them and the AC has reported a value for them.") {
    val enabled = s.profile?.properties?.values?.filter { it.controlEnabled }.orEmpty()
    SectionLabel("Available controls")
    if (enabled.isEmpty()) Text("Waiting for the AC to report its controls.", style = Type.caption, color = Coolhome.colors.inkSoft)
    else
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        enabled.forEach { Pill(RoutinesStore.settingName(it.code, it.name), Coolhome.colors.brand) }
      }
    Spacer(Modifier.height(24.dp))
    SectionLabel("Not available on this model")
    Group {
      ListRow("Gear control", subtitle = "This AC doesn't expose a gear or compressor-limit setting.", chevron = false)
      GroupDivider(16.dp)
      ListRow("Energy readings", subtitle = "The AC doesn't report verified watts or kWh, so no usage charts are shown.", chevron = false)
    }
    Spacer(Modifier.height(24.dp))
    Column {
      SectionLabel("Connection")
      Text(s.message.ifBlank { "—" }, style = Type.caption, color = Coolhome.colors.inkSoft)
    }
    Spacer(Modifier.height(16.dp))
  }
}
