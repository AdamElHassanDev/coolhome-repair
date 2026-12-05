package net.coolhome.companion.ui.household

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Help
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.QuecHomeClient
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.PushTypes
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.CoolSwitch
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

/** The official help pages (strings quec_business_family_helper / quec_business_automation_helper). */
private const val HOME_HELP = "https://iot.elboni.net/house_en.html"
private const val AUTOMATION_HELP = "https://iot.elboni.net/automation_help_v1_en.html"

internal fun openUrl(context: Context, url: String): Boolean {
  if (!url.startsWith("https://")) return false
  return runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
}

/** Rows for the Account screen: help, feedback, legal and about. */
@Composable
fun HelpEntries(onHelp: () -> Unit, onFeedback: () -> Unit) {
  Group {
    ListRow("Help & legal", subtitle = "Guides, privacy policy, user agreement, licences, about", icon = Icons.AutoMirrored.Rounded.Help, onClick = onHelp)
    GroupDivider()
    ListRow("Send feedback", subtitle = "Report a problem to Coolhome's support", icon = Icons.Rounded.Feedback, onClick = onFeedback)
  }
}

@Composable
fun HelpScreen(onBack: () -> Unit, onFeedback: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf<String?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var sheet by remember { mutableStateOf<String?>(null) }

  fun terms(type: String) {
    busy = type
    error = null
    scope.launch {
      HouseholdStore.termsUrl(type)
        .onSuccess { if (!openUrl(context, it)) error = "No browser is available to open the page." }
        .onFailure { error = it.message }
      busy = null
    }
  }

  SubScreen("Help & legal", onBack) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 40.dp)) {
      error?.let { Banner(it, Coolhome.colors.danger); Spacer(Modifier.height(12.dp)) }
      SectionLabel("Guides from Coolhome")
      Group {
        ListRow("Homes and members", subtitle = "How homes, rooms and sharing work", icon = Icons.Rounded.Home, onClick = { openUrl(context, HOME_HELP) })
        GroupDivider()
        ListRow("Automations", subtitle = "Conditions, actions and effective times", icon = Icons.Rounded.AutoMode, onClick = { openUrl(context, AUTOMATION_HELP) })
      }
      Text("These open Coolhome's own help pages in your browser.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(start = 6.dp, top = 6.dp))
      Spacer(Modifier.height(24.dp))
      SectionLabel("Support")
      Group {
        ListRow("Send feedback", subtitle = "Report a problem to Coolhome's support", icon = Icons.Rounded.Feedback, onClick = onFeedback)
        GroupDivider()
        ListRow("Notification types", subtitle = "Which messages Coolhome sends to your account", icon = Icons.Rounded.NotificationsActive, onClick = { sheet = "push" })
      }
      Spacer(Modifier.height(24.dp))
      SectionLabel("Legal")
      Group {
        ListRow("Privacy policy", subtitle = if (busy == "PRIVACY") "Opening…" else "Coolhome's latest version", icon = Icons.Rounded.Policy, enabled = busy == null, onClick = { terms("PRIVACY") })
        GroupDivider()
        ListRow("User agreement", subtitle = if (busy == "SERVICE") "Opening…" else "Coolhome's latest version", icon = Icons.Rounded.Gavel, enabled = busy == null, onClick = { terms("SERVICE") })
        GroupDivider()
        ListRow("Open-source licences", subtitle = "Libraries this app uses", icon = Icons.Rounded.Article, onClick = { sheet = "licences" })
      }
      Spacer(Modifier.height(24.dp))
      SectionLabel("About")
      Group {
        val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "" }
        ListRow("Coolhome Repair", subtitle = "Version $version", icon = Icons.Rounded.Info, chevron = false)
      }
      Text(
        "An independent app for Philips air conditioners on the Coolhome cloud. It works with your Coolhome account and cloud service; it isn't made or supported by Philips or Coolhome.",
        style = Type.caption,
        color = Coolhome.colors.inkFaint,
        modifier = Modifier.padding(start = 6.dp, top = 6.dp),
      )
    }
  }
  when (sheet) {
    "push" -> PushSettingsSheet { sheet = null }
    "licences" -> LicencesSheet { sheet = null }
  }
}

private val LICENCES =
  listOf(
    "AndroidX (Activity, Compose, Core, Lifecycle, Navigation, ProfileInstaller)" to "Apache License 2.0",
    "Jetpack Compose Material 3 and Material Icons" to "Apache License 2.0",
    "Kotlin standard library and kotlinx.coroutines" to "Apache License 2.0",
    "OkHttp and Okio" to "Apache License 2.0",
  )

