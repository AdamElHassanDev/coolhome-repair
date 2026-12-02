package net.coolhome.companion.data

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.Immutable
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.coolhome.companion.AutomationRepository
import net.coolhome.companion.QuecAutomationClient
import net.coolhome.companion.QuecReadClient
import net.coolhome.companion.QuecSceneClient
import net.coolhome.companion.RoutineOperations
import org.json.JSONArray
import org.json.JSONObject

@Immutable
data class Schedule(val time: String, val days: String, val zone: String) {
  val daysLabel: String
    get() = dayLabel(days)
}

@Immutable
data class ActionLine(val device: String, val settings: List<Pair<String, String>>, val other: String?)

@Immutable
data class Automation(
  val fid: String?,
  val home: String,
  val id: String,
  val name: String,
  /** null when the cloud did not return a definite status. */
  val enabled: Boolean?,
  val complete: Boolean,
  val schedules: List<Schedule>,
  val otherTriggers: Int,
  val actions: List<ActionLine>,
  val entry: JSONObject,
) {
  val detail: JSONObject?
    get() = entry.optJSONObject("response")?.optJSONObject("data")
}

@Immutable
data class Scene(
  val fid: String?,
  val home: String,
  val id: String,
  val name: String,
  val favourite: Boolean,
  val actions: List<ActionLine>,
  val entry: JSONObject,
) {
  val data: JSONObject?
    get() = entry.optJSONObject("response")?.optJSONObject("data")
}

@Immutable
data class RoutinesState(
  val backup: JSONObject? = null,
  val automations: List<Automation> = emptyList(),
  val scenes: List<Scene> = emptyList(),
  /** A complete backup is required before any change (0.4 rule). */
  val complete: Boolean = false,
  val fromCache: Boolean = false,
  val updatedAtMs: Long = 0,
  val refreshing: Boolean = false,
  val error: String? = null,
  /** Id of the routine currently being changed, if any. Only one change at a time. */
  val busyId: String? = null,
  val homes: Int = 0,
)

sealed interface RoutineResult {
  data class Done(val title: String, val detail: String, val confirmed: Boolean) : RoutineResult

  data class Failed(val title: String, val detail: String) : RoutineResult
}

class RoutinesStore(context: Context, token: String) : AutoCloseable {
  private val dir = File(context.filesDir, "automation-backups")
  private val reads = QuecReadClient(token)
  private val writes = QuecAutomationClient(token)
  private val sceneWrites = QuecSceneClient(token)
  private val repository = AutomationRepository(reads)
  private val ops =
    RoutineOperations(
      { repository.backupAll() },
      { pk -> reads.tsl(pk) },
      object : RoutineOperations.AutomationWrites {
        override fun create(fid: String, draft: JSONObject) = writes.create(fid, draft)

        override fun edit(fid: String, automationId: String, draft: JSONObject) = writes.edit(fid, automationId, draft)

        override fun status(fid: String, automationId: String, enabled: Boolean) = writes.status(fid, automationId, enabled)

        override fun delete(fid: String, automationId: String) = writes.delete(fid, automationId)
      },
      object : RoutineOperations.SceneWrites {
        override fun create(fid: String, draft: JSONObject) = sceneWrites.create(fid, draft)

        override fun edit(fid: String, sceneId: String, draft: JSONObject) = sceneWrites.edit(fid, sceneId, draft)

        override fun delete(fid: String, sceneId: String) = sceneWrites.delete(fid, sceneId)

        override fun execute(fid: String, sceneId: String) = sceneWrites.execute(fid, sceneId)
      },
      { purpose, data -> save(purpose, data) },
    )
  private val _state = MutableStateFlow(RoutinesState())
  val state: StateFlow<RoutinesState> = _state.asStateFlow()
  private val schemaCache = HashMap<String, JSONObject>()

  init {
    AppGraph.scope.launch {
      val cached = withContext(Dispatchers.IO) { latestSaved() }
      if (cached != null && _state.value.backup == null) _state.value = build(cached, fromCache = true)
    }
  }

