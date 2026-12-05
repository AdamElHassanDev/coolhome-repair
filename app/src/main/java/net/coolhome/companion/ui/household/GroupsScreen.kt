package net.coolhome.companion.ui.household

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Workspaces
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.QuecHomeClient
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Group
import net.coolhome.companion.data.GroupDetail
import net.coolhome.companion.data.Home
import net.coolhome.companion.data.HomeDevice
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.Room
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type
import net.coolhome.companion.ui.components.Group as Card

/** Device groups in a home (the groupdevice endpoints): control several ACs at once. Groups need home mode. */
@Composable
fun GroupsScreen(home: Home, onBack: () -> Unit) {
  var groups by remember { mutableStateOf<List<Group>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var banner by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  var sheet by remember { mutableStateOf<Any?>(null) }
  LaunchedEffect(reload) {
    error = null
    HouseholdStore.groups(home).onSuccess { groups = it }.onFailure { error = it.message }
  }
  SubScreen("Groups in ${home.name}", onBack) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 40.dp)) {
      banner?.let { ResultBanner(it); Spacer(Modifier.height(12.dp)) }
      val list = groups
      if (list == null) {
        LoadingBox(error) { reload++ }
        return@Column
      }
      if (list.isEmpty())
        EmptyState(Icons.Rounded.Workspaces, "No groups yet", "A group lets Coolhome control several ACs together.") {
          if (home.canManage) PrimaryButton("Create a group", { sheet = "create" })
        }
      else
        Card {
          list.forEachIndexed { i, g ->
            if (i > 0) GroupDivider()
            ListRow(
              g.name,
              subtitle = listOfNotNull(g.count?.let { if (it == 1) "1 AC" else "$it ACs" }, g.roomName, if (g.favourite) "Favourite" else null).joinToString(" · ").ifEmpty { null },
              icon = Icons.Rounded.Workspaces,
              onClick = { sheet = g },
            )
          }
          if (home.canManage) {
            GroupDivider()
            ListRow("Create group", icon = Icons.Rounded.Add, onClick = { sheet = "create" })
          }
        }
      if (!home.canManage) {
        Spacer(Modifier.height(12.dp))
        Text("Ordinary members can use groups but can't create, rename or delete them.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(horizontal = 6.dp))
      }
    }
  }
  when (val s = sheet) {
    "create" -> CreateGroupSheet(home, onDismiss = { sheet = null }) { banner = it; reload++ }
    is Group -> GroupSheet(home, s, onDismiss = { sheet = null }) { banner = it; reload++ }
  }
}

