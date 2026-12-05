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
import net.coolhome.companion.SceneDraft
import net.coolhome.companion.TokenSource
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

/** A device group of a home (family device list row with a gdid); actions address it by pk + gdid. */
@Immutable data class DeviceGroup(val pk: String, val gdid: String, val name: String)

sealed interface RoutineResult {
  data class Done(val title: String, val detail: String, val confirmed: Boolean) : RoutineResult

  data class Failed(val title: String, val detail: String) : RoutineResult
}

/** [dir] is this account's backup folder; backups never mix between accounts. */
class RoutinesStore(context: Context, private val dir: File, tokens: TokenSource) : AutoCloseable {
  private val reads = QuecReadClient(tokens)
  private val writes = QuecAutomationClient(tokens)
  private val sceneWrites = QuecSceneClient(tokens)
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

        override fun favourite(fid: String, sceneId: String, on: Boolean) = sceneWrites.favourite(fid, listOf(sceneId), on)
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
            // Debug demo: sample routines from the debug assets, nothing from the cloud.
            val fresh =
              if (AppGraph.demo) JSONObject(AppGraph.app.assets.open("demo-routines.json").bufferedReader().readText()).put("finishedAtEpochMs", System.currentTimeMillis())
              else repository.backupAll()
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

  /** Homes that can hold routines (family id → name). The cloud scopes routines to a home. */
  fun homes(): List<Pair<String, String>> {
    val scopes = _state.value.backup?.optJSONArray("scopes") ?: return emptyList()
    return (0 until scopes.length()).mapNotNull { i ->
      val scope = scopes.optJSONObject(i) ?: return@mapNotNull null
      if (scope.isNull("fid")) return@mapNotNull null
      val fid = scope.optString("fid").takeIf { it.isNotBlank() } ?: return@mapNotNull null
      fid to (scope.optJSONObject("family")?.optString("familyName")?.takeIf { it.isNotBlank() } ?: "Home")
    }
  }

  /** Air conditioners on this account (read-only view of the shared device list). */
  fun airConditioners(): List<Device> = AppGraph.devices.value.devices.filter { it.pk.isNotEmpty() && it.dk.isNotEmpty() }

  private val abilityCache = HashMap<String, List<JSONObject>>()

  /**
   * Properties the automation engine accepts as conditions for [pk] (official ability/published,
   * type 1). Empty when the product publishes none; device conditions are then not offered.
   */
  suspend fun conditionAbility(pk: String): List<JSONObject> =
    withContext(Dispatchers.IO) {
      synchronized(abilityCache) { abilityCache[pk] }
        ?: run {
          val rows =
            if (AppGraph.demo) {
              // Demo build: no cloud. Offer the read-only indoor temperature and power from the bundled TSL.
              val tsl = schemas(listOf(pk))[pk]?.optJSONArray("properties") ?: JSONArray()
              (0 until tsl.length()).mapNotNull { tsl.optJSONObject(it) }.filter { it.optString("code") in setOf("room_temp", "switch") }
            } else {
              val array = QuecAutomationClient.abilityRows(writes.ability(pk, 1), 1) ?: JSONArray()
              (0 until array.length()).mapNotNull { array.optJSONObject(it) }
            }
          // Only shapes the editor can express: a code, a numeric id, and BOOL/ENUM options or numeric bounds.
          rows
            .filter { r ->
              r.optString("code").isNotEmpty() && r.opt("id") is Number &&
                when (r.optString("dataType")) {
                  "BOOL", "ENUM" -> (r.optJSONArray("specs")?.length() ?: 0) > 0
                  "INT", "FLOAT", "DOUBLE" ->
                    r.optJSONObject("specs")?.let { b ->
                      val min = b.optString("min").toBigDecimalOrNull()
                      val max = b.optString("max").toBigDecimalOrNull()
                      val step = b.optString("step").toBigDecimalOrNull()
                      min != null && max != null && step != null && step.signum() > 0 && min <= max
                    } == true
                  else -> false
                }
            }
            .also { synchronized(abilityCache) { abilityCache[pk] = it } }
        }
    }

