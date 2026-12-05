package net.coolhome.companion.ui.household

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Star
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Device
import net.coolhome.companion.data.Home
import net.coolhome.companion.data.HomeDevice
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.Room
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

/**
 * Everything the official device "settings" page offers outside the panel: sharing (owners),
 * room, offline reminder and removal. [onRemoved] runs after a removal Coolhome accepted, so the
 * caller can leave the device page.
 */
@Composable
fun DeviceManageSheet(device: Device, onDismiss: () -> Unit, onRemoved: () -> Unit) {
  var sheet by remember { mutableStateOf<String?>(null) }
  val owner = device.shareCode == null
  var reminder by remember { mutableStateOf<Boolean?>(null) }
  var reminderBusy by remember { mutableStateOf(false) }
  var reminderResult by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  LaunchedEffect(device.id) { reminder = HouseholdStore.offlineReminder(device).getOrNull() }
  val favourites by HouseholdStore.favourites.collectAsStateWithLifecycle()
  var favBusy by remember { mutableStateOf(false) }
  var manualBusy by remember { mutableStateOf(false) }
  val context = androidx.compose.ui.platform.LocalContext.current
  LaunchedEffect(Unit) { HouseholdStore.refreshFavourites() }

  when (sheet) {
    "share" -> { ShareDeviceSheet(device, onDismiss = { sheet = null }); return }
    "room" -> { RoomPickerSheet(device, onDismiss = { sheet = null }); return }
    "remove" -> {
      RemoveDeviceSheet(device, onDismiss = { sheet = null }, onRemoved = onRemoved)
      return
    }
  }

  Sheet(onDismiss = onDismiss, title = device.name, subtitle = if (owner) "You own this AC." else "Shared with you by another account.") {
    Group {
      if (owner) {
        ListRow("Share", subtitle = "Let another Coolhome account control this AC", icon = Icons.Rounded.Share, onClick = { sheet = "share" })
        GroupDivider()
      }
      ListRow("Room", subtitle = "Choose which room this AC is in", icon = Icons.Rounded.MeetingRoom, onClick = { sheet = "room" })
      GroupDivider()
      ListRow(
        "Offline reminder",
        subtitle =
          when (reminder) {
            null -> "Checking…"
            true -> "You get a notification when the AC goes offline"
            false -> "Get a notification when the AC goes offline"
          },
        icon = Icons.Rounded.NotificationsActive,
        chevron = false,
        trailing = {
          CoolSwitch(
            reminder == true,
            enabled = reminder != null && !reminderBusy,
            onChange = { on ->
              reminderBusy = true
              reminderResult = null
              scope.launch {
                val r = HouseholdStore.setOfflineReminder(device, on)
                reminderResult = r
                if (r is AppGraph.ChangeResult.Done) reminder = on
                else reminder = HouseholdStore.offlineReminder(device).getOrNull() ?: reminder
                reminderBusy = false
              }
            },
          )
        },
      )
    }
    Spacer(Modifier.height(20.dp))
    Group {
      ListRow(
        "Favourite",
        subtitle = "Favourites come first on Home",
        icon = Icons.Rounded.Star,
        chevron = false,
        trailing = {
          CoolSwitch(
            device.id in favourites,
            enabled = !favBusy,
            onChange = { on ->
              favBusy = true
              reminderResult = null
              scope.launch {
                val r = HouseholdStore.setFavourite(device.pk, device.dk, on)
                if (r !is AppGraph.ChangeResult.Done) reminderResult = r
                favBusy = false
              }
            },
          )
        },
      )
      GroupDivider()
      ListRow(
        "Product manual",
        subtitle = if (manualBusy) "Opening…" else "Opens the manual Coolhome has for this model",
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        enabled = !manualBusy,
        onClick = {
          manualBusy = true
          reminderResult = null
          scope.launch {
            HouseholdStore.manualUrl(device.pk)
              .onSuccess { url ->
                if (url == null) reminderResult = AppGraph.ChangeResult.Failed("Coolhome has no manual for this model.")
                else if (!openUrl(context, url)) reminderResult = AppGraph.ChangeResult.Failed("No app is available to open the manual.")
              }
              .onFailure { reminderResult = AppGraph.ChangeResult.Failed(it.message ?: "Couldn't reach Coolhome") }
            manualBusy = false
          }
        },
      )
    }
    reminderResult?.let {
      if (it !is AppGraph.ChangeResult.Done) {
        Spacer(Modifier.height(12.dp))
        ResultBanner(it)
      }
    }
    Spacer(Modifier.height(20.dp))
    Group {
      ListRow(
        if (owner) "Remove device" else "Leave shared device",
        subtitle = if (owner) "Unbind it from your account" else "Stop controlling this AC",
        icon = Icons.Rounded.DeleteForever,
        iconTint = Coolhome.colors.danger,
        titleColor = Coolhome.colors.danger,
        onClick = { sheet = "remove" },
      )
    }
  }
}

