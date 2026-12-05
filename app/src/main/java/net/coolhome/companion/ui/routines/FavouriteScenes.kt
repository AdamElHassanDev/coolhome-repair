package net.coolhome.companion.ui.routines

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.RoutineResult
import net.coolhome.companion.data.Scene
import net.coolhome.companion.ui.components.ConfirmSheet
import net.coolhome.companion.ui.components.MessageSheet
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

/**
 * Favourite ("common") scenes of the current home, like the official home page
 * (PhilipschSceneServiceImp.load: selectCommonSceneList page 1, size 10, hidden when empty; a tap
 * runs the scene). Here a tap asks for confirmation, then uses the checked run flow
 * (fresh backup, scene unchanged, only verified settings, one request). [onScene] receives the
 * scene id on a long press, for opening it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FavouriteScenesRow(onScene: (String) -> Unit) {
  val store = AppGraph.routines ?: return
  val state by store.state.collectAsStateWithLifecycle()
  var fid by remember { mutableStateOf<String?>(null) }
  var scenes by remember { mutableStateOf<List<Scene>>(emptyList()) }
  var confirm by remember { mutableStateOf<Scene?>(null) }
  var result by remember { mutableStateOf<RoutineResult?>(null) }
  val scope = rememberCoroutineScope()

  LaunchedEffect(Unit) {
    if (state.backup == null && !state.refreshing) store.refresh()
    fid = HouseholdStore.homes().getOrNull()?.currentFid ?: store.homes().firstOrNull()?.first
  }
  // Reload when the home is known and whenever the routines (favourite flags) change.
  LaunchedEffect(fid, state.updatedAtMs, state.scenes) {
    val f = fid ?: return@LaunchedEffect
    if (state.backup == null) return@LaunchedEffect
    store.commonScenes(f).onSuccess { scenes = it }
  }

  if (scenes.isEmpty()) return
  Column {
    SectionLabel("Favourite scenes", Modifier.padding(start = 6.dp, bottom = 4.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      scenes.forEach { s ->
        val icon = s.data?.optJSONObject("sceneInfo")?.optString("icon")?.takeIf { it.isNotBlank() && it != "null" }
        Row(
          Modifier.widthIn(max = 220.dp)
            .clip(Radii.pill)
            .background(Coolhome.colors.surface)
            .semantics { contentDescription = "Run ${s.name}" }
            .combinedClickable(enabled = state.busyId == null && state.complete, onLongClickLabel = "Open ${s.name}", onLongClick = { onScene(s.id) }) { confirm = s }
            .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(Modifier.size(36.dp).clip(CircleShape).background(Coolhome.colors.sunken), contentAlignment = Alignment.Center) {
            if (icon != null) SceneIconImage(icon, s.name.take(1)) else Text(s.name.take(1), style = Type.captionStrong, color = Coolhome.colors.inkSoft)
          }
          Text(s.name, style = Type.captionStrong, color = Coolhome.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp).padding(start = 10.dp))
        }
      }
    }
  }

  confirm?.let { s ->
    ConfirmSheet(
      "Run ${s.name}?",
      "This sends these settings to your AC now. It's sent once; check the AC afterwards to see what applied.",
      "Run now",
      onConfirm = {
        confirm = null
        scope.launch { result = store.run(s.fid, s.entry) }
      },
      onDismiss = { confirm = null },
      details = { ActionsGroup(s.actions) },
    )
  }
  result?.let { r -> MessageSheet(r.title(), r.detail()) { result = null } }
}
