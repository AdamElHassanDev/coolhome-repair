package net.coolhome.companion.ui.household

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.QuecDeviceClient
import net.coolhome.companion.QuecHomeClient
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Device
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.PairingCode
import net.coolhome.companion.data.ShareUser
import net.coolhome.companion.data.SharePreview
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.OutlineBox
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

private fun copy(context: Context, text: String) {
  val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
  cm.setPrimaryClip(ClipData.newPlainText("Coolhome share code", text))
}

/**
 * Owner side of sharing: a 30-minute share code, as text and as a QR code of the same text (as
 * the official DeviceShareActivity draws it), and the list of people who have access, each revocable.
 */
@Composable
fun ShareDeviceSheet(device: Device, onDismiss: () -> Unit) =
  ShareCodeSheet(
    device.name,
    "Add a shared AC",
    create = { HouseholdStore.createShare(device) },
    users = { HouseholdStore.shareUsers(device) },
    revoke = { HouseholdStore.revokeShare(device, it) },
    onDismiss = onDismiss,
  )

/** Owner side of group sharing (DeviceShareActivity with a gdid): the same page for a device group. */
@Composable
fun ShareGroupSheet(group: net.coolhome.companion.data.Group, onDismiss: () -> Unit) =
  ShareCodeSheet(
    group.name,
    "Add a shared AC",
    create = { HouseholdStore.createGroupShare(group) },
    users = { HouseholdStore.groupShareUsers(group) },
    revoke = { HouseholdStore.revokeGroupShare(group, it) },
    onDismiss = onDismiss,
  )

@Composable
private fun ShareCodeSheet(
  name: String,
  acceptEntry: String,
  create: suspend () -> Result<Pair<String, Long>>,
  users: suspend () -> Result<List<ShareUser>>,
  revoke: suspend (ShareUser) -> AppGraph.ChangeResult,
  onDismiss: () -> Unit,
) {
  val loadUsers = users
  val createCode = create
  val revokeUser = revoke
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var code by remember { mutableStateOf<Pair<String, Long>?>(null) }
  var creating by remember { mutableStateOf(false) }
  var createError by remember { mutableStateOf<String?>(null) }
  var users by remember { mutableStateOf<List<ShareUser>?>(null) }
  var usersError by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var revoke by remember { mutableStateOf<ShareUser?>(null) }
  var copied by remember { mutableStateOf(false) }
  LaunchedEffect(reload) {
    usersError = null
    loadUsers().onSuccess { users = it }.onFailure { usersError = it.message }
  }

  revoke?.let { u ->
    ActionSheet(
      "Stop sharing with ${u.label}?",
      "They lose access to $name straight away. You can share it with them again later.",
      "Stop sharing",
      destructive = true,
      action = { revokeUser(u) },
      onDismiss = { revoke = null; reload++ },
    )
    return
  }

  Sheet(onDismiss = onDismiss, title = "Share $name", subtitle = "The other person scans or enters this code under Account › $acceptEntry.") {
    val c = code
    if (c == null) {
      createError?.let {
        Banner(it, Coolhome.colors.danger)
        Spacer(Modifier.height(12.dp))
      }
      PrimaryButton(
        "Create share code",
        {
          creating = true
          createError = null
          scope.launch {
            createCode().onSuccess { code = it }.onFailure { createError = it.message }
            creating = false
          }
        },
        busy = creating,
      )
    } else {
      Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
        QrImage(c.first, "QR code of the share code", 200.dp)
      }
      Spacer(Modifier.height(12.dp))
      OutlineBox(Modifier.fillMaxWidth()) {
        SelectionContainer {
          Text(c.first, style = Type.headline.copy(fontFamily = FontFamily.Monospace), color = Coolhome.colors.ink, modifier = Modifier.padding(16.dp))
        }
      }
      Spacer(Modifier.height(8.dp))
      Text(
        "Must be accepted by ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(c.second))} (30 minutes). Anyone with the code can accept it, so only send it to people you trust.",
        style = Type.caption,
        color = Coolhome.colors.inkSoft,
      )
      Spacer(Modifier.height(14.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SecondaryButton(if (copied) "Copied" else "Copy", { copy(context, c.first); copied = true }, Modifier.weight(1f))
        SecondaryButton(
          "Send…",
          {
            val send =
              Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Coolhome share code for $name: ${c.first}")
            context.startActivity(Intent.createChooser(send, "Share code"))
          },
          Modifier.weight(1f),
        )
      }
    }
    Spacer(Modifier.height(24.dp))
    SectionLabel("People with access")
    val list = users
    when {
      list == null -> LoadingBox(usersError) { reload++ }
      list.isEmpty() -> Text("Nobody else has access yet.", style = Type.body, color = Coolhome.colors.inkSoft, modifier = Modifier.padding(horizontal = 4.dp))
      else ->
        Group {
          list.forEachIndexed { i, u ->
            if (i > 0) GroupDivider()
            ListRow(
              u.label,
              subtitle = u.sharedAtMs?.let { "Since ${formatTime(it)}" },
              icon = Icons.Rounded.Person,
              chevron = false,
              trailing = { IconButton({ revoke = u }) { Icon(Icons.Rounded.Close, "Stop sharing with ${u.label}", tint = Coolhome.colors.danger) } },
            )
          }
        }
    }
    Spacer(Modifier.height(20.dp))
    SecondaryButton("Done", onDismiss)
  }
}

