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
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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

const val OFFICIAL_PACKAGE = "com.philipsch.androidpr"

@Composable
fun AccountScreen() {
  val context = LocalContext.current
  val hide by AppGraph.prefs.hideContent.collectAsStateWithLifecycle()
  val devices by AppGraph.devices.collectAsStateWithLifecycle()
  var confirmSignOut by remember { mutableStateOf(false) }
  var message by remember { mutableStateOf<Pair<String, String>?>(null) }

  Column(Modifier.fillMaxSize().background(Coolhome.colors.page).statusBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 120.dp)) {
    ScreenTitle("Account")
    Column(Modifier.padding(horizontal = 16.dp)) {
      Group {
        ListRow(
          "Coolhome account",
          subtitle = "Signed in · ${devices.devices.size} ${if (devices.devices.size == 1) "air conditioner" else "air conditioners"}",
          icon = Icons.Rounded.Person,
          chevron = false,
        )
      }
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
          "Open Philips Coolhome",
          subtitle = "Pair a new AC, reset a password, or manage the account",
          icon = Icons.Rounded.Home,
          onClick = {
            val i = context.packageManager.getLaunchIntentForPackage(OFFICIAL_PACKAGE)
            if (i != null) context.startActivity(i)
            else message = "Philips Coolhome isn't installed" to "Install the official app to pair devices or recover your account."
          },
        )
        GroupDivider()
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
        ListRow("Sign out", icon = Icons.AutoMirrored.Rounded.Logout, iconTint = Coolhome.colors.danger, titleColor = Coolhome.colors.danger, chevron = false, onClick = { confirmSignOut = true })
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
  if (confirmSignOut)
    ConfirmSheet(
      "Sign out?",
      "You'll need your Coolhome email and password to sign back in. Your AC and schedules keep running.",
      "Sign out",
      onConfirm = {
        confirmSignOut = false
        AppGraph.signOut()
      },
      onDismiss = { confirmSignOut = false },
      destructive = true,
    )
  message?.let { (t, b) -> MessageSheet(t, b) { message = null } }
}