@Composable
private fun CreateGroupSheet(home: Home, onDismiss: () -> Unit, onDone: (AppGraph.ChangeResult) -> Unit) {
  var devices by remember { mutableStateOf<List<HomeDevice>?>(null) }
  var rooms by remember { mutableStateOf<List<Room>>(emptyList()) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var chosen by remember { mutableStateOf(setOf<String>()) }
  var room by remember { mutableStateOf<Room?>(null) }
  var name by remember { mutableStateOf(TextFieldValue("")) }
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  LaunchedEffect(reload) {
    error = null
    rooms = HouseholdStore.rooms(home).getOrDefault(emptyList())
    HouseholdStore.homeDevices(home).onSuccess { devices = it.filter { d -> d.shareCode == null } }.onFailure { error = it.message }
  }
  Sheet(onDismiss = { if (!busy) onDismiss() }, title = "New group", subtitle = "Choose at least two ACs in ${home.name}.", dismissible = !busy) {
    val list = devices
    if (list == null) {
      LoadingBox(error) { reload++ }
      return@Sheet
    }
    if (list.size < 2) {
      Banner("A group needs at least two of your own ACs in this home.", Coolhome.colors.warn)
      Spacer(Modifier.height(16.dp))
      SecondaryButton("Close", onDismiss)
      return@Sheet
    }
    NameField(name, { name = it }, QuecHomeClient.MAX_PLACE_NAME, "Upstairs", null, !busy, {})
    Card {
      list.forEachIndexed { i, d ->
        if (i > 0) GroupDivider(inset = 16.dp)
        val on = d.id in chosen
        ListRow(d.name, subtitle = d.roomName, chevron = false, enabled = !busy, onClick = { chosen = if (on) chosen - d.id else chosen + d.id }, trailing = {
          if (on) Icon(Icons.Rounded.Check, "Chosen", tint = Coolhome.colors.brand)
        })
      }
    }
    if (rooms.isNotEmpty()) {
      Spacer(Modifier.height(12.dp))
      SectionLabel("Room (optional)")
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        FilterChip(room == null, { room = null }, label = { Text("None") })
        rooms.forEach { r -> FilterChip(room?.frid == r.frid, { room = r }, label = { Text(r.name) }) }
      }
    }
    result?.let { Spacer(Modifier.height(12.dp)); ResultBanner(it) }
    Spacer(Modifier.height(16.dp))
    PrimaryButton(
      "Create group",
      {
        busy = true
        scope.launch {
          val r = HouseholdStore.createGroup(home, name.text, room, list.filter { it.id in chosen })
          busy = false
          if (r is AppGraph.ChangeResult.Failed) result = r else { onDone(r); onDismiss() }
        }
      },
      enabled = (chosen.size >= 2 && name.text.isNotBlank()) || busy,
      busy = busy,
    )
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
}

@Composable
private fun GroupSheet(home: Home, group: Group, onDismiss: () -> Unit, onChanged: (AppGraph.ChangeResult) -> Unit) {
  var mode by remember { mutableStateOf<String?>(null) }
  var detail by remember { mutableStateOf<GroupDetail?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  LaunchedEffect(reload) {
    error = null
    HouseholdStore.groupDetail(group).onSuccess { detail = it }.onFailure { error = it.message }
  }
  when (mode) {
    "rename" -> {
      NameSheet("Rename group", null, group.name, QuecHomeClient.MAX_PLACE_NAME, "Save name", "Upstairs", { HouseholdStore.renameGroup(home, group, it) }, onDismiss, onChanged)
      return
    }
    "delete" -> {
      TypedConfirmSheet(
        "Delete ${group.name}?",
        "Coolhome removes the group from the scenes and automations that use it. The ACs themselves stay on your account.",
        group.name,
        "Delete group",
        action = { HouseholdStore.deleteGroup(home, group) },
        onDismiss = onDismiss,
        onDone = onChanged,
      )
      return
    }
    "share" -> {
      ShareGroupSheet(group, onDismiss)
      return
    }
    "leave" -> {
      TypedConfirmSheet(
        "Leave ${group.name}?",
        "You lose access to this shared group. The owner has to share it again before you can use it.",
        group.name,
        "Leave group",
        action = { HouseholdStore.leaveSharedGroup(home, group) },
        onDismiss = onDismiss,
        onDone = onChanged,
      )
      return
    }
  }
  Sheet(onDismiss = onDismiss, title = group.name, subtitle = listOfNotNull(group.roomName?.let { "In $it" }, if (group.shared) "Shared with you" else null).joinToString(" · ").ifEmpty { null }) {
    detail?.let { GroupControl(it) }
    Spacer(Modifier.height(16.dp))
    SectionLabel("ACs in this group")
    val d = detail
    if (d == null) LoadingBox(error) { reload++ }
    else
      Card {
        d.members.forEachIndexed { i, m ->
          if (i > 0) GroupDivider()
          ListRow(m.name, subtitle = when (m.online) { true -> "Online"; false -> "Offline"; null -> null }, icon = Icons.Rounded.AcUnit, chevron = false)
        }
      }
    if (group.shared) {
      Spacer(Modifier.height(16.dp))
      Card {
        ListRow("Leave shared group", icon = Icons.Rounded.Delete, iconTint = Coolhome.colors.danger, titleColor = Coolhome.colors.danger, onClick = { mode = "leave" })
      }
    } else if (home.canManage) {
      Spacer(Modifier.height(16.dp))
      Card {
        ListRow("Share", subtitle = "Let another Coolhome account use this group", icon = Icons.Rounded.Share, onClick = { mode = "share" })
        GroupDivider()
        ListRow("Rename", icon = Icons.Rounded.Edit, onClick = { mode = "rename" })
        GroupDivider()
        ListRow("Delete group", icon = Icons.Rounded.Delete, iconTint = Coolhome.colors.danger, titleColor = Coolhome.colors.danger, onClick = { mode = "delete" })
      }
    }
    Spacer(Modifier.height(16.dp))
    SecondaryButton("Close", onDismiss)
  }
}


/**
 * Group control: the same setting is sent to every AC in the group through each AC's own controller,
 * so every one gets its own model's checks, interlocks and confirmation (a group never bypasses them).
 */
@androidx.compose.runtime.Composable
private fun GroupControl(d: GroupDetail) {
  val devices by net.coolhome.companion.data.AppGraph.devices.collectAsStateWithLifecycle()
  val acs = d.members.mapNotNull { m -> devices.devices.firstOrNull { it.pk == m.pk && it.dk == m.dk } }
    .mapNotNull { dev -> net.coolhome.companion.data.AppGraph.controller(dev)?.let { dev to it } }
  if (acs.isEmpty()) return
  val states = acs.map { (dev, c) -> dev to c.state.collectAsStateWithLifecycle().value }
  androidx.compose.runtime.DisposableEffect(acs.size) {
    acs.forEach { it.second.setActive(true); it.second.refresh() }
    onDispose { }
  }
  SectionLabel("Control all ${acs.size}")
  Card {
    Column(Modifier.padding(16.dp)) {
      val ready = states.count { it.second.controllable }
      Text(
        if (ready == acs.size) "Each AC applies the change with its own rules and confirms it." else "$ready of ${acs.size} ACs connected; the rest are skipped.",
        style = Type.caption, color = Coolhome.colors.inkSoft,
      )
      Spacer(Modifier.height(12.dp))
      fun each(block: (net.coolhome.companion.data.Ac, net.coolhome.companion.data.AcState) -> Unit) =
        acs.zip(states).forEach { (p, st) -> if (st.second.controllable) runCatching { block(p.second, st.second) } }
      net.coolhome.companion.ui.device.Chips(listOf("on" to "Turn all on", "off" to "Turn all off"), "") { v ->
        each { c, st -> if (st.supported("switch")) c.send("switch", v == "on") }
      }
      Spacer(Modifier.height(12.dp))
      Text("Mode", style = Type.captionStrong, color = Coolhome.colors.ink)
      Spacer(Modifier.height(6.dp))
      net.coolhome.companion.ui.device.Chips(listOf("0" to "Auto", "1" to "Cool", "2" to "Heat", "3" to "Dry", "4" to "Fan"), "") { v ->
        each { c, st -> if (st.power == true && st.supported("mode")) c.send("mode", v) }
      }
      Spacer(Modifier.height(12.dp))
      Text("Temperature", style = Type.captionStrong, color = Coolhome.colors.ink)
      Spacer(Modifier.height(6.dp))
      net.coolhome.companion.ui.device.Chips(listOf("down" to "Cooler", "up" to "Warmer"), "") { v ->
        each { c, st -> if (st.power == true && st.supported("temp_set")) { if (v == "up") c.stepUp() else c.stepDown() } }
      }
      Spacer(Modifier.height(12.dp))
      Text("Fan", style = Type.captionStrong, color = Coolhome.colors.ink)
      Spacer(Modifier.height(6.dp))
      net.coolhome.companion.ui.device.Chips(listOf("0" to "Auto", "1" to "Low", "3" to "Medium", "5" to "High"), "") { v ->
        each { c, st -> if (st.power == true && st.supported("fan_speed")) c.send("fan_speed", v) }
      }
      Spacer(Modifier.height(12.dp))
      states.forEach { (dev, st) ->
        val t = st.target?.let { net.coolhome.companion.data.formatTemp(it) + "°" }
        Text("${dev.name}: " + when { !st.controllable -> "not connected"; st.power != true -> "off"; else -> listOfNotNull(net.coolhome.companion.data.AcState.friendly("mode", st.value("mode")?.toString() ?: ""), t).joinToString(" · ") },
          style = Type.caption, color = Coolhome.colors.inkSoft)
      }
    }
  }
}
