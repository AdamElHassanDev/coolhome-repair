package net.coolhome.companion.pairing

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.coolhome.companion.SessionHolder
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.ui.components.Banner
import net.coolhome.companion.ui.components.EmptyState
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.PrimaryButton
import net.coolhome.companion.ui.components.SecondaryButton
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.components.Spinner
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Radii
import net.coolhome.companion.ui.theme.Type
import org.json.JSONArray

private data class Country(val name: String, val mcc: String)

private fun countries(context: Context): List<Country> =
  runCatching {
    val a = JSONArray(context.assets.open("countries.json").bufferedReader().readText())
    (0 until a.length()).map { a.getJSONObject(it).let { o -> Country(o.getString("n"), o.getString("m")) } }
  }.getOrDefault(emptyList())

private fun permissions(): Array<String> =
  if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION)
  else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

private fun granted(context: Context) = permissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

@Suppress("DEPRECATION")
private fun currentSsid(context: Context): String {
  val wm = context.applicationContext.getSystemService(WifiManager::class.java) ?: return ""
  val s = runCatching { wm.connectionInfo?.ssid }.getOrNull()?.trim('"') ?: return ""
  return if (s == "<unknown ssid>") "" else s
}

private fun phoneMcc(context: Context): String? {
  val tm = context.getSystemService(TelephonyManager::class.java) ?: return null
  return listOf(tm.networkOperator, tm.simOperator).firstOrNull { it != null && it.length >= 3 }?.substring(0, 3)
}

/**
 * Adds a new AC over Bluetooth, exactly as the official app does: find it, send it your Wi-Fi and
 * Coolhome's server address, then bind it to this account and set its time zone.
 */