/** Removal needs the AC's name typed back, because it can't be undone from this app. */
@Composable
fun RemoveDeviceSheet(device: Device, onDismiss: () -> Unit, onRemoved: () -> Unit) {
  val owner = device.shareCode == null
  var typed by remember { mutableStateOf(TextFieldValue("")) }
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  val matches = typed.text.trim().equals(device.name.trim(), ignoreCase = true)
  Sheet(
    onDismiss = { if (!busy) onDismiss() },
    title = if (owner) "Remove ${device.name}?" else "Leave ${device.name}?",
    subtitle =
      if (owner)
        "This unbinds the AC from your Coolhome account. Everyone you shared it with loses access, and its cloud schedules stop. To use it again it must be paired from scratch over Wi-Fi. This can't be undone."
      else "You'll lose access to this AC. The owner has to share it again before you can control it. This can't be undone.",
    dismissible = !busy,
  ) {
    val r = result
    if (r != null && r !is AppGraph.ChangeResult.Failed) {
      ResultBanner(r)
      Spacer(Modifier.height(20.dp))
      PrimaryButton("OK", { onDismiss(); onRemoved() })
      return@Sheet
    }
    Text("Type the AC's name to confirm: ${device.name}", style = Type.caption, color = Coolhome.colors.inkSoft)
    Spacer(Modifier.height(8.dp))
    NameField(typed, { typed = it }, 64, device.name, null, !busy, {})
    if (r != null) {
      Spacer(Modifier.height(8.dp))
      ResultBanner(r)
    }
    Spacer(Modifier.height(16.dp))
    PrimaryButton(
      if (owner) "Remove permanently" else "Leave permanently",
      {
        if (!matches) return@PrimaryButton
        busy = true
        scope.launch {
          result = HouseholdStore.removeDevice(device)
          busy = false
        }
      },
      color = Coolhome.colors.danger,
      enabled = matches || busy,
      busy = busy,
    )
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
}

/** Picks the room for [device] in the current home. */
@Composable
fun RoomPickerSheet(device: Device, onDismiss: () -> Unit) {
  var home by remember { mutableStateOf<Home?>(null) }
  var rooms by remember { mutableStateOf<List<Room>?>(null) }
  var entry by remember { mutableStateOf<HomeDevice?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf<String?>(null) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  var reload by remember { mutableStateOf(0) }
  val scope = rememberCoroutineScope()
  LaunchedEffect(reload) {
    error = null
    rooms = null
    val info = HouseholdStore.homes().getOrElse { error = it.message; return@LaunchedEffect }
    val h = info.homes.firstOrNull { it.fid == info.currentFid } ?: info.homes.firstOrNull()
    if (h == null) {
      error = "Your account has no homes, so rooms aren't available. Create a home under Account › Homes & rooms."
      return@LaunchedEffect
    }
    home = h
    rooms = HouseholdStore.rooms(h).getOrElse { error = it.message; return@LaunchedEffect }
    entry = HouseholdStore.homeDevices(h).getOrNull()?.firstOrNull { it.id == device.id }
  }
  Sheet(onDismiss = { if (busy == null) onDismiss() }, title = "Room", subtitle = home?.let { "In ${it.name}" }, dismissible = busy == null) {
    val list = rooms
    if (list == null) {
      LoadingBox(error) { reload++ }
      return@Sheet
    }
    if (entry == null) {
      Banner("This AC isn't listed in ${home?.name ?: "this home"}, so it can't be moved here.", Coolhome.colors.warn)
      Spacer(Modifier.height(12.dp))
    }
    if (list.isEmpty()) Text("No rooms yet. Add rooms under Account › Homes & rooms.", style = Type.body, color = Coolhome.colors.inkSoft)
    else
      Group {
        list.forEachIndexed { i, room ->
          if (i > 0) GroupDivider(inset = 16.dp)
          val current = entry?.frid == room.frid
          ListRow(
            room.name,
            chevron = false,
            enabled = entry != null && busy == null,
            onClick = {
              val e = entry ?: return@ListRow
              val h = home ?: return@ListRow
              if (current) return@ListRow
              busy = room.frid
              result = null
              scope.launch {
                val r = HouseholdStore.moveDevice(h, e, room)
                result = r
                if (r !is AppGraph.ChangeResult.Failed) entry = e.copy(frid = room.frid, roomName = room.name)
                busy = null
              }
            },
            trailing = {
              if (busy == room.frid) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), color = Coolhome.colors.brand, strokeWidth = 2.dp)
              else if (current) Icon(Icons.Rounded.Check, "Current room", tint = Coolhome.colors.brand)
            },
          )
        }
      }
    result?.let {
      Spacer(Modifier.height(12.dp))
      ResultBanner(it)
    }
    Spacer(Modifier.height(16.dp))
    SecondaryButton("Close", onDismiss, enabled = busy == null)
  }
}
