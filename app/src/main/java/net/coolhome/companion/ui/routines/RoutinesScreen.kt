package net.coolhome.companion.ui.routines

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.coolhome.companion.data.ActionLine
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Automation
import net.coolhome.companion.data.RoutineResult
import net.coolhome.companion.data.RoutinesState
import net.coolhome.companion.data.Scene
import net.coolhome.companion.data.zoneLabel
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.ConfirmSheet
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.MessageSheet
import net.coolhome.companion.ui.components.Pill
import net.coolhome.companion.ui.components.RoundIconButton
import net.coolhome.companion.ui.components.ScreenTitle
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.device.clock
import net.coolhome.companion.ui.device.stamp
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

private sealed interface Pending {
  data class Delete(val a: Automation) : Pending

  data class DeleteScene(val s: Scene) : Pending

  data class Run(val s: Scene) : Pending
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutinesScreen(initialTab: String, onEditAutomation: (String, Boolean) -> Unit, onEditScene: (String?, String?) -> Unit) {
  val store = AppGraph.routines ?: return
  val state by store.state.collectAsStateWithLifecycle()
  var tab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
  var openAutomation by remember { mutableStateOf<Automation?>(null) }
  var openScene by remember { mutableStateOf<Scene?>(null) }
  var picker by remember { mutableStateOf<String?>(null) } // "automation" | "scene"
  var pending by remember { mutableStateOf<Pending?>(null) }
  var result by remember { mutableStateOf<RoutineResult?>(null) }
  var json by remember { mutableStateOf<Pair<String, String>?>(null) }
  val scope = rememberCoroutineScope()
  var history by remember { mutableStateOf<Triple<String?, String, Pair<String, Boolean>>?>(null) } // fid, id, (name, scene)
  var allHistory by remember { mutableStateOf<Boolean?>(null) } // true = automations tab
  allHistory?.let { automations ->
    androidx.activity.compose.BackHandler { allHistory = null }
    net.coolhome.companion.ui.household.RunLogScreen(onBack = { allHistory = null }, initialAutomations = automations)
    return
  }
  LaunchedEffect(Unit) { if (!state.refreshing && (state.fromCache || state.backup == null || System.currentTimeMillis() - state.updatedAtMs > 60_000)) store.refresh() }

  fun go(block: suspend () -> RoutineResult) {
    scope.launch { result = block() }
  }

  PullToRefreshBox(state.refreshing, { store.refresh() }, Modifier.fillMaxSize().background(Coolhome.colors.page)) {
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 120.dp)) {
      item {
        ScreenTitle("Routines") {
          RoundIconButton(Icons.Rounded.Add, if (tab == "scenes") "New scene" else "New automation", { picker = if (tab == "scenes") "scene" else "automation" })
        }
      }
      item { Tabs(tab) { tab = it } }
      item { StatusRow(state) }
      if (tab == "automations") {
        if (state.automations.isEmpty() && state.backup != null)
          item {
            EmptyState(
              Icons.Rounded.Schedule,
              if (state.complete) "No automations yet" else "Couldn't load automations",
              if (state.complete) "Tap + to run your AC at set times or when the room gets too warm." else "Pull down to try again. Nothing was changed.",
            )
          }
        homeGrouped(state, state.automations.map { it.home to it }) { a ->
          AutomationCard(
            a,
            busy = state.busyId == a.id,
            locked = state.busyId != null || !state.complete,
            onToggle = { on -> go { store.automation(a.fid, a.entry, null, if (on) "enable" else "disable") } },
            onOpen = { openAutomation = a },
          )
        }
      } else {
        if (state.scenes.isEmpty() && state.backup != null)
          item {
            EmptyState(
              Icons.Rounded.TouchApp,
              if (state.complete) "No scenes yet" else "Couldn't load scenes",
              if (state.complete) "A scene applies a set of AC settings when you tap it. Create one with the + button." else "Pull down to try again. Nothing was changed.",
            )
          }
        homeGrouped(state, state.scenes.map { it.home to it }) { s ->
          SceneCard(s, busy = state.busyId == s.id, locked = state.busyId != null || !state.complete, onRun = { pending = Pending.Run(s) }, onOpen = { openScene = s })
        }
      }
      if (state.backup == null && state.refreshing) item { Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Coolhome.colors.brand) } }
    }
  }

  openAutomation?.let { a ->
    val live = state.automations.firstOrNull { it.id == a.id && it.fid == a.fid } ?: a
    Sheet({ openAutomation = null }, title = live.name, subtitle = scheduleText(live)) {
      ActionsGroup(live.actions)
      Spacer(Modifier.height(20.dp))
      Group {
        ListRow("Edit", icon = Icons.Rounded.Edit, enabled = live.complete && state.complete, onClick = { openAutomation = null; onEditAutomation(live.id, false) })
        GroupDivider()
        ListRow("Duplicate", icon = Icons.Rounded.ContentCopy, enabled = live.complete && state.complete, onClick = { openAutomation = null; onEditAutomation(live.id, true) })
        GroupDivider()
        ListRow("Save as a scene", subtitle = "Same AC settings, run with a tap", icon = Icons.Rounded.TouchApp, enabled = live.complete && state.complete, onClick = { openAutomation = null; onEditScene(null, live.id) })
        GroupDivider()
        ListRow("History", subtitle = "When it ran and what happened", icon = Icons.Rounded.History, onClick = { openAutomation = null; history = Triple(live.fid, live.id, live.name to false) })
        GroupDivider()
        ListRow("View raw configuration", icon = Icons.Rounded.Code, onClick = { json = live.name to (live.detail?.toString(2) ?: "{}") })
      }
      Spacer(Modifier.height(12.dp))
      Group {
        ListRow("Delete automation", icon = Icons.Rounded.Delete, iconTint = Coolhome.colors.danger, titleColor = Coolhome.colors.danger, chevron = false, enabled = state.complete && state.busyId == null, onClick = { openAutomation = null; pending = Pending.Delete(live) })
      }
      Spacer(Modifier.height(8.dp))
      Text("Runs in the cloud, so your phone doesn't need to be on.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(8.dp))
    }
  }

  openScene?.let { s ->
    Sheet({ openScene = null }, title = s.name, subtitle = "Tap-to-run scene") {
      ActionsGroup(s.actions)
      Spacer(Modifier.height(20.dp))
      Group {
        ListRow("Edit", icon = Icons.Rounded.Edit, enabled = state.complete && s.data != null, onClick = { openScene = null; onEditScene(s.id, null) })
        GroupDivider()
        ListRow("History", subtitle = "When it ran and what happened", icon = Icons.Rounded.History, onClick = { openScene = null; history = Triple(s.fid, s.id, s.name to true) })
        GroupDivider()
        ListRow("View raw configuration", icon = Icons.Rounded.Code, onClick = { json = s.name to (s.data?.toString(2) ?: "{}") })
      }
      Spacer(Modifier.height(12.dp))
      Group {
        ListRow("Delete scene", icon = Icons.Rounded.Delete, iconTint = Coolhome.colors.danger, titleColor = Coolhome.colors.danger, chevron = false, enabled = state.complete && state.busyId == null, onClick = { openScene = null; pending = Pending.DeleteScene(s) })
      }
    }
  }

  history?.let { (fid, id, meta) ->
    RoutineHistorySheet(fid, id, meta.first, meta.second, onDismiss = { history = null }, onAll = { history = null; allHistory = !meta.second })
  }

  picker?.let { kind ->
    val templates = state.automations.filter { it.complete && it.fid != null }
    val scene = kind == "scene"
    Sheet(
      { picker = null },
      title = if (scene) "New scene" else "New automation",
      subtitle =
        if (scene) "Pick the air conditioners and the settings to apply. Nothing runs when you save."
        else "Choose when it runs and what it does to your air conditioners.",
    ) {
      if (!state.complete) Banner("Routines are still loading. Pull down to refresh first.", Coolhome.colors.warn)
      Group {
        ListRow(
          "Start from scratch",
          subtitle = if (scene) "Choose each AC and its settings" else "Set a time or an AC condition, then the settings",
          icon = Icons.Rounded.Add,
          enabled = state.complete,
          onClick = {
            picker = null
            if (scene) onEditScene(null, null) else onEditAutomation("", true)
          },
        )
      }
      if (!scene) {
        Spacer(Modifier.height(10.dp))
        Group {
          ListRow(
            "Change an AC without turning it on",
            subtitle = "Power: Keep same. E.g. at 18:00 set 24°; if it's off it stays off",
            icon = Icons.Rounded.Add,
            enabled = state.complete,
            onClick = {
              picker = null
              NewAutomationTemplate.onlyIfOn = true
              onEditAutomation("", true)
            },
          )
        }
      }
      if (state.complete && templates.isNotEmpty()) {
        Spacer(Modifier.height(20.dp))
        SectionLabel(if (scene) "Or copy the settings of an automation" else "Or duplicate an automation")
        Group {
          templates.forEachIndexed { i, a ->
            if (i > 0) GroupDivider()
            ListRow(a.name, subtitle = summary(a.actions), icon = Icons.Rounded.ContentCopy, onClick = {
              picker = null
              if (scene) onEditScene(null, a.id) else onEditAutomation(a.id, true)
            })
          }
        }
      }
    }
  }

  when (val p = pending) {
    is Pending.Delete ->
      ConfirmSheet(
        "Delete ${p.a.name}?",
        "It will stop running. This can't be undone, but a backup is saved first.",
        "Delete",
        onConfirm = { pending = null; go { store.automation(p.a.fid, p.a.entry, null, "delete") } },
        onDismiss = { pending = null },
        destructive = true,
      )
    is Pending.DeleteScene ->
      ConfirmSheet(
        "Delete ${p.s.name}?",
        "Automations that use this scene may stop working. A backup is saved first.",
        "Delete",
        onConfirm = { pending = null; go { store.scene(p.s.fid, p.s.entry, null, "delete") } },
        onDismiss = { pending = null },
        destructive = true,
      )
    is Pending.Run ->
      ConfirmSheet(
        "Run ${p.s.name}?",
        "This sends these settings to your AC now. It's sent once; check the AC afterwards to see what applied.",
        "Run now",
        onConfirm = { pending = null; go { store.run(p.s.fid, p.s.entry) } },
        onDismiss = { pending = null },
        details = { ActionsGroup(p.s.actions) },
      )
    null -> {}
  }

  result?.let { r ->
    when (r) {
      is RoutineResult.Done -> MessageSheet(r.title, r.detail) { result = null }
      is RoutineResult.Failed -> MessageSheet(r.title, r.detail) { result = null }
    }
  }
  json?.let { (title, text) ->
    Sheet({ json = null }, title = title) {
      SelectionContainer {
        Text(text, style = Type.caption.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp), color = Coolhome.colors.ink, modifier = Modifier.clip(Radii.control).background(Coolhome.colors.surface).padding(14.dp))
      }
    }
  }
}

