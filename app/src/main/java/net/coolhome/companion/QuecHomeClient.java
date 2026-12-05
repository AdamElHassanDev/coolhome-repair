package net.coolhome.companion;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * App-shell features of the official Philips Coolhome app V1.2.5, sent exactly as its SDK sends
 * them (see QuecHttp for the encoding rules): removing and sharing devices, homes and rooms, the
 * message centre, the offline reminder and routine run logs. Writes are sent once and never
 * retried; callers read back to confirm.
 */
public final class QuecHomeClient implements AutoCloseable {
  static final String BINDING = "/v2/binding/enduserapi/";
  static final String FAMILY = "/v2/family/enduserapi/";
  static final String PUSH = "/v2/mobilepush/enduserapi/";
  static final String CEP = "/v2/cep/enduserapi/";

  /** Official name limits: homes and rooms 30 (layout maxLength), device names 64. */
  public static final int MAX_PLACE_NAME = 30;

  /** The official share page offers the code for 30 minutes (DeviceShareActivity: now + 1800000). */
  public static final long SHARE_ACCEPT_WINDOW_MS = 1_800_000L;

  /** Message-centre tabs and the firstLabelList value the official list fragment sends for each. */
  public static final String LABEL_DEVICE = "3", LABEL_SMART = "2", LABEL_SYSTEM = "1";

  /** Group share codes go to the device-group service in the official app, not supported here. */
  public static boolean isGroupShare(String code) {
    return code != null && code.startsWith("share_gd_");
  }

  private final QuecHttp http;

  public QuecHomeClient(TokenSource tokens) {
    this(new QuecHttp(tokens));
  }

  public QuecHomeClient(QuecHttp http) {
    this.http = http;
  }

  // ---------------------------------------------------------------- validation

  static String id(String v) {
    if (v == null || v.isEmpty() || v.length() > 256 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0)
      throw new IllegalArgumentException("Invalid identifier");
    return v;
  }

  /** JSON string literal; key order then matches Gson's field order on every org.json. */
  static String q(String v) {
    return JSONObject.quote(v);
  }

  /** Trimmed name or a user-readable reason. */
  public static String name(String name, int max) {
    String n = name == null ? "" : name.trim();
    if (n.isEmpty()) throw new IllegalArgumentException("Enter a name");
    if (n.codePointCount(0, n.length()) > max)
      throw new IllegalArgumentException("Use " + max + " characters or fewer");
    for (int i = 0; i < n.length(); i++)
      if (Character.isISOControl(n.charAt(i)))
        throw new IllegalArgumentException("The name can't contain line breaks");
    return n;
  }

  /** What a scanned QR code turned out to be (PhilipschScanCodeActivity.handlerQrCode). */
  public enum ScanKind { SHARE, GROUP_SHARE, PAIRING, MATTER, UNKNOWN }

  /**
   * Classifies scanned text exactly as the official scanner does (RecognizeCodeUtils): the raw
   * text is the share code when it matches {@code ^share_.*} (no trimming; '.' stops at line
   * breaks), and {@code share_gd_} codes are group shares (DeviceAddActivity:82). Pairing
   * ({@code pk=…sn=…v=}) and Matter ({@code MT:}) codes are checked first, in the same order.
   */
  public static ScanKind classifyScan(String text) {
    if (text == null || text.isEmpty()) return ScanKind.UNKNOWN;
    if (text.startsWith("pk=") && text.contains("sn=") && text.contains("v=")) return ScanKind.PAIRING;
    if (java.util.regex.Pattern.matches("^share_.*", text)) return text.startsWith("share_gd_") ? ScanKind.GROUP_SHARE : ScanKind.SHARE;
    if (text.startsWith("MT:")) return ScanKind.MATTER;
    return ScanKind.UNKNOWN;
  }

  /** A share code as typed or pasted; whitespace removed. */
  public static String shareCode(String raw) {
    String c = raw == null ? "" : raw.replaceAll("\\s+", "");
    if (c.isEmpty()) throw new IllegalArgumentException("Enter the share code");
    if (c.length() > 256) throw new IllegalArgumentException("That doesn't look like a share code");
    return c;
  }

  // ---------------------------------------------------------------- device: remove / share

  /** Owner removes the AC from the account (IDevServiceImpl.unBindDevice: DELETE pk, dk). */
  public JSONObject unbind(String pk, String dk) throws IOException {
    return http.delete(BINDING + "unbundlingDeviceDk", QuecHttp.params("pk", id(pk), "dk", id(dk)), "remove device");
  }

