package net.coolhome.companion.data

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.coolhome.companion.QuecReadClient
import net.coolhome.companion.SessionHolder
import org.json.JSONArray
import org.json.JSONObject

@Immutable
data class Device(
  val pk: String,
  val dk: String,
  val name: String,
  val product: String,
  val reportedOnline: Boolean?,
  /** Set when the AC was shared with this account; renaming then uses the share endpoint. */
  val shareCode: String? = null,
) {
  val id
    get() = "$pk:$dk"
}

@Immutable
data class DevicesState(
  val devices: List<Device> = emptyList(),
  val loaded: Boolean = false,
  val refreshing: Boolean = false,
  val error: String? = null,
  val updatedAtMs: Long = 0,
)

class CoolhomeApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    AppGraph.init(this)
  }
}

/** Process-wide owner of the session and of every long-lived store. */
object AppGraph {
  lateinit var app: Context
    private set

  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val _signedIn = MutableStateFlow(false)
  val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()
  private val _devices = MutableStateFlow(DevicesState())
  val devices: StateFlow<DevicesState> = _devices.asStateFlow()
  private val controllers = LinkedHashMap<String, Ac>()
  /** Debug builds only: a simulated AC for UI review, enabled by a marker file. */
  var demo = false
    private set
  private var foreground = false
  lateinit var lastKnown: LastKnownStore
    private set

  lateinit var prefs: AppPrefs
    private set

  var routines: RoutinesStore? = null
    private set

  fun init(context: Context) {
    app = context.applicationContext
    SessionHolder.init(app)
    lastKnown = LastKnownStore(app)
    prefs = AppPrefs(app)
    demo = net.coolhome.companion.BuildConfig.DEBUG && File(app.filesDir, "demo-mode").exists()
    _signedIn.value = demo || SessionHolder.hasSession()
    if (demo) {
      _devices.value = DevicesState(listOf(Device("demo", "ac", "Living room", "Wall Split", true)), loaded = true)
      routines = RoutinesStore(app, "demo")
    } else if (_signedIn.value) startSession()
    ProcessLifecycleOwner.get()
      .lifecycle
      .addObserver(
        object : DefaultLifecycleObserver {
          override fun onStart(owner: LifecycleOwner) {
            foreground = true
            controllers.values.forEach { it.setActive(true) }
            if (_signedIn.value) refreshDevices(quiet = true)
          }

          override fun onStop(owner: LifecycleOwner) {
            foreground = false
            controllers.values.forEach { it.setActive(false) }
          }
        }
      )
  }

  private fun token(): String? = SessionHolder.getToken()

  private fun startSession() {
    _devices.value = DevicesState(devices = loadCachedDevices(), loaded = cacheFile().exists())
    routines = RoutinesStore(app, token()!!)
    refreshDevices(quiet = false)
  }

  fun onSignedIn() {
    _signedIn.value = SessionHolder.hasSession()
    if (_signedIn.value) startSession()
  }

  fun signOut() {
    controllers.values.forEach { it.close() }
    controllers.clear()
    routines?.close()
    routines = null
    SessionHolder.clear()
    lastKnown.clear()
    cacheFile().delete()
    _devices.value = DevicesState()
    _signedIn.value = false
  }

  /** One warm controller per device, created on first use and shared by every screen. */
  fun controller(device: Device): Ac? {
    if (demo) return controllers.getOrPut(device.id) { DemoAc(app) }
    val t = token() ?: return null
    return controllers.getOrPut(device.id) {
      AcController(app, t, device.pk, device.dk, lastKnown).also { if (!foreground) it.setActive(false) }
    }
  }

  fun refreshDevices(quiet: Boolean) {
    if (demo) return
    val t = token() ?: return
    if (_devices.value.refreshing) return
    _devices.value = _devices.value.copy(refreshing = true, error = if (quiet) _devices.value.error else null)
    scope.launch {
      val result =
        withContext(Dispatchers.IO) {
          runCatching { fetchDeviceRows(t) }
        }
      result
        .onSuccess { rows ->
          runCatching { cacheFile().writeText(rows.toString()) }
          _devices.value = DevicesState(parse(rows), loaded = true, updatedAtMs = System.currentTimeMillis())
          // Keep streams warm for listed devices (bounded) so Home shows live state.
          _devices.value.devices.take(4).forEach { controller(it) }
        }
        .onFailure { e ->
          _devices.value =
            _devices.value.copy(
              refreshing = false,
              loaded = true,
              error = e.message ?: "Couldn't reach Coolhome. Check your connection.",
            )
        }
    }
  }

