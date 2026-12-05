package net.coolhome.companion.data

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.coolhome.companion.QuecHomeClient
import net.coolhome.companion.QuecPaas
import net.coolhome.companion.QuecReadClient
import net.coolhome.companion.SessionHolder
import net.coolhome.companion.TokenSource
import org.json.JSONArray
import org.json.JSONObject

@Immutable data class Home(val fid: String, val name: String, val role: Int?, val location: String?, val coordinates: String? = null) {
  /** familyCoordinates is "lon,lat" (WeatherViewModel splits it that way). */
  val latLon: Pair<Double, Double>?
    get() {
      val p = coordinates?.split(",")?.mapNotNull { it.trim().toDoubleOrNull() } ?: return null
      return if (p.size == 2 && p[1] in -90.0..90.0 && p[0] in -180.0..180.0) p[1] to p[0] else null
    }
  /** Owner (1) and administrators (2) manage the home; ordinary members (3) only use it (MemberRole). */
  val canManage get() = role == 1 || role == 2
}

@Immutable data class HomesInfo(val homes: List<Home>, val currentFid: String?, val modeEnabled: Boolean?, val autoSwitch: Boolean? = null)

@Immutable data class Room(val frid: String, val name: String, val sort: Int)

@Immutable data class HomeDevice(
  val pk: String,
  val dk: String,
  val name: String,
  val frid: String?,
  val roomName: String?,
  val fid: String? = null,
  val shareCode: String? = null,
  val favourite: Boolean = false,
) {
  val id get() = "$pk:$dk"
  /** CommonUsedRepo.getCommonUsedDeviceType: 1 in a home, 2 shared with you, 3 your own outside homes. */
  val commonType get() = if (fid.isNullOrEmpty()) (if (shareCode.isNullOrEmpty()) 3 else 2) else 1
}

@Immutable data class Member(val uid: String, val name: String, val email: String?, val phone: String?, val role: Int?) {
  val roleLabel get() = roleName(role)
}

fun roleName(role: Int?) = when (role) { 1 -> "Home creator"; 2 -> "Administrator"; 3 -> "Ordinary member"; else -> "Member" }

@Immutable data class Invite(val fid: String, val homeName: String, val role: Int?, val expiresMs: Long?)

@Immutable data class Weather(
  val temperature: String?,
  val text: String?,
  val humidity: String?,
  val aqi: String?,
  val category: String?,
  val pm25: String?,
  val city: String?,
)

@Immutable data class PushTypes(val notice: Boolean, val alert: Boolean, val fault: Boolean)

@Immutable data class Group(val gdid: String, val name: String, val frid: String?, val roomName: String?, val favourite: Boolean, val count: Int?, val shareCode: String? = null) {
  /** Shared with this account by someone else (its row carries the share code). */
  val shared get() = shareCode != null
}

@Immutable data class GroupMember(val pk: String, val dk: String, val name: String, val online: Boolean?)

@Immutable data class GroupDetail(val group: Group, val members: List<GroupMember>)

@Immutable data class ShareUser(val shareCode: String, val label: String, val sharedAtMs: Long?)

@Immutable data class SharePreview(val code: String, val name: String, val product: String?, val pk: String?, val dk: String?, val gdid: String? = null) {
  val isGroup get() = QuecHomeClient.isGroupShare(code)
}

@Immutable data class MsgCounts(val device: Int, val smart: Int, val system: Int) {
  val total get() = device + smart + system
}

/** An AC's own pairing QR code (pk=…&sn=…&v=…), as the official scanner reads it. */
@Immutable
data class PairingCode(val pk: String, val sn: String)

@Immutable
data class Message(val id: String, val title: String, val content: String, val timeMs: Long?, val read: Boolean, val pk: String?, val dk: String?)

@Immutable data class MessagePage(val items: List<Message>, val hasMore: Boolean)

/** One scene or automation run. [result]: true ok, false failed, null partly. */
@Immutable data class RunLog(val id: Long, val name: String, val timeMs: Long?, val result: Boolean?)

@Immutable data class RunStep(val name: String, val detail: String?, val ok: Boolean?)

/** Message-centre tabs in the official order, with the firstLabelList value each sends. */
enum class MessageTab(val label: String, val title: String) {
  Device(QuecHomeClient.LABEL_DEVICE, "Device"),
  Smart(QuecHomeClient.LABEL_SMART, "Smart"),
  System(QuecHomeClient.LABEL_SYSTEM, "System"),
}

/**
 * Homes, rooms, sharing, device removal, the message centre, the offline reminder and run logs.
 * Every write is sent once and then read back: Done only when Coolhome shows it.
 */
object HouseholdStore {
  private val _deviceRooms = MutableStateFlow<Map<String, String>>(emptyMap())
  /** Device id (pk:dk) → room name in the current home, for grouping the Home list. Empty outside home mode. */
  val deviceRooms: StateFlow<Map<String, String>> = _deviceRooms.asStateFlow()
  private val _unread = MutableStateFlow<MsgCounts?>(null)
  /** Unread messages per tab, or null until loaded. */
  val unread: StateFlow<MsgCounts?> = _unread.asStateFlow()
  private var stateAccount: String? = null

  private const val SIGNED_OUT = "Your Coolhome sign-in has ended. Sign in again."
  private const val DEMO = "Not available in demo mode."

  private fun prefs() = AppGraph.app.getSharedPreferences("household", android.content.Context.MODE_PRIVATE)

  /**
   * The official app keeps the current home on the phone (MMKV "familyId") and asks
   * getCurrentFamily for it; Coolhome answers with that home, or its default when none is kept.
   */
  private fun currentHomeFid(c: QuecHomeClient): String? {
    val account = AppGraph.session.value ?: return null
    val kept = prefs().getString("fid:$account", null)
    val fid = text(c.currentFamily(kept).optJSONObject("data"), "fid") ?: return null
    if (fid != kept && account == AppGraph.session.value) prefs().edit().putString("fid:$account", fid).apply()
    return fid
  }

  private fun tokens(): TokenSource? = SessionHolder.activeId()?.let { SessionHolder.tokens(it) }

  /** Drops state that belongs to another account. */
  private fun sameAccount(): Boolean {
    val now = AppGraph.session.value
    if (stateAccount != now) {
      stateAccount = now
      _deviceRooms.value = emptyMap()
      _unread.value = null
    }
    return true
  }

  private suspend fun <T> read(block: (QuecHomeClient) -> T): Result<T> {
    if (AppGraph.demo) return Result.failure(IllegalStateException(DEMO))
    val t = tokens() ?: return Result.failure(IllegalStateException(SIGNED_OUT))
    return withContext(Dispatchers.IO) {
      runCatching { QuecHomeClient(t).use(block) }.recoverCatching { throw IllegalStateException(readMessage(it), it) }
    }
  }

