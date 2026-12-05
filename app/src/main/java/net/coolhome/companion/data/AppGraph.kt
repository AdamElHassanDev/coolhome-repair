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
import net.coolhome.companion.QuecAuthClient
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
  /** Wi-Fi signal the module last reported, in dBm. */
  val signalDbm: Int? = null,
  val lastOnlineMs: Long? = null,
  val lastOfflineMs: Long? = null,
  val activatedMs: Long? = null,
  val addedMs: Long? = null,
) {
  val id
    get() = "$pk:$dk"

  /** The official app's device page shows the device key as the MAC address. */
  val mac: String?
    get() = dk.takeIf { it.matches(Regex("[0-9A-Fa-f]{12}")) }?.uppercase()?.chunked(2)?.joinToString(":")
}

/** Module details from getDeviceBusinessAttributes (data.deviceData), which the official "Device info" page reads. */
@Immutable
data class DeviceDetails(
  /** Wi-Fi module firmware; the official app's "Version" row. */
  val firmware: String?,
  val module: String?,
  val sdkVersion: String?,
  val protocolVersions: String?,
  val signalDbm: Int?,
  /** TSL device_id ("Model ID") as stored in the cloud. */
  val modelId: String?,
  val updatedAt: String?,
)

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
    net.coolhome.companion.notify.MessageAlerts.ensureScheduled(this)
  }
}

/** Process-wide owner of the saved accounts, the active session and every long-lived store. */
object AppGraph {
  lateinit var app: Context
    private set

  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val _signedIn = MutableStateFlow(false)
  /** True while the active account has a session (or in demo mode). */
  val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()
  private val _accounts = MutableStateFlow<List<SessionHolder.Account>>(emptyList())
  val accounts: StateFlow<List<SessionHolder.Account>> = _accounts.asStateFlow()
  private val _activeId = MutableStateFlow<String?>(null)
  val activeId: StateFlow<String?> = _activeId.asStateFlow()
  private val _login = MutableStateFlow(LoginRequest())
  /** What the sign-in screen should show: why it's open, which email to fill, whether it can be cancelled. */
  val login: StateFlow<LoginRequest> = _login.asStateFlow()
  private val _devices = MutableStateFlow(DevicesState())
  val devices: StateFlow<DevicesState> = _devices.asStateFlow()
  private val controllers = LinkedHashMap<String, Ac>()
  /** Debug builds only: a simulated AC for UI review, enabled by a marker file. */
  var demo = false
    private set
  private var foreground = false
  /** Account the current session objects (controllers, routines, caches) belong to. */
  private var sessionAccount: String? = null
    set(value) {
      field = value
      _session.value = value
    }
  private val _session = MutableStateFlow<String?>(null)
  /** The account whose session is open; screens are rebuilt when it changes so none keeps another account's stores. */
  val session: StateFlow<String?> = _session.asStateFlow()
  lateinit var lastKnown: LastKnownStore
    private set

  lateinit var prefs: AppPrefs
    private set

  var routines: RoutinesStore? = null
    private set

  @Immutable
  data class LoginRequest(
    /** True when adding another account while one is signed in; the screen offers Cancel. */
    val adding: Boolean = false,
    val email: String = "",
    val notice: String? = null,
  )

