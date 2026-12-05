package net.coolhome.companion.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Calendar
import net.coolhome.companion.data.Ac
import net.coolhome.companion.data.AcState
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Automation
import net.coolhome.companion.data.Device
import net.coolhome.companion.data.Link
import net.coolhome.companion.data.RoutinesState
import net.coolhome.companion.data.formatTemp
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.LinkBadge
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.ScreenTitle
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.pressable
import net.coolhome.companion.ui.device.modeIcon
import net.coolhome.companion.ui.theme.Climates
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onDevice: (Device) -> Unit, onRoutines: () -> Unit, onScene: (String) -> Unit, onAdd: () -> Unit = {}) {
  val devices by AppGraph.devices.collectAsStateWithLifecycle()
  val routinesStore = AppGraph.routines
  val routines = routinesStore?.state?.collectAsStateWithLifecycle()?.value ?: RoutinesState()
  val favs by net.coolhome.companion.data.HouseholdStore.favourites.collectAsStateWithLifecycle()
  var homeFid by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
  LaunchedEffect(devices.updatedAtMs) {
    runCatching { net.coolhome.companion.data.HouseholdStore.refreshFavourites() }
    net.coolhome.companion.data.HouseholdStore.homes().onSuccess { i -> homeFid = i.currentFid ?: i.homes.firstOrNull()?.fid }
  }
  // Favourite ACs first, as on the official home page; otherwise the cloud's order.
  val ordered = devices.devices.sortedByDescending { "${it.pk}:${it.dk}" in favs }
  LaunchedEffect(routinesStore) { if (routinesStore != null && routinesStore.state.value.updatedAtMs == 0L) routinesStore.refresh() }

  PullToRefreshBox(
    isRefreshing = devices.refreshing,
    onRefresh = {
      AppGraph.refreshDevices(quiet = false)
      routinesStore?.refresh()
    },
    modifier = Modifier.fillMaxSize().background(Coolhome.colors.page),
  ) {
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 120.dp)) {
      item {
        ScreenTitle(greeting(), trailing = {
          net.coolhome.companion.ui.components.RoundIconButton(androidx.compose.material.icons.Icons.Rounded.Add, "Add an air conditioner", onAdd)
        })
      }
      if (devices.error != null && devices.devices.isEmpty())
        item {
          EmptyState(Icons.Rounded.CloudOff, "Can't reach Coolhome", devices.error ?: "", Modifier.padding(horizontal = 16.dp))
        }
      else if (devices.loaded && devices.devices.isEmpty() && !devices.refreshing)
        item {
          EmptyState(Icons.Rounded.AcUnit, "No air conditioners yet", "Add your AC over Bluetooth, or accept one someone shared with you.", action = {
            net.coolhome.companion.ui.components.PrimaryButton("Add an air conditioner", onAdd)
          })
        }
      else if (!devices.loaded)
        item { Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Coolhome.colors.brand) } }
      if (devices.error != null && devices.devices.isNotEmpty())
        item { Banner("Couldn't refresh the device list. Showing your saved devices.", Coolhome.colors.warn, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
      homeFid?.let { f -> if (devices.devices.isNotEmpty()) item(key = "weather") { net.coolhome.companion.ui.household.WeatherCard(f, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) } }
      if (devices.devices.isNotEmpty()) item(key = "fav-scenes") { net.coolhome.companion.ui.routines.FavouriteScenesRow(onScene) }
      items(ordered, key = { it.id }) { d ->
        val controller = remember(d.id) { AppGraph.controller(d) }
        if (controller != null) DeviceCard(d, controller, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { onDevice(d) }
      }
      val next = nextAutomation(routines.automations)
      val favourites = routines.scenes.filter { it.favourite }.ifEmpty { routines.scenes }.take(3)
      if (devices.devices.isNotEmpty() && (next != null || favourites.isNotEmpty()))
        item {
          Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp)) {
            SectionLabel("Routines")
            Group {
              if (next != null) {
                val (a, sched) = next
                ListRow(
                  a.name,
                  subtitle = "Next at ${sched.time} · ${sched.daysLabel}",
                  icon = Icons.Rounded.Schedule,
                  onClick = onRoutines,
                )
              }
              favourites.forEachIndexed { i, sc ->
                if (i > 0 || next != null) GroupDivider()
                ListRow(sc.name, subtitle = "Tap-to-run scene", icon = Icons.Rounded.TouchApp, onClick = { onScene(sc.id) })
              }
            }
          }
        }
    }
  }
}

private fun greeting(): String {
  val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
  return when (h) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
  }
}