  /** Someone the AC was shared with leaves it (cancelShareByReceiver: DELETE shareCode). */
  public JSONObject leaveShared(String shareCode) throws IOException {
    if (isGroupShare(shareCode)) throw new IllegalArgumentException("Group shares aren't supported");
    return http.delete(BINDING + "shareUserUnshareDevice", QuecHttp.params("shareCode", id(shareCode)), "leave share");
  }

  /**
   * Creates a share code (shareDeviceInfo: POST form acceptingExpireAt (epoch ms), pk, dk,
   * coverMark=1; sharingExpireAt only when > 0, and the official page sends 0). Returns the code.
   */
  public String createShare(String pk, String dk, long acceptingExpireAtMs) throws IOException {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("acceptingExpireAt", String.valueOf(acceptingExpireAtMs));
    form.put("pk", id(pk));
    form.put("dk", id(dk));
    form.put("coverMark", "1");
    JSONObject r = http.form("POST", BINDING + "shareInfo", form, false, "share");
    String code = r.optString("data", "").trim();
    if (code.isEmpty() || "null".equals(code)) throw new IOException("Coolhome didn't return a share code");
    return code;
  }

  /** People the AC is shared with: data[] of {shareInfo{shareCode,...}, userInfo{email, phone,...}}. */
  public JSONObject shareUsers(String pk, String dk) throws IOException {
    return http.get(BINDING + "deviceShareUserList", QuecHttp.params("pk", id(pk), "dk", id(dk)), "shared users");
  }

  /** Owner stops sharing with one person (cancelShareByOwner: DELETE shareCode). */
  public JSONObject revokeShare(String shareCode) throws IOException {
    return http.delete(BINDING + "ownerUserUnshareDevice", QuecHttp.params("shareCode", id(shareCode)), "stop sharing");
  }

  /** What a share code points at (queryDeviceInfo: GET shareCode). */
  public JSONObject sharePreview(String shareCode) throws IOException {
    String c = shareCode(shareCode);
    if (isGroupShare(c)) throw new IllegalArgumentException("Group share codes use groupSharePreview");
    return http.get(BINDING + "deviceInfo", QuecHttp.params("shareCode", c), "share code");
  }

  /** Accepts a share (acceptShareDevice: POST form deviceName, shareCode). */
  public JSONObject acceptShare(String shareCode, String deviceName) throws IOException {
    if (isGroupShare(shareCode(shareCode))) throw new IllegalArgumentException("Group share codes use acceptGroupShare");
    Map<String, String> form = new LinkedHashMap<>();
    form.put("deviceName", name(deviceName, QuecDeviceClient.MAX_NAME));
    form.put("shareCode", shareCode(shareCode));
    return http.form("POST", BINDING + "shareDevice", form, false, "accept share");
  }

  // ---------------------------------------------------------------- add an AC by its serial number

