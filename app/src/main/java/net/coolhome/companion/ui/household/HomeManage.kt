package net.coolhome.companion.ui.household

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.coolhome.companion.QuecHomeClient
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Home
import net.coolhome.companion.data.HouseholdStore
import net.coolhome.companion.data.Invite
import net.coolhome.companion.data.Member
import net.coolhome.companion.data.Weather
import net.coolhome.companion.data.roleName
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

/** For actions that can't be undone: [phrase] must be typed back before [confirm] is enabled. */
@Composable
internal fun TypedConfirmSheet(
  title: String,
  body: String,
  phrase: String,
  confirm: String,
  action: suspend () -> AppGraph.ChangeResult,
  onDismiss: () -> Unit,
  onDone: (AppGraph.ChangeResult) -> Unit,
) {
  var typed by remember { mutableStateOf(TextFieldValue("")) }
  var busy by remember { mutableStateOf(false) }
  var result by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  val matches = typed.text.trim().equals(phrase.trim(), ignoreCase = true)
  Sheet(onDismiss = { if (!busy) onDismiss() }, title = title, subtitle = body, dismissible = !busy) {
    val r = result
    if (r != null && r !is AppGraph.ChangeResult.Failed) {
      ResultBanner(r)
      Spacer(Modifier.height(20.dp))
      PrimaryButton("OK", { onDismiss(); onDone(r) })
      return@Sheet
    }
    Text("Type \"$phrase\" to confirm", style = Type.caption, color = Coolhome.colors.inkSoft)
    Spacer(Modifier.height(8.dp))
    NameField(typed, { typed = it }, 64, phrase, null, !busy, {})
    if (r != null) {
      Spacer(Modifier.height(8.dp))
      ResultBanner(r)
    }
    Spacer(Modifier.height(16.dp))
    PrimaryButton(
      confirm,
      {
        if (!matches) return@PrimaryButton
        busy = true
        scope.launch {
          result = action()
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

// ---------------------------------------------------------------- home mode and invitations

/** Home mode and Auto-shift switches (Settings › Home mode and Home management in the official app). */
@Composable
internal fun HomeModeGroup(modeEnabled: Boolean?, autoSwitch: Boolean?, onChanged: (AppGraph.ChangeResult) -> Unit) {
  var confirmMode by remember { mutableStateOf<Boolean?>(null) }
  var busy by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  Group {
    ListRow(
      "Home mode",
      subtitle = "Organise ACs into homes and rooms and share homes with people",
      icon = Icons.Rounded.Home,
      chevron = false,
      trailing = { net.coolhome.companion.ui.components.CoolSwitch(modeEnabled == true, { confirmMode = it }, enabled = modeEnabled != null && !busy) },
    )
    if (modeEnabled == true) {
      GroupDivider()
      ListRow(
        "Auto-shift",
        subtitle = "Coolhome switches the current home by your phone's location. This app never sends your location; it only stores the setting.",
        icon = Icons.Rounded.Cloud,
        chevron = false,
        trailing = {
          net.coolhome.companion.ui.components.CoolSwitch(
            autoSwitch == true,
            { on ->
              busy = true
              scope.launch {
                onChanged(HouseholdStore.setAutoSwitch(on))
                busy = false
              }
            },
            enabled = autoSwitch != null && !busy,
          )
        },
      )
    }
  }
  confirmMode?.let { on ->
    ActionSheet(
      if (on) "Turn on home mode?" else "Turn off home mode?",
      if (on) "Homes let you sort ACs into rooms and invite family members to use them."
      else "Homes, rooms, members and groups are hidden while home mode is off. Turn home mode on to manage them.",
      if (on) "Turn on" else "Turn off",
      destructive = !on,
      action = { HouseholdStore.setHomeMode(on) },
      onDismiss = { confirmMode = null },
      onFinished = onChanged,
    )
  }
}

/** Invitations other people sent this account (FamilyManagerActivity's pending list). */
@Composable
internal fun InvitationsGroup(onChanged: (AppGraph.ChangeResult) -> Unit) {
  var invites by remember { mutableStateOf<List<Invite>>(emptyList()) }
  var reload by remember { mutableStateOf(0) }
  var open by remember { mutableStateOf<Invite?>(null) }
  LaunchedEffect(reload) { HouseholdStore.invites().onSuccess { invites = it } }
  val now = System.currentTimeMillis()
  val live = invites.filter { it.expiresMs == null || it.expiresMs > now }
  if (live.isEmpty()) return
  SectionLabel("Invitations")
  Group {
    live.forEachIndexed { i, inv ->
      if (i > 0) GroupDivider()
      ListRow(
        inv.homeName,
        subtitle = listOfNotNull("Join as ${roleName(inv.role).lowercase()}", inv.expiresMs?.let { "expires ${formatTime(it)}" }).joinToString(" · "),
        icon = Icons.Rounded.Mail,
        onClick = { open = inv },
      )
    }
  }
  Spacer(Modifier.height(24.dp))
  open?.let { inv ->
    var answer by remember(inv) { mutableStateOf<Boolean?>(null) }
    val a = answer
    if (a == null)
      Sheet(onDismiss = { open = null }, title = "Join ${inv.homeName}?", subtitle = "You were invited as ${roleName(inv.role).lowercase()}. Joining lets you use the ACs in that home.") {
        PrimaryButton("Join home", { answer = true })
        Spacer(Modifier.height(10.dp))
        SecondaryButton("Decline", { answer = false }, color = Coolhome.colors.danger)
      }
    else
      ActionSheet(
        if (a) "Join ${inv.homeName}?" else "Decline the invitation?",
        if (a) "You'll see this home in your homes list." else "The person who invited you has to send a new invitation if you change your mind.",
        if (a) "Join" else "Decline",
        destructive = !a,
        action = { HouseholdStore.answerInvite(inv, a) },
        onDismiss = { open = null; reload++ },
        onFinished = onChanged,
      )
  }
}

// ---------------------------------------------------------------- members

@Composable
fun MembersScreen(home: Home, onBack: () -> Unit) {
  var members by remember { mutableStateOf<List<Member>?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var reload by remember { mutableStateOf(0) }
  var banner by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  var sheet by remember { mutableStateOf<Any?>(null) }
  LaunchedEffect(reload) {
    error = null
    HouseholdStore.members(home).onSuccess { members = it }.onFailure { error = it.message }
  }
  SubScreen("Members of ${home.name}", onBack) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 40.dp)) {
      banner?.let { ResultBanner(it); Spacer(Modifier.height(12.dp)) }
      val list = members
      if (list == null) {
        LoadingBox(error) { reload++ }
        return@Column
      }
      Group {
        list.forEachIndexed { i, m ->
          if (i > 0) GroupDivider()
          val self = HouseholdStore.isSelf(m)
          ListRow(
            if (self) "${m.name} (you)" else m.name,
            subtitle = listOfNotNull(m.roleLabel, m.email ?: m.phone).joinToString(" · "),
            icon = if (m.role == 1 || m.role == 2) Icons.Rounded.AdminPanelSettings else Icons.Rounded.Person,
            chevron = HouseholdStore.canEdit(home, m),
            enabled = HouseholdStore.canEdit(home, m),
            onClick = { sheet = m },
          )
        }
        if (home.canManage) {
          if (list.isNotEmpty()) GroupDivider()
          ListRow("Invite someone", subtitle = "By the email of their Coolhome account", icon = Icons.Rounded.Add, onClick = { sheet = "invite" })
        }
      }
      Spacer(Modifier.height(12.dp))
      Text(
        "Administrators can add and remove ACs, manage members and change the home. Ordinary members can use the ACs in the home.",
        style = Type.caption,
        color = Coolhome.colors.inkFaint,
        modifier = Modifier.padding(horizontal = 6.dp),
      )
    }
  }
  when (val s = sheet) {
    "invite" -> InviteSheet(home, onDismiss = { sheet = null }) { banner = it }
    is Member -> MemberSheet(home, s, onDismiss = { sheet = null }) { banner = it; reload++ }
  }
}

@Composable
private fun RolePicker(role: Int, onRole: (Int) -> Unit, enabled: Boolean) {
  Group {
    listOf(2 to "Can add and remove ACs, manage members and change the home.", 3 to "Can use the ACs in the home.").forEachIndexed { i, (r, desc) ->
      if (i > 0) GroupDivider(inset = 16.dp)
      ListRow(roleName(r), subtitle = desc, chevron = false, enabled = enabled, onClick = { onRole(r) }, trailing = {
        if (role == r) Icon(Icons.Rounded.Check, "Selected", tint = Coolhome.colors.brand)
      })
    }
  }
}

@Composable
private fun InviteSheet(home: Home, onDismiss: () -> Unit, onDone: (AppGraph.ChangeResult) -> Unit) {
  var email by remember { mutableStateOf(TextFieldValue("")) }
  var name by remember { mutableStateOf(TextFieldValue("")) }
  var role by remember { mutableStateOf(QuecHomeClient.ROLE_MEMBER) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  Sheet(onDismiss = { if (!busy) onDismiss() }, title = "Invite to ${home.name}", subtitle = "They have 24 hours to accept it, under Account › Homes & rooms › Invitations.", dismissible = !busy) {
    androidx.compose.material3.OutlinedTextField(
      email.text,
      { email = TextFieldValue(it.take(100)) },
      singleLine = true,
      enabled = !busy,
      label = { Text("Their account email") },
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
      modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    NameField(name, { name = it }, QuecHomeClient.MAX_PLACE_NAME, "Name shown in the home", null, !busy, {})
    Spacer(Modifier.height(6.dp))
    RolePicker(role, { role = it }, !busy)
    error?.let { Spacer(Modifier.height(12.dp)); ResultBanner(it) }
    Spacer(Modifier.height(16.dp))
    PrimaryButton(
      "Send invitation",
      {
        busy = true
        scope.launch {
          val r = HouseholdStore.inviteMember(home, email.text, name.text, role)
          busy = false
          if (r is AppGraph.ChangeResult.Failed) error = r else { onDone(r); onDismiss() }
        }
      },
      enabled = (email.text.isNotBlank() && name.text.isNotBlank()) || busy,
      busy = busy,
    )
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
}

@Composable
private fun MemberSheet(home: Home, member: Member, onDismiss: () -> Unit, onChanged: (AppGraph.ChangeResult) -> Unit) {
  var mode by remember { mutableStateOf<String?>(null) }
  var role by remember { mutableStateOf(member.role ?: 3) }
  when (mode) {
    "rename" -> {
      NameSheet("Rename ${member.name}", "Only changes the name shown in ${home.name}.", member.name, QuecHomeClient.MAX_PLACE_NAME, "Save name", "Name", { HouseholdStore.renameMember(home, member, it) }, onDismiss, onChanged)
      return
    }
    "role" -> {
      ActionSheet(
        "Make ${member.name} ${roleName(role).lowercase()}?",
        if (role == 2) "Administrators can remove ACs and members from ${home.name}." else "${member.name} will only be able to use the ACs.",
        "Change role",
        destructive = false,
        action = { HouseholdStore.setMemberRole(home, member, role) },
        onDismiss = onDismiss,
        onFinished = onChanged,
      )
      return
    }
    "remove" -> {
      TypedConfirmSheet(
        "Remove ${member.name}?",
        "Once removed, ${member.name} can't operate the devices in ${home.name}. You'd have to invite them again.",
        member.name,
        "Remove member",
        action = { HouseholdStore.removeMember(home, member) },
        onDismiss = onDismiss,
        onDone = onChanged,
      )
      return
    }
  }
  Sheet(onDismiss = onDismiss, title = member.name, subtitle = listOfNotNull(member.roleLabel, member.email).joinToString(" · ")) {
    Group { ListRow("Rename", icon = Icons.Rounded.Edit, onClick = { mode = "rename" }) }
    Spacer(Modifier.height(16.dp))
    SectionLabel("Role")
    RolePicker(role, { role = it }, true)
    if (role != member.role) {
      Spacer(Modifier.height(10.dp))
      PrimaryButton("Save role", { mode = "role" })
    }
    Spacer(Modifier.height(16.dp))
    Group {
      ListRow("Remove from home", icon = Icons.Rounded.PersonRemove, iconTint = Coolhome.colors.danger, titleColor = Coolhome.colors.danger, onClick = { mode = "remove" })
    }
    Spacer(Modifier.height(16.dp))
    SecondaryButton("Close", onDismiss)
  }
}

// ---------------------------------------------------------------- location and weather

/** Typed place and coordinates; the official app picks them on a map, this app never reads the phone's location. */
@Composable
internal fun LocationSheet(home: Home, onDismiss: () -> Unit, onDone: (AppGraph.ChangeResult) -> Unit) {
  val start = home.latLon
  var place by remember { mutableStateOf(home.location.orEmpty()) }
  var lat by remember { mutableStateOf(start?.first?.toString().orEmpty()) }
  var lon by remember { mutableStateOf(start?.second?.toString().orEmpty()) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<AppGraph.ChangeResult?>(null) }
  val scope = rememberCoroutineScope()
  val la = lat.trim().replace(',', '.').toDoubleOrNull()
  val lo = lon.trim().replace(',', '.').toDoubleOrNull()
  Sheet(
    onDismiss = { if (!busy) onDismiss() },
    title = "Location of ${home.name}",
    subtitle = "Used for the weather card and Coolhome's location-based automations. You can copy coordinates from any map app.",
    dismissible = !busy,
  ) {
    androidx.compose.material3.OutlinedTextField(place, { place = it.take(100) }, singleLine = true, enabled = !busy, label = { Text("Place name (optional)") }, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      val num = KeyboardOptions(keyboardType = KeyboardType.Decimal)
      androidx.compose.material3.OutlinedTextField(lat, { lat = it.take(12) }, singleLine = true, enabled = !busy, label = { Text("Latitude") }, isError = lat.isNotBlank() && (la == null || la !in -90.0..90.0), keyboardOptions = num, modifier = Modifier.weight(1f))
      androidx.compose.material3.OutlinedTextField(lon, { lon = it.take(12) }, singleLine = true, enabled = !busy, label = { Text("Longitude") }, isError = lon.isNotBlank() && (lo == null || lo !in -180.0..180.0), keyboardOptions = num, modifier = Modifier.weight(1f))
    }
    error?.let { Spacer(Modifier.height(12.dp)); ResultBanner(it) }
    Spacer(Modifier.height(16.dp))
    PrimaryButton(
      "Save location",
      {
        val a = la ?: return@PrimaryButton
        val o = lo ?: return@PrimaryButton
        busy = true
        scope.launch {
          val r = HouseholdStore.setHomeLocation(home, place, a, o)
          busy = false
          if (r is AppGraph.ChangeResult.Failed) error = r else { onDone(r); onDismiss() }
        }
      },
      enabled = (la != null && lo != null && la in -90.0..90.0 && lo in -180.0..180.0) || busy,
      busy = busy,
    )
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Cancel", onDismiss, enabled = !busy)
  }
}

/**
 * Current weather at a home's saved location (quecweather/weather/user/now, as the official home
 * header shows it). Renders nothing when the home has no location or the weather can't be read.
 */
@Composable
fun WeatherCard(fid: String, modifier: Modifier = Modifier) {
  var weather by remember(fid) { mutableStateOf<Weather?>(null) }
  LaunchedEffect(fid) { weather = HouseholdStore.weather(fid).getOrNull() }
  val w = weather ?: return
  if (w.temperature == null && w.text == null) return
  Group(modifier) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(listOfNotNull(w.temperature?.let { "$it°C" }, w.text).joinToString("  "), style = Type.headline, color = Coolhome.colors.ink)
        val extra = listOfNotNull(w.humidity?.let { "Humidity $it%" }, w.aqi?.let { "AQI $it" + (w.category?.let { c -> " ($c)" } ?: "") }, w.pm25?.let { "PM2.5 $it" })
        if (extra.isNotEmpty()) Text(extra.joinToString(" · "), style = Type.caption, color = Coolhome.colors.inkSoft)
      }
      w.city?.let { Pill(it, Coolhome.colors.brand) }
    }
  }
}

/** Remove (creator) or leave (everyone else) a home, with the home's name typed back. */
@Composable
internal fun RemoveHomeSheet(home: Home, onDismiss: () -> Unit, onDone: (AppGraph.ChangeResult) -> Unit) {
  val owner = home.role == 1
  TypedConfirmSheet(
    if (owner) "Remove ${home.name}?" else "Leave ${home.name}?",
    if (owner)
      "Coolhome deletes everything set up in this home (\"All the data set will be deleted when you remove the home\"), and its members lose access. This can't be undone."
    else "Coolhome deletes the home's data for you (\"All the data set will be deleted when you leave the home\"), and you lose access to its ACs until someone invites you again.",
    home.name,
    if (owner) "Remove home" else "Leave home",
    action = { if (owner) HouseholdStore.deleteHome(home) else HouseholdStore.leaveHome(home) },
    onDismiss = onDismiss,
    onDone = onDone,
  )
}