private fun <T> androidx.compose.foundation.lazy.LazyListScope.homeGrouped(state: RoutinesState, rows: List<Pair<String, T>>, card: @Composable (T) -> Unit) {
  val groups = rows.groupBy({ it.first }, { it.second })
  groups.forEach { (home, list) ->
    if (state.homes > 1) item { SectionLabel(home, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) }
    items(list) { Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { card(it) } }
  }
}

@Composable
private fun Tabs(tab: String, onTab: (String) -> Unit) {
  Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radii.pill).background(Coolhome.colors.sunken).padding(4.dp)) {
    listOf("automations" to "Automations", "scenes" to "Scenes").forEach { (k, label) ->
      val sel = k == tab
      val bg by animateColorAsState(if (sel) Coolhome.colors.surfaceRaised else Color.Transparent, tween(220), label = "t")
      Box(
        Modifier.weight(1f).height(40.dp).clip(Radii.pill).background(bg).semantics { selected = sel }.pressable(role = Role.Tab) { onTab(k) },
        contentAlignment = Alignment.Center,
      ) {
        Text(label, style = Type.captionStrong, color = if (sel) Coolhome.colors.ink else Coolhome.colors.inkSoft)
      }
    }
  }
}

@Composable
private fun StatusRow(state: RoutinesState) {
  Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
    when {
      state.error != null -> Banner(state.error + (if (state.backup != null) " Showing the copy from ${stamp(state.updatedAtMs)}." else ""), Coolhome.colors.warn, icon = Icons.Rounded.CloudOff)
      state.backup != null && !state.complete -> Banner("Some routines didn't load. Refresh before making changes.", Coolhome.colors.warn)
      state.refreshing && state.backup != null -> Text("Checking for changes…", style = Type.caption, color = Coolhome.colors.inkFaint)
      state.busyId != null -> Text("Saving a backup, sending the change and checking it…", style = Type.caption, color = Coolhome.colors.inkSoft)
      state.backup != null -> Text("Updated ${stamp(state.updatedAtMs)} · runs in the cloud", style = Type.caption, color = Coolhome.colors.inkFaint)
    }
  }
}

