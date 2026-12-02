package net.coolhome.companion.data

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.coolhome.companion.DeviceRepository
import net.coolhome.companion.ModelProfile
import net.coolhome.core.StateStore
import net.coolhome.core.TargetTemperatureIntent
import org.json.JSONObject

/** What the UI may say about the link to the AC. Never claims more than the feedback proves. */
enum class Link {
  /** Repository paused (app in background) or not yet started. */
  Paused,
  Connecting,
  /** Cloud connected, waiting for the first genuine device report. */
  Awaiting,
  Responding,
  AcOffline,
  CloudDown,
  NoNetwork,
}

/** Last values the AC itself confirmed, persisted so the app opens instantly with real context. */
@Immutable
data class LastKnown(val values: Map<String, String>, val atMs: Long) {
  fun json(): String = JSONObject().put("at", atMs).put("v", JSONObject(values)).toString()

  companion object {
    fun parse(raw: String?): LastKnown? =
      try {
        if (raw == null) null
        else {
          val o = JSONObject(raw)
          val v = o.getJSONObject("v")
          LastKnown(v.keys().asSequence().associateWith { v.getString(it) }, o.getLong("at"))
        }
      } catch (_: Exception) {
        null
      }
  }
}

/**
 * Immutable view of one AC. Confirmed values come only from fresh device feedback, exactly as in
 * 0.4: `value()` returns null unless the field is CONFIRMED (and target is in the panel range).
 */
@Immutable
class AcState(
  val snapshot: StateStore.Snapshot?,
  val profile: ModelProfile?,
  val message: String,
  val live: Boolean,
  /** Locally requested target not yet confirmed by the AC (relative-tap intent). */
  val desiredTarget: Double?,
  val targetQueued: Boolean,
  val lastKnown: LastKnown?,
) {
  fun value(code: String): Any? {
    val s = snapshot ?: return null
    if (!live) return null
    val f = s.fields[code]
    val result = if (f != null && f.freshness == StateStore.Freshness.CONFIRMED) f.value else null
    if (code == "temp_set" && result is Number) {
      val t = result.toDouble()
      return when (value("temp_unit")?.toString()) {
        "0" -> if (t in 16.0..31.0) result else null
        "1" -> if (t in 61.0..88.0) result else null
        else -> null
      }
    }
    return result
  }

  /** Confirmed value, or else the last value the AC confirmed earlier (for muted display). */
  fun shown(code: String): Any? =
    value(code)
      ?: snapshot?.fields?.get(code)?.let { it.value ?: it.cachedValue }
      ?: lastKnown?.values?.get(code)?.let { raw ->
        when (code) {
          "switch" -> raw.toBooleanStrictOrNull()
          "temp_set",
          "room_temp" -> raw.toDoubleOrNull()
          else -> raw
        }
      }

  fun isConfirmed(code: String) = value(code) != null

  val link: Link
    get() {
      val s = snapshot
      if (!live || s == null) return if (lastKnown != null || s != null) Link.Paused else Link.Connecting
      if (message.startsWith("Phone network unavailable")) return Link.NoNetwork
      if (s.cloud != StateStore.Cloud.CONNECTED)
        return if (s.cloud == StateStore.Cloud.UNKNOWN) Link.Connecting else Link.CloudDown
      return when (s.connectivity) {
        StateStore.Connectivity.OFFLINE -> Link.AcOffline
        else ->
          if (value("switch") != null || value("room_temp") != null) Link.Responding
          else Link.Awaiting
      }
    }

  val controllable: Boolean
    get() = link == Link.Responding

  fun supported(code: String): Boolean {
    val p = profile ?: return false
    val s = snapshot ?: return false
    if (!controllable) return false
    val prop = p.properties[code] ?: return false
    val cap = s.capabilities[code] ?: return false
    return prop.controlEnabled &&
      cap.writable &&
      value(code) != null &&
      (code != "temp_set" || value("temp_unit")?.toString() == "0")
  }

  fun options(code: String): List<Pair<String, String>> =
    profile?.properties?.get(code)?.enums?.entries?.map { it.key to it.value } ?: emptyList()

  fun label(code: String, raw: Any?): String {
    if (raw == null) return "—"
    if (raw is Boolean) return if (raw) "On" else "Off"
    val key = raw.toString()
    return friendly(code, key) ?: profile?.properties?.get(code)?.enums?.get(key) ?: key
  }

  fun pending(code: String): StateStore.Command? =
    snapshot?.commands?.lastOrNull { it.field == code && it.isPending }

  val anyPending: Boolean
    get() = snapshot?.commands?.any { it.isPending } == true || targetQueued

  /** Most recent command failure, if it is newer than every pending command. */
  val lastFailure: StateStore.Command?
    get() {
      val cmds = snapshot?.commands ?: return null
      if (cmds.any { it.isPending }) return null
      val latest = cmds.lastOrNull() ?: return null
      return if (
        latest.status == StateStore.CommandStatus.FAILED ||
          latest.status == StateStore.CommandStatus.TIMED_OUT ||
          latest.status == StateStore.CommandStatus.CANCELLED
      )
        latest
      else null
    }

  val power: Boolean?
    get() = value("switch") as? Boolean

  val target: Double?
    get() = (value("temp_set") as? Number)?.toDouble()

  val room: Double?
    get() = (value("room_temp") as? Number)?.toDouble()

  val fahrenheit: Boolean
    get() = value("temp_unit")?.toString() == "1"

  val lastConfirmedAtMs: Long
    get() = snapshot?.lastConfirmedAtMs ?: 0

  companion object {
    val Empty = AcState(null, null, "", false, null, false, null)

    /** Short plain labels; vendor names like "Dehum." and "13 Left Swing" read poorly. */
    fun friendly(code: String, key: String): String? =
      when (code) {
        "mode" ->
          when (key) {
            "0" -> "Auto"
            "1" -> "Cool"
            "2" -> "Heat"
            "3" -> "Dry"
            "4" -> "Fan"
            else -> null
          }
        "fan_speed" ->
          when (key) {
            "0" -> "Auto"
            "1" -> "Low"
            "3" -> "Medium"
            "5" -> "High"
            else -> null
          }
        "fan_type" ->
          when (key) {
            "0" -> "Fixed"
            "1" -> "Swing"
            "2" -> "Soft air"
            "9" -> "Ceiling"
            "10" -> "Floor"
            else -> null
          }
        "horizontal" ->
          when (key) {
            "0" -> "Fixed"
            "1" -> "Swing"
            "2" -> "Left"
            "3" -> "Right"
            else -> null
          }
        else -> null
      }
  }
}