  private fun fetchDeviceRows(t: String): JSONArray {
    val client = QuecReadClient(t)
    try {
      val all = JSONArray()
      var page = 1
      while (page <= 10) {
        val root = client.devices(page)
        val rows = items(root) ?: throw IllegalStateException("The cloud returned an unsupported device list.")
        for (i in 0 until rows.length()) all.put(rows.get(i))
        val data = root.optJSONObject("data")
        if (data == null || !data.optBoolean("hasNextPage", false)) break
        page++
      }
      return all
    } finally {
      client.close()
    }
  }

  sealed interface RenameResult {
    data object Done : RenameResult
    /** Sent, but the re-read didn't show the new name yet. */
    data class Unconfirmed(val message: String) : RenameResult
    /** Nothing was sent (invalid name, no session) or the cloud refused it. */
    data class Failed(val message: String) : RenameResult
  }

  /** Renames once (no retry), then re-reads the device list and only reports Done if it shows the new name. */
  suspend fun renameDevice(device: Device, newName: String): RenameResult {
    val name =
      try {
        net.coolhome.companion.QuecDeviceClient.validName(newName)
      } catch (e: IllegalArgumentException) {
        return RenameResult.Failed(e.message ?: "Enter a valid name")
      }
    if (name == device.name) return RenameResult.Done
    if (demo) {
      kotlinx.coroutines.delay(700)
      _devices.value = _devices.value.copy(devices = _devices.value.devices.map { if (it.id == device.id) it.copy(name = name) else it })
      return RenameResult.Done
    }
    val t = token() ?: return RenameResult.Failed("Your Coolhome sign-in has expired. Sign out and sign in again.")
    return withContext(Dispatchers.IO) {
      try {
        val client = net.coolhome.companion.QuecDeviceClient(t)
        val share = device.shareCode
        if (share != null) client.renameShared(share, name) else client.rename(device.pk, device.dk, name)
      } catch (e: Exception) {
        val m = e.message ?: "Couldn't reach Coolhome"
        return@withContext when {
          m == "Session expired" -> RenameResult.Failed("Your Coolhome sign-in has expired. Sign out and sign in again.")
          e is net.coolhome.companion.QuecDeviceClient.RejectedException || e is IllegalArgumentException -> RenameResult.Failed("$m. The name wasn't changed.")
          else -> RenameResult.Unconfirmed("$m. If it reached Coolhome the name may already have changed; pull to refresh on Home to check.")
        }
      }
      try {
        val rows = fetchDeviceRows(t)
        runCatching { cacheFile().writeText(rows.toString()) }
        val list = parse(rows)
        _devices.value = _devices.value.copy(devices = list, updatedAtMs = System.currentTimeMillis(), error = null)
        if (list.firstOrNull { it.id == device.id }?.name == name) RenameResult.Done
        else RenameResult.Unconfirmed("Coolhome accepted the change but still shows the old name. Pull to refresh on Home in a moment.")
      } catch (e: Exception) {
        RenameResult.Unconfirmed("Coolhome accepted the new name, but the check afterwards failed. Pull to refresh on Home to confirm.")
      }
    }
  }

  private fun cacheFile() = File(app.filesDir, "devices-cache.json")

  private fun loadCachedDevices(): List<Device> =
    try {
      parse(JSONArray(cacheFile().readText()))
    } catch (_: Exception) {
      emptyList()
    }

  private fun parse(rows: JSONArray): List<Device> =
    (0 until rows.length()).mapNotNull { i ->
      val d = rows.optJSONObject(i) ?: return@mapNotNull null
      val pk = d.optString("productKey")
      val dk = d.optString("deviceKey")
      if (pk.isEmpty() || dk.isEmpty()) return@mapNotNull null
      Device(
        pk = pk,
        dk = dk,
        name = d.optString("deviceName").ifBlank { d.optString("productName", "Air conditioner") },
        product = d.optString("productName", "Air conditioner"),
        reportedOnline =
          if (d.has("onlineStatus")) d.optInt("onlineStatus", -1).let { if (it < 0) null else it == 1 } else null,
        shareCode = d.optString("shareCode").takeIf { it.isNotBlank() && it != "null" },
      )
    }

  private fun items(root: JSONObject): JSONArray? {
    val d = root.opt("data")
    if (d is JSONArray) return d
    if (d is JSONObject) for (key in arrayOf("list", "rows", "records")) d.optJSONArray(key)?.let { return it }
    return null
  }
}

class AppPrefs(context: Context) {
  private val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
  private val _hideContent = MutableStateFlow(prefs.getBoolean("hideContent", true))
  /** FLAG_SECURE: hide app content from screenshots and the recents preview. Default on. */
  val hideContent: StateFlow<Boolean> = _hideContent.asStateFlow()

  fun setHideContent(value: Boolean) {
    prefs.edit().putBoolean("hideContent", value).apply()
    _hideContent.value = value
  }
}