  private fun readMessage(e: Throwable): String =
    when (e) {
      is TokenSource.SessionExpiredException -> e.message ?: SIGNED_OUT
      is QuecPaas.RejectedException -> refusal(e)
      is IllegalArgumentException -> e.message ?: "Check what you entered"
      else -> e.message ?: "Couldn't reach Coolhome. Check your connection."
    }

  /** Sends one write, then [confirm]s with a fresh read. */
  private suspend fun write(
    send: (QuecHomeClient) -> Unit,
    done: String,
    confirm: (QuecHomeClient) -> Boolean,
  ): AppGraph.ChangeResult {
    if (AppGraph.demo) return AppGraph.ChangeResult.Failed(DEMO)
    val t = tokens() ?: return AppGraph.ChangeResult.Failed(SIGNED_OUT)
    val account = AppGraph.session.value
    return withContext(Dispatchers.IO) {
      try {
        QuecHomeClient(t).use(send)
      } catch (e: Exception) {
        return@withContext failure(e)
      }
      if (account != AppGraph.session.value)
        return@withContext AppGraph.ChangeResult.Unconfirmed("Coolhome accepted it, but you switched accounts before it could be checked.")
      try {
        if (QuecHomeClient(t).use(confirm)) AppGraph.ChangeResult.Done(done)
        else AppGraph.ChangeResult.Unconfirmed("Coolhome accepted it, but doesn't show the change yet. Refresh in a moment.")
      } catch (e: Exception) {
        AppGraph.ChangeResult.Unconfirmed("Coolhome accepted it, but checking afterwards failed. Refresh to confirm.")
      }
    }
  }

  /** Codes FamilyUtil handles: home mode switched off / on since the screen was loaded. */
  private fun refusal(e: QuecPaas.RejectedException): String =
    when (e.code) {
      5973 -> "Home mode is off on this account, so homes and rooms can't be changed"
      100007 -> "Home mode was just turned on for this account. Go back and open this page again"
      // DeviceAddActivity's bind results.
      5049, 50009 -> "This AC has already been added to an account"
      5864 -> "Home members can't accept home device sharing"
      5461 -> "Adding the AC timed out. Please add it again"
      else -> e.message ?: "Coolhome refused the request"
    }

  /** Refusals and pre-send failures changed nothing; anything else may or may not have arrived. */
  private fun failure(e: Exception): AppGraph.ChangeResult =
    when (e) {
      is TokenSource.SessionExpiredException ->
        AppGraph.ChangeResult.Failed(if (e.renewed) "Your sign-in was renewed. Nothing was changed; try again." else e.message ?: SIGNED_OUT)
      is QuecPaas.RejectedException -> AppGraph.ChangeResult.Failed("${refusal(e)}. Nothing was changed.")
      is IllegalArgumentException -> AppGraph.ChangeResult.Failed(e.message ?: "Check what you entered.")
      else -> AppGraph.ChangeResult.Unconfirmed("${e.message ?: "Connection problem"}. It may or may not have reached Coolhome; refresh to check.")
    }

  // ------------------------------------------------------------------ parsing helpers

  private fun rows(root: JSONObject): JSONArray {
    val d = root.opt("data")
    if (d is JSONArray) return d
    if (d is JSONObject) for (key in arrayOf("list", "rows", "records")) d.optJSONArray(key)?.let { return it }
    return JSONArray()
  }

  private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

