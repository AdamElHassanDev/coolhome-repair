package net.coolhome.companion.ui.account

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.coolhome.companion.BuildConfig
import net.coolhome.companion.MainActivity
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.ui.components.ConfirmSheet
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.MessageSheet
import net.coolhome.companion.ui.components.ScreenTitle
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type


@Composable
fun AccountScreen(onHousehold: (String) -> Unit = {}) {
  val context = LocalContext.current
  val hide by AppGraph.prefs.hideContent.collectAsStateWithLifecycle()
  val devices by AppGraph.devices.collectAsStateWithLifecycle()
  val accounts by AppGraph.accounts.collectAsStateWithLifecycle()
  val activeId by AppGraph.activeId.collectAsStateWithLifecycle()
  var confirmSignOut by remember { mutableStateOf(false) }
  var confirmRemove by remember { mutableStateOf<net.coolhome.companion.SessionHolder.Account?>(null) }
  val active = accounts.firstOrNull { it.id == activeId }
  var message by remember { mutableStateOf<Pair<String, String>?>(null) }
  var changing by remember { mutableStateOf(false) }
  var deleting by remember { mutableStateOf(false) }
  var naming by remember { mutableStateOf(false) }
  var nickname by remember { mutableStateOf<String?>(null) }
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  fun token(): String? = net.coolhome.companion.SessionHolder.activeId()?.let { runCatching { net.coolhome.companion.SessionHolder.tokens(it).current() }.getOrNull() }
  androidx.compose.runtime.LaunchedEffect(activeId) {
    nickname = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
      runCatching {
        val id = net.coolhome.companion.SessionHolder.activeId() ?: return@runCatching null
        net.coolhome.companion.QuecReadClient(net.coolhome.companion.SessionHolder.tokens(id)).userInfo().optJSONObject("data")?.optString("nikeName")?.takeIf { it.isNotBlank() && it != "null" }
      }.getOrNull()
    }
  }
  if (changing) {
    net.coolhome.companion.ui.login.CodeFlowScreen(
      net.coolhome.companion.ui.login.CodeFlow.Change,
      active?.email.orEmpty(),
      onDone = { _, msg -> changing = false; message = "Password changed" to "$msg Other phones signed in to this account may need to sign in again." },
      onCancel = { changing = false },
    )
    return
  }

  Column(Modifier.fillMaxSize().background(Coolhome.colors.page).statusBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 120.dp)) {
    ScreenTitle("Account")
    Column(Modifier.padding(horizontal = 16.dp)) {
      Group {
        ListRow(
          active?.email?.ifEmpty { null } ?: "Coolhome account",
          subtitle = "Signed in · ${devices.devices.size} ${if (devices.devices.size == 1) "air conditioner" else "air conditioners"}",
          icon = Icons.Rounded.Person,
          chevron = false,
          trailing = { Icon(Icons.Rounded.Check, "Current account", tint = Coolhome.colors.brand) },
        )
      }
      Spacer(Modifier.height(24.dp))
      SectionLabel("Profile")
      Group {
        ListRow("Name", subtitle = nickname ?: "Not set", icon = Icons.Rounded.Person, onClick = { naming = true })
        GroupDivider()
        ListRow("Change password", subtitle = "We'll email a code to ${active?.email?.ifEmpty { null } ?: "your address"}", icon = Icons.Rounded.Shield, onClick = { changing = true }, enabled = !active?.email.isNullOrEmpty())
        GroupDivider()
        ListRow("Delete account", subtitle = "Remove this account and everything linked to it", icon = Icons.Rounded.Close, iconTint = Coolhome.colors.danger, onClick = { deleting = true }, enabled = !active?.email.isNullOrEmpty())
      }
      Spacer(Modifier.height(24.dp))
      SectionLabel("Saved accounts")
      Group {
        val others = accounts.filter { it.id != activeId }
        others.forEach { a ->
          ListRow(
            a.email.ifEmpty { "Coolhome account" },
            subtitle = if (a.signedIn) "Tap to switch" else "Signed out · tap to sign in again",
            icon = Icons.Rounded.Person,
            iconTint = if (a.signedIn) Coolhome.colors.brand else Coolhome.colors.inkFaint,
            onClick = { AppGraph.switchAccount(a.id) },
            trailing = {
              IconButton({ confirmRemove = a }) { Icon(Icons.Rounded.Close, "Remove ${a.email.ifEmpty { "account" }}", tint = Coolhome.colors.inkSoft) }
            },
          )
          GroupDivider()
        }
        ListRow(
          "Add account",
          subtitle = "Sign in to another Coolhome account and switch between them",
          icon = Icons.Rounded.PersonAdd,
          onClick = { AppGraph.addAccount() },
        )
      }
      Spacer(Modifier.height(24.dp))
      SectionLabel("Home")
      net.coolhome.companion.ui.household.HouseholdEntries(
        onHomes = { onHousehold("household") },
        onMessages = { onHousehold("messages") },
        onHistory = { onHousehold("runlogs") },
      )
      Spacer(Modifier.height(24.dp))
      SectionLabel("Notifications")
      Group {
        var alerts by remember { mutableStateOf(net.coolhome.companion.notify.MessageAlerts.enabled(context)) }
        val askPermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
          if (ok) { net.coolhome.companion.notify.MessageAlerts.setEnabled(context, true); alerts = true }
          else message = "Notifications are off" to "Allow notifications for this app in Android settings to get AC alerts."
        }
        ListRow(
          "AC alerts on this phone",
          subtitle = "Checks your Coolhome messages about every 15 minutes and notifies you of new ones (AC offline, faults, automations, notices)",
          icon = Icons.Rounded.Info,
          chevron = false,
          trailing = {
            CoolSwitch(alerts, { on ->
              if (on && !net.coolhome.companion.notify.MessageAlerts.canNotify(context) && android.os.Build.VERSION.SDK_INT >= 33)
                askPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
              else { net.coolhome.companion.notify.MessageAlerts.setEnabled(context, on); alerts = on }
            })
          },
        )
      }
      Spacer(Modifier.height(24.dp))
      SectionLabel("Help & feedback")
      net.coolhome.companion.ui.household.HelpEntries(onHelp = { onHousehold("help") }, onFeedback = { onHousehold("feedback") })
      Spacer(Modifier.height(24.dp))
      SectionLabel("Appearance")
      val theme by AppGraph.prefs.theme.collectAsStateWithLifecycle()
      net.coolhome.companion.ui.routines.Pills(
        listOf<Pair<String?, String>>(
          net.coolhome.companion.data.AppPrefs.THEME_SYSTEM to "System",
          net.coolhome.companion.data.AppPrefs.THEME_LIGHT to "Light",
          net.coolhome.companion.data.AppPrefs.THEME_DARK to "Dark",
        ),
        theme,
      ) { it?.let(AppGraph.prefs::setTheme) }
      Text(
        if (theme == net.coolhome.companion.data.AppPrefs.THEME_SYSTEM) "Follows your phone's light or dark setting." else "Always ${theme}, whatever your phone is set to.",
        style = net.coolhome.companion.ui.theme.Type.caption,
        color = net.coolhome.companion.ui.theme.Coolhome.colors.inkSoft,
        modifier = Modifier.padding(start = 8.dp, top = 8.dp),
      )
      Spacer(Modifier.height(24.dp))
      SectionLabel("Privacy")
      Group {
        ListRow(
          "Hide app content",
          subtitle = "Blocks screenshots and blanks the app in recent apps",
          icon = Icons.Rounded.VisibilityOff,
          chevron = false,
          trailing = { CoolSwitch(hide, { AppGraph.prefs.setHideContent(it) }) },
        )
      }
      Spacer(Modifier.height(24.dp))
      SectionLabel("More")
      Group {
        ListRow(
          "Backups & diagnostics",
          subtitle = "Inspect devices and save routine backups",
          icon = Icons.Rounded.Shield,
          onClick = { context.startActivity(Intent(context, MainActivity::class.java)) },
        )
        GroupDivider()
        ListRow(
          "About",
          subtitle = "Coolhome Repair ${BuildConfig.VERSION_NAME}",
          icon = Icons.Rounded.Info,
          onClick = {
            message =
              "Coolhome Repair" to
                "A personal controller for your Coolhome air conditioner with restored schedules and scenes.\n\nEvery setting shown as current has been confirmed by the AC itself. Routine changes are backed up first and checked against Coolhome afterwards."
          },
        )
      }
      Spacer(Modifier.height(24.dp))
      Group {
        ListRow(if (accounts.size > 1) "Sign out of this account" else "Sign out", icon = Icons.AutoMirrored.Rounded.Logout, iconTint = Coolhome.colors.danger, titleColor = Coolhome.colors.danger, chevron = false, onClick = { confirmSignOut = true })
      }
      Spacer(Modifier.height(16.dp))
      Text(
        "Your AC settings and cloud schedules stay as they are when you sign out.",
        style = Type.caption,
        color = Coolhome.colors.inkFaint,
        modifier = Modifier.padding(horizontal = 8.dp),
      )
    }
  }
  confirmRemove?.let { a ->
    ConfirmSheet(
      "Remove ${a.email.ifEmpty { "this account" }}?",
      "Its saved sign-in is deleted from this phone. Its ACs and schedules keep running.",
      "Remove",
      onConfirm = {
        confirmRemove = null
        AppGraph.removeAccount(a.id)
      },
      onDismiss = { confirmRemove = null },
      destructive = true,
    )
  }
  if (confirmSignOut)
    ConfirmSheet(
      "Sign out?",
      if (accounts.size > 1) "This account is removed from the phone and you'll switch to your next saved account. Your AC and schedules keep running."
      else "You'll need your Coolhome email and password to sign back in. Your AC and schedules keep running.",
      "Sign out",
      onConfirm = {
        confirmSignOut = false
        AppGraph.signOut()
      },
      onDismiss = { confirmSignOut = false },
      destructive = true,
    )
  message?.let { (t, b) -> MessageSheet(t, b) { message = null } }
  if (deleting)
    net.coolhome.companion.ui.login.DeleteAccountSheet(
      active?.email.orEmpty(),
      token = { token() },
      onDeleted = { msg ->
        deleting = false
        activeId?.let { AppGraph.removeAccount(it) }
        message = "Account" to msg
      },
      onDismiss = { deleting = false },
    )
  if (naming) {
    var draft by remember { mutableStateOf(nickname.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    net.coolhome.companion.ui.components.Sheet({ if (!busy) naming = false }, title = "Your name", subtitle = "2 to 11 letters or numbers.") {
      androidx.compose.material3.OutlinedTextField(draft, { draft = it.take(11) }, singleLine = true, enabled = !busy, modifier = androidx.compose.ui.Modifier.fillMaxWidth())
      err?.let { Spacer(Modifier.height(10.dp)); net.coolhome.companion.ui.components.Banner(it, Coolhome.colors.danger) }
      Spacer(Modifier.height(16.dp))
      net.coolhome.companion.ui.components.PrimaryButton("Save", {
        busy = true; err = null
        scope.launch {
          try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { net.coolhome.companion.QuecAccountClient(context.applicationContext).setNickname(token(), draft) }
            nickname = draft.trim(); naming = false
          } catch (e: Exception) {
            err = if (e is IllegalArgumentException || e is net.coolhome.companion.QuecAccountClient.AccountException) e.message else "Couldn't reach Coolhome. Try again."
          } finally { busy = false }
        }
      }, busy = busy)
      Spacer(Modifier.height(8.dp))
    }
  }
}
