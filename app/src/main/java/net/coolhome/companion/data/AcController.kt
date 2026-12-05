package net.coolhome.companion.data

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.coolhome.companion.DeviceRepository
import net.coolhome.companion.ModelProfile
import net.coolhome.companion.PanelBodies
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
  /** Last valid STRUCT reports (e.g. `fault`), which the state store can't hold. Read only. */
  val structs: Map<String, ModelProfile.Observation> = emptyMap(),
  /** Latest WARN/ERROR device event (e.g. fault_event), if any. */
  val alarm: DeviceRepository.Alarm? = null,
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
      // Official-panel switches may never be echoed by the AC; they're shown as unconfirmed.
      (value(code) != null || code in PANEL_SWITCHES || code.endsWith("_more")) &&
      (code != "temp_set" || value("temp_unit")?.toString().let { it == "0" || it == "1" })
  }

  /**
   * The AC reported this setting recently, but with a value its schema doesn't list (e.g. an
   * undocumented airflow direction). It can still be changed to a listed value.
   */
  fun unrecognised(code: String): Boolean =
    live && snapshot?.fields?.get(code)?.freshness == StateStore.Freshness.INVALID

  /** [supported], or reported with an unrecognised value (so the user can pick a known one). */
  fun changeable(code: String): Boolean {
    if (supported(code)) return true
    if (!controllable || !unrecognised(code)) return false
    val prop = profile?.properties?.get(code) ?: return false
    val cap = snapshot?.capabilities?.get(code) ?: return false
    return prop.controlEnabled && cap.writable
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

  /** The AC's temperature unit ("0" °C, "1" °F): confirmed, else last known, else null. */
  val unit: String?
    get() = (value("temp_unit") ?: shown("temp_unit"))?.toString()?.takeIf { it == "0" || it == "1" }

  /** Unit for display; °C until the AC has ever said otherwise. */
  val displayUnit: String
    get() = unit ?: "0"

  val unitSymbol: String
    get() = if (displayUnit == "1") "°F" else "°C"

  /** Set-point bounds and step of the official dial (module 933): 16–31 / 0.5 or 61–88 / 1. */
  val targetMin: Double
    get() = if (displayUnit == "1") 61.0 else 16.0

  val targetMax: Double
    get() = if (displayUnit == "1") 88.0 else 31.0

  val targetStep: Double
    get() = if (displayUnit == "1") 1.0 else 0.5

  /** A set-point in either unit shown in the AC's unit, as the panel does (parseTemperature). */
  fun targetShown(t: Double): Double = PanelBodies.inUnit(t, displayUnit)

  /** room_temp is always °C; in °F the panel shows (t × 1.8 + 32) to one decimal (module 1269). */
  fun roomShown(celsius: Double): Double = PanelBodies.roomInUnit(celsius, displayUnit)

  /** The confirmed, else last known, target in the AC's unit. */
  val shownTarget: Double?
    get() = (target ?: (shown("temp_set") as? Number)?.toDouble())?.let(::targetShown)

  /** The confirmed, else last known, room temperature in the AC's unit. */
  val shownRoom: Double?
    get() = (room ?: (shown("room_temp") as? Number)?.toDouble())?.let(::roomShown)

  val lastConfirmedAtMs: Long
    get() = snapshot?.lastConfirmedAtMs ?: 0

  /**
   * Raised alarms: members of a reported fault/alarm STRUCT that are true (or non-zero), named
   * from the product TSL (e.g. "Indoor Fan Fault"). Empty when none are raised or none reported.
   */
  val faults: List<String>
    get() {
      val p = profile ?: return emptyList()
      val reported = structs.values.filter { isAlarmStruct(it.code) }.flatMap { p.raisedMembers(it.code, it.value) }
      return (reported + (liveAlarm?.let { a -> a.messages.ifEmpty { listOf(a.name) } } ?: emptyList())).distinct()
    }

  /**
   * A WARN/ERROR event counts until a newer fault report supersedes it (the AC re-reports its fault
   * group every minute while connected), and for at most 30 minutes.
   */
  private val liveAlarm: DeviceRepository.Alarm?
    get() {
      val a = alarm ?: return null
      val newer = structs.values.any { isAlarmStruct(it.code) && it.reportedAtMs > a.atMs }
      return if (newer || System.currentTimeMillis() - a.atMs > 30 * 60_000) null else a
    }

  /** When the fault report or alarm shown by [faults] was taken (ms), or 0. */
  val faultsAtMs: Long
    get() = maxOf(structs.values.filter { isAlarmStruct(it.code) }.maxOfOrNull { it.reportedAtMs } ?: 0, liveAlarm?.atMs ?: 0)

  /** Writable "More settings" controls (official universal-panel rules), in TSL order. */
  val genericControls: List<ModelProfile.Property>
    get() {
      val p = profile ?: return emptyList()
      return p.properties.values.filter {
        it.code != DeviceRepository.COUNTDOWN && it.controlEnabled && DeviceRepository.isGeneric(it) && value(it.code) != null
      }
    }

  /** Reported read-only values not shown elsewhere (TEXT, numbers, choices), in TSL order. */
  val genericReadings: List<ModelProfile.Property>
    get() {
      val p = profile ?: return emptyList()
      return p.properties.values.filter {
        !it.controlEnabled &&
          it.code !in DeviceRepository.HANDLED &&
          it.code !in ENERGY &&
          it.dataType != "STRUCT" &&
          !ModelProfile.isDenied(it.code) &&
          value(it.code) != null
      }
    }

  /** Reported STRUCTs other than alarms, for a read-only breakdown. */
  val otherStructs: List<ModelProfile.Observation>
    get() = structs.values.filter { !isAlarmStruct(it.code) && !ModelProfile.isDenied(it.code) }

  companion object {
    val Empty = AcState(null, null, "", false, null, false, null)

    /** Energy readings shown as a live reading (no official chart parameters are known). */
    val ENERGY: Set<String> = DeviceRepository.ENERGY

    fun isAlarmStruct(code: String): Boolean {
      val c = code.lowercase()
      return c.contains("fault") || c.contains("alarm") || c.contains("error") || c.contains("warn")
    }

    /** Switches from the official panel's More sheet (see DeviceRepository.PANEL_BOOL). */
    val PANEL_SWITCHES = setOf("health", "dry", "cleaning", "sterilize", "heat")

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
            "2" -> "Med-low"
            "3" -> "Medium"
            "4" -> "Med-high"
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

  /** Called before a manual change that stops a running sleep curve (set by AppGraph). */
  var onCurveStopper: ((String) -> Unit)? = null

  protected abstract fun isQueued(code: String): Boolean

  abstract fun refresh()

  abstract fun setActive(active: Boolean)

  /**
   * The AC's alarm/fault history as the official AlarmFaultPage lists it (messages of type 2),
   * newest first. Blocking: call off the main thread. Null when unavailable here (demo).
   */
  open fun faultHistory(page: Int): List<PanelBodies.FaultRecord>? = null

  fun toggle(code: String) {
    val s = _state.value
    if (!s.supported(code)) return
    send(code, (s.value(code) ?: s.shown(code)) != true)
  }

  /** Relative step (± the unit's step) built on the latest requested target, as in 0.4. */
  fun step(delta: Double): Boolean {
    val s = _state.value
    val confirmed = s.target ?: return false
    if (!s.supported("temp_set")) return false
    val base = intent.desired() ?: confirmed
    val next = intent.adjust(confirmed, delta, s.targetMin, s.targetMax)
    if (Math.abs(next - base) < 1e-7) return false
    send("temp_set", next)
    _state.value = _state.value.copyWith(desiredTarget = intent.desired(), targetQueued = isQueued("temp_set"))
    return true
  }

  /** One step of the unit's grid: ±0.5 °C or ±1 °F. */
  fun stepUp(): Boolean = step(_state.value.targetStep)

  fun stepDown(): Boolean = step(-_state.value.targetStep)

  /** Absolute target from the dial; routed through the same intent so taps stay coherent. */
  fun setTarget(target: Double): Boolean {
    val s = _state.value
    val confirmed = s.target ?: return false
    val base = intent.desired() ?: confirmed
    val snapped = (Math.round(target / s.targetStep) * s.targetStep).coerceIn(s.targetMin, s.targetMax)
    return step(snapped - base)
  }

  /** Forget a requested target when the unit changes: it was in the other unit. */
  protected fun resetTargetOnUnitChange(previous: AcState, next: StateStore.Snapshot) {
    val before = previous.snapshot?.fields?.get("temp_unit")?.value
    val after = next.fields["temp_unit"]?.value
    if (before != null && after != null && before != after) intent.reconcile(null, false)
  }
}

/**
 * Owns one [DeviceRepository] for the app session so screens share one warm stream instead of
 * reconnecting on every navigation. Active only while the app is in the foreground.
 */
class AcController(
  context: Context,
  private val tokens: net.coolhome.companion.TokenSource,
  val pk: String,
  val dk: String,
  private val store: LastKnownStore,
) : Ac() {
  override val id = "$pk:$dk"
  private var live = false
  private val repository: DeviceRepository

  init {
    _state.value = AcState.Empty.copyWith(lastKnown = store.load(id))
    repository = DeviceRepository(context.applicationContext, tokens, pk, dk) { s, p, m -> onChanged(s, p, m) }
    live = true
  }

  private fun onChanged(s: StateStore.Snapshot, p: ModelProfile?, m: String) {
    resetTargetOnUnitChange(_state.value, s)
    val reported = (s.fields["temp_set"]?.takeIf { it.freshness == StateStore.Freshness.CONFIRMED }?.value as? Number)?.toDouble()
    intent.reconcile(reported, repository.hasOutstanding("temp_set"))
    val next = AcState(s, p, m, live, intent.desired(), intent.desired() != null && repository.isQueued("temp_set"), _state.value.lastKnown, repository.structs(), repository.alarm())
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
    // Shown as live (Connecting…) straight away on resume, not as paused until the first event.
    _state.value = _state.value.copyWith(live = active)
  }

  override fun refresh() = repository.refresh()

  override fun send(code: String, value: Any) {
    if (code in net.coolhome.companion.DeviceRepository.CURVE_STOPPERS) onCurveStopper?.invoke(code)
    repository.command(code, value)
  }

  override fun isQueued(code: String) = repository.isQueued(code)

  override fun faultHistory(page: Int): List<PanelBodies.FaultRecord> =
    net.coolhome.companion.QuecPaas(tokens).use { paas ->
      PanelBodies.faultHistory(paas.call("GET", PanelBodies.faultHistoryUrl(pk, dk, page, 15), null, true, "fault history"))
    }

  override fun close() {
    repository.close()
  }
}

internal fun AcState.copyWith(
  live: Boolean = this.live,
  desiredTarget: Double? = this.desiredTarget,
  targetQueued: Boolean = this.targetQueued,
  lastKnown: LastKnown? = this.lastKnown,
) = AcState(snapshot, profile, message, live, desiredTarget, targetQueued, lastKnown, structs, alarm)

/** Last confirmed AC values, kept per account. */
class LastKnownStore(context: Context, accountId: String) {
  private val prefs = context.getSharedPreferences(prefsName(accountId), Context.MODE_PRIVATE)

  companion object {
    fun prefsName(accountId: String) = "last-known-$accountId"

    /** Moves every entry from one prefs file to another (used when data changes owner). */
    fun moveAll(context: Context, from: String, to: String) {
      val src = context.getSharedPreferences(from, Context.MODE_PRIVATE)
      val all = src.all
      if (all.isEmpty()) return
      val dst = context.getSharedPreferences(to, Context.MODE_PRIVATE).edit()
      for ((k, v) in all) if (v is String) dst.putString(k, v)
      dst.commit()
      src.edit().clear().commit()
    }
  }

  fun load(id: String) = LastKnown.parse(prefs.getString(id, null))

  fun save(id: String, value: LastKnown) {
    prefs.edit().putString(id, value.json()).apply()
  }

  fun clear() = prefs.edit().clear().apply()
}
