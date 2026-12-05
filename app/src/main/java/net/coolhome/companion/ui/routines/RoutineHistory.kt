package net.coolhome.companion.ui.routines

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.RunLog
import net.coolhome.companion.data.RunStep
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.Pill
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

private fun whenText(ms: Long?): String = ms?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) } ?: "Time unknown"

@Composable
private fun Result(ok: Boolean?) =
  when (ok) {
    true -> Pill("Succeeded", Coolhome.colors.good)
    false -> Pill("Failed", Coolhome.colors.danger)
    null -> Pill("Partly", Coolhome.colors.warn)
  }

/**
 * Recent runs of one automation or scene (read-only). The list comes from the official history
 * endpoints filtered by this routine's id; the steps of a run use the shared run-history reader.
 * [onAll] opens the full history screen.
 */
@Composable
fun RoutineHistorySheet(fid: String?, id: String, name: String, scene: Boolean, onDismiss: () -> Unit, onAll: () -> Unit) {
  val store = AppGraph.routines ?: return
  var runs by remember { mutableStateOf<List<RunLog>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var open by remember { mutableStateOf<RunLog?>(null) }
  LaunchedEffect(id) {
    (if (scene) store.sceneRuns(fid, id) else store.automationRuns(fid, id))
      .onSuccess { runs = it }
      .onFailure { error = "Couldn't load the history. Check your connection and try again." }
  }
  val o = open
  if (o != null) {
    RunStepsSheet(o, scene) { open = null }
    return
  }
  Sheet(onDismiss, title = "History", subtitle = name) {
    val r = runs
    when {
      error != null -> Text(error!!, style = Type.body, color = Coolhome.colors.inkSoft)
      r == null -> CircularProgressIndicator(color = Coolhome.colors.brand)
      r.isEmpty() -> Text(if (scene) "No recent runs of this scene." else "No recent runs of this automation.", style = Type.body, color = Coolhome.colors.inkSoft)
      else ->
        Group {
          r.forEachIndexed { i, log ->
            if (i > 0) GroupDivider()
            ListRow(whenText(log.timeMs), onClick = { open = log }, trailing = { Result(log.result) })
          }
        }
    }
    Spacer(Modifier.height(16.dp))
    Group { ListRow("All history", subtitle = "Every automation and scene in this home", icon = Icons.Rounded.History, onClick = onAll) }
  }
}

@Composable
private fun RunStepsSheet(log: RunLog, scene: Boolean, onDismiss: () -> Unit) {
  var steps by remember { mutableStateOf<List<RunStep>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(log.id) {
    (if (scene) HouseholdStore.sceneLogDetail(log) else HouseholdStore.automationLogDetail(log))
      .onSuccess { steps = it }
      .onFailure { error = "Couldn't load this run. Check your connection and try again." }
  }
  Sheet(onDismiss, title = log.name, subtitle = whenText(log.timeMs)) {
    val s = steps
    when {
      error != null -> Text(error!!, style = Type.body, color = Coolhome.colors.inkSoft)
      s == null -> CircularProgressIndicator(color = Coolhome.colors.brand)
      s.isEmpty() -> Text("No details recorded for this run.", style = Type.body, color = Coolhome.colors.inkSoft)
      else ->
        Group {
          s.forEachIndexed { i, step ->
            if (i > 0) GroupDivider()
            ListRow(step.name, subtitle = step.detail, chevron = false, trailing = { Result(step.ok) })
          }
        }
    }
  }
}