/** The enabled automation whose time comes next today (or the earliest tomorrow). */
fun nextAutomation(list: List<Automation>): Pair<Automation, net.coolhome.companion.data.Schedule>? {
  val now = Calendar.getInstance()
  val minutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
  val candidates =
    list.filter { it.enabled == true }.flatMap { a -> a.schedules.map { a to it } }.mapNotNull { (a, s) ->
      val parts = s.time.split(":")
      val m = (parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
      Triple(a, s, if (m >= minutes) m - minutes else m + 1440 - minutes)
    }
  return candidates.minByOrNull { it.third }?.let { it.first to it.second }
}

@Composable
private fun DeviceCard(d: Device, controller: Ac, modifier: Modifier, onOpen: () -> Unit) {
  val s by controller.state.collectAsStateWithLifecycle()
  val power = s.power ?: (s.shown("switch") as? Boolean)
  val mode = (s.value("mode") ?: s.shown("mode"))?.toString()
  val climate = Climates.forMode(mode, power)
  val glow by animateColorAsState(if (Coolhome.colors.dark) climate.glowDark else climate.glowLight, tween(600), label = "g")
  val confirmed = s.isConfirmed("switch")
  // Both shown in the AC's own unit: room_temp converted like the panel (module 1269).
  val room = s.shownRoom
  val target = s.desiredTarget ?: s.shownTarget
  val curves by net.coolhome.companion.data.AppGraph.sleepCurves.collectAsStateWithLifecycle()
  val timers by net.coolhome.companion.data.AppGraph.timerCache.collectAsStateWithLifecycle()
  val activity = remember(s, curves, timers) { net.coolhome.companion.ui.device.activityText(s, d.id, curves[d.id]?.firstOrNull { it.enabled }) }
  androidx.compose.runtime.LaunchedEffect(d.id) {
    while (true) {
      net.coolhome.companion.data.AppGraph.loadTimerCache(d)
      if (net.coolhome.companion.data.AppGraph.timerCache.value[d.id]?.any { it.enabled } != true) break
      kotlinx.coroutines.delay(60_000)
    }
  }

  Column(
    modifier
      .fillMaxWidth()
      .shadow(if (Coolhome.colors.dark) 0.dp else 18.dp, Radii.group, ambientColor = Color(0x14000000), spotColor = Color(0x1A000000))
      .clip(Radii.group)
      .background(Brush.linearGradient(listOf(glow, Coolhome.colors.surface)))
      .pressable(haptic = false, onClick = onOpen)
      .padding(20.dp)
  ) {
    Row(verticalAlignment = Alignment.Top) {
      Column(Modifier.weight(1f)) {
        Text(d.name, style = Type.title, color = Coolhome.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val rooms by net.coolhome.companion.data.HouseholdStore.deviceRooms.collectAsStateWithLifecycle()
        rooms[d.id]?.let { Text(it, style = Type.caption, color = Coolhome.colors.inkSoft) }
        Spacer(Modifier.height(6.dp))
        LinkBadge(s.link)
      }
      androidx.compose.runtime.LaunchedEffect(d.id) { net.coolhome.companion.data.AppGraph.loadSleepCurves(d) }
      val confirmPower = net.coolhome.companion.ui.device.rememberPowerToggle(s, controller)
      QuickPower(power, confirmed, s.supported("switch"), s.pending("switch") != null, climate.accent) { confirmPower() }
    }
    Spacer(Modifier.height(26.dp))
    Row(verticalAlignment = Alignment.Bottom) {
      Column(Modifier.weight(1f)) {
        Text("Room", style = Type.caption, color = Coolhome.colors.inkSoft)
        Text(room?.let { formatTemp(it) + "°" } ?: "––", style = Type.numeral.copy(fontSize = androidx.compose.ui.unit.TextUnit(56f, androidx.compose.ui.unit.TextUnitType.Sp), lineHeight = androidx.compose.ui.unit.TextUnit(60f, androidx.compose.ui.unit.TextUnitType.Sp)), color = if (s.room != null) Coolhome.colors.ink else Coolhome.colors.inkFaint)
      }
      Column(horizontalAlignment = Alignment.End) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(modeIcon(if (power == true) mode else null), null, tint = if (power == true) climate.accent else Coolhome.colors.inkFaint, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(statusWord(s, power, mode), style = Type.bodyStrong, color = Coolhome.colors.ink)
        }
        Spacer(Modifier.height(2.dp))
        Text(target?.let { "Set to ${formatTemp(it)}°" } ?: "Target unknown", style = Type.caption, color = Coolhome.colors.inkSoft)
      }
    }
    if (activity != null) {
      Spacer(Modifier.height(10.dp))
      Text(activity, style = Type.caption, color = Coolhome.colors.inkSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    net.coolhome.companion.ui.device.FaultBanner(s, Modifier.padding(top = 12.dp))
  }
}

private fun statusWord(s: AcState, power: Boolean?, mode: String?): String =
  when {
    power == null -> "Unknown"
    power == false -> "Off"
    else -> AcState.friendly("mode", mode ?: "") ?: "On"
  } + if (!s.isConfirmed("switch") && power != null) " (last known)" else ""

@Composable
private fun QuickPower(on: Boolean?, confirmed: Boolean, enabled: Boolean, pending: Boolean, accent: Color, onClick: () -> Unit) {
  val bg by animateColorAsState(if (on == true && confirmed) accent else Coolhome.colors.surfaceRaised, tween(300), label = "qp")
  Box(
    Modifier.size(48.dp)
      .shadow(6.dp, CircleShape, ambientColor = Color(0x22000000), spotColor = Color(0x22000000))
      .clip(CircleShape)
      .background(bg)
      .semantics {
        contentDescription = "Power"
        stateDescription = if (on == true) "On" else if (on == false) "Off" else "Unknown"
      }
      .pressable(enabled = enabled && !pending, role = Role.Switch, onClick = onClick)
      .alpha(if (enabled || pending) 1f else 0.55f),
    contentAlignment = Alignment.Center,
  ) {
    if (pending) CircularProgressIndicator(Modifier.size(20.dp), color = if (on == true) Color.White else accent, strokeWidth = 2.dp)
    else Icon(Icons.Rounded.PowerSettingsNew, null, tint = if (on == true && confirmed) Color.White else Coolhome.colors.ink, modifier = Modifier.size(24.dp))
  }
}