@Composable
fun AddDeviceScreen(onClose: () -> Unit, onAdded: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val pairer = remember { BlePairer(context.applicationContext) }
  val prefs = remember { context.getSharedPreferences("add-device", Context.MODE_PRIVATE) }
  val countryList = remember { countries(context) }
  var step by remember { mutableIntStateOf(0) }
  var ready by remember { mutableStateOf(granted(context)) }
  val found = remember { mutableStateListOf<Pair<FoundAc, String>>() }
  val rejected = remember { mutableStateListOf<String>() }
  var chosen by remember { mutableStateOf<Pair<FoundAc, String>?>(null) }
  var ssid by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var mcc by remember { mutableStateOf(prefs.getString("mcc", null) ?: phoneMcc(context) ?: "") }
  var pickCountry by remember { mutableStateOf(false) }
  var acceptShare by remember { mutableStateOf(false) }
  var roomFor by remember { mutableStateOf<Triple<String, String, String>?>(null) }
  var status by remember { mutableStateOf("") }
  var error by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf(false) }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ready = granted(context) }

  DisposableEffect(Unit) { onDispose { pairer.stopScan() } }
  BackHandler(enabled = !busy) { if (step in 1..2) { pairer.stopScan(); step-- } else onClose() }

  fun scan() {
    found.clear(); rejected.clear(); error = null
    val tokens = SessionHolder.activeId()?.let { SessionHolder.tokens(it) } ?: return
    val client = QuecProvisionClient(tokens)
    pairer.startScan(onFound = { ac ->
      val key = ac.advert.pk + ":" + ac.advert.dk
      if (found.any { it.first.advert.pk + ":" + it.first.advert.dk == key } || key in rejected) return@startScan
      rejected += key // until the cloud accepts the product (the official listing gate)
      scope.launch {
        val info = withContext(Dispatchers.IO) { runCatching { client.productInfo(ac.advert.pk, null) }.getOrNull() } ?: return@launch
        val name = (info.optString("productName").ifBlank { "Air conditioner" }) + "_" + ac.advert.dk.takeLast(4).uppercase(Locale.ROOT)
        rejected.remove(key)
        found += ac to name
      }
    }, onError = { error = it })
  }

  Column(Modifier.fillMaxSize().background(Coolhome.colors.page).statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal = 24.dp)) {
    Text(if (step in 1..2) "Back" else "Close", style = Type.captionStrong, color = Coolhome.colors.brand,
      modifier = Modifier.padding(top = 8.dp).clip(Radii.pill).clickable(enabled = !busy) { if (step in 1..2) { pairer.stopScan(); step-- } else onClose() }.padding(10.dp))
    Spacer(Modifier.height(16.dp))
    Text("Add an air conditioner", style = Type.display, color = Coolhome.colors.ink)
    Spacer(Modifier.height(16.dp))
    when (step) {
      0 -> Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(
          "1. Plug in the AC and switch it on.\n2. Put it in pairing mode: on most remotes, press the display/LED button 6 times or hold it for a few seconds until the AC beeps. Its Wi-Fi symbol should flash.\n3. Keep your phone near the AC and connected to the 2.4 GHz Wi-Fi it should use.",
          style = Type.body, color = Coolhome.colors.inkSoft,
        )
        Spacer(Modifier.height(16.dp))
        Text("The app needs Bluetooth and location access to find the AC and read your Wi-Fi name. Nothing is shared except with Coolhome.", style = Type.caption, color = Coolhome.colors.inkFaint)
        error?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
        Spacer(Modifier.height(24.dp))
        PrimaryButton("Start", {
          error = null
          val lm = context.getSystemService(LocationManager::class.java)
          when {
            !pairer.available -> error = "This phone has no Bluetooth."
            !granted(context) -> launcher.launch(permissions())
            !pairer.enabled -> { error = "Turn on Bluetooth."; runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } }
            lm != null && !lm.isLocationEnabled -> { error = "Turn on Location so the app can find the AC and read your Wi-Fi name."; runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } }
            else -> { ssid = currentSsid(context); password = prefs.getString("pw:$ssid", "") ?: ""; step = 1; scan() }
          }
        })
        if (!ready) Text("You'll be asked for permission first.", style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(12.dp))
        net.coolhome.companion.ui.household.ScanAcQrButton(Modifier.fillMaxWidth(), onAdded = { onAdded("The AC was added to your account.") })
        Spacer(Modifier.height(8.dp))
        SecondaryButton("I have a share code", { acceptShare = true })
      }
      1 -> Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Spinner()
          Text("  Looking for ACs in pairing mode…", style = Type.body, color = Coolhome.colors.inkSoft)
        }
        error?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
        Spacer(Modifier.height(16.dp))
        if (found.isEmpty())
          EmptyState(Icons.Rounded.Bluetooth, "Nothing found yet", "Make sure the AC is in pairing mode (Wi-Fi symbol flashing) and within a few metres. ACs already on Wi-Fi don't show up.")
        else
          LazyColumn(Modifier.heightIn(max = 480.dp)) {
            items(found, key = { it.first.advert.pk + it.first.advert.dk }) { (ac, name) ->
              Group(Modifier.padding(vertical = 4.dp)) {
                ListRow(name, subtitle = "Signal ${ac.rssi} dBm", icon = Icons.Rounded.AcUnit, onClick = { pairer.stopScan(); chosen = ac to name; step = 2 })
              }
            }
          }
      }
      2 -> Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("Which Wi-Fi should ${chosen?.second ?: "the AC"} use? It must be 2.4 GHz.", style = Type.body, color = Coolhome.colors.inkSoft)
        Spacer(Modifier.height(16.dp))
        val colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Coolhome.colors.brand, focusedContainerColor = Coolhome.colors.surface, unfocusedContainerColor = Coolhome.colors.surface)
        OutlinedTextField(ssid, { ssid = it }, label = { Text("Wi-Fi name") }, singleLine = true, shape = Radii.control, colors = colors, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(password, { password = it }, label = { Text("Wi-Fi password") }, singleLine = true, shape = Radii.control, colors = colors,
          visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        Group {
          ListRow("Country", subtitle = countryList.firstOrNull { it.mcc == mcc }?.name ?: "Choose your country (sets the Coolhome server region)", onClick = { pickCountry = true })
        }
        error?.let { Spacer(Modifier.height(12.dp)); Banner(it, Coolhome.colors.danger) }
        Spacer(Modifier.height(24.dp))
        PrimaryButton("Connect", {
          val target = chosen ?: return@PrimaryButton
          if (ssid.isBlank()) { error = "Enter the Wi-Fi name."; return@PrimaryButton }
          if (!mcc.matches(Regex("[0-9]{3}"))) { error = "Choose your country."; return@PrimaryButton }
          error = null; busy = true; step = 3
          prefs.edit().putString("mcc", mcc).putString("pw:$ssid", password).apply()
          scope.launch {
            try {
              val tokens = SessionHolder.activeId()?.let { SessionHolder.tokens(it) } ?: throw IllegalStateException("Signed out")
              val client = QuecProvisionClient(tokens)
              status = "Getting Coolhome's server address…"
              val boot = withContext(Dispatchers.IO) { client.bootstrap(mcc) }
              val url = QuecProvisionClient.address(boot, target.first.advert.endpointType())
              val payload = QuecBleCodec.wifiConfig(ssid, password, url, if (url != null) mcc.toInt() else null)
              val reply = pairer.provision(target.first, payload) { status = it }
              status = "Adding it to your account…"
              val deadline = System.currentTimeMillis() + 120_000
              var bound = false
              while (!bound && System.currentTimeMillis() < deadline) {
                bound = withContext(Dispatchers.IO) { runCatching { client.bind(reply.pk, reply.dk, reply.authCode, target.second, target.first.advert.capabilities(), null) }.getOrDefault(false) }
                if (!bound) delay(2000)
              }
              if (!bound) throw IllegalStateException("The AC got your Wi-Fi details but didn't come online within 2 minutes. Check the password and that the network is 2.4 GHz, then try again.")
              val offset = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
              withContext(Dispatchers.IO) { runCatching { client.setTimeZone(reply.pk, reply.dk, QuecBleCodec.timeZone(offset)) } }
              AppGraph.refreshDevices(quiet = true)
              roomFor = Triple(reply.pk, reply.dk, "${target.second} was added.")
            } catch (e: Exception) {
              error = e.message ?: "Setup failed."
              step = 2
            } finally {
              busy = false
            }
          }
        })
      }
      else -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        Spinner()
        Spacer(Modifier.height(20.dp))
        Text(status, style = Type.body, color = Coolhome.colors.inkSoft)
        Spacer(Modifier.height(12.dp))
        Text("This can take up to 2 minutes. Keep the app open.", style = Type.caption, color = Coolhome.colors.inkFaint)
      }
    }
  }

  roomFor?.let { (pk, dk, msg) ->
    net.coolhome.companion.ui.household.AssignRoomSheet(pk, dk, onDone = { roomFor = null; onAdded(msg) })
  }
  if (acceptShare) net.coolhome.companion.ui.household.AcceptShareSheet(onDismiss = { acceptShare = false; AppGraph.refreshDevices(quiet = true) })
  if (pickCountry)
    Sheet({ pickCountry = false }, title = "Country") {
      LazyColumn(Modifier.heightIn(max = 520.dp)) {
        items(countryList, key = { it.name }) { c ->
          ListRow(c.name, chevron = false, onClick = { mcc = c.mcc; pickCountry = false })
          GroupDivider(16.dp)
        }
      }
    }
}