  fun init(context: Context) {
    app = context.applicationContext
    SessionHolder.init(app)
    prefs = AppPrefs(app)
    demo = net.coolhome.companion.BuildConfig.DEBUG && File(app.filesDir, "demo-mode").exists()
    lastKnown = LastKnownStore(app, "demo")
    SessionHolder.setListener(
      object : SessionHolder.Listener {
        override fun accountsChanged() {
          scope.launch { syncAccounts() }
        }

        override fun sessionEnded(accountId: String) {
          scope.launch { onSessionEnded(accountId) }
        }
      }
    )
    syncAccounts()
    if (demo) {
      _signedIn.value = true
      _devices.value = DevicesState(listOf(Device("demo", "ac", "Living room", "Wall Split", true)), loaded = true)
      routines = RoutinesStore(app, File(app.filesDir, "demo-backups"), net.coolhome.companion.TokenSource.fixed("demo"))
    } else {
      migrateLegacyData()
      openActive()
    }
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

  private fun tokens(): net.coolhome.companion.TokenSource? =
    sessionAccount?.let { SessionHolder.tokens(it) }

  private fun syncAccounts() {
    _accounts.value = SessionHolder.accounts()
    _activeId.value = SessionHolder.activeId()
  }

  /** Starts the active account's session, or shows sign-in when it has none. */
  private fun openActive() {
    syncAccounts()
    val active = SessionHolder.active()
    if (active != null && active.signedIn) {
      _signedIn.value = true
      startSession(active.id)
    } else {
      _signedIn.value = false
      _login.value = LoginRequest(email = active?.email.orEmpty())
    }
  }

  private fun startSession(id: String) {
    closeSession()
    sessionAccount = id
    lastKnown = LastKnownStore(app, id)
    _devices.value = DevicesState(devices = loadCachedDevices(), loaded = cacheFile().exists())
    routines = RoutinesStore(app, File(accountDir(id), "automation-backups"), SessionHolder.tokens(id))
    refreshDevices(quiet = false)
    if (id == SessionHolder.LEGACY_ID) identifyLegacyAccount()
  }

  /** Closes everything that holds the current account's token or data. */
  private fun closeSession() {
    controllers.values.forEach { it.close() }
    controllers.clear()
    routines?.close()
    routines = null
    sessionAccount = null
    _devices.value = DevicesState()
  }

  /** A sign-in from the login screen. Becomes the active account. */
  fun onSignedIn(email: String, session: QuecAuthClient.Session) {
    val legacyEmailUnknown = SessionHolder.accounts().any { it.id == SessionHolder.LEGACY_ID }
    SessionHolder.signIn(email, session)
    if (legacyEmailUnknown) identifyLegacyAccount()
    _login.value = LoginRequest()
    openActive()
  }

  /** Opens sign-in for another account; the current one keeps running underneath until it succeeds. */
  fun addAccount() {
    _login.value = LoginRequest(adding = true)
  }

  fun cancelLogin() {
    _login.value = LoginRequest()
  }

  fun switchAccount(id: String) {
    if (demo || id == sessionAccount) {
      _login.value = LoginRequest()
      return
    }
    closeSession()
    SessionHolder.setActive(id)
    _login.value = LoginRequest()
    openActive()
  }

  /** Signs the active account out and forgets it; another saved account takes over if there is one. */
  fun signOut() {
    val id = SessionHolder.activeId() ?: run {
      _signedIn.value = false
      return
    }
    // Also end the session on the server (official userLogout); the phone forgets it either way.
    if (!demo) {
      val token = runCatching { SessionHolder.tokens(id).current() }.getOrNull()
      if (token != null) scope.launch(Dispatchers.IO) { runCatching { net.coolhome.companion.QuecAccountClient(app).logout(token) } }
    }
    removeAccount(id)
  }

  /** Forgets a saved account. Its routine backups stay on the phone, as they did after sign-out before. */
  fun removeAccount(id: String) {
    val wasOpen = id == sessionAccount
    if (wasOpen) closeSession()
    SessionHolder.remove(id)
    LastKnownStore(app, id).clear()
    File(accountDir(id), "devices-cache.json").delete()
    if (wasOpen || SessionHolder.activeId() != sessionAccount) openActive() else syncAccounts()
  }

  private fun onSessionEnded(id: String) {
    syncAccounts()
    if (id != sessionAccount) return
    closeSession()
    val email = SessionHolder.accounts().firstOrNull { it.id == id }?.email.orEmpty()
    _signedIn.value = false
    _login.value =
      LoginRequest(
        email = email,
        notice = "Your Coolhome sign-in${if (email.isEmpty()) "" else " for $email"} has ended. Sign in again to keep using it.",
      )
  }

  // ------------------------------------------------------------------ per-account data

  private fun accountDir(id: String) = File(File(app.filesDir, "accounts"), id)

  /**
   * Data from the single-account version (device list cache, last-known AC values, routine backups)
   * moves into the migrated "legacy" account's folder, so it never shows up under another account.
   */
  private fun migrateLegacyData() {
    if (SessionHolder.accounts().none { it.id == SessionHolder.LEGACY_ID }) return
    val dir = accountDir(SessionHolder.LEGACY_ID).apply { mkdirs() }
    File(app.filesDir, "devices-cache.json").takeIf { it.exists() }?.let { it.renameTo(File(dir, "devices-cache.json")) }
    File(app.filesDir, "automation-backups").takeIf { it.exists() }?.let { old ->
      val target = File(dir, "automation-backups")
      if (!target.exists()) old.renameTo(target)
    }
    LastKnownStore.moveAll(app, "last-known", LastKnownStore.prefsName(SessionHolder.LEGACY_ID))
  }

  /** Looks up the email of the session migrated from the single-account version, then files it under that email. */
  private fun identifyLegacyAccount() {
    scope.launch {
      val email =
        withContext(Dispatchers.IO) {
          runCatching {
              QuecReadClient(SessionHolder.tokens(SessionHolder.LEGACY_ID)).use { it.userInfo().getJSONObject("data").optString("email") }
            }
            .getOrNull()
        }
      if (email.isNullOrBlank() || SessionHolder.accounts().none { it.id == SessionHolder.LEGACY_ID }) return@launch
      val reopen = sessionAccount == SessionHolder.LEGACY_ID
      if (reopen) closeSession()
      val id = SessionHolder.adoptLegacy(email)
      if (id != null) {
        val from = accountDir(SessionHolder.LEGACY_ID)
        val to = accountDir(id)
        if (from.exists() && !to.exists()) from.renameTo(to)
        else if (from.exists()) {
          // Already have data for this email: keep the newer device cache; leave old backups in place.
          File(from, "automation-backups").takeIf { it.exists() && !File(to, "automation-backups").exists() }?.renameTo(File(to, "automation-backups"))
        }
        LastKnownStore.moveAll(app, LastKnownStore.prefsName(SessionHolder.LEGACY_ID), LastKnownStore.prefsName(id))
      }
      if (reopen) openActive() else syncAccounts()
    }
  }

  /** One warm controller per device, created on first use and shared by every screen. */
  fun controller(device: Device): Ac? {
    if (demo) return controllers.getOrPut(device.id) { DemoAc(app) }
    val t = tokens() ?: return null
    return controllers.getOrPut(device.id) {
      AcController(app, t, device.pk, device.dk, lastKnown).also { c ->
        if (!foreground) c.setActive(false)
        // As in the official panel, a manual change ends a running sleep curve in the cloud too.
        c.onCurveStopper = {
          if (_sleepCurves.value[device.id]?.any { it.enabled } == true)
            scope.launch {
              val r = stopSleepCurves(device, null)
              if (r !is ChangeResult.Done && r != null) _notices.tryEmit("The sleep curve may still be running: ${(r as? ChangeResult.Failed)?.message ?: (r as? ChangeResult.Unconfirmed)?.message}")
            }
        }
      }
    }
  }

  fun refreshDevices(quiet: Boolean) {
    if (demo) return
    val t = tokens() ?: return
    val account = sessionAccount
    if (_devices.value.refreshing) return
    _devices.value = _devices.value.copy(refreshing = true, error = if (quiet) _devices.value.error else null)
    scope.launch {
      val result =
        withContext(Dispatchers.IO) {
          runCatching { fetchDeviceRows(t) }
        }
      // A switch while loading: this result belongs to another account.
      if (account != sessionAccount) return@launch
      result
        .onSuccess { rows ->
          runCatching { cacheFile().writeText(rows.toString()) }
          val parsed = parse(rows)
          _devices.value = DevicesState(parsed, loaded = true, updatedAtMs = System.currentTimeMillis())
          // Close the live connection of any AC that's no longer on this account (removed or unshared).
          val ids = parsed.map { it.id }.toSet()
          controllers.keys.filter { it !in ids }.forEach { id -> controllers.remove(id)?.close() }
          // Room names for the home cards (official family mode).
          runCatching { net.coolhome.companion.data.HouseholdStore.refreshDeviceRooms() }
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

  private fun fetchDeviceRows(t: net.coolhome.companion.TokenSource): JSONArray {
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
    val t = tokens() ?: return RenameResult.Failed("Your Coolhome sign-in has ended. Sign in again.")
    val account = sessionAccount
    return withContext(Dispatchers.IO) {
      try {
        val client = net.coolhome.companion.QuecDeviceClient(t)
        val share = device.shareCode
        if (share != null) client.renameShared(share, name) else client.rename(device.pk, device.dk, name)
      } catch (e: Exception) {
        val m = e.message ?: "Couldn't reach Coolhome"
        return@withContext when {
          e is net.coolhome.companion.TokenSource.SessionExpiredException ->
            RenameResult.Failed(if (e.renewed) "Your sign-in was renewed. The name wasn't changed; try again." else "Your Coolhome sign-in has ended. Sign in again.")
          m == "Session expired" -> RenameResult.Failed("Your Coolhome sign-in has ended. Sign in again.")
          e is net.coolhome.companion.QuecDeviceClient.RejectedException || e is IllegalArgumentException -> RenameResult.Failed("$m. The name wasn't changed.")
          else -> RenameResult.Unconfirmed("$m. If it reached Coolhome the name may already have changed; pull to refresh on Home to check.")
        }
      }
      try {
        val rows = fetchDeviceRows(t)
        val list = parse(rows)
        // Only update the list and cache if the same account is still open.
        val same = withContext(Dispatchers.Main) {
          (account == sessionAccount).also { same ->
            if (same) {
              runCatching { cacheFile().writeText(rows.toString()) }
              _devices.value = _devices.value.copy(devices = list, updatedAtMs = System.currentTimeMillis(), error = null)
            }
          }
        }
        if (!same) RenameResult.Done
        else if (list.firstOrNull { it.id == device.id }?.name == name) RenameResult.Done
        else RenameResult.Unconfirmed("Coolhome accepted the change but still shows the old name. Pull to refresh on Home in a moment.")
      } catch (e: Exception) {
        RenameResult.Unconfirmed("Coolhome accepted the new name, but the check afterwards failed. Pull to refresh on Home to confirm.")
      }
    }
  }

  private fun cacheFile() = File(accountDir(sessionAccount ?: "none"), "devices-cache.json").also { it.parentFile?.mkdirs() }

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
        signalDbm = d.opt("signalStrength")?.toString()?.toIntOrNull()?.takeIf { it in -130..0 },
        lastOnlineMs = millis(d, "lastConnTimeTs"),
        lastOfflineMs = millis(d, "lastOfflineTimeTs"),
        activatedMs = millis(d, "activeTimeTs"),
        addedMs = millis(d, "deviceBindTimeTs"),
      )
    }

  private fun millis(o: JSONObject, key: String): Long? =
    o.opt(key)?.toString()?.toLongOrNull()?.takeIf { it > 0 }?.let { if (it < 100_000_000_000L) it * 1000 else it }

  private fun text(o: JSONObject?, key: String): String? =
    o?.opt(key)?.takeIf { it != JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

  /** Reads the AC's module details. Read-only; nothing is sent to the AC. */
  suspend fun deviceDetails(device: Device): Result<DeviceDetails> {
    if (demo) return Result.success(DeviceDetails("DEMO_1.0.0", "Demo module", "2.2.0", "3.0.0 / 1.3.0", -55, "2048", null))
    val t = tokens() ?: return Result.failure(IllegalStateException("Signed out"))
    return withContext(Dispatchers.IO) {
      runCatching {
        QuecReadClient(t).use { client ->
          val data = client.attributes(device.pk, device.dk).getJSONObject("data")
          val dd = data.optJSONObject("deviceData")
          val tsl = data.optJSONArray("customizeTslInfo")
          var modelId: String? = null
          if (tsl != null)
            for (i in 0 until tsl.length()) {
              val row = tsl.optJSONObject(i) ?: continue
              if (row.optString("resourceCode") == "device_id")
                modelId = text(row, "resourceValce") ?: text(row, "resourceValue")
            }
          val com = text(dd, "comProtocolVer")
          val dat = text(dd, "dataProtocolVer")
          DeviceDetails(
            firmware = text(dd, "version"),
            module = text(dd, "type"),
            sdkVersion = text(dd, "sdkVer"),
            protocolVersions = listOfNotNull(com, dat).joinToString(" / ").ifEmpty { null },
            signalDbm = dd?.opt("signalStrength")?.toString()?.toIntOrNull()?.takeIf { it in -130..0 },
            modelId = modelId,
            updatedAt = text(dd, "updateTime"),
          )
        }
      }
    }
  }

  // ------------------------------------------------------------------ timers

  sealed interface ChangeResult {
    /** The cloud accepted it and a fresh read shows it. */
    data class Done(val message: String) : ChangeResult
    /** Sent, but the read-back didn't show it (yet). */
    data class Unconfirmed(val message: String) : ChangeResult
    /** Nothing changed. */
    data class Failed(val message: String) : ChangeResult
  }

  private val demoTimers = mutableListOf<AcTimer>()

  suspend fun timers(device: Device): Result<List<AcTimer>> {
    if (demo) return Result.success(demoTimers.toList())
    val t = tokens() ?: return Result.failure(IllegalStateException("Signed out"))
    return withContext(Dispatchers.IO) {
      runCatching {
        net.coolhome.companion.QuecTimerClient(t).use { c ->
          val list = c.list(device.pk, device.dk)
          (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(AcTimer::parse) }.sortedBy { it.minutes }
        }
      }
    }
  }

  private val _timerCache = MutableStateFlow<Map<String, List<AcTimer>>>(emptyMap())
  /** Last-read timers per device id, for the "Timer: on at 07:30" status line (panel 1269). */
  val timerCache: StateFlow<Map<String, List<AcTimer>>> = _timerCache.asStateFlow()

  /** Reads a device's timers into [timerCache]; screens poll it every minute while one is on. */
  suspend fun loadTimerCache(device: Device): Result<List<AcTimer>> =
    timers(device).onSuccess { _timerCache.value = _timerCache.value + (device.id to it) }

  /** The enabled timer that fires next (the panel's useClosestTiming), if any. */
  fun nextTimer(deviceId: String, now: java.util.Calendar = java.util.Calendar.getInstance()): AcTimer? =
    _timerCache.value[deviceId].orEmpty().mapNotNull { t -> t.nextRunMs(now)?.let { t to it } }.minByOrNull { it.second }?.first

  /** Adds or replaces a timer, then reads the list back to confirm. */
  suspend fun saveTimer(device: Device, timer: AcTimer, profile: net.coolhome.companion.ModelProfile?, unit: String): ChangeResult {
    if (demo) {
      demoTimers.removeAll { it.ruleId != null && it.ruleId == timer.ruleId }
      demoTimers += timer.copy(ruleId = timer.ruleId ?: java.util.UUID.randomUUID().toString())
      return ChangeResult.Done("Timer saved")
    }
    val t = tokens() ?: return ChangeResult.Failed("Your Coolhome sign-in has ended. Sign in again.")
    return withContext(Dispatchers.IO) {
      val before = runCatching { net.coolhome.companion.QuecTimerClient(t).use { it.list(device.pk, device.dk) } }.getOrNull()
      try {
        net.coolhome.companion.QuecTimerClient(t).use { c ->
          val body = timer.toRequest(device.pk, device.dk, profile, unit)
          if (timer.ruleId == null) c.add(body) else c.update(body)
        }
      } catch (e: Exception) {
        return@withContext writeFailure(e)
      }
      confirmTimers(device, t) { list ->
        list.any { it.minutes == timer.minutes && it.powerOn == timer.powerOn && it.repeat == timer.repeat && it.enabled == timer.enabled &&
          (timer.ruleId == null || it.ruleId == timer.ruleId) &&
          (timer.ruleId != null || before == null || list.size > before.length()) }
      }
    }
  }

  suspend fun setTimerEnabled(device: Device, timer: AcTimer, enabled: Boolean): ChangeResult {
    if (demo) {
      val i = demoTimers.indexOfFirst { it.ruleId == timer.ruleId }
      if (i >= 0) demoTimers[i] = demoTimers[i].copy(enabled = enabled)
      return ChangeResult.Done(if (enabled) "Timer on" else "Timer off")
    }
    val t = tokens() ?: return ChangeResult.Failed("Your Coolhome sign-in has ended. Sign in again.")
    val raw = timer.raw ?: return ChangeResult.Failed("Refresh the timers first.")
    return withContext(Dispatchers.IO) {
      try {
        // The panel puts the whole item back with pk/dk, groupId and the flipped flag.
        val body = JSONObject(raw.toString())
          .put("pk", raw.optString("productKey", device.pk).ifEmpty { device.pk })
          .put("dk", raw.optString("deviceKey", device.dk).ifEmpty { device.dk })
          .put("groupId", net.coolhome.companion.QuecTimerClient.GROUP)
          .put("enabled", enabled)
        net.coolhome.companion.QuecTimerClient(t).use { it.update(body) }
      } catch (e: Exception) {
        return@withContext writeFailure(e)
      }
      confirmTimers(device, t) { list -> list.any { it.ruleId == timer.ruleId && it.enabled == enabled } }
    }
  }

  suspend fun deleteTimer(device: Device, timer: AcTimer): ChangeResult {
    if (demo) {
      demoTimers.removeAll { it.ruleId == timer.ruleId }
      return ChangeResult.Done("Timer deleted")
    }
    val t = tokens() ?: return ChangeResult.Failed("Your Coolhome sign-in has ended. Sign in again.")
    val id = timer.ruleId ?: return ChangeResult.Failed("This timer isn't saved yet.")
    return withContext(Dispatchers.IO) {
      try {
        net.coolhome.companion.QuecTimerClient(t).use { it.delete(listOf(id)) }
      } catch (e: Exception) {
        return@withContext writeFailure(e)
      }
      confirmTimers(device, t) { list -> list.none { it.ruleId == id } }
    }
  }

  // ------------------------------------------------------------------ sleep curves

  private val _sleepCurves = MutableStateFlow<Map<String, List<SleepCurveInfo>>>(emptyMap())
  /** Last-read curve list per device id; the device screen shows the running one. */
  val sleepCurves: StateFlow<Map<String, List<SleepCurveInfo>>> = _sleepCurves.asStateFlow()
  private val _notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
  /** One-off messages for whichever screen is showing (e.g. a curve that couldn't be stopped). */
  val notices: kotlinx.coroutines.flow.SharedFlow<String> = _notices
  private val demoCurves = LinkedHashMap<String, SleepCurve>()
  private val demoEnabled = HashSet<String>()

  private fun publishCurves(device: Device, list: List<SleepCurveInfo>) {
    _sleepCurves.value = _sleepCurves.value + (device.id to list)
  }

  suspend fun loadSleepCurves(device: Device): Result<List<SleepCurveInfo>> {
    if (demo) {
      val list = demoCurves.values.map { SleepCurveInfo(it.id!!, it.name, it.hours, it.id in demoEnabled) }
      publishCurves(device, list)
      return Result.success(list)
    }
    val t = tokens() ?: return Result.failure(IllegalStateException("Signed out"))
    return withContext(Dispatchers.IO) {
      runCatching {
        val a = net.coolhome.companion.QuecSleepClient(t).use { it.list(device.pk, device.dk) }
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(SleepCurveInfo::parse) }
      }.onSuccess { publishCurves(device, it) }
    }
  }

  suspend fun sleepCurve(device: Device, info: SleepCurveInfo, unit: String): Result<SleepCurve> {
    val id = info.id
    if (demo) return demoCurves[id]?.let { Result.success(it) } ?: Result.failure(IllegalStateException("Not found"))
    val t = tokens() ?: return Result.failure(IllegalStateException("Signed out"))
    return withContext(Dispatchers.IO) {
      runCatching {
        val o = net.coolhome.companion.QuecSleepClient(t).use { it.get(info.rawId) }
        SleepCurve.parse(id, o, unit, info.rawId) ?: throw java.io.IOException("Coolhome sent a curve this app can't read")
      }
    }
  }

  suspend fun suggestedCurve(mode: String, hours: Int, unit: String): Result<List<Int>> {
    if (demo) return Result.success(List(hours + 1) { i -> if (mode == "1") (24 + minOf(i, 3) - if (i >= hours - 1) 1 else 0) else (22 - minOf(i, 3)) })
    val t = tokens() ?: return Result.failure(IllegalStateException("Signed out"))
    return withContext(Dispatchers.IO) {
      runCatching {
        val o = net.coolhome.companion.QuecSleepClient(t).use { it.suggested(mode, hours) }
        SleepCurve.suggestedTemps(o, unit).also { if (it.size != hours + 1) throw java.io.IOException("Coolhome's suggestion didn't match $hours hours") }
      }
    }
  }

  suspend fun saveSleepCurve(device: Device, curve: SleepCurve, profile: net.coolhome.companion.ModelProfile?, unit: String, dryOn: Boolean): ChangeResult {
    if (demo) {
      val id = curve.id ?: java.util.UUID.randomUUID().toString()
      demoCurves[id] = curve.copy(id = id)
      loadSleepCurves(device)
      return ChangeResult.Done("Sleep curve saved")
    }
    val t = tokens() ?: return ChangeResult.Failed("Your Coolhome sign-in has ended. Sign in again.")
    return withContext(Dispatchers.IO) {
      val before = _sleepCurves.value[device.id]?.size
      try {
        net.coolhome.companion.QuecSleepClient(t).use { c ->
          val body = curve.toRequest(device.pk, device.dk, profile, unit, dryOn)
          if (curve.id == null) c.save(body) else c.update(body)
        }
      } catch (e: Exception) {
        return@withContext writeFailure(e)
      }
      confirmCurves(device) { list ->
        if (curve.id != null) list.any { it.id == curve.id && it.name == curve.name.trim() && it.hours == curve.hours }
        else list.any { it.name == curve.name.trim() && it.hours == curve.hours } && (before == null || list.size > before)
      }
    }
  }

  /**
   * The panel's enable/disable (module 1718): turning one on first turns off any other running
   * curve, then sets the AC's diy_sleep_switch. Unlike the panel, the AC flag is only written once
   * the cloud has accepted the change.
   */
  suspend fun setSleepCurveEnabled(device: Device, curve: SleepCurveInfo, enabled: Boolean, ac: Ac?): ChangeResult {
    val others = _sleepCurves.value[device.id].orEmpty().filter { it.enabled && it.id != curve.id }
    if (demo) {
      if (enabled) demoEnabled.clear()
      if (enabled) demoEnabled += curve.id else demoEnabled -= curve.id
      ac?.send("diy_sleep_switch", enabled)
      loadSleepCurves(device)
      return ChangeResult.Done(if (enabled) "${curve.name} is on" else "${curve.name} is off")
    }
    val t = tokens() ?: return ChangeResult.Failed("Your Coolhome sign-in has ended. Sign in again.")
    return withContext(Dispatchers.IO) {
      val stopped = ArrayList<String>()
      try {
        net.coolhome.companion.QuecSleepClient(t).use { c ->
          if (enabled) others.forEach { c.setEnabled(it.rawId, false); stopped += it.name }
          c.setEnabled(curve.rawId, enabled)
        }
      } catch (e: Exception) {
        loadSleepCurves(device)
        val base = writeFailure(e)
        if (stopped.isEmpty()) return@withContext base
        return@withContext ChangeResult.Failed("${stopped.joinToString()} was turned off, but ${curve.name} couldn't be turned on: ${(base as? ChangeResult.Failed)?.message ?: (base as? ChangeResult.Unconfirmed)?.message}")
      }
      val flagged = withContext(Dispatchers.Main) {
        val a = ac ?: return@withContext true
        if (a.state.value.supported("diy_sleep_switch")) { a.send("diy_sleep_switch", enabled); true } else false
      }
      val r = confirmCurves(device) { list -> list.any { it.id == curve.id && it.enabled == enabled } && (!enabled || list.none { it.enabled && it.id != curve.id }) }
      if (!flagged && r is ChangeResult.Done)
        ChangeResult.Unconfirmed("Coolhome ${if (enabled) "started" else "stopped"} the curve, but the AC isn't connected, so its sleep-curve flag wasn't updated. It will follow the curve once it's back online.")
      else r
    }
  }

  /** Stops whichever curve is running (before power-off or a manual change, as the panel does). */
  suspend fun stopSleepCurves(device: Device, ac: Ac?): ChangeResult? {
    val running = _sleepCurves.value[device.id].orEmpty().filter { it.enabled }
    if (running.isEmpty()) return null
    var last: ChangeResult? = null
    for (c in running) last = setSleepCurveEnabled(device, c, false, ac)
    return last
  }

  suspend fun deleteSleepCurve(device: Device, curve: SleepCurveInfo): ChangeResult {
    if (curve.enabled) return ChangeResult.Failed("Turn the curve off before deleting it.")
    if (demo) {
      demoCurves.remove(curve.id)
      loadSleepCurves(device)
      return ChangeResult.Done("Sleep curve deleted")
    }
    val t = tokens() ?: return ChangeResult.Failed("Your Coolhome sign-in has ended. Sign in again.")
    return withContext(Dispatchers.IO) {
      try {
        net.coolhome.companion.QuecSleepClient(t).use { it.delete(curve.rawId) }
      } catch (e: Exception) {
        return@withContext writeFailure(e)
      }
      confirmCurves(device) { list -> list.none { it.id == curve.id } }
    }
  }

  private suspend fun confirmCurves(device: Device, check: (List<SleepCurveInfo>) -> Boolean): ChangeResult {
    val r = loadSleepCurves(device)
    return r.fold(
      { if (check(it)) ChangeResult.Done("Saved and confirmed by Coolhome") else ChangeResult.Unconfirmed("Coolhome accepted it, but the list doesn't show the change yet. Refresh in a moment.") },
      { ChangeResult.Unconfirmed("Coolhome accepted it, but checking afterwards failed. Refresh to confirm.") },
    )
  }

  private fun confirmTimers(device: Device, t: net.coolhome.companion.TokenSource, check: (List<AcTimer>) -> Boolean): ChangeResult =
    try {
      val list = net.coolhome.companion.QuecTimerClient(t).use { it.list(device.pk, device.dk) }
      val parsed = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(AcTimer::parse) }
      if (check(parsed)) ChangeResult.Done("Saved and confirmed by Coolhome")
      else ChangeResult.Unconfirmed("Coolhome accepted it, but the timer list doesn't show the change yet. Refresh in a moment.")
    } catch (e: Exception) {
      ChangeResult.Unconfirmed("Coolhome accepted it, but checking afterwards failed. Refresh to confirm.")
    }

  /** Refusals and pre-send failures changed nothing; anything else may or may not have reached Coolhome. */
  private fun writeFailure(e: Exception): ChangeResult =
    when (e) {
      is net.coolhome.companion.TokenSource.SessionExpiredException ->
        ChangeResult.Failed(if (e.renewed) "Your sign-in was renewed. Nothing was changed; try again." else e.message ?: "Sign in again.")
      is net.coolhome.companion.QuecPaas.RejectedException -> ChangeResult.Failed("${e.message}. Nothing was changed.")
      is IllegalArgumentException -> ChangeResult.Failed(e.message ?: "Check the timer settings.")
      else -> ChangeResult.Unconfirmed("${e.message ?: "Connection problem"}. It may or may not have been saved; refresh to check.")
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

  private val _theme = MutableStateFlow(prefs.getString("theme", THEME_SYSTEM).takeIf { it in THEMES } ?: THEME_SYSTEM)
  /** Appearance: follow the phone (default), or always light / always dark. */
  val theme: StateFlow<String> = _theme.asStateFlow()

  fun setTheme(value: String) {
    if (value !in THEMES) return
    prefs.edit().putString("theme", value).apply()
    _theme.value = value
  }

  companion object {
    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"
    val THEMES = setOf(THEME_SYSTEM, THEME_LIGHT, THEME_DARK)
  }
}
