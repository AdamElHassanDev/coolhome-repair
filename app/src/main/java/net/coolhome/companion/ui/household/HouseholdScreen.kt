package net.coolhome.companion.ui.household

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Workspaces
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.QrCode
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.coolhome.companion.QuecHomeClient
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Device
import net.coolhome.companion.data.Home
import net.coolhome.companion.data.HomeDevice
import net.coolhome.companion.data.HomesInfo
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.Room
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.Pill
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

/**
 * Rows for the Account screen: homes and rooms, messages (with the unread count), run history and
 * accepting a shared AC. The accept sheet is handled here.
 */
@Composable
fun HouseholdEntries(onHomes: () -> Unit, onMessages: () -> Unit, onHistory: () -> Unit) {
  val unread by HouseholdStore.unread.collectAsStateWithLifecycle()
  var accept by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { HouseholdStore.refreshUnread() }
  Group {
    ListRow(
      "Messages",
      subtitle = "Device alerts, smart routines and system notices",
      icon = Icons.Rounded.Notifications,
      onClick = onMessages,
      trailing = { unread?.total?.takeIf { it > 0 }?.let { Pill(if (it > 99) "99+" else "$it", Coolhome.colors.danger, filled = true) } },
    )
    GroupDivider()
    ListRow("Homes & rooms", subtitle = "Homes, rooms, and which room each AC is in", icon = Icons.Rounded.Home, onClick = onHomes)
    GroupDivider()
    ListRow("Run history", subtitle = "When your scenes and automations ran", icon = Icons.Rounded.History, onClick = onHistory)
    GroupDivider()
    ListRow("Add a shared AC", subtitle = "Scan or enter a share code someone sent you", icon = Icons.Rounded.QrCode, onClick = { accept = true })
  }
  if (accept) AcceptShareSheet { accept = false }
}