  fun refresh() {
    if (_state.value.refreshing || _state.value.busyId != null) return
    _state.value = _state.value.copy(refreshing = true, error = null)
    AppGraph.scope.launch {
      val r =
        withContext(Dispatchers.IO) {
          runCatching {
            val fresh = repository.backupAll()
            // Only complete reads are worth keeping; a partial one must never push a good copy out.
            if (fresh.optBoolean("complete")) {
              save("inspection", fresh)
              prune()
            }
            fresh
          }
        }
      r.onSuccess { fresh ->
          val current = _state.value
          // A failed refresh comes back as an incomplete backup; never let it replace a complete one.
          _state.value =
            if (!fresh.optBoolean("complete") && current.backup != null && current.complete)
              current.copy(refreshing = false, error = "Couldn't refresh from Coolhome.")
            else build(fresh, fromCache = false)
        }
        .onFailure {
          _state.value =
            _state.value.copy(refreshing = false, error = it.message ?: "Couldn't load routines. Check your connection.")
        }
    }
  }

  /** TSL schemas for every product referenced by [devices] (cached for the session). */
  suspend fun schemas(productKeys: Collection<String>): Map<String, JSONObject> =
    withContext(Dispatchers.IO) {
      productKeys.filter { it.isNotEmpty() }.distinct().associateWith { pk ->
        synchronized(schemaCache) { schemaCache[pk] } ?: (if (AppGraph.demo) JSONObject(AppGraph.app.assets.open("demo-tsl.json").bufferedReader().readText()) else reads.tsl(pk)).getJSONObject("data").also {
          synchronized(schemaCache) { schemaCache[pk] = it }
        }
      }
    }

  suspend fun automation(fid: String?, baseline: JSONObject, draft: JSONObject?, op: String): RoutineResult =
    mutate(baseline.optString("id")) {
      val o = ops.perform(fid, baseline, draft, op)
      o.after to
        if (o.confirmed)
          RoutineResult.Done(
            when (op) {
              "create" -> "Automation created"
              "edit" -> "Changes saved"
              "enable" -> "Automation turned on"
              "disable" -> "Automation turned off"
              else -> "Automation deleted"
            },
            "Coolhome confirmed the change.",
            true,
          )
        else
          RoutineResult.Done(
            "Sent, but not confirmed yet",
            "Coolhome accepted the request but the re-read didn't match. Refresh and check it before trying again. A backup was saved first.",
            false,
          )
    }

  suspend fun scene(fid: String?, baseline: JSONObject, draft: JSONObject?, op: String): RoutineResult =
    mutate(baseline.optString("id")) {
      val o = ops.performScene(fid, baseline, draft, op)
      o.after to
        if (o.confirmed)
          RoutineResult.Done(
            when (op) {
              "create" -> "Scene created"
              "edit" -> "Scene saved"
              else -> "Scene deleted"
            },
            "Coolhome confirmed the change. Saving a scene never runs it.",
            true,
          )
        else
          RoutineResult.Done(
            "Sent, but not confirmed yet",
            "Refresh and check the scene before trying again. A backup was saved first.",
            false,
          )
    }

  suspend fun run(fid: String?, baseline: JSONObject): RoutineResult =
    mutate(baseline.optString("id")) {
      val o = ops.runScene(fid, baseline)
      null to
        if (o.failCount > 0)
          RoutineResult.Done(
            "Ran with ${o.failCount} failed ${if (o.failCount == 1) "action" else "actions"}",
            "Some actions may have applied. Check your AC before running it again.",
            false,
          )
        else
          RoutineResult.Done(
            "Scene sent",
            "Coolhome accepted the request. Your AC's controls will show what it actually applied.",
            false,
          )
    }

  private suspend fun mutate(id: String, work: () -> Pair<JSONObject?, RoutineResult>): RoutineResult {
    if (_state.value.busyId != null) return RoutineResult.Failed("Please wait", "Another change is still being checked.")
    if (!_state.value.complete)
      return RoutineResult.Failed("Refresh needed", "Routines must be fully loaded before a change. Pull to refresh and try again.")
    _state.value = _state.value.copy(busyId = id)
    val r = withContext(Dispatchers.IO) { runCatching { work() } }
    return r.fold(
      onSuccess = { (after, result) ->
        _state.value = (if (after != null) build(after, false) else _state.value).copy(busyId = null)
        result
      },
      onFailure = { e ->
        _state.value = _state.value.copy(busyId = null)
        if (e is RoutineOperations.NotSentException)
          RoutineResult.Failed("Nothing was changed", notSentReason(e.message))
        else
          RoutineResult.Failed(
            "Not confirmed",
            (e.message ?: "Request failed") + "\n\nIf the request reached Coolhome it may already have taken effect. Refresh before trying again.",
          )
      },
    )
  }