  private fun text(o: JSONObject?, key: String): String? =
    o?.opt(key)?.takeIf { it != JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

  private fun millis(o: JSONObject?, vararg keys: String): Long? {
    for (k in keys) {
      val v = text(o, k)?.toLongOrNull()?.takeIf { it > 0 } ?: continue
      return if (v < 100_000_000_000L) v * 1000 else v
    }
    return null
  }

  private fun hasNext(root: JSONObject, page: Int, got: Int, pageSize: Int): Boolean {
    val d = root.optJSONObject("data") ?: return false
    if (d.has("hasNextPage")) return d.optBoolean("hasNextPage")
    val total = d.optInt("total", -1)
    return if (total >= 0) page * pageSize < total else got >= pageSize
  }

  // ------------------------------------------------------------------ remove / leave

  /** Owner: unbinds the AC from the account. Shared: leaves the share. Confirmed by re-reading the device list. */
  suspend fun removeDevice(device: Device): AppGraph.ChangeResult {
    val share = device.shareCode
    val r =
      write(
        send = { if (share != null) it.leaveShared(share) else it.unbind(device.pk, device.dk) },
        done = if (share != null) "You no longer have access to ${device.name}" else "${device.name} was removed from your account",
        confirm = { _ -> deviceRows().none { text(it, "productKey") == device.pk && text(it, "deviceKey") == device.dk } },
      )
    if (r !is AppGraph.ChangeResult.Failed) withContext(Dispatchers.Main) { AppGraph.refreshDevices(quiet = true) }
    return r
  }

  private fun deviceRows(): List<JSONObject> {
    val t = tokens() ?: throw IllegalStateException(SIGNED_OUT)
    val out = ArrayList<JSONObject>()
    QuecReadClient(t).use { c ->
      var page = 1
      while (page <= 10) {
        val root = c.devices(page)
        val list = rows(root)
        out += objects(list)
        if (!hasNext(root, page, list.length(), 10)) break
        page++
      }
    }
    return out
  }

  // ------------------------------------------------------------------ sharing (owner)

  /** Creates a share code valid for 30 minutes, like the official share page. */
  suspend fun createShare(device: Device): Result<Pair<String, Long>> {
    val expires = System.currentTimeMillis() + QuecHomeClient.SHARE_ACCEPT_WINDOW_MS
    if (AppGraph.demo) return Result.failure(IllegalStateException(DEMO))
    val t = tokens() ?: return Result.failure(IllegalStateException(SIGNED_OUT))
    return withContext(Dispatchers.IO) {
      try {
        Result.success(QuecHomeClient(t).use { it.createShare(device.pk, device.dk, expires) } to expires)
      } catch (e: Exception) {
        Result.failure(IllegalStateException(readMessage(e), e))
      }
    }
  }

  suspend fun shareUsers(device: Device): Result<List<ShareUser>> = read { c -> parseShareUsers(c.shareUsers(device.pk, device.dk)) }

  private fun parseShareUsers(root: JSONObject): List<ShareUser> =
    objects(rows(root)).mapNotNull { row ->
      val info = row.optJSONObject("shareInfo")
      val user = row.optJSONObject("userInfo")
      val code = text(info, "shareCode") ?: return@mapNotNull null
      val label =
        if (user == null || user.length() == 0) "Not accepted yet"
        else text(user, "email") ?: text(user, "phone") ?: text(user, "nikeName") ?: text(user, "nickName") ?: "Coolhome user"
      ShareUser(code, label, millis(info, "acceptingTimeTs", "acceptingTime", "shareTimeTs", "createTimeTs"))
    }

  suspend fun revokeShare(device: Device, user: ShareUser): AppGraph.ChangeResult =
    write(
      send = { it.revokeShare(user.shareCode) },
      done = "${user.label} no longer has access",
      confirm = { c -> parseShareUsers(c.shareUsers(device.pk, device.dk)).none { it.shareCode == user.shareCode } },
    )

  // ------------------------------------------------------------------ sharing (receiver)

  suspend fun previewShare(code: String): Result<SharePreview> {
    val clean = try { QuecHomeClient.shareCode(code) } catch (e: IllegalArgumentException) { return Result.failure(e) }
    if (QuecHomeClient.isGroupShare(clean))
      return read { c ->
        val d = c.groupSharePreview(clean).optJSONObject("data") ?: throw IllegalStateException("Coolhome didn't find that group share")
        SharePreview(clean, text(d, "groupDeviceName") ?: "Group of ACs", "Group of ACs", null, null, text(d, "gdid"))
      }
    return read { c ->
      val d = c.sharePreview(clean).optJSONObject("data")
      SharePreview(
        clean,
        text(d, "deviceName") ?: text(d, "productName") ?: "Air conditioner",
        text(d, "productName"),
        text(d, "productKey"),
        text(d, "deviceKey"),
      )
    }
  }

  suspend fun acceptShare(preview: SharePreview, name: String): AppGraph.ChangeResult {
    if (preview.isGroup) {
      // The official add page shows the group's name read-only and sends only the code (DeviceRepository.addShareGroup).
      return write(
        send = { it.acceptGroupShare(preview.code) },
        done = "${preview.name} was added",
        confirm = { c ->
          val fid = currentHomeFid(c) ?: return@write false
          groupList(c, fid).any { it.shareCode == preview.code || (preview.gdid != null && it.gdid == preview.gdid) }
        },
      )
    }
    val r =
      write(
        send = { it.acceptShare(preview.code, name) },
        done = "Added to your account",
        confirm = { _ ->
          deviceRows().any {
            text(it, "shareCode") == preview.code || (preview.pk != null && text(it, "productKey") == preview.pk && text(it, "deviceKey") == preview.dk)
          }
        },
      )
    if (r !is AppGraph.ChangeResult.Failed) withContext(Dispatchers.Main) { AppGraph.refreshDevices(quiet = true) }
    return r
  }

  // ------------------------------------------------------------------ add an AC by serial number

  /** Reads a scanned pairing code; null when the official scanner would do nothing with it. */
  fun pairingCode(text: String): PairingCode? = QuecHomeClient.pairingCode(text)?.let { PairingCode(it[0], it[1]) }

  /**
   * As DeviceAddViewModel.addDeviceBySN: binds by serial number into the current home when home
   * mode is on (else to the account), then, when Coolhome answers 200 with the AC's dk, sets its
   * time zone to the phone's (result ignored, as there). Confirmed by re-reading the device list.
   */
  suspend fun bindBySn(code: PairingCode, name: String): Pair<AppGraph.ChangeResult, String?> {
    val clean =
      try { QuecHomeClient.name(name, net.coolhome.companion.QuecDeviceClient.MAX_NAME) }
      catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") to null }
    // The official app reads home mode and the current home from what it keeps on the phone; here they're read first, so a failed read sends nothing.
    val fid =
      read { c ->
        val cfg = runCatching { c.familyModeConfig().optJSONObject("data") }.getOrNull()
        if (cfg?.optBoolean("enabledFamilyMode") == true) runCatching { currentHomeFid(c) }.getOrNull() else null
      }.getOrElse { return AppGraph.ChangeResult.Failed("${it.message ?: "Couldn't reach Coolhome"}. Nothing was changed.") to null }
    var dk: String? = null
    val r =
      write(
        send = { c ->
          dk = text(c.bindDeviceSn(code.pk, code.sn, clean, fid).optJSONObject("data"), "dk")
          dk?.let { k -> runCatching { c.setDeviceTimeZone(code.pk, k, QuecHomeClient.officialTimeZone()) } }
        },
        done = "$clean was added",
        confirm = { _ ->
          val k = dk
          deviceRows().any { text(it, "productKey") == code.pk && (if (k != null) text(it, "deviceKey") == k else text(it, "sn") == code.sn) }
        },
      )
    if (r !is AppGraph.ChangeResult.Failed) withContext(Dispatchers.Main) { AppGraph.refreshDevices(quiet = true) }
    // The official app opens its room page next only in home mode (DeviceAddActivity: type 1 && isFamilyModel).
    return r to (if (r !is AppGraph.ChangeResult.Failed && fid != null) dk else null)
  }

  // ------------------------------------------------------------------ after adding: name, room, favourite

  /** What the post-add page edits; null when home mode is off (the official page then has no rooms). */
  @Immutable
  data class RoomSetup(val home: Home, val name: String, val rooms: List<Room>, val frid: String?, val favourite: Boolean)

  /**
   * Loads the official post-add page (EditDeviceActivity / EditDeviceViewModel) for one AC: home
   * mode and the current home, its rooms (getFamilyRoomList), and the AC's name. The official page
   * starts with favourite on (DeviceUtil.getData: isCommonUsed true).
   */
  suspend fun roomSetup(pk: String, dk: String): Result<RoomSetup?> =
    read { c ->
      val cfg = c.familyModeConfig().optJSONObject("data")
      if (cfg?.optBoolean("enabledFamilyMode") != true) return@read null
      val fid = currentHomeFid(c) ?: return@read null
      val home = parseHomes(c.families()).firstOrNull { it.fid == fid } ?: Home(fid, "Home", null, null, null)
      val rooms = parseRooms(c.rooms(fid))
      val d = homeDeviceList(c, fid).firstOrNull { it.pk == pk && it.dk == dk }
      val name = d?.name ?: deviceRows().firstOrNull { text(it, "productKey") == pk && text(it, "deviceKey") == dk }?.let { text(it, "deviceName") } ?: "Air conditioner"
      RoomSetup(home, name, rooms, d?.frid?.takeIf { f -> rooms.any { it.frid == f } }, true)
    }

  /** The page's Save: setDeviceInfo, then a re-read of the home's devices. */
  suspend fun saveRoomSetup(setup: RoomSetup, pk: String, dk: String, name: String, room: Room?, favourite: Boolean): AppGraph.ChangeResult {
    val clean =
      try { QuecHomeClient.name(name, net.coolhome.companion.QuecDeviceClient.MAX_NAME) }
      catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") }
    var refused: String? = null
    val r =
      write(
        send = { c ->
          val failed = c.setDeviceInfo(setup.home.fid, pk, dk, clean, room?.frid, favourite).optJSONObject("data")?.optJSONArray("failureList")
          if (failed != null && failed.length() > 0) refused = text(failed.optJSONObject(0), "msg") ?: ""
        },
        done = if (room != null) "$clean is in ${room.name}" else "$clean saved",
        confirm = { c ->
          homeDeviceList(c, setup.home.fid).any { it.pk == pk && it.dk == dk && it.name == clean && (room == null || it.frid == room.frid) }
        },
      )
    refused?.let { m ->
      // EditDeviceActivity: "Information failed to be set", with Retry or Exit.
      return AppGraph.ChangeResult.Failed(if (m.isEmpty()) "Coolhome couldn't save these settings. Try again, or skip and change them later" else "$m. Try again, or skip and change them later")
    }
    refreshDeviceRooms()
    refreshFavourites()
    if (r !is AppGraph.ChangeResult.Failed) withContext(Dispatchers.Main) { AppGraph.refreshDevices(quiet = true) }
    return r
  }

  // ------------------------------------------------------------------ offline reminder

  suspend fun offlineReminder(device: Device): Result<Boolean> =
    read { c -> reminderOn(c.offlineReminder(device.pk, device.dk)) }

  private fun reminderOn(root: JSONObject): Boolean {
    val v = root.optJSONObject("data")?.opt("enableOfflineReminder")
    return v?.toString() == "1" || v == true || v?.toString() == "true"
  }

  suspend fun setOfflineReminder(device: Device, on: Boolean): AppGraph.ChangeResult =
    write(
      send = { it.setOfflineReminder(device.pk, device.dk, on) },
      done = if (on) "Offline reminder on" else "Offline reminder off",
      confirm = { reminderOn(it.offlineReminder(device.pk, device.dk)) == on },
    )

  // ------------------------------------------------------------------ homes and rooms

  private fun parseHomes(root: JSONObject): List<Home> =
    objects(rows(root)).mapNotNull { o ->
      val fid = text(o, "fid") ?: return@mapNotNull null
      Home(fid, text(o, "familyName") ?: "Home", o.opt("memberRole")?.toString()?.toIntOrNull(), text(o, "familyLocation"), text(o, "familyCoordinates"))
    }

  suspend fun homes(): Result<HomesInfo> =
    read { c ->
      val cfg = runCatching { c.familyModeConfig().optJSONObject("data") }.getOrNull()
      val mode = cfg?.let { if (it.has("enabledFamilyMode")) it.optBoolean("enabledFamilyMode") else null }
      val auto = cfg?.let { if (it.has("enabledAutoSwitch")) it.optBoolean("enabledAutoSwitch") else null }
      // With home mode off Coolhome may refuse the list (5973); the mode switch must still show.
      val list = try { parseHomes(c.families()) } catch (e: QuecPaas.RejectedException) { if (e.code == 5973) emptyList() else throw e }
      val current = if (list.isEmpty()) null else runCatching { currentHomeFid(c) }.getOrNull()
      HomesInfo(list, current, mode, auto)
    }

  /** Makes a home current, as the official home switcher does (getCurrentFamily with its fid). */
  suspend fun switchHome(home: Home): AppGraph.ChangeResult {
    val account = AppGraph.session.value ?: return AppGraph.ChangeResult.Failed(SIGNED_OUT)
    val r = read { c -> text(c.currentFamily(home.fid).optJSONObject("data"), "fid") }
    return r.fold(
      { fid ->
        if (fid != home.fid) AppGraph.ChangeResult.Failed("Coolhome didn't switch to ${home.name}. Nothing was changed.")
        else {
          if (account == AppGraph.session.value) prefs().edit().putString("fid:$account", fid).apply()
          refreshDeviceRooms()
          AppGraph.ChangeResult.Done("${home.name} is now your current home")
        }
      },
      { AppGraph.ChangeResult.Failed("${it.message ?: "Couldn't reach Coolhome"}. Nothing was changed.") },
    )
  }

  suspend fun addHome(name: String): AppGraph.ChangeResult {
    val clean = try { QuecHomeClient.name(name, QuecHomeClient.MAX_PLACE_NAME) } catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") }
    val before = read { c -> parseHomes(c.families()).count { it.name == clean } }.getOrNull() ?: 0
    return write(
      send = { it.addFamily(clean) },
      done = "Home added",
      confirm = { c -> parseHomes(c.families()).count { it.name == clean } > before },
    )
  }

  suspend fun renameHome(home: Home, name: String): AppGraph.ChangeResult {
    val clean = try { QuecHomeClient.name(name, QuecHomeClient.MAX_PLACE_NAME) } catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") }
    return write(
      send = { it.renameFamily(home.fid, clean) },
      done = "Home renamed",
      confirm = { c -> parseHomes(c.families()).any { it.fid == home.fid && it.name == clean } },
    )
  }

  private fun parseRooms(root: JSONObject): List<Room> =
    objects(rows(root)).mapNotNull { o ->
      val frid = text(o, "frid") ?: return@mapNotNull null
      Room(frid, text(o, "roomName") ?: "Room", o.optInt("roomSort", 0))
    }.sortedBy { it.sort }

  suspend fun rooms(home: Home): Result<List<Room>> = read { parseRooms(it.rooms(home.fid)) }

  suspend fun addRoom(home: Home, name: String): AppGraph.ChangeResult {
    val clean = try { QuecHomeClient.name(name, QuecHomeClient.MAX_PLACE_NAME) } catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") }
    val before = read { c -> parseRooms(c.rooms(home.fid)).count { it.name == clean } }.getOrNull() ?: 0
    return write(
      send = { it.addRoom(home.fid, clean) },
      done = "Room added",
      confirm = { c -> parseRooms(c.rooms(home.fid)).count { it.name == clean } > before },
    )
  }

  suspend fun renameRoom(home: Home, room: Room, name: String): AppGraph.ChangeResult {
    val clean = try { QuecHomeClient.name(name, QuecHomeClient.MAX_PLACE_NAME) } catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") }
    return write(
      send = { it.renameRoom(room.frid, clean) },
      done = "Room renamed",
      confirm = { c -> parseRooms(c.rooms(home.fid)).any { it.frid == room.frid && it.name == clean } },
    ).also { refreshDeviceRooms() }
  }

  suspend fun deleteRoom(home: Home, room: Room): AppGraph.ChangeResult =
    write(
      send = { it.deleteRooms(listOf(room.frid)) },
      done = "${room.name} deleted",
      confirm = { c -> parseRooms(c.rooms(home.fid)).none { it.frid == room.frid } },
    ).also { refreshDeviceRooms() }

  /** Saves the whole order (roomSort = index), as the official room manager does. */
  suspend fun sortRooms(home: Home, ordered: List<Room>): AppGraph.ChangeResult =
    write(
      send = { it.sortRooms(ordered.map { r -> r.frid }) },
      done = "Room order saved",
      confirm = { c -> parseRooms(c.rooms(home.fid)).map { it.frid }.filter { f -> ordered.any { it.frid == f } } == ordered.map { it.frid } },
    )

  private fun homeDeviceList(c: QuecHomeClient, fid: String): List<HomeDevice> {
    val out = ArrayList<HomeDevice>()
    var page = 1
    while (page <= 10) {
      val root = c.familyDevices(fid, page, 100)
      val list = rows(root)
      objects(list).forEach { o ->
        if (text(o, "gdid") != null) return@forEach
        val pk = text(o, "productKey") ?: return@forEach
        val dk = text(o, "deviceKey") ?: return@forEach
        out += HomeDevice(pk, dk, text(o, "deviceName") ?: "Air conditioner", text(o, "frid"), text(o, "roomName"), text(o, "fid"), text(o, "shareCode"), o.optBoolean("isCommonUsed", false))
      }
      if (!hasNext(root, page, list.length(), 100)) break
      page++
    }
    return out
  }

  suspend fun homeDevices(home: Home): Result<List<HomeDevice>> = read { homeDeviceList(it, home.fid) }

  suspend fun moveDevice(home: Home, device: HomeDevice, room: Room): AppGraph.ChangeResult =
    write(
      send = { it.moveDevice(device.pk, device.dk, device.frid, room.frid) },
      done = "${device.name} moved to ${room.name}",
      confirm = { c -> homeDeviceList(c, home.fid).any { it.id == device.id && it.frid == room.frid } },
    ).also { refreshDeviceRooms() }

  /** Reloads [deviceRooms] for the current home. Quiet: failures keep the last map. */
  fun refreshDeviceRooms() {
    sameAccount()
    if (AppGraph.demo) return
    val account = AppGraph.session.value
    AppGraph.scope.launch {
      val r = read { c ->
        val fid = currentHomeFid(c) ?: return@read emptyMap<String, String>()
        homeDeviceList(c, fid).mapNotNull { d -> d.roomName?.let { d.id to it } }.toMap()
      }
      if (account == AppGraph.session.value) r.onSuccess { _deviceRooms.value = it }
    }
  }

  // ------------------------------------------------------------------ message centre

  suspend fun messageCounts(): Result<MsgCounts> {
    sameAccount()
    val account = AppGraph.session.value
    return read { c ->
      val d = c.messageStats().optJSONObject("data")
      fun unread(k: String) = d?.optJSONObject(k)?.optInt("unRead", 0) ?: 0
      MsgCounts(unread("device"), unread("smart"), unread("system"))
    }.onSuccess { if (account == AppGraph.session.value) _unread.value = it }
  }

  /** Refreshes [unread] in the background. */
  fun refreshUnread() {
    AppGraph.scope.launch { messageCounts() }
  }

  private fun parseMessages(root: JSONObject): List<Message> =
    objects(rows(root)).mapNotNull { o ->
      val id = text(o, "id") ?: return@mapNotNull null
      Message(
        id,
        text(o, "title") ?: "",
        text(o, "content") ?: "",
        millis(o, "addTime", "time"),
        o.optBoolean("isRead", false),
        text(o, "pk") ?: text(o, "productKey"),
        text(o, "dk") ?: text(o, "deviceKey"),
      )
    }

  /** Official page size is 20. */
  suspend fun messages(tab: MessageTab, page: Int): Result<MessagePage> =
    read { c ->
      val root = c.messages(tab.label, page, 20)
      val list = parseMessages(root)
      MessagePage(list, hasNext(root, page, list.size, 20))
    }

  /** Marks [ids] read, or the whole tab when [ids] is null (the official "mark all as read"). */
  private fun messagePages(c: QuecHomeClient, tab: MessageTab, pages: Int): List<Message> {
    val out = ArrayList<Message>()
    for (p in 1..pages.coerceIn(1, 10)) {
      val root = c.messages(tab.label, p, 20)
      val list = parseMessages(root)
      out += list
      if (!hasNext(root, p, list.size, 20)) break
    }
    return out
  }

  /** [pages] = how many pages the list has loaded, so the check covers where the message was. */
  suspend fun markRead(tab: MessageTab, ids: List<String>?, pages: Int = 1): AppGraph.ChangeResult =
    write(
      send = { it.markRead(ids?.takeIf { l -> l.isNotEmpty() }, tab.label) },
      done = if (ids == null) "All marked as read" else "Marked as read",
      confirm = { c ->
        if (ids == null) {
          val d = c.messageStats().optJSONObject("data")
          val key = when (tab) { MessageTab.Device -> "device"; MessageTab.Smart -> "smart"; MessageTab.System -> "system" }
          (d?.optJSONObject(key)?.optInt("unRead", 0) ?: 0) == 0
        } else messagePages(c, tab, pages).none { it.id in ids && !it.read }
      },
    ).also { refreshUnread() }

  suspend fun deleteMessage(tab: MessageTab, message: Message, pages: Int = 1): AppGraph.ChangeResult =
    write(
      send = { it.deleteMessage(message.id) },
      done = "Message deleted",
      confirm = { c -> messagePages(c, tab, pages).none { it.id == message.id } },
    ).also { refreshUnread() }

  // ------------------------------------------------------------------ run logs

  /** The official log pages pass the current home only in home mode (FamilyUtil.getFamilyId). */
  private fun logFid(c: QuecHomeClient): String? {
    val enabled = runCatching { c.familyModeConfig().optJSONObject("data")?.optBoolean("enabledFamilyMode", false) }.getOrNull() ?: false
    if (!enabled) return null
    return currentHomeFid(c)
  }

  private class Optional<T>(val value: T)

  private fun sceneResult(v: Int?): Boolean? = when (v) { 1 -> true; 2 -> false; else -> null }

  private fun automationResult(v: Int?): Boolean? = when (v) { 0 -> true; 1 -> false; else -> null }

  /** Official page size is 10; pass the last id to load more. */
  suspend fun sceneLogs(lastId: Long = 0): Result<List<RunLog>> =
    read { c ->
      objects(rows(c.sceneLogs(logFid(c), lastId, 10))).mapNotNull { o ->
        val id = text(o, "executionId")?.toLongOrNull() ?: return@mapNotNull null
        RunLog(id, text(o, "sceneName") ?: "Scene", millis(o, "executionTime"), sceneResult(text(o, "executionResult")?.toIntOrNull()))
      }
    }

  suspend fun sceneLogDetail(log: RunLog): Result<List<RunStep>> =
    read { c ->
      val d = c.sceneLogDetail(log.id).optJSONObject("data")
      objects(d?.optJSONArray("executionList")).map { o ->
        val r = text(o, "executionResult")?.toIntOrNull()
        RunStep(text(o, "deviceName") ?: "Device", null, if (r == null) null else r == 1)
      }
    }

  suspend fun clearSceneLogs(): AppGraph.ChangeResult {
    val fid = read { Optional(logFid(it)) }.getOrElse { return AppGraph.ChangeResult.Failed(it.message ?: "Couldn't reach Coolhome. Nothing was changed.") }.value
    return write(
      send = { it.clearSceneLogs(fid) },
      done = "Scene history cleared",
      confirm = { c -> rows(c.sceneLogs(fid, 0, 10)).length() == 0 },
    )
  }

  suspend fun automationLogs(lastId: Long = 0): Result<List<RunLog>> =
    read { c ->
      objects(rows(c.automationLogs(logFid(c), lastId))).mapNotNull { o ->
        val id = text(o, "logId")?.toLongOrNull() ?: return@mapNotNull null
        RunLog(id, text(o, "name") ?: "Automation", millis(o, "time"), automationResult(text(o, "result")?.toIntOrNull()))
      }
    }

  suspend fun automationLogDetail(log: RunLog): Result<List<RunStep>> =
    read { c ->
      val d = c.automationLogDetail(logFid(c), log.id).optJSONObject("data")
      objects(d?.optJSONArray("logDetails")).map { o ->
        val actions = objects(o.optJSONArray("action")).mapNotNull { a ->
          val n = text(a, "name") ?: return@mapNotNull null
          val v = text(a, "value")
          if (v != null) "$n: $v${text(a, "unit") ?: ""}" else n
        }
        RunStep(text(o, "actionName") ?: "Action", actions.joinToString(", ").ifEmpty { null }, if (o.has("result")) o.optBoolean("result") else null)
      }
    }

  suspend fun clearAutomationLogs(): AppGraph.ChangeResult {
    val fid = read { Optional(logFid(it)) }.getOrElse { return AppGraph.ChangeResult.Failed(it.message ?: "Couldn't reach Coolhome. Nothing was changed.") }.value
    return write(
      send = { it.clearAutomationLogs(fid) },
      done = "Automation history cleared",
      confirm = { c -> rows(c.automationLogs(fid, 0)).length() == 0 },
    )
  }

  // ------------------------------------------------------------------ writes Coolhome can't read back

  /** For requests with no read endpoint (invitations, feedback): the ack is all there is. */
  private suspend fun sendOnly(send: (QuecHomeClient) -> Unit, done: String): AppGraph.ChangeResult {
    if (AppGraph.demo) return AppGraph.ChangeResult.Failed(DEMO)
    val t = tokens() ?: return AppGraph.ChangeResult.Failed(SIGNED_OUT)
    return withContext(Dispatchers.IO) {
      try {
        QuecHomeClient(t).use(send)
        AppGraph.ChangeResult.Done(done)
      } catch (e: Exception) {
        failure(e)
      }
    }
  }

  private fun forgetHome(fid: String) {
    val account = AppGraph.session.value ?: return
    if (prefs().getString("fid:$account", null) == fid) prefs().edit().remove("fid:$account").apply()
  }

  // ------------------------------------------------------------------ home mode, delete / leave, location

  private fun modeConfig(c: QuecHomeClient): JSONObject? = c.familyModeConfig().optJSONObject("data")

  /** Home mode on/off for the account (SystemSettingRepository.enabledFamilyMode). */
  suspend fun setHomeMode(on: Boolean): AppGraph.ChangeResult =
    write(
      send = { it.setFamilyMode(on) },
      done = if (on) "Home mode is on" else "Home mode is off",
      confirm = { c -> modeConfig(c)?.optBoolean("enabledFamilyMode") == on },
    ).also { refreshDeviceRooms() }

  /** Auto-shift: Coolhome switches the current home by the phone's location (FamilyManagerActivity). */
  suspend fun setAutoSwitch(on: Boolean): AppGraph.ChangeResult =
    write(
      send = { it.setAutoSwitch(on) },
      done = if (on) "Auto-shift is on" else "Auto-shift is off",
      confirm = { c -> modeConfig(c)?.optBoolean("enabledAutoSwitch") == on },
    )

  /** Owner only (FamilyDetailActivity shows Remove Home for role 1). */
  suspend fun deleteHome(home: Home): AppGraph.ChangeResult {
    if (home.role != 1) return AppGraph.ChangeResult.Failed("Only the home creator can remove a home.")
    return write(
      send = { it.deleteFamily(home.fid) },
      done = "${home.name} was removed",
      confirm = { c -> parseHomes(c.families()).none { it.fid == home.fid } },
    ).also { if (it !is AppGraph.ChangeResult.Failed) { forgetHome(home.fid); refreshDeviceRooms() } }
  }

  /** Administrators and members leave instead (FamilyDetailActivity: Leave Home). */
  suspend fun leaveHome(home: Home): AppGraph.ChangeResult {
    if (home.role == 1) return AppGraph.ChangeResult.Failed("The home creator can't leave; remove the home instead.")
    return write(
      send = { it.leaveFamily(home.fid) },
      done = "You left ${home.name}",
      confirm = { c -> parseHomes(c.families()).none { it.fid == home.fid } },
    ).also { if (it !is AppGraph.ChangeResult.Failed) { forgetHome(home.fid); refreshDeviceRooms() } }
  }

  /** Typed coordinates only; this app never reads the phone's location. */
  suspend fun setHomeLocation(home: Home, place: String, lat: Double, lon: Double): AppGraph.ChangeResult {
    if (lat.isNaN() || lat !in -90.0..90.0 || lon.isNaN() || lon !in -180.0..180.0)
      return AppGraph.ChangeResult.Failed("Enter a latitude from -90 to 90 and a longitude from -180 to 180.")
    return write(
      send = { it.setFamilyLocation(home.fid, place, lat, lon) },
      done = "Location saved for ${home.name}",
      confirm = { c ->
        parseHomes(c.families()).firstOrNull { it.fid == home.fid }?.latLon?.let { (a, o) -> Math.abs(a - lat) < 1e-5 && Math.abs(o - lon) < 1e-5 } == true
      },
    )
  }

  // ------------------------------------------------------------------ members and invitations

  private fun parseMembers(root: JSONObject): List<Member> =
    objects(rows(root)).mapNotNull { o ->
      val uid = text(o, "uid") ?: return@mapNotNull null
      Member(uid, text(o, "memberName") ?: text(o, "email") ?: "Member", text(o, "email"), text(o, "phone"), o.opt("memberRole")?.toString()?.toIntOrNull())
    }

  suspend fun members(home: Home): Result<List<Member>> = read { parseMembers(it.members(home.fid)) }

  /** True for the signed-in account's own row (matched by email; Coolhome's member rows carry no "you" flag). */
  fun isSelf(member: Member): Boolean {
    val id = SessionHolder.activeId() ?: return false
    val email = SessionHolder.accounts().firstOrNull { it.id == id }?.email ?: return false
    return member.email != null && member.email.equals(email, ignoreCase = true)
  }

  /** MemberRole.hasRight: you aren't an ordinary member, the target isn't the creator, and it isn't you. */
  fun canEdit(home: Home, member: Member): Boolean =
    home.role != null && home.role != 3 && member.role != 1 && !isSelf(member)

  /** Invitation valid for 24 hours, as MemberAddActivity sets invalidTime. */
  suspend fun inviteMember(home: Home, email: String, name: String, role: Int): AppGraph.ChangeResult {
    if (!home.canManage) return AppGraph.ChangeResult.Failed("Only the home creator or an administrator can invite people.")
    return sendOnly(
      { it.inviteMember(home.fid, email, name, role, System.currentTimeMillis() + 86_400_000L) },
      "Invitation sent to ${email.trim()}. They have 24 hours to accept it under Account › Homes & rooms.",
    )
  }

  suspend fun invites(): Result<List<Invite>> =
    read { c ->
      objects(rows(c.invites())).mapNotNull { o ->
        val fid = text(o, "fid") ?: return@mapNotNull null
        Invite(fid, text(o, "familyName") ?: "A home", o.opt("memberRole")?.toString()?.toIntOrNull(), millis(o, "invalidTimeTs", "invalidTime"))
      }
    }

  suspend fun answerInvite(invite: Invite, accept: Boolean): AppGraph.ChangeResult =
    write(
      send = { it.answerInvite(invite.fid, accept) },
      done = if (accept) "You joined ${invite.homeName}" else "Invitation declined",
      confirm = { c ->
        if (accept) parseHomes(c.families()).any { it.fid == invite.fid }
        else objects(rows(c.invites())).none { text(it, "fid") == invite.fid }
      },
    )

  suspend fun renameMember(home: Home, member: Member, name: String): AppGraph.ChangeResult {
    val clean = try { QuecHomeClient.name(name, QuecHomeClient.MAX_PLACE_NAME) } catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") }
    return write(
      send = { it.renameMember(home.fid, member.uid, clean) },
      done = "Name saved",
      confirm = { c -> parseMembers(c.members(home.fid)).any { it.uid == member.uid && it.name == clean } },
    )
  }

  suspend fun setMemberRole(home: Home, member: Member, role: Int): AppGraph.ChangeResult =
    write(
      send = { it.setMemberRole(home.fid, member.uid, role) },
      done = "${member.name} is now ${roleName(role).lowercase()}",
      confirm = { c -> parseMembers(c.members(home.fid)).any { it.uid == member.uid && it.role == role } },
    )

  suspend fun removeMember(home: Home, member: Member): AppGraph.ChangeResult =
    write(
      send = { it.removeMember(home.fid, member.uid) },
      done = "${member.name} was removed from ${home.name}",
      confirm = { c -> parseMembers(c.members(home.fid)).none { it.uid == member.uid } },
    )

  // ------------------------------------------------------------------ favourites ("common used")

  private val _favourites = MutableStateFlow<Set<String>>(emptySet())
  /**
   * Favourite ACs in the current home as "pk:dk" ids, for ordering Home. Empty until
   * [refreshFavourites] runs, outside home mode, and after an account switch.
   */
  val favourites: StateFlow<Set<String>> = _favourites.asStateFlow()
  private var favouritesAccount: String? = null

  private fun favouriteIds(c: QuecHomeClient, fid: String): Set<String> =
    objects(rows(c.commonDevices(fid))).mapNotNull { o ->
      if (text(o, "gdid") != null) return@mapNotNull null
      val pk = text(o, "productKey") ?: return@mapNotNull null
      val dk = text(o, "deviceKey") ?: return@mapNotNull null
      "$pk:$dk"
    }.toSet()

  /** Quiet reload of [favourites]; failures keep the last set. */
  fun refreshFavourites() {
    val account = AppGraph.session.value
    if (favouritesAccount != account) { favouritesAccount = account; _favourites.value = emptySet() }
    if (AppGraph.demo || account == null) return
    AppGraph.scope.launch {
      val r = read { c -> currentHomeFid(c)?.let { favouriteIds(c, it) } ?: emptySet() }
      r.onSuccess { if (account == AppGraph.session.value) _favourites.value = it }
    }
  }

  /** Adds or removes [device] (pk:dk) from the current home's favourites. */
  suspend fun setFavourite(pk: String, dk: String, on: Boolean): AppGraph.ChangeResult {
    val target = read { c ->
      val fid = currentHomeFid(c) ?: throw IllegalStateException("Favourites belong to a home, and Coolhome has none for this account yet")
      val row = homeDeviceList(c, fid).firstOrNull { it.pk == pk && it.dk == dk }
        ?: throw IllegalStateException("This AC isn't in your current home")
      fid to row
    }.getOrElse { return AppGraph.ChangeResult.Failed("${it.message ?: "Couldn't reach Coolhome"}. Nothing was changed.") }
    val (fid, row) = target
    return write(
      send = { if (on) it.addFavourite(fid, pk, dk, row.commonType) else it.removeFavourite(fid, pk, dk, row.commonType) },
      done = if (on) "${row.name} added to favourites" else "${row.name} removed from favourites",
      confirm = { c -> favouriteIds(c, fid).let { ids -> ("$pk:$dk" in ids) == on }.also { ok -> if (ok) _favourites.value = favouriteIds(c, fid) } },
    )
  }

  // ------------------------------------------------------------------ weather

  /** Weather for a home's saved coordinates (WeatherViewModel); null when the home has no location. */
  suspend fun weather(fid: String): Result<Weather?> =
    read { c ->
      val home = parseHomes(c.families()).firstOrNull { it.fid == fid } ?: return@read null
      val (lat, lon) = home.latLon ?: return@read null
      val d = c.weather(fid, lat, lon).optJSONObject("data") ?: return@read null
      Weather(text(d, "temperature"), text(d, "text"), text(d, "humidity"), text(d, "aqi"), text(d, "category"), text(d, "pm2p5"), text(d, "cityName") ?: home.location)
    }

  // ------------------------------------------------------------------ manual, push types, terms, feedback

  /** https link to the product manual, or null when Coolhome has none (panel getProductManual: data.url). */
  suspend fun manualUrl(pk: String): Result<String?> =
    read { c ->
      val d = c.productManual(pk).opt("data")
      val url = (d as? JSONObject)?.let { text(it, "url") } ?: (d as? String)?.trim()
      url?.takeIf { it.startsWith("https://") }
    }

  private fun parsePush(root: JSONObject): PushTypes {
    val parts = (text(root, "data") ?: "").split(",").map { it.trim() }.toSet()
    return PushTypes("1" in parts, "2" in parts, "3" in parts)
  }

  suspend fun pushTypes(): Result<PushTypes> = read { parsePush(it.pushTypes()) }

  suspend fun setPushTypes(p: PushTypes): AppGraph.ChangeResult =
    write(
      send = { it.setPushTypes(p.notice, p.alert, p.fault) },
      done = "Notification settings saved",
      confirm = { c -> parsePush(c.pushTypes()) == p },
    )

  /** Latest privacy policy (PRIVACY) or user agreement (SERVICE) page. */
  suspend fun termsUrl(type: String): Result<String> =
    read { c ->
      val d = c.termsLatest(type).optJSONObject("data")
      listOf("htmlEnFileUrl", "htmlFileUrl", "pdfEnFileUrl", "pdfFileUrl").firstNotNullOfOrNull { k -> text(d, k)?.takeIf { it.startsWith("https://") } }
        ?: throw IllegalStateException("Coolhome didn't return a link")
    }

  suspend fun sendFeedback(title: String, text: String): AppGraph.ChangeResult =
    sendOnly({ it.feedback(title, text) }, "Sent to the Coolhome vendor's support team.")

  // ------------------------------------------------------------------ device groups

  private fun parseGroup(o: JSONObject): Group? {
    val gdid = text(o, "gdid") ?: return null
    return Group(gdid, text(o, "deviceName") ?: text(o, "groupDeviceName") ?: "Group", text(o, "frid"), text(o, "roomName"),
      o.optBoolean("isCommonUsed", false), o.opt("groupDeviceDeviceNum")?.toString()?.toIntOrNull(), text(o, "shareCode"))
  }

  private fun groupList(c: QuecHomeClient, fid: String): List<Group> {
    val out = ArrayList<Group>()
    var page = 1
    while (page <= 10) {
      val root = c.familyDevicesWithGroups(fid, page, 100)
      val list = rows(root)
      objects(list).mapNotNullTo(out) { parseGroup(it) }
      if (!hasNext(root, page, list.length(), 100)) break
      page++
    }
    return out
  }

  suspend fun groups(home: Home): Result<List<Group>> = read { groupList(it, home.fid) }

  suspend fun groupDetail(group: Group): Result<GroupDetail> =
    read { c ->
      val d = c.groupInfo(group.gdid).optJSONObject("data") ?: throw IllegalStateException("Coolhome didn't return the group")
      val g = parseGroup(d.also { if (!it.has("gdid")) it.put("gdid", group.gdid) }) ?: group
      GroupDetail(g, objects(d.optJSONArray("deviceList")).mapNotNull { o ->
        val pk = text(o, "productKey") ?: return@mapNotNull null
        val dk = text(o, "deviceKey") ?: return@mapNotNull null
        GroupMember(pk, dk, text(o, "deviceName") ?: "Air conditioner", if (o.has("onlineStatus")) o.optInt("onlineStatus") == 1 else null)
      })
    }

  /** GroupCreateActivity: current home, optional room, favourite by default. */
  suspend fun createGroup(home: Home, name: String, room: Room?, devices: List<HomeDevice>, favourite: Boolean = true): AppGraph.ChangeResult {
    if (!home.canManage) return AppGraph.ChangeResult.Failed("The ordinary member cannot create a group.")
    val clean = try { QuecHomeClient.name(name, QuecHomeClient.MAX_PLACE_NAME) } catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") }
    if (devices.size < 2) return AppGraph.ChangeResult.Failed("Choose at least two ACs.")
    val before = read { c -> groupList(c, home.fid).count { it.name == clean } }.getOrNull() ?: 0
    return write(
      send = { it.createGroup(home.fid, room?.frid, clean, favourite, devices.map { d -> arrayOf(d.pk, d.dk) }) },
      done = "Group $clean created",
      confirm = { c -> groupList(c, home.fid).count { it.name == clean } > before },
    )
  }

  suspend fun renameGroup(home: Home, group: Group, name: String): AppGraph.ChangeResult {
    val clean = try { QuecHomeClient.name(name, QuecHomeClient.MAX_PLACE_NAME) } catch (e: IllegalArgumentException) { return AppGraph.ChangeResult.Failed(e.message ?: "Enter a name") }
    return write(
      send = { it.renameGroup(home.fid, group.frid, group.gdid, clean, group.favourite) },
      done = "Group renamed",
      confirm = { c -> groupList(c, home.fid).any { it.gdid == group.gdid && it.name == clean } },
    )
  }

  suspend fun deleteGroup(home: Home, group: Group): AppGraph.ChangeResult =
    write(
      send = { it.deleteGroups(listOf(group.gdid)) },
      done = "${group.name} deleted. The ACs in it are unchanged.",
      confirm = { c -> groupList(c, home.fid).none { it.gdid == group.gdid } },
    )

  // ------------------------------------------------------------------ group sharing

  /** Owner side (DeviceShareViewModel.getGroupShareInfo): accept within 30 minutes, share lasts 7 days. */
  suspend fun createGroupShare(group: Group): Result<Pair<String, Long>> {
    val now = System.currentTimeMillis()
    val expires = now + QuecHomeClient.SHARE_ACCEPT_WINDOW_MS
    if (AppGraph.demo) return Result.failure(IllegalStateException(DEMO))
    val t = tokens() ?: return Result.failure(IllegalStateException(SIGNED_OUT))
    return withContext(Dispatchers.IO) {
      try {
        Result.success(QuecHomeClient(t).use { it.createGroupShare(group.gdid, expires, now + 604_800_000L) } to expires)
      } catch (e: Exception) {
        Result.failure(IllegalStateException(readMessage(e), e))
      }
    }
  }

  suspend fun groupShareUsers(group: Group): Result<List<ShareUser>> = read { c -> parseShareUsers(c.groupShareUsers(group.gdid)) }

  suspend fun revokeGroupShare(group: Group, user: ShareUser): AppGraph.ChangeResult =
    write(
      send = { it.revokeGroupShare(user.shareCode) },
      done = "${user.label} no longer has access to ${group.name}",
      confirm = { c -> parseShareUsers(c.groupShareUsers(group.gdid)).none { it.shareCode == user.shareCode } },
    )

  /** Receiver leaves a group someone shared (DeviceListRepo.unBindGroup). */
  suspend fun leaveSharedGroup(home: Home, group: Group): AppGraph.ChangeResult {
    val code = group.shareCode ?: return AppGraph.ChangeResult.Failed("${group.name} isn't shared with you.")
    return write(
      send = { it.leaveSharedGroup(code) },
      done = "You no longer have access to ${group.name}",
      confirm = { c -> groupList(c, home.fid).none { it.gdid == group.gdid } },
    )
  }
}