  /**
   * {pk, sn} from an AC's own pairing QR code, read as PhilipschScanCodeActivity.handlerQrCode
   * does: split on '&' with trailing empty parts dropped, exactly three parts, then
   * part[0].substring(3) is the product key and part[1].substring(3) the serial number. Null where
   * the official scanner does nothing (or would crash on a short part, or get an empty value).
   */
  public static String[] pairingCode(String text) {
    if (classifyScan(text) != ScanKind.PAIRING) return null;
    String[] parts = text.split("&"); // String.split drops trailing empty strings, like the Kotlin code
    if (parts.length != 3 || parts[0].length() <= 3 || parts[1].length() <= 3) return null;
    String pk = parts[0].substring(3), sn = parts[1].substring(3);
    try {
      return new String[] {id(pk), id(sn)};
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * Binds an AC by product key and serial number (HttpUrl.getBindDeviceSn: POST form). With home
   * mode on and a current home the official app sends {pk, sn, deviceName, fid}
   * (ISmartHomeServiceImpl.bindDeviceSn); otherwise {pk, sn, deviceName} (IDevServiceImpl.bindDeviceSn).
   * Answers {data: {pk, dk, moduleType}}.
   */
  public JSONObject bindDeviceSn(String pk, String sn, String deviceName, String fid) throws IOException {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("pk", id(pk));
    form.put("sn", id(sn));
    form.put("deviceName", name(deviceName, QuecDeviceClient.MAX_NAME));
    if (fid != null && !fid.isEmpty()) form.put("fid", id(fid));
    return http.form("POST", BINDING + "bindDeviceSn", form, false, "add AC");
  }

  /**
   * The official post-add page's Save (EditDeviceActivity → ISmartHomeServiceImpl.setDeviceInfo):
   * PUT JSON list of DeviceInfo, here one AC, built as DeviceUtil.getData does (type 1, newFrid
   * always present, "" for no room) and written in Gson field order with nulls left out.
   * Answers {data: {failureList: [...]}}; a non-empty list means the AC wasn't updated.
   */
  public JSONObject setDeviceInfo(String fid, String pk, String dk, String deviceName, String newFrid, boolean favourite)
      throws IOException {
    String body =
        "[{\"deviceName\":" + q(name(deviceName, QuecDeviceClient.MAX_NAME))
            + ",\"dk\":" + q(id(dk))
            + ",\"fid\":" + q(id(fid))
            + ",\"isCommonUsed\":" + favourite
            + ",\"newFrid\":" + q(newFrid == null || newFrid.isEmpty() ? "" : id(newFrid))
            + ",\"pk\":" + q(id(pk))
            + ",\"type\":1}]";
    return http.json("PUT", FAMILY + "setDeviceInfo", body, "AC settings");
  }

  /** IDevServiceImpl.setDeviceTimeZone: PUT form pk, dk, timeZone ("GMT+08:00"). */
  public JSONObject setDeviceTimeZone(String pk, String dk, String timeZone) throws IOException {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("pk", id(pk));
    form.put("dk", id(dk));
    form.put("timeZone", id(timeZone));
    return http.form("PUT", BINDING + "setDeviceTimeZone", form, false, "AC time zone");
  }

  /**
   * QuecTimeZoneUtil.getCurrentTimeZone: the phone's current UTC offset (daylight saving included)
   * named from a fixed table; offsets missing from the table (including 0) become "GMT+00:00".
   */
  public static String officialTimeZone(int offsetMinutes) {
    switch (offsetMinutes) {
      case -720: case -660: case -600: case -540: case -480: case -420: case -360: case -300:
      case -240: case -210: case -180: case -120: case -60:
      case 60: case 120: case 180: case 210: case 240: case 270: case 300: case 330: case 345:
      case 360: case 390: case 420: case 480: case 540: case 570: case 600: case 630: case 660:
      case 720: case 780:
        int a = Math.abs(offsetMinutes);
        return String.format(java.util.Locale.ROOT, "GMT%s%02d:%02d", offsetMinutes < 0 ? "-" : "+", a / 60, a % 60);
      default:
        return "GMT+00:00";
    }
  }

  public static String officialTimeZone() {
    return officialTimeZone(java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000);
  }

  // ---------------------------------------------------------------- offline reminder

  /** GET productKey, deviceKey; data.enableOfflineReminder is 1 or 0. */
  public JSONObject offlineReminder(String pk, String dk) throws IOException {
    return http.get(
        BINDING + "getOfflineReminderInfo",
        QuecHttp.params("productKey", id(pk), "deviceKey", id(dk)),
        "offline reminder");
  }

  /** POST JSON {deviceKey, enableOfflineReminder: "1"|"0", productKey} (Gson of OfflineReminder). */
  public JSONObject setOfflineReminder(String pk, String dk, boolean enabled) throws IOException {
    String body =
        "{\"deviceKey\":" + q(id(dk)) + ",\"enableOfflineReminder\":" + q(enabled ? "1" : "0")
            + ",\"productKey\":" + q(id(pk)) + "}";
    return http.json("POST", BINDING + "setOfflineReminder", body, "offline reminder");
  }

  // ---------------------------------------------------------------- homes and rooms

  /** {data: {enabledFamilyMode}} */
  public JSONObject familyModeConfig() throws IOException {
    return http.get(FAMILY + "getFamilyModeConfig", new LinkedHashMap<>(), "home mode");
  }

  /** The official home screen asks for page 1 with pageSize 100000. */
  public JSONObject families() throws IOException {
    return http.get(FAMILY + "getFamilyList", QuecHttp.params("page", "1", "pageSize", "100000"), "homes");
  }

  /** The current home; passing a fid makes it current (FamilyHomeViewModel.switchFamily). */
  public JSONObject currentFamily(String fid) throws IOException {
    return http.get(FAMILY + "getCurrentFamily", QuecHttp.params("fid", fid), "current home");
  }

  /** POST JSON CreateFamily: {familyName} (Gson omits the unset location and rooms). */
  public JSONObject addFamily(String name) throws IOException {
    return http.json("POST", FAMILY + "addFamily", "{\"familyName\":" + q(name(name, MAX_PLACE_NAME)) + "}", "home");
  }

  /** PUT form fid, familyName. */
  public JSONObject renameFamily(String fid, String name) throws IOException {
    return http.form(
        "PUT", FAMILY + "setFamily", QuecHttp.params("fid", id(fid), "familyName", name(name, MAX_PLACE_NAME)), false, "home");
  }

  public JSONObject rooms(String fid) throws IOException {
    return http.get(
        FAMILY + "getFamilyRoomList", QuecHttp.params("fid", id(fid), "page", "1", "pageSize", "100000"), "rooms");
  }

  /** POST form fid, roomName. */
  public JSONObject addRoom(String fid, String name) throws IOException {
    return http.form(
        "POST", FAMILY + "addFamilyRoom", QuecHttp.params("fid", id(fid), "roomName", name(name, MAX_PLACE_NAME)), false, "room");
  }

  /** PUT form frid, roomName. */
  public JSONObject renameRoom(String frid, String name) throws IOException {
    return http.form(
        "PUT", FAMILY + "setFamilyRoom", QuecHttp.params("frid", id(frid), "roomName", name(name, MAX_PLACE_NAME)), false, "room");
  }

  /** DELETE with "json" = ["frid", ...] (in the query and as the body, like the SDK). */
  public JSONObject deleteRooms(List<String> frids) throws IOException {
    JSONArray a = new JSONArray();
    for (String f : frids) a.put(id(f));
    if (a.length() == 0) throw new IllegalArgumentException("No rooms selected");
    return http.deleteJson(FAMILY + "deleteFamilyRoom", a.toString(), "room");
  }

  /** PUT JSON [{frid, roomSort}] with roomSort = list index from 0 (RoomManagerViewModel.sort). */
  public JSONObject sortRooms(List<String> fridsInOrder) throws IOException {
    StringBuilder a = new StringBuilder("[");
    for (int i = 0; i < fridsInOrder.size(); i++) {
      if (i > 0) a.append(',');
      a.append("{\"frid\":").append(q(id(fridsInOrder.get(i)))).append(",\"roomSort\":").append(i).append('}');
    }
    if (fridsInOrder.isEmpty()) throw new IllegalArgumentException("No rooms to sort");
    return http.json("PUT", FAMILY + "setFamilyRoomSort", a.append(']').toString(), "room order");
  }

  /**
   * Devices in a home with their room (frid, roomName). Query as Gson-serialised FamilyDevice from
   * family/repo/FamilyRepo: fid, isAddOwnerDevice=true, isAssociation=false,
   * isGroupDeviceShow=false, page, pageSize.
   */
  public JSONObject familyDevices(String fid, int page, int pageSize) throws IOException {
    Map<String, String> q = new LinkedHashMap<>();
    q.put("fid", id(fid));
    q.put("isAddOwnerDevice", "true");
    q.put("isAssociation", "false");
    q.put("isGroupDeviceShow", "false");
    q.put("page", String.valueOf(page));
    q.put("pageSize", String.valueOf(pageSize));
    return http.get(FAMILY + "getFamilyDeviceList", q, "home devices");
  }

  /** POST JSON [{dk, newFrid, oldFrid?, pk}]; not sent when the device is already in that room. */
  public JSONObject moveDevice(String pk, String dk, String oldFrid, String newFrid) throws IOException {
    if (newFrid != null && newFrid.equals(oldFrid)) throw new IllegalArgumentException("Already in that room");
    StringBuilder m = new StringBuilder("[{\"dk\":").append(q(id(dk))).append(",\"newFrid\":").append(q(id(newFrid)));
    if (oldFrid != null && !oldFrid.isEmpty()) m.append(",\"oldFrid\":").append(q(id(oldFrid)));
    m.append(",\"pk\":").append(q(id(pk))).append("}]");
    return http.json("POST", FAMILY + "addDeviceInFamilyRoom", m.toString(), "room");
  }

  // ---------------------------------------------------------------- message centre

  /** {data: {device|smart|system: {read, unRead}}} */
  public JSONObject messageStats() throws IOException {
    return http.get(PUSH + "v2/getMsgStats", new LinkedHashMap<>(), "message counts");
  }

  /** GET page, pageSize (official: 20), firstLabelList. */
  public JSONObject messages(String label, int page, int pageSize) throws IOException {
    return http.get(
        PUSH + "userMsgList",
        QuecHttp.params("page", String.valueOf(page), "pageSize", String.valueOf(pageSize), "firstLabelList", label),
        "messages");
  }

  /** POST form msgIdList (comma-joined; omitted = mark the whole tab read), firstLabelList. */
  public JSONObject markRead(List<String> ids, String label) throws IOException {
    String joined = ids == null ? null : String.join(",", ids);
    return http.form("POST", PUSH + "readMsg", QuecHttp.params("msgIdList", joined, "firstLabelList", label), false, "mark read");
  }

  /** DELETE msgId. */
  public JSONObject deleteMessage(String id) throws IOException {
    return http.delete(PUSH + "deleteMsg", QuecHttp.params("msgId", id(id)), "message");
  }

  // ---------------------------------------------------------------- run logs

  /**
   * Scene run history: POST form fid (always sent, "" outside home mode), lastExecutionId (0 for
   * the first page), limit (official: 10).
   */
  public JSONObject sceneLogs(String fid, long lastExecutionId, int limit) throws IOException {
    Map<String, String> f = new LinkedHashMap<>();
    f.put("fid", fid == null ? "" : fid);
    f.put("lastExecutionId", String.valueOf(lastExecutionId));
    f.put("limit", String.valueOf(limit));
    return http.form("POST", CEP + "selectSceneLogList", f, true, "scene history");
  }

  /** POST form executionId. */
  public JSONObject sceneLogDetail(long executionId) throws IOException {
    Map<String, String> f = new LinkedHashMap<>();
    f.put("executionId", String.valueOf(executionId));
    return http.form("POST", CEP + "selectSceneLogDetail", f, true, "scene history");
  }

  /** POST form fid. */
  public JSONObject clearSceneLogs(String fid) throws IOException {
    Map<String, String> f = new LinkedHashMap<>();
    f.put("fid", fid == null ? "" : fid);
    return http.form("POST", CEP + "deleteSceneLog", f, false, "scene history");
  }

  /** GET fid (if any), lastLogId (omitted for the first page). No limit is sent. */
  public JSONObject automationLogs(String fid, long lastLogId) throws IOException {
    return http.get(
        CEP + "automation/log/list",
        QuecHttp.params("fid", fid, "lastLogId", lastLogId != 0 ? String.valueOf(lastLogId) : null),
        "automation history");
  }

  /** GET fid (if any), logId. */
  public JSONObject automationLogDetail(String fid, long logId) throws IOException {
    return http.get(
        CEP + "automation/log/detail",
        QuecHttp.params("fid", fid, "logId", logId != 0 ? String.valueOf(logId) : null),
        "automation history");
  }

  /** DELETE fid (if any). */
  public JSONObject clearAutomationLogs(String fid) throws IOException {
    return http.delete(CEP + "automation/log/clear", QuecHttp.params("fid", fid), "automation history");
  }

  // ---------------------------------------------------------------- homes: delete, leave, mode, location

  /** Owner removes a home (deleteFamily: DELETE fid). */
  public JSONObject deleteFamily(String fid) throws IOException {
    return http.delete(FAMILY + "deleteFamily", QuecHttp.params("fid", id(fid)), "remove home");
  }

  /** Non-owner leaves a home (leaveFamily: DELETE fid). */
  public JSONObject leaveFamily(String fid) throws IOException {
    return http.delete(FAMILY + "leaveFamily", QuecHttp.params("fid", id(fid)), "leave home");
  }

  /** PUT form enabled=true|false (SystemSettingRepository). */
  public JSONObject setFamilyMode(boolean enabled) throws IOException {
    return http.form("PUT", FAMILY + "enabledFamilyMode", QuecHttp.params("enabled", String.valueOf(enabled)), false, "home mode");
  }

  /** PUT form enabled (FamilyManagerActivity "Auto-shift"). */
  public JSONObject setAutoSwitch(boolean enabled) throws IOException {
    return http.form("PUT", FAMILY + "enabledAutoSwitch", QuecHttp.params("enabled", String.valueOf(enabled)), false, "auto-shift");
  }

  /** PUT form fid, familyLocation, familyCoordinates ("lon,lat", as WeatherViewModel reads it). */
  public JSONObject setFamilyLocation(String fid, String location, double lat, double lon) throws IOException {
    if (Double.isNaN(lat) || lat < -90 || lat > 90 || Double.isNaN(lon) || lon < -180 || lon > 180)
      throw new IllegalArgumentException("Enter a latitude from -90 to 90 and a longitude from -180 to 180");
    String place = location == null ? "" : location.trim();
    if (place.length() > 100) throw new IllegalArgumentException("Use 100 characters or fewer");
    return http.form(
        "PUT",
        FAMILY + "setFamily",
        QuecHttp.params("fid", id(fid), "familyLocation", place, "familyCoordinates", coord(lon) + "," + coord(lat)),
        false,
        "home location");
  }

  static String coord(double v) {
    return java.math.BigDecimal.valueOf(v).setScale(6, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
  }

  // ---------------------------------------------------------------- members

  /** Roles (MemberRole): 1 creator, 2 administrator, 3 ordinary member. */
  public static final int ROLE_OWNER = 1, ROLE_ADMIN = 2, ROLE_MEMBER = 3;

  public JSONObject members(String fid) throws IOException {
    return http.get(FAMILY + "getFamilyMemberList", QuecHttp.params("fid", id(fid), "page", "1", "pageSize", "100"), "members");
  }

  /**
   * POST form from Gson(InviteFamily) (MemberAddActivity): email, fid, invalidTime (now + 24 h, in
   * ms), memberName, memberRole; Gson field order, unset fields omitted.
   */
  public JSONObject inviteMember(String fid, String email, String memberName, int role, long invalidTimeMs) throws IOException {
    String e = email == null ? "" : email.trim();
    if (!e.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")) throw new IllegalArgumentException("Enter a valid email address");
    if (role != ROLE_ADMIN && role != ROLE_MEMBER) throw new IllegalArgumentException("Choose a role");
    Map<String, String> f = new LinkedHashMap<>();
    f.put("email", e);
    f.put("fid", id(fid));
    f.put("invalidTime", String.valueOf(invalidTimeMs));
    f.put("memberName", name(memberName, MAX_PLACE_NAME));
    f.put("memberRole", String.valueOf(role));
    return http.form("POST", FAMILY + "inviteFamilyMember", f, false, "invite");
  }

  /** Invitations to this account: FamilyModel rows. */
  public JSONObject invites() throws IOException {
    return http.get(FAMILY + "getFamilyInviteList", QuecHttp.params("page", "1", "pageSize", "100"), "invitations");
  }

  /** POST form fid, decide (1 accept, 0 decline: FamilyManagerActivity). */
  public JSONObject answerInvite(String fid, boolean accept) throws IOException {
    return http.form("POST", FAMILY + "familyMemberInviteHandle", QuecHttp.params("fid", id(fid), "decide", accept ? "1" : "0"), false, "invitation");
  }

  public JSONObject renameMember(String fid, String uid, String name) throws IOException {
    return http.form(
        "PUT", FAMILY + "setFamilyMemberName", QuecHttp.params("fid", id(fid), "memberUid", id(uid), "memberName", name(name, MAX_PLACE_NAME)), false, "member");
  }

  public JSONObject setMemberRole(String fid, String uid, int role) throws IOException {
    if (role != ROLE_ADMIN && role != ROLE_MEMBER) throw new IllegalArgumentException("Choose a role");
    return http.form("PUT", FAMILY + "setFamilyMemberRole", QuecHttp.params("fid", id(fid), "memberUid", id(uid), "memberRole", String.valueOf(role)), false, "member role");
  }

  public JSONObject removeMember(String fid, String uid) throws IOException {
    return http.delete(FAMILY + "deleteFamilyMember", QuecHttp.params("fid", id(fid), "memberUid", id(uid)), "member");
  }

  // ---------------------------------------------------------------- favourites ("common used")

  /** GET fid, page, pageSize, isGroupDeviceShow (device/list/repo/FamilyRepo passes true). */
  public JSONObject commonDevices(String fid) throws IOException {
    Map<String, String> q = new LinkedHashMap<>();
    q.put("fid", id(fid));
    q.put("page", "1");
    q.put("pageSize", "100");
    q.put("isGroupDeviceShow", "true");
    return http.get(FAMILY + "getCommonUsedDeviceList", q, "favourites");
  }

  /**
   * JSON {deviceList:[{dk,pk,type}],fid}; type 1 = in a home, 2 = shared with you, 3 = own device
   * outside homes (CommonUsedRepo.getCommonUsedDeviceType).
   */
  static String commonBody(String fid, String pk, String dk, int type) {
    if (type < 1 || type > 3) throw new IllegalArgumentException("type");
    return "{\"deviceList\":[{\"dk\":" + q(id(dk)) + ",\"pk\":" + q(id(pk)) + ",\"type\":" + type + "}],\"fid\":" + q(id(fid)) + "}";
  }

  public JSONObject addFavourite(String fid, String pk, String dk, int type) throws IOException {
    return http.json("POST", FAMILY + "addCommonUsedDevice", commonBody(fid, pk, dk, type), "favourite");
  }

  public JSONObject removeFavourite(String fid, String pk, String dk, int type) throws IOException {
    return http.deleteJson(FAMILY + "deleteCommonUsedDevice", commonBody(fid, pk, dk, type), "favourite");
  }

  // ---------------------------------------------------------------- weather, manual, push, terms, feedback

  /** GET fid, lang=en, lat, lon (WeatherViewModel outside China; FamilyRepo.getWeather). */
  public JSONObject weather(String fid, double lat, double lon) throws IOException {
    return http.get(
        "/v2/quecweather/weather/user/now",
        QuecHttp.params("fid", id(fid), "lang", "en", "lat", coord(lat), "lon", coord(lon)),
        "weather");
  }

  /** GET pk; data.url is the manual (the panel's getProductManual). */
  public JSONObject productManual(String pk) throws IOException {
    return http.get(BINDING + "getProductManual", QuecHttp.params("pk", id(pk)), "product manual");
  }

  /** data is the comma list, e.g. "1,2,3" (1 notify, 2 alert, 3 fault; "4" = none). */
  public JSONObject pushTypes() throws IOException {
    return http.get(PUSH + "getRecvMsgPushType", new LinkedHashMap<>(), "push settings");
  }

  /** Built exactly like PushSettingActivity.getType: "1," "2," "3", or "4" when all are off. */
  public static String pushTypeValue(boolean notice, boolean alarm, boolean fault) {
    StringBuilder sb = new StringBuilder();
    if (notice) sb.append("1,");
    if (alarm) sb.append("2,");
    if (fault) sb.append("3");
    if (sb.length() == 0) sb.append("4");
    return sb.toString();
  }

  /** POST form recvMsgPushType. */
  public JSONObject setPushTypes(boolean notice, boolean alarm, boolean fault) throws IOException {
    return http.form("POST", PUSH + "setRecvMsgPushType", QuecHttp.params("recvMsgPushType", pushTypeValue(notice, alarm, fault)), false, "push settings");
  }

  /** GET type (PRIVACY|SERVICE), appId, platform=APP; data has htmlEnFileUrl / pdfEnFileUrl. */
  public JSONObject termsLatest(String type) throws IOException {
    if (!"PRIVACY".equals(type) && !"SERVICE".equals(type)) throw new IllegalArgumentException("type");
    return http.get(
        "/v2/contentagreement/enduserapi/terms/latest",
        QuecHttp.params("type", type, "appId", APP_ID, "platform", "APP"),
        "terms");
  }

  /**
   * Title limit from quec_feedback_title_placeholder ("within 20 words", applied here as characters);
   * minimum from quec_user_feedback_content_remind ("no less than 20 words"). The 500 maximum is this
   * app's own cap.
   */
  public static final int FEEDBACK_TITLE_MAX = 20, FEEDBACK_TEXT_MIN = 20, FEEDBACK_TEXT_MAX = 500;

  /** POST form feedback, title (FeedBackViewModel.submit; no picture). */
  public JSONObject feedback(String title, String text) throws IOException {
    String t = name(title, FEEDBACK_TITLE_MAX);
    String body = text == null ? "" : text.trim();
    if (body.codePointCount(0, body.length()) < FEEDBACK_TEXT_MIN)
      throw new IllegalArgumentException("Describe the problem in at least " + FEEDBACK_TEXT_MIN + " characters");
    if (body.codePointCount(0, body.length()) > FEEDBACK_TEXT_MAX)
      throw new IllegalArgumentException("Use " + FEEDBACK_TEXT_MAX + " characters or fewer");
    return http.form("POST", "/v2/workorder/enduserapi/feedback", QuecHttp.params("feedback", body, "title", t), false, "feedback");
  }

  // ---------------------------------------------------------------- group sharing (GroupShareRepository)

  /** Group share codes go into a URL as-is (acceptanceGroupDeviceShare appends "?shareCode=" raw). */
  static String groupShareCode(String code) {
    String c = shareCode(code);
    if (!isGroupShare(c)) throw new IllegalArgumentException("That isn't a group share code");
    if (!c.matches("[A-Za-z0-9_\\-.~]+")) throw new IllegalArgumentException("That doesn't look like a share code");
    return c;
  }

  /** GET shareCode: GroupBasicInfoBean {fid, frid, gdid, groupDeviceName, isCommonUsed}. */
  public JSONObject groupSharePreview(String code) throws IOException {
    return http.get(GROUP + "getGroupDeviceByShareCode", QuecHttp.params("shareCode", groupShareCode(code)), "group share");
  }

  /** POST to acceptanceGroupDeviceShare?shareCode=… with an empty form (acceptShare); no name is sent. */
  public JSONObject acceptGroupShare(String code) throws IOException {
    return http.form("POST", GROUP + "acceptanceGroupDeviceShare?shareCode=" + groupShareCode(code), new LinkedHashMap<>(), false, "group share");
  }

  /** Receiver leaves a shared group (DeviceListRepo.unBindGroup → unShareGroupDevice: DELETE shareCode). */
  public JSONObject leaveSharedGroup(String code) throws IOException {
    return http.delete(GROUP + "unShareGroupDevice", QuecHttp.params("shareCode", groupShareCode(code)), "leave group");
  }

  /**
   * Owner creates a group share code: POST JSON, Gson of a LinkedHashMap in this order: gdid,
   * acceptingExpireAt (now + 30 min), sharingExpireAt (now + 7 days), coverMark 1
   * (DeviceShareViewModel.getGroupShareInfo). Returns the code (data).
   */
  public String createGroupShare(String gdid, long acceptingExpireAtMs, long sharingExpireAtMs) throws IOException {
    String body = "{\"gdid\":" + q(id(gdid)) + ",\"acceptingExpireAt\":" + acceptingExpireAtMs + ",\"sharingExpireAt\":" + sharingExpireAtMs + ",\"coverMark\":1}";
    JSONObject r = http.json("POST", GROUP + "shareGroupDeviceInfo", body, "group share");
    String code = r.optString("data", "");
    if (!isGroupShare(code)) throw new IOException("Coolhome didn't return a share code");
    return code;
  }

  /** GET gdid: data[] of GroupShareInfoBean {shareInfo{shareCode,...}, userInfo{email, nikeName, phone}}. */
  public JSONObject groupShareUsers(String gdid) throws IOException {
    return http.get(GROUP + "groupDeviceShareUserList", QuecHttp.params("gdid", id(gdid)), "group share list");
  }

  /** Owner revokes one person's access (ownerUnShareGroupDevice: DELETE shareCode). */
  public JSONObject revokeGroupShare(String code) throws IOException {
    return http.delete(GROUP + "ownerUnShareGroupDevice", QuecHttp.params("shareCode", groupShareCode(code)), "group share");
  }

  // ---------------------------------------------------------------- device groups

  static final String GROUP = "/v2/groupdevice/enduserapi/";
  /** Same app id QuecAccountClient sends to contentagreement (terms/history, terms/latest). */
  static final String APP_ID = "1320709666265786";

  /** Groups appear as rows with a gdid in the home device list when isGroupDeviceShow=true. */
  public JSONObject familyDevicesWithGroups(String fid, int page, int pageSize) throws IOException {
    Map<String, String> q = new LinkedHashMap<>();
    q.put("fid", id(fid));
    q.put("isAddOwnerDevice", "true");
    q.put("isAssociation", "false");
    q.put("isGroupDeviceShow", "true");
    q.put("page", String.valueOf(page));
    q.put("pageSize", String.valueOf(pageSize));
    return http.get(FAMILY + "getFamilyDeviceList", q, "home devices");
  }

  /** GET gdid: GroupBean {deviceName, deviceList[], frid, isCommonUsed, ...}. */
  public JSONObject groupInfo(String gdid) throws IOException {
    return http.get(GROUP + "groupDeviceInfo", QuecHttp.params("gdid", id(gdid)), "group");
  }

  /**
   * POST JSON GroupCreateBean (GroupCreateActivity): {deviceList:[{deviceKey,productKey}], fid,
   * frid?, groupDeviceName, isCommonUsed}.
   */
  public JSONObject createGroup(String fid, String frid, String name, boolean favourite, List<String[]> pkDk) throws IOException {
    // Two or more: this app's own rule (a one-AC group adds nothing); not taken from GroupCreateActivity.
    if (pkDk == null || pkDk.size() < 2) throw new IllegalArgumentException("Choose at least two ACs");
    StringBuilder sb = new StringBuilder("{\"deviceList\":[");
    for (int i = 0; i < pkDk.size(); i++) {
      if (i > 0) sb.append(',');
      sb.append("{\"deviceKey\":").append(q(id(pkDk.get(i)[1]))).append(",\"productKey\":").append(q(id(pkDk.get(i)[0]))).append('}');
    }
    sb.append("],\"fid\":").append(q(id(fid)));
    if (frid != null && !frid.isEmpty()) sb.append(",\"frid\":").append(q(id(frid)));
    sb.append(",\"groupDeviceName\":").append(q(name(name, MAX_PLACE_NAME))).append(",\"isCommonUsed\":").append(favourite).append('}');
    return http.json("POST", GROUP + "addGroupDevice", sb.toString(), "group");
  }

  /** PUT JSON GroupBasicInfoBean (DeviceListFragment rename): {fid, frid?, gdid, groupDeviceName, isCommonUsed}. */
  public JSONObject renameGroup(String fid, String frid, String gdid, String name, boolean favourite) throws IOException {
    StringBuilder sb = new StringBuilder("{\"fid\":").append(q(id(fid)));
    if (frid != null && !frid.isEmpty()) sb.append(",\"frid\":").append(q(id(frid)));
    sb.append(",\"gdid\":").append(q(id(gdid))).append(",\"groupDeviceName\":").append(q(name(name, MAX_PLACE_NAME)));
    sb.append(",\"isCommonUsed\":").append(favourite).append('}');
    return http.json("PUT", GROUP + "setGroupDeviceBasics", sb.toString(), "group");
  }

  /** DELETE gdidList=a,b (batchDeleteGroupDevice). */
  public JSONObject deleteGroups(List<String> gdids) throws IOException {
    if (gdids == null || gdids.isEmpty()) throw new IllegalArgumentException("No group selected");
    for (String g : gdids) id(g);
    return http.delete(GROUP + "batchDeleteGroupDevice", QuecHttp.params("gdidList", String.join(",", gdids)), "group");
  }

  @Override
  public void close() {
    http.close();
  }
}
