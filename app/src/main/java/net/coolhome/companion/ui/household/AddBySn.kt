package net.coolhome.companion.ui.household

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.QuecDeviceClient
import net.coolhome.companion.QuecHomeClient
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.PairingCode
import net.coolhome.companion.data.Room
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

/**
 * The official naming page for a serial-number add (DeviceAddActivity, type 1): the serial number
 * shown read-only, an empty name field (64 characters, Confirm needs at least one), then
 * bindDeviceSn. On success the devices are refreshed quietly.
 */
@Composable
fun BindBySnSheet(code: PairingCode, onDismiss: () -> Unit, onAdded: () -> Unit = {}) {
  val scope = rememberCoroutineScope()
  var name by remember { mutableStateOf(TextFieldValue("")) }
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  var roomFor by remember { mutableStateOf<String?>(null) }
  // As DeviceAddActivity: after "Bind Successfully" in home mode, the room page follows.
  roomFor?.let { dk ->
    AssignRoomSheet(code.pk, dk, onDone = { onAdded(); onDismiss() })
    return
  }
  Sheet(onDismiss = { if (!busy) onDismiss() }, title = "Add an air conditioner", subtitle = "Give this AC a name to add it to your account.", dismissible = !busy) {
    val r = result
    if (r != null && r !is AppGraph.ChangeResult.Failed) {
      ResultBanner(r)
      Spacer(Modifier.height(20.dp))
      PrimaryButton("OK", { onAdded(); onDismiss() })
      return@Sheet
    }
    Group { ListRow(code.sn, subtitle = "Serial number", chevron = false) }
    Spacer(Modifier.height(16.dp))
    Text("Device name", style = Type.caption, color = Coolhome.colors.inkSoft)
    Spacer(Modifier.height(8.dp))
    NameField(name, { name = it; result = null }, QuecDeviceClient.MAX_NAME, "Living room", null, !busy, {})
    if (r != null) {
      Spacer(Modifier.height(12.dp))
      ResultBanner(r)
    }
    Spacer(Modifier.height(16.dp))
    PrimaryButton(
      "Add AC",
      {
        busy = true
        scope.launch {
          val (r, dk) = HouseholdStore.bindBySn(code, name.text)
          result = r
          busy = false
          if (dk != null) roomFor = dk
        }
      },
      enabled = name.text.isNotBlank() || busy,
      busy = busy,
    )
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
}

/** What a scan in the add flow led to. */
private sealed interface AddScan {
  data class Bind(val code: PairingCode) : AddScan
  data class Share(val code: String) : AddScan
  data class Problem(val message: String) : AddScan
}

/**
 * "Scan the AC's QR code" on the add flow, handled as the official scanner does
 * (PhilipschScanCodeActivity.handlerQrCode): a pairing code (pk=…&sn=…&v=…) opens the naming page
 * and binds by serial number; a share code opens the shared-AC page with it; anything else says
 * the code wasn't recognised. Show it when the option is tapped; [onDismiss] when it closes,
 * [onAdded] after an AC was added.
 */
@Composable
fun ScanAcQrCode(onDismiss: () -> Unit, onAdded: () -> Unit = {}) {
  var scanning by remember { mutableStateOf(true) }
  var outcome by remember { mutableStateOf<AddScan?>(null) }
  if (scanning)
    QrScanDialog(
      onText = { text ->
        scanning = false
        outcome =
          when (QuecHomeClient.classifyScan(text)) {
            QuecHomeClient.ScanKind.PAIRING ->
              HouseholdStore.pairingCode(text)?.let { AddScan.Bind(it) } ?: AddScan.Problem("This AC's QR code couldn't be read. Please scan again.")
            QuecHomeClient.ScanKind.SHARE, QuecHomeClient.ScanKind.GROUP_SHARE -> AddScan.Share(text)
            QuecHomeClient.ScanKind.MATTER -> AddScan.Problem("That's a Matter setup code. Matter ACs can't be added here.")
            QuecHomeClient.ScanKind.UNKNOWN -> AddScan.Problem("Sorry. The QR code on the device is not recognized. Please scan again.")
          }
      },
      onDismiss = { scanning = false; if (outcome == null) onDismiss() },
    )
  when (val o = outcome) {
    null -> {}
    is AddScan.Bind -> BindBySnSheet(o.code, onDismiss, onAdded)
    is AddScan.Share -> AcceptShareSheet(initialCode = o.code, onDismiss = onDismiss)
    is AddScan.Problem ->
      Sheet(onDismiss = onDismiss, title = "Scan the AC's QR code") {
        Text(o.message, style = Type.body, color = Coolhome.colors.ink)
        Spacer(Modifier.height(16.dp))
        PrimaryButton("Scan again", { outcome = null; scanning = true })
        Spacer(Modifier.height(10.dp))
        SecondaryButton("Cancel", onDismiss)
      }
  }
}

/** A ready-made "Scan the AC's QR code" button that runs [ScanAcQrCode]. */
@Composable
fun ScanAcQrButton(modifier: Modifier = Modifier, onAdded: () -> Unit = {}) {
  var open by remember { mutableStateOf(false) }
  SecondaryButton("Scan the AC's QR code", { open = true }, modifier)
  if (open) ScanAcQrCode(onDismiss = { open = false }, onAdded = onAdded)
}

/**
 * The official post-add page (EditDeviceActivity), for one AC just added by serial number or
 * Bluetooth: its name, room in the current home and favourite (on by default, as the official
 * page), saved together with setDeviceInfo. With home mode off the official page has no rooms,
 * so this calls [onDone] straight away. Skip, closing the sheet, or a save calls [onDone].
 */
@Composable
fun AssignRoomSheet(pk: String, dk: String, onDone: () -> Unit) {
  val scope = rememberCoroutineScope()
  var setup by remember { mutableStateOf<HouseholdStore.RoomSetup?>(null) }
  var loadError by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var name by remember { mutableStateOf(TextFieldValue("")) }
  var room by remember { mutableStateOf<Room?>(null) }
  var favourite by remember { mutableStateOf(true) }
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  LaunchedEffect(pk, dk, reload) {
    loadError = null
    HouseholdStore.roomSetup(pk, dk)
      .onSuccess { s ->
        if (s == null) onDone()
        else {
          setup = s
          name = TextFieldValue(s.name.take(QuecDeviceClient.MAX_NAME))
          room = s.rooms.firstOrNull { it.frid == s.frid }
          favourite = s.favourite
        }
      }
      .onFailure { loadError = it.message ?: "Couldn't load your rooms" }
  }
  Sheet(onDismiss = { if (!busy) onDone() }, title = "Set up your AC", subtitle = setup?.let { "Choose where it goes in ${it.home.name}." }, dismissible = !busy) {
    val s = setup
    if (s == null) {
      LoadingBox(loadError) { reload++ }
      Spacer(Modifier.height(12.dp))
      SecondaryButton("Skip", onDone)
      return@Sheet
    }
    val r = result
    if (r != null && r !is AppGraph.ChangeResult.Failed) {
      ResultBanner(r)
      Spacer(Modifier.height(20.dp))
      PrimaryButton("OK", onDone)
      return@Sheet
    }
    Text("Device name", style = Type.caption, color = Coolhome.colors.inkSoft)
    Spacer(Modifier.height(8.dp))
    NameField(name, { name = it; result = null }, QuecDeviceClient.MAX_NAME, "Living room", null, !busy, {})
    Spacer(Modifier.height(12.dp))
    SectionLabel("Room")
    if (s.rooms.isEmpty()) Text("${s.home.name} has no rooms yet. You can add rooms from your home settings.", style = Type.caption, color = Coolhome.colors.inkSoft)
    else
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        FilterChip(room == null, { room = null; result = null }, label = { Text("None") }, enabled = !busy)
        s.rooms.forEach { rm -> FilterChip(room?.frid == rm.frid, { room = rm; result = null }, label = { Text(rm.name) }, enabled = !busy) }
      }
    Spacer(Modifier.height(12.dp))
    Group {
      ListRow("Favourite", subtitle = "Favourites come first on Home", icon = Icons.Rounded.Star, chevron = false, trailing = {
        CoolSwitch(favourite, enabled = !busy, onChange = { favourite = it; result = null })
      })
    }
    if (r != null) {
      Spacer(Modifier.height(12.dp))
      ResultBanner(r)
    }
    Spacer(Modifier.height(16.dp))
    PrimaryButton(
      if (r != null) "Try again" else "Save",
      {
        busy = true
        scope.launch {
          result = HouseholdStore.saveRoomSetup(s, pk, dk, name.text, room, favourite)
          busy = false
        }
      },
      enabled = name.text.isNotBlank() || busy,
      busy = busy,
    )
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Skip", onDone, enabled = !busy)
  }
}