@Composable
private fun AutomationCard(a: Automation, busy: Boolean, locked: Boolean, onToggle: (Boolean) -> Unit, onOpen: () -> Unit) {
  val on = a.enabled == true
  val sched = a.schedules.firstOrNull()
  Column(
    Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).pressable(haptic = false, onClick = onOpen).padding(start = 20.dp, end = 14.dp, top = 16.dp, bottom = 18.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(sched?.time ?: "Trigger", style = Type.numeralSmall, color = if (on) Coolhome.colors.ink else Coolhome.colors.inkFaint)
        Text(
          listOfNotNull(sched?.daysLabel, a.name).joinToString("  ·  "),
          style = Type.captionStrong,
          color = Coolhome.colors.inkSoft,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Box(Modifier.size(width = 60.dp, height = 48.dp), contentAlignment = Alignment.Center) {
        when {
          busy -> CircularProgressIndicator(Modifier.size(22.dp), color = Coolhome.colors.brand, strokeWidth = 2.5.dp)
          a.enabled == null -> Pill("Unknown", Coolhome.colors.inkFaint)
          else -> CoolSwitch(on, { onToggle(it) }, enabled = !locked && a.complete)
        }
      }
    }
    if (a.actions.isNotEmpty()) {
      Spacer(Modifier.height(12.dp))
      SettingsChips(a.actions, dim = !on)
    }
    if (!a.complete) {
      Spacer(Modifier.height(10.dp))
      Text("Details didn't load. Refresh to make changes.", style = Type.caption, color = Coolhome.colors.warn)
    }
  }
}