@Composable
private fun LicencesSheet(onDismiss: () -> Unit) {
  Sheet(onDismiss = onDismiss, title = "Open-source licences") {
    Group {
      LICENCES.forEachIndexed { i, (name, licence) ->
        if (i > 0) GroupDivider(inset = 16.dp)
        ListRow(name, subtitle = licence, chevron = false)
      }
    }
    Spacer(Modifier.height(10.dp))
    Text("Apache License 2.0: https://www.apache.org/licenses/LICENSE-2.0", style = Type.caption, color = Coolhome.colors.inkFaint)
    Spacer(Modifier.height(16.dp))
    SecondaryButton("Close", onDismiss)
  }
}

/** Notify / Alert / Fault, as PushSettingActivity offers them (getRecvMsgPushType / setRecvMsgPushType). */
@Composable
fun PushSettingsSheet(onDismiss: () -> Unit) {
  var state by remember { mutableStateOf<PushTypes?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  LaunchedEffect(reload) {
    error = null
    HouseholdStore.pushTypes().onSuccess { state = it }.onFailure { error = it.message }
  }
  Sheet(onDismiss = { if (!busy) onDismiss() }, title = "Notification types", subtitle = "Which messages Coolhome sends to this account. It applies to every phone signed in to this account.", dismissible = !busy) {
    val s = state
    if (s == null) {
      LoadingBox(error) { reload++ }
      return@Sheet
    }
    fun set(next: PushTypes) {
      busy = true
      result = null
      scope.launch {
        val r = HouseholdStore.setPushTypes(next)
        result = r
        state = if (r is AppGraph.ChangeResult.Done) next else HouseholdStore.pushTypes().getOrNull() ?: s
        busy = false
      }
    }
    Group {
      ListRow("Notices", subtitle = "Device and account notices", chevron = false, trailing = { CoolSwitch(s.notice, { set(s.copy(notice = it)) }, enabled = !busy) })
      GroupDivider(inset = 16.dp)
      ListRow("Alerts", subtitle = "Alerts your ACs raise", chevron = false, trailing = { CoolSwitch(s.alert, { set(s.copy(alert = it)) }, enabled = !busy) })
      GroupDivider(inset = 16.dp)
      ListRow("Faults", subtitle = "Fault reports from your ACs", chevron = false, trailing = { CoolSwitch(s.fault, { set(s.copy(fault = it)) }, enabled = !busy) })
    }
    result?.let { if (it !is AppGraph.ChangeResult.Done) { Spacer(Modifier.height(12.dp)); ResultBanner(it) } }
    Spacer(Modifier.height(16.dp))
    SecondaryButton("Close", onDismiss, enabled = !busy)
  }
}

/** workorder/enduserapi/feedback: title and description (FeedBackViewModel). No picture: the official app only sends a local file path. */
@Composable
fun FeedbackScreen(onBack: () -> Unit) {
  var title by remember { mutableStateOf("") }
  var text by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  val textLen = text.trim().codePointCount(0, text.trim().length)
  val ok = title.isNotBlank() && textLen >= QuecHomeClient.FEEDBACK_TEXT_MIN
  SubScreen("Send feedback", onBack) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 40.dp)) {
      val r = result
      if (r is AppGraph.ChangeResult.Done) {
        ResultBanner(r)
        Spacer(Modifier.height(20.dp))
        PrimaryButton("Done", onBack)
        return@Column
      }
      Banner(
        "This goes to the Coolhome vendor's support team with your Coolhome account, not to the makers of this app. Don't include passwords or other private details.",
        Coolhome.colors.warn,
      )
      Spacer(Modifier.height(16.dp))
      OutlinedTextField(
        title,
        { if (it.codePointCount(0, it.length) <= QuecHomeClient.FEEDBACK_TITLE_MAX) title = it },
        singleLine = true,
        enabled = !busy,
        label = { Text("Title") },
        supportingText = { Text("${title.trim().length}/${QuecHomeClient.FEEDBACK_TITLE_MAX}") },
        modifier = Modifier.fillMaxWidth(),
      )
      Spacer(Modifier.height(8.dp))
      OutlinedTextField(
        text,
        { if (it.codePointCount(0, it.length) <= QuecHomeClient.FEEDBACK_TEXT_MAX) text = it },
        enabled = !busy,
        label = { Text("Describe the problem") },
        supportingText = { Text(if (textLen < QuecHomeClient.FEEDBACK_TEXT_MIN) "At least ${QuecHomeClient.FEEDBACK_TEXT_MIN} characters" else "$textLen/${QuecHomeClient.FEEDBACK_TEXT_MAX}") },
        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
      )
      r?.let { Spacer(Modifier.height(12.dp)); ResultBanner(it) }
      Spacer(Modifier.height(16.dp))
      PrimaryButton(
        "Send to Coolhome support",
        {
          busy = true
          scope.launch {
            result = HouseholdStore.sendFeedback(title, text)
            busy = false
          }
        },
        enabled = ok || busy,
        busy = busy,
      )
    }
  }
}