/** Anything the device screens can drive: the real cloud controller or the debug demo. */
abstract class Ac : AutoCloseable {
  abstract val id: String
  protected val intent = TargetTemperatureIntent()
  protected val _state = MutableStateFlow(AcState.Empty)
  val state: StateFlow<AcState> = _state.asStateFlow()

  abstract fun send(code: String, value: Any)

  protected abstract fun isQueued(code: String): Boolean

  abstract fun refresh()

  abstract fun setActive(active: Boolean)

  fun toggle(code: String) {
    val s = _state.value
    if (!s.supported(code)) return
    send(code, s.value(code) != true)
  }

  /** Relative step (±0.5) built on the latest requested target, as in 0.4. */
  fun step(delta: Double): Boolean {
    val s = _state.value
    val confirmed = s.target ?: return false
    if (!s.supported("temp_set")) return false
    val base = intent.desired() ?: confirmed
    val next = intent.adjust(confirmed, delta, 16.0, 31.0)
    if (Math.abs(next - base) < 1e-7) return false
    send("temp_set", next)
    _state.value = _state.value.copyWith(desiredTarget = intent.desired(), targetQueued = isQueued("temp_set"))
    return true
  }

  /** Absolute target from the dial; routed through the same intent so taps stay coherent. */
  fun setTarget(target: Double): Boolean {
    val confirmed = _state.value.target ?: return false
    val base = intent.desired() ?: confirmed
    val snapped = (Math.round(target * 2) / 2.0).coerceIn(16.0, 31.0)
    return step(snapped - base)
  }
}

/**
 * Owns one [DeviceRepository] for the app session so screens share one warm stream instead of
 * reconnecting on every navigation. Active only while the app is in the foreground.
 */
class AcController(
  context: Context,
  token: String,
  val pk: String,
  val dk: String,
  private val store: LastKnownStore,
) : Ac() {
  override val id = "$pk:$dk"
  private var live = false
  private val repository: DeviceRepository

  init {
    _state.value = AcState.Empty.copyWith(lastKnown = store.load(id))
    repository = DeviceRepository(context.applicationContext, token, pk, dk) { s, p, m -> onChanged(s, p, m) }
    live = true
  }

  private fun onChanged(s: StateStore.Snapshot, p: ModelProfile?, m: String) {
    val reported = (s.fields["temp_set"]?.takeIf { it.freshness == StateStore.Freshness.CONFIRMED }?.value as? Number)?.toDouble()
    intent.reconcile(reported, repository.hasOutstanding("temp_set"))
    val next = AcState(s, p, m, live, intent.desired(), intent.desired() != null && repository.isQueued("temp_set"), _state.value.lastKnown)
    _state.value = next.copyWith(lastKnown = remember(next) ?: next.lastKnown)
  }

  private fun remember(s: AcState): LastKnown? {
    val codes = listOf("switch", "temp_set", "room_temp", "mode", "fan_speed", "temp_unit")
    val confirmed = codes.mapNotNull { c -> s.value(c)?.let { c to it.toString() } }.toMap()
    if (confirmed.isEmpty()) return null
    val merged = (s.lastKnown?.values ?: emptyMap()) + confirmed
    val at = s.lastConfirmedAtMs.takeIf { it > 0 } ?: System.currentTimeMillis()
    val lk = LastKnown(merged, at)
    if (lk.values != s.lastKnown?.values) store.save(id, lk)
    return lk
  }

  override fun setActive(active: Boolean) {
    live = active
    repository.active(active)
    // active(false) resets the repository without publishing; never keep showing it as live.
    if (!active) _state.value = _state.value.copyWith(live = false)
  }

  override fun refresh() = repository.refresh()

  override fun send(code: String, value: Any) = repository.command(code, value)

  override fun isQueued(code: String) = repository.isQueued(code)

  override fun close() {
    repository.close()
  }
}

internal fun AcState.copyWith(
  live: Boolean = this.live,
  desiredTarget: Double? = this.desiredTarget,
  targetQueued: Boolean = this.targetQueued,
  lastKnown: LastKnown? = this.lastKnown,
) = AcState(snapshot, profile, message, live, desiredTarget, targetQueued, lastKnown)

class LastKnownStore(context: Context) {
  private val prefs = context.getSharedPreferences("last-known", Context.MODE_PRIVATE)

  fun load(id: String) = LastKnown.parse(prefs.getString(id, null))

  fun save(id: String, value: LastKnown) {
    prefs.edit().putString(id, value.json()).apply()
  }

  fun clear() = prefs.edit().clear().apply()
}