@Composable
private fun SceneCard(s: Scene, busy: Boolean, locked: Boolean, onRun: () -> Unit, onOpen: () -> Unit) {
  Column(Modifier.fillMaxWidth().clip(Radii.group).background(Coolhome.colors.surface).pressable(haptic = false, onClick = onOpen).padding(start = 20.dp, end = 14.dp, top = 16.dp, bottom = 18.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(s.name, style = Type.headline, color = Coolhome.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
          if (s.favourite) {
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.Star, "Favourite", tint = Coolhome.colors.warn, modifier = Modifier.size(16.dp))
          }
        }
        Text("Tap-to-run", style = Type.caption, color = Coolhome.colors.inkSoft)
      }
      Row(
        Modifier.height(44.dp).clip(Radii.pill).background(Coolhome.colors.brand).pressable(enabled = !locked && s.data != null, onClick = onRun).alpha(if (!locked && s.data != null) 1f else 0.4f).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
        else Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text("Run", style = Type.captionStrong, color = Color.White)
      }
    }
    if (s.actions.isNotEmpty()) {
      Spacer(Modifier.height(12.dp))
      SettingsChips(s.actions, dim = false)
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsChips(actions: List<ActionLine>, dim: Boolean) {
  FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.alpha(if (dim) 0.55f else 1f)) {
    meaningful(actions).take(6).forEach { (k, v) ->
      Box(Modifier.clip(Radii.pill).background(Coolhome.colors.sunken).padding(horizontal = 10.dp, vertical = 5.dp)) {
        Text(chipText(k, v), style = Type.micro, color = Coolhome.colors.inkSoft)
      }
    }
  }
}

private val ORDER = listOf("Power", "Mode", "Temperature", "Fan")
private val TOGGLES = setOf("Turbo", "Quiet", "Eco", "Sleep", "Display light")

/** What a routine actually does, in reading order; "Turbo Off"-style no-ops are left out. */
fun meaningful(actions: List<ActionLine>): List<Pair<String, String>> =
  actions
    .flatMap { line -> line.settings.ifEmpty { listOf((line.other ?: "Action") to "") } }
    .filterNot { (k, v) -> k in TOGGLES && v == "Off" }
    .sortedBy { (k, _) -> ORDER.indexOf(k).let { if (it < 0) 99 else it } }

private fun chipText(k: String, v: String) =
  when (k) {
    "Power" -> when (v) { "On" -> "Turn on"; "Keep same" -> "Keep power"; else -> "Turn off" }
    "Temperature", "Mode" -> v
    "Fan" -> "$v fan"
    "" -> v
    else -> if (v.isEmpty()) k else if (v == "On") k else "$k $v"
  }

@Composable
fun ActionsGroup(actions: List<ActionLine>) {
  actions.forEach { line ->
    SectionLabel(line.device)
    Group {
      if (line.settings.isEmpty()) ListRow(line.other ?: "Action", chevron = false)
      line.settings.sortedBy { (k, _) -> ORDER.indexOf(k).let { if (it < 0) 99 else it } }.forEachIndexed { i, (k, v) ->
        if (i > 0) GroupDivider(16.dp)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp)) {
          Text(k, style = Type.body, color = Coolhome.colors.inkSoft, modifier = Modifier.weight(1f))
          Text(v, style = Type.bodyStrong, color = Coolhome.colors.ink)
        }
      }
    }
    Spacer(Modifier.height(12.dp))
  }
}

fun scheduleText(a: Automation): String {
  val parts = a.schedules.map { "${it.time} · ${it.daysLabel} · ${zoneLabel(it.zone)}" }.toMutableList()
  if (a.otherTriggers > 0) parts += "${a.otherTriggers} device or compound trigger${if (a.otherTriggers > 1) "s" else ""}"
  val status = when (a.enabled) { true -> "On"; false -> "Off"; null -> "Status unknown" }
  return (listOf(status) + parts).joinToString("\n")
}

fun summary(actions: List<ActionLine>): String =
  meaningful(actions).take(4).joinToString(" · ") { chipText(it.first, it.second) }.ifEmpty { "AC settings" }