  private fun notSentReason(raw: String?): String =
    when {
      raw == null -> "The change wasn't sent. Try again."
      raw.startsWith("Session expired") -> "Your Coolhome sign-in has expired. Sign out and sign in again, then retry."
      raw.contains("changed since inspection") || raw.contains("changed;") || raw.contains("configuration changed") ->
        "This routine was changed somewhere else (maybe in the Philips app). Refresh, check it, and try again."
      raw.contains("incomplete") -> "Coolhome didn't return all your routines, so the change wasn't sent. Check your connection and try again."
      else -> "$raw\n\nThe change wasn't sent."
    }

  // ------------------------------------------------------------------ persistence

  private fun save(purpose: String, data: JSONObject) {
    if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create private backup folder; no change sent")
    val destination = File(dir, "${System.currentTimeMillis()}-${UUID.randomUUID()}-$purpose.json")
    val file = AtomicFile(destination)
    val stream = file.startWrite()
    try {
      stream.write(data.toString().toByteArray(StandardCharsets.UTF_8))
      file.finishWrite(stream)
    } catch (e: IOException) {
      file.failWrite(stream)
      throw e
    }
  }

  /** Keeps the 12 newest read-only inspections. Change backups (before/receipt/after) are kept. */
  private fun prune() {
    val inspections = dir.listFiles { f -> f.name.endsWith("-inspection.json") }?.sortedByDescending { stampOf(it) } ?: return
    inspections.drop(12).forEach { it.delete() }
  }

  private fun stampOf(f: java.io.File) = f.name.substringBefore('-').toLongOrNull() ?: 0

  private fun latestSaved(): JSONObject? {
    val files =
      dir.listFiles { f -> f.name.endsWith("-inspection.json") || f.name.contains("-after-") }
        ?.sortedByDescending { stampOf(it) } ?: return null
    for (f in files) {
      try {
        val j = JSONObject(f.readText())
        if (j.optBoolean("complete")) return j
      } catch (_: Exception) {}
    }
    return null
  }

  override fun close() {
    reads.close()
    writes.close()
    sceneWrites.close()
  }

  // ------------------------------------------------------------------ parsing

  private fun build(backup: JSONObject, fromCache: Boolean): RoutinesState {
    val automations = ArrayList<Automation>()
    val scenes = ArrayList<Scene>()
    val scopes = backup.optJSONArray("scopes") ?: JSONArray()
    for (s in 0 until scopes.length()) {
      val scope = scopes.optJSONObject(s) ?: continue
      val fid = if (scope.isNull("fid")) null else scope.optString("fid")
      val home = scope.optJSONObject("family")?.optString("familyName")?.takeIf { it.isNotBlank() } ?: "Home"
      scope.optJSONObject("automations")?.optJSONArray("details")?.let { rows ->
        for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { automations += automation(fid, home, it) }
      }
      scope.optJSONObject("scenes")?.optJSONArray("details")?.let { rows ->
        for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { scenes += scene(fid, home, it) }
      }
    }
    return RoutinesState(
      backup = backup,
      automations = automations.sortedBy { it.schedules.firstOrNull()?.time ?: "99" },
      scenes = scenes,
      complete = backup.optBoolean("complete"),
      fromCache = fromCache,
      updatedAtMs = backup.optLong("finishedAtEpochMs", System.currentTimeMillis()),
      homes = scopes.length(),
    )
  }