  suspend fun automation(fid: String?, baseline: JSONObject?, draft: JSONObject?, op: String): RoutineResult =
    mutate(baseline?.optString("id") ?: "new") {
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

  suspend fun scene(fid: String?, baseline: JSONObject?, draft: JSONObject?, op: String): RoutineResult =
    mutate(baseline?.optString("id") ?: "new") {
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

  /** Favourite (common) scene on/off, sent immediately like the official editor's star. */
  suspend fun favourite(fid: String?, baseline: JSONObject, on: Boolean): RoutineResult =
    mutate(baseline.optString("id")) {
      val o = ops.performFavourite(fid, baseline, on)
      o.after to
        if (o.confirmed) RoutineResult.Done(if (on) "Added to favourites" else "Removed from favourites", "Coolhome confirmed the change.", true)
        else RoutineResult.Done("Sent, but not confirmed yet", "Refresh and check the scene before trying again. A backup was saved first.", false)
    }

  /**
   * Favourite scenes of [fid] in the cloud's order, as the official home page loads them
   * (selectCommonSceneList, page 1, pageSize 10). Only ids that are also in the loaded scene list
   * are returned, so they can run through the normal checked run flow.
   */
  suspend fun commonScenes(fid: String): Result<List<Scene>> =
    withContext(Dispatchers.IO) {
      runCatching {
        if (AppGraph.demo) return@runCatching _state.value.scenes.filter { it.fid == fid && it.favourite }
        val data = sceneWrites.commonScenes(fid, 1, 10).opt("data")
        val rows = (data as? JSONArray) ?: (data as? JSONObject)?.let { it.optJSONArray("list") ?: it.optJSONArray("rows") } ?: JSONArray()
        val ids = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.mapNotNull { r ->
          (r.optJSONObject("sceneInfo")?.optString("sceneId") ?: r.optString("sceneId")).takeIf { it.isNotBlank() && it != "null" }
        }
        val known = _state.value.scenes.filter { it.fid == fid }.associateBy { it.id }
        ids.distinct().mapNotNull { known[it] }
      }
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

  // ------------------------------------------------------------------ home data for the editors

  /** The home's "lng,lat" (getFamilyList familyCoordinates), needed for daytime/night active hours. */
  fun homeLocation(fid: String?): String? {
    val scopes = _state.value.backup?.optJSONArray("scopes") ?: return null
    for (i in 0 until scopes.length()) {
      val scope = scopes.optJSONObject(i) ?: continue
      if (scope.isNull("fid") || scope.optString("fid") != fid) continue
      val c = scope.optJSONObject("family")?.optString("familyCoordinates")?.trim().orEmpty()
      return c.takeIf { it.matches(Regex("-?[0-9]{1,3}(\\.[0-9]+)?,\\s*-?[0-9]{1,3}(\\.[0-9]+)?")) }
    }
    return null
  }

  /** Device groups of [fid] (read-only, official picker query). Empty in the demo build. */
  suspend fun groups(fid: String): Result<List<DeviceGroup>> =
    withContext(Dispatchers.IO) {
      runCatching {
        if (AppGraph.demo) return@runCatching emptyList()
        val out = ArrayList<DeviceGroup>()
        var page = 1
        while (page <= 10) {
          val response = writes.familyDevicesWithGroups(fid, page)
          QuecAutomationClient.groupRows(response).forEach {
            out += DeviceGroup(it.optString("productKey"), it.optString("gdid"), it.optString("deviceName").takeIf { n -> n.isNotBlank() && n != "null" } ?: "Device group")
          }
          val d = response.optJSONObject("data")
          val rows = (d?.optJSONArray("list") ?: d?.optJSONArray("rows") ?: d?.optJSONArray("records"))?.length() ?: 0
          val total = response.optJSONObject("data")?.optInt("total", -1) ?: -1
          if (rows < 20 || (total >= 0 && page * 20 >= total)) break
          page++
        }
        out.distinctBy { it.pk to it.gdid }
      }
    }

  // ------------------------------------------------------------------ test runs (actuate devices; nothing saved)

  /**
   * Official "Test": POST automation/test, then read getTestAutomation after the 6 s test timeout,
   * at most TEST_REPEAT times (AutoConstants; the SDK's own polling loop is not decompiled, see
   * AutoRepository.testAutomation). Never retries the test itself.
   */
  suspend fun testAutomation(fid: String?, draft: JSONObject): RoutineResult {
    if (fid == null) return RoutineResult.Failed("Nothing was sent", notSentReason("family context"))
    if (AppGraph.demo) return RoutineResult.Failed("Not available in the demo", "Test runs need a Coolhome account.")
    if (_state.value.busyId != null) return RoutineResult.Failed("Please wait", "Another change is still being checked.")
    _state.value = _state.value.copy(busyId = "test")
    try {
      try {
        withContext(Dispatchers.IO) { ops.checkBeforeTest(fid, draft) }
      } catch (e: RoutineOperations.NotSentException) {
        return RoutineResult.Failed("Nothing was sent", notSentReason(e.message))
      } catch (e: IllegalArgumentException) {
        return RoutineResult.Failed("Nothing was sent", e.message ?: "Check the steps and try again.")
      }
      val receipt =
        try {
          withContext(Dispatchers.IO) { writes.test(fid, draft) }
        } catch (e: IllegalArgumentException) {
          return RoutineResult.Failed("Nothing was sent", e.message ?: "Check the steps and try again.")
        } catch (e: TokenSource.SessionExpiredException) {
          return RoutineResult.Failed("Nothing was sent", if (e.renewed) "Your Coolhome sign-in was renewed. Try again." else "Your Coolhome sign-in has ended. Sign in again, then retry.")
        } catch (e: Exception) {
          return RoutineResult.Failed("Test not confirmed", (e.message ?: "Request failed") + "\n\nIf it reached Coolhome your AC may already have changed. Check it before testing again.")
        }
      val id = receipt.opt("data")?.toString()?.toLongOrNull()
        ?: return RoutineResult.Done("Test sent", "Coolhome accepted the test but returned no result to check. Look at your AC to see what happened.", false)
      repeat(QuecAutomationClient.TEST_REPEAT) {
        kotlinx.coroutines.delay(QuecAutomationClient.TEST_TIMEOUT_MS)
        val data = withContext(Dispatchers.IO) { runCatching { writes.testResult(id).optJSONObject("data") }.getOrNull() }
        when (RoutineOperations.testOutcome(data)) {
          0 -> return RoutineResult.Done("Test passed", "Every step reached its device (${data!!.optInt("successCount")} of ${data.optInt("successCount")}). Nothing was saved.", true)
          1 -> return RoutineResult.Done("Partly worked", "${data!!.optInt("failCount")} of ${data.optInt("failCount") + data.optInt("successCount")} steps failed.${failures(data)}\n\nNothing was saved.", false)
          2 -> return RoutineResult.Done("Test failed", "No step reached its device.${failures(data)}\n\nNothing was saved.", false)
          else -> {}
        }
      }
      return RoutineResult.Done("No result yet", "Coolhome accepted the test but hasn't reported back. Check your AC to see what happened. Nothing was saved.", false)
    } finally {
      _state.value = _state.value.copy(busyId = null)
    }
  }

  private fun failures(data: JSONObject?): String {
    val names = ArrayList<String>()
    data?.optString("overallFailMsg")?.takeIf { it.isNotBlank() && it != "null" }?.let { names += it }
    val list = data?.optJSONArray("failActionList")
    for (i in 0 until (list?.length() ?: 0)) {
      val row = list!!.optJSONObject(i) ?: continue
      val n = row.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: continue
      val msg = row.optString("failMsg").takeIf { it.isNotBlank() && it != "null" }
      names += if (msg != null) "$n: $msg" else n
    }
    return if (names.isEmpty()) "" else "\n\n" + names.joinToString("\n")
  }

  /**
   * Official scene "Test" (POST sceneTest): runs the draft once without saving it. Same checks as
   * running a saved scene (SceneDraft.validate against the TSL).
   */
  suspend fun testScene(fid: String?, draft: JSONObject): RoutineResult {
    if (fid == null) return RoutineResult.Failed("Nothing was sent", notSentReason("family context"))
    if (AppGraph.demo) return RoutineResult.Failed("Not available in the demo", "Test runs need a Coolhome account.")
    if (_state.value.busyId != null) return RoutineResult.Failed("Please wait", "Another change is still being checked.")
    _state.value = _state.value.copy(busyId = "test")
    try {
      val list = draft.getJSONObject("sceneInfo").getJSONArray("metaDataList")
      try {
        SceneDraft.validate(draft, schemas((0 until list.length()).map { list.getJSONObject(it).optString("productKey") }))
      } catch (e: Exception) {
        return RoutineResult.Failed("Nothing was sent", e.message ?: "Check the scene and try again.")
      }
      val data =
        try {
          withContext(Dispatchers.IO) { sceneWrites.test(fid, draft) }.optJSONObject("data")
        } catch (e: TokenSource.SessionExpiredException) {
          return RoutineResult.Failed("Nothing was sent", if (e.renewed) "Your Coolhome sign-in was renewed. Try again." else "Your Coolhome sign-in has ended. Sign in again, then retry.")
        } catch (e: Exception) {
          return RoutineResult.Failed("Test not confirmed", (e.message ?: "Request failed") + "\n\nIf it reached Coolhome your AC may already have changed. Check it before testing again.")
        }
      val failed = data?.optInt("failCount", 0) ?: 0
      return if (failed > 0)
        RoutineResult.Done("Ran with $failed failed ${if (failed == 1) "device" else "devices"}", "Some settings may have applied. Check your AC. Nothing was saved.", false)
      else RoutineResult.Done("Test sent", "Coolhome accepted it. Your AC's controls will show what it actually applied. Nothing was saved.", false)
    } finally {
      _state.value = _state.value.copy(busyId = null)
    }
  }

  // ------------------------------------------------------------------ run history (read-only)

  /** Recent runs of one automation (first page of automation/log/list, filtered by automationId). */
  suspend fun automationRuns(fid: String?, automationId: String): Result<List<RunLog>> =
    withContext(Dispatchers.IO) {
      runCatching {
        if (fid == null || AppGraph.demo) return@runCatching emptyList()
        val data = writes.logs(fid, 0).opt("data")
        val rows = (data as? JSONArray) ?: (data as? JSONObject)?.optJSONArray("list") ?: JSONArray()
        (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.filter { it.optString("automationId") == automationId }.mapNotNull { o ->
          val id = o.optString("logId").toLongOrNull() ?: return@mapNotNull null
          RunLog(id, o.optString("name").ifBlank { "Automation" }, logTime(o.optLong("time")), when (o.optInt("result", -1)) { 0 -> true; 1 -> false; else -> null })
        }
      }
    }

  /** Recent runs of one scene (selectSceneLogList, 50 newest, filtered by sceneId). */
  suspend fun sceneRuns(fid: String?, sceneId: String): Result<List<RunLog>> =
    withContext(Dispatchers.IO) {
      runCatching {
        if (fid == null || AppGraph.demo) return@runCatching emptyList()
        val data = sceneWrites.logs(fid, 0, 50).opt("data")
        val rows = (data as? JSONArray) ?: (data as? JSONObject)?.optJSONArray("list") ?: JSONArray()
        (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.filter { it.optString("sceneId") == sceneId }.mapNotNull { o ->
          val id = o.optString("executionId").toLongOrNull() ?: return@mapNotNull null
          RunLog(id, o.optString("sceneName").ifBlank { "Scene" }, logTime(o.optLong("executionTime")), when (o.optInt("executionResult", -1)) { 1 -> true; 2 -> false; else -> null })
        }
      }
    }

  private fun logTime(v: Long): Long? = v.takeIf { it > 0 }?.let { if (it < 100_000_000_000L) it * 1000 else it }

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
        if (e is TokenSource.SessionExpiredException)
          // The cloud refused the request on the session alone, so nothing was applied.
          RoutineResult.Failed(
            "Nothing was changed",
            if (e.renewed) "Your Coolhome sign-in was renewed. Try again." else "Your Coolhome sign-in has ended. Sign in again, then retry.",
          )
        else if (e is RoutineOperations.NotSentException && e.cause is TokenSource.SessionExpiredException)
          RoutineResult.Failed(
            "Nothing was changed",
            if ((e.cause as TokenSource.SessionExpiredException).renewed) "Your Coolhome sign-in was renewed. Try again."
            else "Your Coolhome sign-in has ended. Sign in again, then retry.",
          )
        else if (e is RoutineOperations.NotSentException)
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
      raw.startsWith("Session expired") -> "Your Coolhome sign-in has ended. Sign in again, then retry."
      raw.contains("changed since inspection") || raw.contains("changed;") || raw.contains("configuration changed") ->
        "This routine was changed somewhere else, for example on another phone. Refresh, check it, and try again."
      raw.contains("family context") -> "Routines are saved to a home, and this account doesn't have one yet. Add one in Account › Homes & rooms, then try again."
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
          out +=
            when (a.optInt("type")) {
              1 -> ActionLine("Wait", emptyList(), delayLabel(a.optInt("delayTime")))
              4 -> ActionLine("Scene", emptyList(), "Run ${a.optString("name").ifBlank { "a scene" }}")
              else -> ActionLine(a.optString("name", "Action"), emptyList(), "Scene or other action")
            }
          continue
        }
        val name = a.optString("name", "Device")
        val values = settings(props)
        // No power in the step: "Keep same" (an AC that's off stays off).
        val shown = if (values.none { it.first == "Power" }) listOf("Power" to "Keep same") + values else values
        out += ActionLine(if (a.optInt("type") == 3) "$name (group)" else name, shown, null)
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

/** "UTC+03:00" for any stored spelling ("+03:00", "GMT+03:00"); the raw text if it isn't an offset. */
/** "2 min 30 s" for a delay step's seconds. */
fun delayLabel(seconds: Int): String {
  val m = seconds / 60
  val sec = seconds % 60
  return "Wait " + listOfNotNull(if (m > 0) "$m min" else null, if (sec > 0 || m == 0) "$sec s" else null).joinToString(" ")
}

fun zoneLabel(zone: String): String =
  try {
    "UTC" + RoutineOperations.offset(zone).id.let { if (it == "Z") "+00:00" else it }
  } catch (_: Exception) {
    zone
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
