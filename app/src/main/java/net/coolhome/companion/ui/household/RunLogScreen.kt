package net.coolhome.companion.ui.household

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.TouchApp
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.RunLog
import net.coolhome.companion.data.RunStep
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.Pill
import net.coolhome.companion.ui.components.RoundIconButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/** Scene and automation run history from Coolhome, as the official log pages show it. */
@Composable
fun RunLogScreen(onBack: () -> Unit, initialAutomations: Boolean = false) {
  val scope = rememberCoroutineScope()
  var automations by remember { mutableStateOf(initialAutomations) }
  var logs by remember { mutableStateOf<List<RunLog>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var more by remember { mutableStateOf(false) }
  var loadingMore by remember { mutableStateOf(false) }
  var open by remember { mutableStateOf<RunLog?>(null) }
  var clear by remember { mutableStateOf(false) }

  suspend fun load(last: Long) = if (automations) HouseholdStore.automationLogs(last) else HouseholdStore.sceneLogs(last)

  LaunchedEffect(automations, reload) {
    logs = null
    error = null
    load(0).onSuccess { logs = it; more = it.isNotEmpty() && (automations || it.size >= 10) }.onFailure { error = it.message }
  }

  SubScreen("Run history", onBack, trailing = {
    if (!logs.isNullOrEmpty()) RoundIconButton(Icons.Rounded.DeleteSweep, "Clear history", { clear = true })
  }) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      listOf(false to "Scenes", true to "Automations").forEach { (auto, label) ->
        val selected = auto == automations
        Row(
          Modifier.clip(Radii.pill)
            .background(if (selected) Coolhome.colors.ink else Coolhome.colors.surface)
            .pressable(role = Role.Tab) { automations = auto }
            .padding(horizontal = 16.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) { Text(label, style = Type.captionStrong, color = if (selected) Coolhome.colors.page else Coolhome.colors.ink) }
      }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 40.dp)) {
      val list = logs
      when {
        list == null -> LoadingBox(error) { reload++ }
        list.isEmpty() -> EmptyState(Icons.Rounded.History, "No runs yet", if (automations) "Automations that run will show here." else "Scenes you run will show here.")
        else -> {
          Group {
            list.forEachIndexed { i, log ->
              if (i > 0) GroupDivider()
              ListRow(
                log.name,
                subtitle = formatTime(log.timeMs).ifEmpty { null },
                icon = if (automations) Icons.Rounded.Bolt else Icons.Rounded.TouchApp,
                onClick = { open = log },
                trailing = { ResultPill(log.result) },
              )
            }
          }
          if (more) {
            Spacer(Modifier.height(12.dp))
            SecondaryButton(
              if (loadingMore) "Loading…" else "Load more",
              {
                loadingMore = true
                scope.launch {
                  load(list.last().id).onSuccess { next ->
                    val fresh = next.filter { n -> list.none { it.id == n.id } }
                    logs = list + fresh
                    more = fresh.isNotEmpty() && (automations || next.size >= 10)
                  }
                  loadingMore = false
                }
              },
              enabled = !loadingMore,
            )
          }
        }
      }
    }
  }

  open?.let { RunLogSheet(it, automations) { open = null } }
  if (clear)
    ActionSheet(
      if (automations) "Clear automation history?" else "Clear scene history?",
      "Every entry is deleted from your Coolhome account. Your scenes and automations aren't changed.",
      "Clear history",
      destructive = true,
      action = { if (automations) HouseholdStore.clearAutomationLogs() else HouseholdStore.clearSceneLogs() },
      onDismiss = { clear = false; reload++ },
    )
}

@Composable
private fun ResultPill(result: Boolean?) =
  when (result) {
    true -> Pill("Succeeded", Coolhome.colors.good)
    false -> Pill("Failed", Coolhome.colors.danger)
    null -> Pill("Partly", Coolhome.colors.warn)
  }

@Composable
private fun RunLogSheet(log: RunLog, automation: Boolean, onDismiss: () -> Unit) {
  var steps by remember { mutableStateOf<List<RunStep>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  LaunchedEffect(reload) {
    error = null
    (if (automation) HouseholdStore.automationLogDetail(log) else HouseholdStore.sceneLogDetail(log)).onSuccess { steps = it }.onFailure { error = it.message }
  }
  Sheet(onDismiss = onDismiss, title = log.name, subtitle = formatTime(log.timeMs).ifEmpty { null }) {
    val s = steps
    when {
      s == null -> LoadingBox(error) { reload++ }
      s.isEmpty() -> Text("No details recorded for this run.", style = Type.body, color = Coolhome.colors.inkSoft)
      else ->
        Group {
          s.forEachIndexed { i, step ->
            if (i > 0) GroupDivider(inset = 16.dp)
            ListRow(step.name, subtitle = step.detail, chevron = false, trailing = { ResultPill(step.ok) })
          }
        }
    }
    Spacer(Modifier.height(16.dp))
    SecondaryButton("Close", onDismiss)
  }
}