  private fun automation(fid: String?, home: String, entry: JSONObject): Automation {
    val summary = entry.optJSONObject("summary")
    val detail = entry.optJSONObject("response")?.optJSONObject("data")
    val status = summary?.opt("status")
    val enabled =
      when {
        summary == null || summary.isNull("status") -> null
        status is Boolean -> status
        "true".equals(status.toString(), true) -> true
        "false".equals(status.toString(), true) -> false
        else -> null
      }
    val schedules = ArrayList<Schedule>()
    var other = 0
    detail?.optJSONArray("conditions")?.let { c ->
      for (i in 0 until c.length()) {
        val timer = c.optJSONObject(i)?.optJSONObject("timer")
        if (timer != null) schedules += Schedule(timer.optString("time"), timer.optString("dayOfWeek"), timer.optString("timeZone"))
        else other++
      }
    }
    return Automation(
      fid,
      home,
      entry.optString("id"),
      summary?.optString("name")?.takeIf { it.isNotBlank() } ?: detail?.optString("name") ?: "Automation",
      enabled,
      entry.optBoolean("complete") && detail != null,
      schedules,
      other,
      automationActions(detail),
      entry,
    )
  }

  private fun scene(fid: String?, home: String, entry: JSONObject): Scene {
    val data = entry.optJSONObject("response")?.optJSONObject("data")
    val info = data?.optJSONObject("sceneInfo")
    return Scene(
      fid,
      home,
      entry.optString("id"),
      info?.optString("name")?.takeIf { it.isNotBlank() } ?: "Scene",
      data?.optBoolean("isCommon") == true,
      sceneActions(data),
      entry,
    )
  }

  companion object {
    fun automationActions(rule: JSONObject?): List<ActionLine> {
      val out = ArrayList<ActionLine>()
      val actions = rule?.optJSONArray("actions") ?: return out
      for (i in 0 until actions.length()) {
        val a = actions.optJSONObject(i) ?: continue
        val props = a.optJSONArray("property")
        if (props == null) {
          out += ActionLine(a.optString("name", "Action"), emptyList(), if (a.optInt("type") == 1) "Delay" else "Scene or other action")
          continue
        }
        out += ActionLine(a.optString("name", "Device"), settings(props), null)
      }
      return out
    }

    fun sceneActions(scene: JSONObject?): List<ActionLine> {
      val out = ArrayList<ActionLine>()
      val devices = scene?.optJSONObject("sceneInfo")?.optJSONArray("metaDataList") ?: return out
      for (i in 0 until devices.length()) {
        val d = devices.optJSONObject(i) ?: continue
        out += ActionLine(d.optString("deviceName", "Device"), settings(d.optJSONArray("actionList") ?: JSONArray()), null)
      }
      return out
    }

    private fun settings(props: JSONArray): List<Pair<String, String>> {
      val out = ArrayList<Pair<String, String>>()
      for (p in 0 until props.length()) {
        val v = props.optJSONObject(p) ?: continue
        val code = v.optString("code")
        if (code == "temp_unit") continue
        out += settingName(code, v.optString("name", code)) to settingValue(code, v)
      }
      return out
    }

    fun settingName(code: String, fallback: String) =
      when (code) {
        "switch" -> "Power"
        "temp_set" -> "Temperature"
        "mode" -> "Mode"
        "fan_speed" -> "Fan"
        "strong_wind_switch" -> "Turbo"
        "silent_wind_switch" -> "Quiet"
        "eco" -> "Eco"
        "sleep" -> "Sleep"
        "display" -> "Display light"
        "fan_type" -> "Up–down airflow"
        "horizontal" -> "Left–right airflow"
        else -> fallback
      }

    fun settingValue(code: String, p: JSONObject): String {
      val raw = p.opt("value")?.toString() ?: ""
      if (code == "temp_set") return raw.toDoubleOrNull()?.let { formatTemp(it) + "°" } ?: raw
      AcState.friendly(code, raw)?.let { return it }
      if (raw == "true") return "On"
      if (raw == "false") return "Off"
      return p.optString("subName", raw).ifBlank { raw }
    }
  }
}

fun formatTemp(t: Double): String = if (t == Math.rint(t)) t.toLong().toString() else String.format(java.util.Locale.US, "%.1f", t)

fun dayLabel(days: String): String {
  if (days.isEmpty()) return "Once"
  if (days == "1,2,3,4,5,6,7") return "Every day"
  if (days == "1,2,3,4,5") return "Weekdays"
  if (days == "6,7") return "Weekends"
  val names = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
  return days.split(",").mapNotNull { it.toIntOrNull()?.let { n -> names.getOrNull(n - 1) } }.joinToString(", ").ifEmpty { days }
}