@Composable
fun HouseholdScreen(onBack: () -> Unit) {
  val scope = rememberCoroutineScope()
  val devices by AppGraph.devices.collectAsStateWithLifecycle()
  var info by remember { mutableStateOf<HomesInfo?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var selectedFid by remember { mutableStateOf<String?>(null) }
  var rooms by remember { mutableStateOf<List<Room>?>(null) }
  var order by remember { mutableStateOf<List<Room>?>(null) }
  var roomsError by remember { mutableStateOf<String?>(null) }
  var homeDevices by remember { mutableStateOf<List<HomeDevice>>(emptyList()) }
  var roomReload by remember { mutableStateOf(0) }
  var sheet by remember { mutableStateOf<Any?>(null) }
  var savingOrder by remember { mutableStateOf(false) }
  var banner by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  var page by remember { mutableStateOf<Pair<String, Home>?>(null) }

  LaunchedEffect(reload) {
    error = null
    HouseholdStore.homes()
      .onSuccess {
        info = it
        if (selectedFid == null || it.homes.none { h -> h.fid == selectedFid }) selectedFid = it.currentFid ?: it.homes.firstOrNull()?.fid
      }
      .onFailure { error = it.message }
  }
  val home = info?.homes?.firstOrNull { it.fid == selectedFid }
  LaunchedEffect(home?.fid, roomReload) {
    rooms = null
    order = null
    roomsError = null
    val h = home ?: return@LaunchedEffect
    HouseholdStore.rooms(h).onSuccess { rooms = it; order = it }.onFailure { roomsError = it.message }
    homeDevices = HouseholdStore.homeDevices(h).getOrDefault(emptyList())
  }

  fun refreshAll() {
    reload++
    roomReload++
  }

  page?.let { (kind, h) ->
    if (kind == "members") MembersScreen(h, onBack = { page = null; reload++ }) else GroupsScreen(h, onBack = { page = null })
    return
  }

  SubScreen("Homes & rooms", onBack) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 40.dp)) {
      val i = info
      if (i == null) {
        LoadingBox(error) { reload++ }
        return@Column
      }
      banner?.let {
        ResultBanner(it)
        Spacer(Modifier.height(12.dp))
      }
      HomeModeGroup(i.modeEnabled, i.autoSwitch) { banner = it; reload++ }
      Spacer(Modifier.height(24.dp))
      InvitationsGroup { banner = it; reload++ }
      if (i.modeEnabled == false)
        Banner("Home mode is off on this account. Homes and rooms you set here are saved in Coolhome.", Coolhome.colors.warn, Modifier.padding(bottom = 12.dp))
      if (i.homes.isEmpty()) {
        EmptyState(Icons.Rounded.Home, "No homes yet", "Create a home to organise your ACs into rooms.") {
          PrimaryButton("Create a home", { sheet = "addHome" })
        }
      } else {
        SectionLabel("Homes")
        Group {
          i.homes.forEachIndexed { idx, h ->
            if (idx > 0) GroupDivider()
            val current = h.fid == i.currentFid
            ListRow(
              h.name,
              subtitle = listOfNotNull(if (current) "Current home" else null, if (h.fid == selectedFid) "Showing rooms" else "Tap to show rooms").joinToString(" · "),
              icon = Icons.Rounded.Home,
              iconTint = if (h.fid == selectedFid) Coolhome.colors.brand else Coolhome.colors.inkFaint,
              chevron = false,
              onClick = { selectedFid = h.fid },
              trailing = { IconButton({ sheet = h }) { Icon(Icons.Rounded.Edit, "Edit ${h.name}", tint = Coolhome.colors.inkSoft) } },
            )
          }
          GroupDivider()
          ListRow("Add home", icon = Icons.Rounded.Add, onClick = { sheet = "addHome" })
        }
      }
      if (home != null) {
        Spacer(Modifier.height(16.dp))
        WeatherCard(home.fid)
        Spacer(Modifier.height(16.dp))
        Group {
          ListRow("Members", subtitle = "People who share ${home.name}", icon = Icons.Rounded.People, onClick = { page = "members" to home })
          GroupDivider()
          ListRow("Groups", subtitle = "Groups of ACs in this home", icon = Icons.Rounded.Workspaces, onClick = { page = "groups" to home })
        }
        Spacer(Modifier.height(24.dp))
        SectionLabel("Rooms in ${home.name}")
        val list = order
        if (list == null) LoadingBox(roomsError) { roomReload++ }
        else
          Group {
            list.forEachIndexed { idx, room ->
              if (idx > 0) GroupDivider()
              val count = homeDevices.count { it.frid == room.frid }
              ListRow(
                room.name,
                subtitle = if (count == 1) "1 AC" else "$count ACs",
                icon = Icons.Rounded.MeetingRoom,
                chevron = false,
                onClick = { sheet = room },
                trailing = {
                  IconButton({ order = list.toMutableList().apply { add(idx - 1, removeAt(idx)) } }, enabled = idx > 0 && !savingOrder) {
                    Icon(Icons.Rounded.KeyboardArrowUp, "Move ${room.name} up", tint = if (idx > 0) Coolhome.colors.inkSoft else Coolhome.colors.inkFaint)
                  }
                  IconButton({ order = list.toMutableList().apply { add(idx + 1, removeAt(idx)) } }, enabled = idx < list.size - 1 && !savingOrder) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "Move ${room.name} down", tint = if (idx < list.size - 1) Coolhome.colors.inkSoft else Coolhome.colors.inkFaint)
                  }
                },
              )
            }
            if (list.isNotEmpty()) GroupDivider()
            ListRow("Add room", icon = Icons.Rounded.Add, onClick = { sheet = "addRoom" })
          }
        if (list != null && rooms != null && list.map { it.frid } != rooms!!.map { it.frid }) {
          Spacer(Modifier.height(12.dp))
          PrimaryButton(
            "Save room order",
            {
              savingOrder = true
              scope.launch {
                val r = HouseholdStore.sortRooms(home, list)
                banner = r
                savingOrder = false
                roomReload++
              }
            },
            busy = savingOrder,
          )
          Spacer(Modifier.height(8.dp))
          SecondaryButton("Undo", { order = rooms }, enabled = !savingOrder)
        }
      }
      if (devices.devices.isNotEmpty()) {
        Spacer(Modifier.height(24.dp))
        SectionLabel("Your ACs")
        Group {
          devices.devices.forEachIndexed { idx, d ->
            if (idx > 0) GroupDivider()
            val room = homeDevices.firstOrNull { it.id == d.id }?.roomName
            ListRow(
              d.name,
              subtitle = listOfNotNull(room ?: if (home != null) "No room" else null, if (d.shareCode != null) "Shared with you" else null).joinToString(" · ").ifEmpty { null },
              icon = Icons.Rounded.AcUnit,
              onClick = { sheet = d },
            )
          }
        }
      }
    }
  }

  when (val s = sheet) {
    "addHome" ->
      NameSheet("New home", null, "", QuecHomeClient.MAX_PLACE_NAME, "Create home", "My home", { HouseholdStore.addHome(it) }, { sheet = null }) {
        banner = it
        reload++
      }
    "addRoom" ->
      home?.let { h ->
        NameSheet("New room in ${h.name}", null, "", QuecHomeClient.MAX_PLACE_NAME, "Add room", "Bedroom", { HouseholdStore.addRoom(h, it) }, { sheet = null }) {
          banner = it
          roomReload++
        }
      }
    is Home -> HomeSheet(s, info?.currentFid == s.fid, onDismiss = { sheet = null }) { banner = it; refreshAll() }
    is Room -> home?.let { h -> RoomSheet(h, s, onDismiss = { sheet = null }) { banner = it; roomReload++ } }
    is Device -> DeviceManageSheet(s, onDismiss = { sheet = null; roomReload++ }, onRemoved = { sheet = null; roomReload++ })
  }
}