/** Receiver side: enter or paste a share code, check what it is, then add it under a name. */
@Composable
fun AcceptShareSheet(initialCode: String? = null, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var codeField by remember { mutableStateOf(TextFieldValue("")) }
  var preview by remember { mutableStateOf<SharePreview?>(null) }
  var nameField by remember { mutableStateOf(TextFieldValue("")) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  var scanning by remember { mutableStateOf(false) }
  var pairing by remember { mutableStateOf<PairingCode?>(null) }

  fun lookUp(code: String) {
    busy = true
    error = null
    scope.launch {
      HouseholdStore.previewShare(code)
        .onSuccess {
          preview = it
          val n = it.name.take(QuecDeviceClient.MAX_NAME)
          nameField = TextFieldValue(n, TextRange(n.length))
        }
        .onFailure { error = it.message ?: "That code didn't work" }
      busy = false
    }
  }

  // A code scanned elsewhere (the add flow) is looked up straight away, as jumpDeviceAddShare does.
  LaunchedEffect(initialCode) {
    if (!initialCode.isNullOrEmpty()) {
      codeField = TextFieldValue(initialCode, TextRange(initialCode.length))
      lookUp(initialCode)
    }
  }

  pairing?.let { BindBySnSheet(it, onDismiss = { pairing = null }, onAdded = onDismiss) }

  if (scanning)
    QrScanDialog(
      onText = { text ->
        scanning = false
        // As the official scanner: the raw text is the code when it matches ^share_.* (RecognizeCodeUtils).
        when (QuecHomeClient.classifyScan(text)) {
          QuecHomeClient.ScanKind.SHARE, QuecHomeClient.ScanKind.GROUP_SHARE -> {
            codeField = TextFieldValue(text, TextRange(text.length))
            lookUp(text)
          }
          // As the official scanner: an AC's own code opens the serial-number add page.
          QuecHomeClient.ScanKind.PAIRING ->
            HouseholdStore.pairingCode(text)?.let { pairing = it } ?: run { error = "This AC's QR code couldn't be read. Please scan again." }
          QuecHomeClient.ScanKind.MATTER -> error = "That's a Matter setup code, not a share code."
          QuecHomeClient.ScanKind.UNKNOWN -> error = "Sorry. The QR code is not recognized. Please scan again."
        }
      },
      onDismiss = { scanning = false },
    )

  Sheet(onDismiss = { if (!busy) onDismiss() }, title = "Add a shared AC", subtitle = "Scan the QR code on the owner's phone, or enter the code they sent you. Codes expire 30 minutes after they're made.", dismissible = !busy) {
    val r = result
    if (r != null && r !is AppGraph.ChangeResult.Failed) {
      ResultBanner(r)
      Spacer(Modifier.height(20.dp))
      PrimaryButton("OK", onDismiss)
      return@Sheet
    }
    val p = preview
    if (p == null) {
      NameField(codeField, { codeField = it; error = null }, 256, "Share code", error, !busy, {})
      Spacer(Modifier.height(8.dp))
      SecondaryButton("Scan QR code", { error = null; scanning = true }, enabled = !busy)
      Spacer(Modifier.height(8.dp))
      SecondaryButton(
        "Paste",
        {
          val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
          val t = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
          val code = t?.substringAfterLast(' ')
          if (!code.isNullOrEmpty()) codeField = TextFieldValue(code, TextRange(code.length))
        },
        enabled = !busy,
      )
      Spacer(Modifier.height(12.dp))
      PrimaryButton(
        "Continue",
        { lookUp(codeField.text) },
        enabled = codeField.text.isNotBlank() || busy,
        busy = busy,
      )
    } else {
      Group { ListRow(p.name, subtitle = p.product ?: "Air conditioner", chevron = false) }
      Spacer(Modifier.height(16.dp))
      if (p.isGroup) {
        // As the official add page: a shared group keeps its owner's name.
        Text("This adds the group with its name. Its ACs are controlled together, as the owner set it up.", style = Type.caption, color = Coolhome.colors.inkSoft)
        Spacer(Modifier.height(12.dp))
      } else {
        Text("Name it on your account", style = Type.caption, color = Coolhome.colors.inkSoft)
        Spacer(Modifier.height(8.dp))
        NameField(nameField, { nameField = it }, QuecDeviceClient.MAX_NAME, "Living room", null, !busy, {})
      }
      if (r != null) {
        ResultBanner(r)
        Spacer(Modifier.height(12.dp))
      }
      PrimaryButton(
        if (p.isGroup) "Add group" else "Add AC",
        {
          busy = true
          scope.launch {
            result = HouseholdStore.acceptShare(p, nameField.text)
            busy = false
          }
        },
        enabled = p.isGroup || nameField.text.isNotBlank() || busy,
        busy = busy,
      )
      Spacer(Modifier.height(10.dp))
      SecondaryButton("Use a different code", { preview = null; result = null }, enabled = !busy)
    }
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
}
