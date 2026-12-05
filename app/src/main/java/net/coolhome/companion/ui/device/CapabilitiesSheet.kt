package net.coolhome.companion.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import net.coolhome.companion.ModelProfile
import net.coolhome.companion.data.AcState
import net.coolhome.companion.data.AppGraph
import net.coolhome.companion.data.Device
import net.coolhome.companion.data.DeviceDetails
import net.coolhome.companion.data.RoutinesStore
import net.coolhome.companion.data.formatTemp
import net.coolhome.companion.ui.components.Group
import net.coolhome.companion.ui.components.GroupDivider
import net.coolhome.companion.ui.components.ListRow
import net.coolhome.companion.ui.components.Pill
import net.coolhome.companion.ui.components.SectionLabel
import net.coolhome.companion.ui.components.Sheet
import net.coolhome.companion.ui.theme.Coolhome
import net.coolhome.companion.ui.theme.Type

/**
 * Everything the cloud tells us about this AC: device and module details (as on the official app's
 * device-info page, plus what it fetches but doesn't show), the settings the AC reports, and every
 * feature the model's schema lists — marked by whether this AC has ever reported it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CapabilitiesSheet(s: AcState, deviceId: String, onDismiss: () -> Unit) {
  val devices by AppGraph.devices.collectAsStateWithLifecycle()
  val device = devices.devices.firstOrNull { it.id == deviceId }
  var details by remember { mutableStateOf<DeviceDetails?>(null) }
  var detailsError by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(device?.id) {
    if (device != null)
      AppGraph.deviceDetails(device).onSuccess { details = it }.onFailure { detailsError = "Couldn't load module details: ${it.message ?: "no connection"}" }
  }

  Sheet(onDismiss, title = "About this AC", subtitle = "Everything Coolhome reports about this unit. Controls appear only when this model declares them and the AC has reported a value for them.") {
    if (device != null) {
      SectionLabel("Device")
      Group { DeviceRows(device, details, s) }
      detailsError?.let {
        Spacer(Modifier.height(6.dp))
        Text(it, style = Type.caption, color = Coolhome.colors.inkFaint, modifier = Modifier.padding(horizontal = 8.dp))
      }
      Spacer(Modifier.height(24.dp))
    }

    val profile = s.profile
    val props = profile?.properties?.values?.toList().orEmpty()
    val enabled = props.filter { it.controlEnabled }
    val reported = props.filter { !it.controlEnabled && s.value(it.code) != null && it.code !in HIDDEN }
    // STRUCT reports (alarms) live outside the state store; they're shown under Alarms instead.
    val listedOnly = props.filter { !it.controlEnabled && s.value(it.code) == null && it.code !in HIDDEN && it.dataType != "STRUCT" }

    SectionLabel("Available controls")
    if (enabled.isEmpty()) Text("Waiting for the AC to report its controls.", style = Type.caption, color = Coolhome.colors.inkSoft)
    else
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        enabled.forEach { Pill(RoutinesStore.settingName(it.code, it.name), Coolhome.colors.brand) }
      }

    if (reported.isNotEmpty()) {
      Spacer(Modifier.height(24.dp))
      SectionLabel("Reported by your AC")
      Group {
        reported.forEachIndexed { i, p ->
          if (i > 0) GroupDivider(16.dp)
          ListRow(label(p), subtitle = valueText(p, s.value(p.code)) + (readOnlyWhy(p.code)?.let { " · $it" } ?: ""), chevron = false)
        }
      }
    }

    if (!s.controllable && profile != null) {
      Spacer(Modifier.height(24.dp))
      Text("Connect to the AC to see which of this model's other features it reports.", style = Type.caption, color = Coolhome.colors.inkSoft)
    } else if (listedOnly.isNotEmpty()) {
      Spacer(Modifier.height(24.dp))
      SectionLabel("Listed for this model, unconfirmed on your AC")
      Text(
        "The model's schema includes these, but Coolhome has never received a value for them from your AC, so they may be for other units in the range. They're listed rather than shown as buttons, so nothing is sent to an AC that may not support them.",
        style = Type.caption,
        color = Coolhome.colors.inkSoft,
      )
      Spacer(Modifier.height(10.dp))
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listedOnly.forEach { Pill(label(it), Coolhome.colors.inkSoft) }
      }
    }

    // Gear/power-limit has no official panel UI; when a model declares and reports one it appears
    // under More settings like any other setting (universal panel rules).
    val gear = props.any { p -> GEAR.any { p.code.contains(it) } }
    val energy = AcState.ENERGY.any { (s.value(it) as? Number)?.toDouble()?.let { v -> v != 0.0 } == true }
    if (!gear || !energy) {
      Spacer(Modifier.height(24.dp))
      SectionLabel("Not available on this model")
      Group {
        if (!gear) ListRow("Gear control", subtitle = "This model doesn't declare a gear or power-limit setting.", chevron = false)
        if (!gear && !energy) GroupDivider(16.dp)
        if (!energy) ListRow("Energy readings", subtitle = "This AC hasn't reported power use or running time. Coolhome has no usage-chart parameters for this AC, so only live readings are shown when reported.", chevron = false)
      }
    }
    Spacer(Modifier.height(24.dp))
    Column {
      SectionLabel("Connection")
      Text(s.message.ifBlank { "—" }, style = Type.caption, color = Coolhome.colors.inkSoft)
    }
    Spacer(Modifier.height(16.dp))
  }
}

@Composable
private fun DeviceRows(d: Device, details: DeviceDetails?, s: AcState) {
  fun reported(code: String) = s.value(code)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
  val rows = buildList {
    add("Model" to d.product)
    // Model identifiers the AC reports about itself (TSL device_short_code / device_id).
    reported("device_short_code")?.let { add("Model number" to it) }
    (reported("device_id") ?: details?.modelId)?.let { add("Model ID" to it) }
    reported("air_conditio_program_ver_num")?.let { add("AC firmware" to it) }
    reported("protocol_version")?.let { add("AC protocol version" to it) }
    d.reportedOnline?.let { online ->
      val since = if (online) d.lastOnlineMs else d.lastOfflineMs
      add("Cloud status" to ((if (online) "Online" else "Offline") + (since?.let { " since ${dateTime(it)}" } ?: "")))
    }
    (details?.signalDbm ?: d.signalDbm)?.let { add("Wi-Fi signal" to signal(it)) }
    d.mac?.let { add("MAC address" to it) }
    details?.firmware?.let { add("Wi-Fi module firmware" to it) }
    details?.module?.let { m -> add("Wi-Fi module" to (m + (details.sdkVersion?.let { " · SDK $it" } ?: ""))) }
    details?.protocolVersions?.let { add("Protocol versions" to it) }
    d.activatedMs?.let { add("First activated" to dateTime(it)) }
    d.addedMs?.let { add("Added to this account" to dateTime(it)) }
    if (d.shareCode != null) add("Access" to "Shared with you by another account")
    add("Product / device key" to "${d.pk} / ${d.dk}")
  }
  rows.forEachIndexed { i, (k, v) ->
    if (i > 0) GroupDivider(16.dp)
    ListRow(k, subtitle = v, chevron = false)
  }
}

private val GEAR = listOf("gear", "power_limit", "energy_level", "power_level")

/** Codes never worth listing: inspection/diagnostic internals and raw identifiers shown above. */
private val HIDDEN = setOf("examination_mode", "examination_score", "device_id", "device_short_code", "protocol_version", "air_conditio_program_ver_num")