@Composable
private fun HomeSheet(home: Home, current: Boolean, onDismiss: () -> Unit, onChanged: (AppGraph.ChangeResult) -> Unit) {
  var mode by remember { mutableStateOf<String?>(null) }
  when (mode) {
    "location" -> {
      LocationSheet(home, onDismiss, onChanged)
      return
    }
    "remove" -> {
      RemoveHomeSheet(home, onDismiss, onChanged)
      return
    }
    "rename" -> {
      NameSheet("Rename home", null, home.name, QuecHomeClient.MAX_PLACE_NAME, "Save name", "My home", { HouseholdStore.renameHome(home, it) }, onDismiss, onChanged)
      return
    }
    "current" -> {
      ActionSheet(
        "Make ${home.name} your current home?",
        "The current home is the one Coolhome uses for rooms, scenes and automations on this account.",
        "Make current",
        destructive = false,
        action = { HouseholdStore.switchHome(home) },
        onDismiss = onDismiss,
        onFinished = onChanged,
      )
      return
    }
  }
  Sheet(onDismiss = onDismiss, title = home.name, subtitle = listOfNotNull(net.coolhome.companion.data.roleName(home.role).takeIf { home.role != null }, home.location).joinToString(" · ").ifEmpty { null }) {
    Group {
      if (home.canManage) {
        ListRow("Rename", icon = Icons.Rounded.Edit, onClick = { mode = "rename" })
        GroupDivider()
        ListRow("Location", subtitle = home.location ?: if (home.latLon == null) "Not set" else "Set", icon = Icons.Rounded.Place, onClick = { mode = "location" })
      }
      if (!current) {
        if (home.canManage) GroupDivider()
        ListRow("Make current home", icon = Icons.Rounded.Home, onClick = { mode = "current" })
      }
    }
    Spacer(Modifier.height(16.dp))
    Group {
      val owner = home.role == 1
      ListRow(
        if (owner) "Remove home" else "Leave home",
        icon = if (owner) Icons.Rounded.Delete else Icons.AutoMirrored.Rounded.Logout,
        iconTint = Coolhome.colors.danger,
        titleColor = Coolhome.colors.danger,
        onClick = { mode = "remove" },
      )
    }
    Spacer(Modifier.height(16.dp))
    SecondaryButton("Close", onDismiss)
  }
}

@Composable
private fun RoomSheet(home: Home, room: Room, onDismiss: () -> Unit, onChanged: (AppGraph.ChangeResult) -> Unit) {
  var mode by remember { mutableStateOf<String?>(null) }
  when (mode) {
    "rename" -> {
      NameSheet("Rename room", null, room.name, QuecHomeClient.MAX_PLACE_NAME, "Save name", "Bedroom", { HouseholdStore.renameRoom(home, room, it) }, onDismiss, onChanged)
      return
    }
    "delete" -> {
      ActionSheet(
        "Delete ${room.name}?",
        "ACs in this room stay on your account without a room.",
        "Delete room",
        destructive = true,
        action = { HouseholdStore.deleteRoom(home, room) },
        onDismiss = onDismiss,
        onFinished = onChanged,
      )
      return
    }
  }
  Sheet(onDismiss = onDismiss, title = room.name, subtitle = "In ${home.name}") {
    Group {
      ListRow("Rename", icon = Icons.Rounded.Edit, onClick = { mode = "rename" })
      GroupDivider()
      ListRow("Delete room", icon = Icons.Rounded.Delete, iconTint = Coolhome.colors.danger, titleColor = Coolhome.colors.danger, onClick = { mode = "delete" })
    }
    Spacer(Modifier.height(16.dp))
    Text("Move ACs between rooms from the AC list below.", style = Type.caption, color = Coolhome.colors.inkFaint)
    Spacer(Modifier.height(16.dp))
    SecondaryButton("Close", onDismiss)
  }
}