private fun label(p: ModelProfile.Property): String =
  when (p.code) {
    "diy_sleep_switch" -> "Custom sleep curve"
    "temp_unit" -> "Temperature unit"
    "sterilize" -> "57 °C self-clean (sterilise)"
    "cleaning" -> "Self-clean"
    "load_power_consumption" -> "Power consumption"
    "air_conditioning_buzzer" -> "Beep"
    "new_trend" -> "Fresh air"
    "temp_display_mode" -> "Temperature shown on display"
    else -> RoutinesStore.settingName(p.code, p.name)
  }

private fun valueText(p: ModelProfile.Property, v: Any?): String =
  when {
    v == null -> "—"
    v is Boolean -> if (v) "On" else "Off"
    p.code == "temp_unit" -> when (v.toString()) { "0" -> "Celsius (°C)"; "1" -> "Fahrenheit (°F)"; else -> p.enums[v.toString()] ?: v.toString() }
    p.enums.isNotEmpty() -> AcState.friendly(p.code, v.toString()) ?: p.enums[v.toString()] ?: v.toString()
    v is Number && p.code == "temp_set" -> formatTemp(v.toDouble()) + "°"
    v is Number -> formatTemp(v.toDouble()) + (p.unit.takeIf { it.isNotBlank() && it != "null" }?.let { " $it" } ?: "")
    else -> v.toString()
  }

private fun readOnlyWhy(code: String): String? =
  when (code) {
    "temp_unit" -> "this model's unit isn't verified as changeable from the app; set it on the remote"
    "diy_sleep_switch" -> "on while a sleep curve runs (Sleep curves, on the AC screen)"
    else -> null
  }

private fun signal(dbm: Int): String {
  val q = when {
    dbm >= -55 -> "excellent"
    dbm >= -67 -> "good"
    dbm >= -75 -> "fair"
    else -> "weak"
  }
  return "$dbm dBm ($q)"
}

private fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
