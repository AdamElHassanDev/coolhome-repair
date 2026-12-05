package net.coolhome.companion;

import java.io.IOException;
import java.util.*;

/**
 * Offline checks that device removal, sharing, homes/rooms, the message centre, the offline
 * reminder and run logs are sent exactly as the official app V1.2.5 sends them
 * (HttpServiceManagerImpl: GET/DELETE in the query, POST/PUT as a form or the "json" body).
 */
public final class HouseholdOfflineTest {
  private static int checks;

  private static void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }

  private static void eq(Object want, Object got, String what) {
    check(Objects.equals(want, got), what + ": expected <" + want + "> got <" + got + ">");
  }

  static final class Call {
    final String method, url, auth, type, body;

    Call(String method, String url, String auth, String type, String body) {
      this.method = method;
      this.url = url;
      this.auth = auth;
      this.type = type;
      this.body = body;
    }
  }

  static final class Recorder implements QuecHttp.Transport {
    final List<Call> calls = new ArrayList<>();
    final Deque<String> replies = new ArrayDeque<>();

    Recorder reply(String... r) {
      replies.addAll(Arrays.asList(r));
      return this;
    }

    public String exchange(String method, String url, String auth, String type, String body) {
      calls.add(new Call(method, url, auth, type, body));
      return replies.isEmpty() ? "{\"code\":200,\"data\":{}}" : replies.removeFirst();
    }

    Call last() {
      return calls.get(calls.size() - 1);
    }
  }

  static TokenSource renewing(final int[] renewals) {
    return new TokenSource() {
      String token = "t1";

      public String current() {
        return token;
      }

      public String renew(String rejected) {
        renewals[0]++;
        return token = "t" + (renewals[0] + 1);
      }

      public void invalidated(String rejected) {}
    };
  }

  static final String H = "https://iot-api.elboni.net";

  private static void shape(Call c, String method, String url, String type, String body) {
    eq(method, c.method, url + " method");
    eq(H + url, c.url, "url");
    eq(type, c.type, url + " content type");
    eq(body, c.body, url + " body");
  }

  public static void main(String[] args) throws Exception {
    Recorder r = new Recorder();
    int[] renewals = {0};
    QuecHomeClient c = new QuecHomeClient(new QuecHttp(renewing(renewals), r));
    String form = QuecHttp.FORM, json = QuecHttp.JSON;

    // Remove / share
    c.unbind("pk1", "dk 1");
    shape(r.last(), "DELETE", "/v2/binding/enduserapi/unbundlingDeviceDk?pk=pk1&dk=dk+1", null, null);
    eq("t1", r.last().auth, "raw token in Authorization");
    c.leaveShared("abc");
    shape(r.last(), "DELETE", "/v2/binding/enduserapi/shareUserUnshareDevice?shareCode=abc", null, null);
    r.reply("{\"code\":200,\"data\":\"CODE123\"}");
    eq("CODE123", c.createShare("pk1", "dk1", 1700000000000L), "share code");
    shape(r.last(), "POST", "/v2/binding/enduserapi/shareInfo", form, "acceptingExpireAt=1700000000000&pk=pk1&dk=dk1&coverMark=1");
    c.shareUsers("pk1", "dk1");
    shape(r.last(), "GET", "/v2/binding/enduserapi/deviceShareUserList?pk=pk1&dk=dk1", null, null);
    c.revokeShare("abc");
    shape(r.last(), "DELETE", "/v2/binding/enduserapi/ownerUserUnshareDevice?shareCode=abc", null, null);
    c.sharePreview(" ab c\n");
    shape(r.last(), "GET", "/v2/binding/enduserapi/deviceInfo?shareCode=abc", null, null);
    c.acceptShare("abc", " Bedroom AC ");
    shape(r.last(), "POST", "/v2/binding/enduserapi/shareDevice", form, "deviceName=Bedroom+AC&shareCode=abc");
    int before = r.calls.size();
    try {
      c.acceptShare("share_gd_1", "x");
      check(false, "group share must not be sent to the device endpoint");
    } catch (IllegalArgumentException expected) {
    }
    eq(before, r.calls.size(), "nothing sent for a group code");

    // Offline reminder
    c.offlineReminder("pk1", "dk1");
    shape(r.last(), "GET", "/v2/binding/enduserapi/getOfflineReminderInfo?productKey=pk1&deviceKey=dk1", null, null);
    c.setOfflineReminder("pk1", "dk1", true);
    shape(r.last(), "POST", "/v2/binding/enduserapi/setOfflineReminder", json,
        "{\"deviceKey\":\"dk1\",\"enableOfflineReminder\":\"1\",\"productKey\":\"pk1\"}");

    // Homes and rooms
    c.families();
    shape(r.last(), "GET", "/v2/family/enduserapi/getFamilyList?page=1&pageSize=100000", null, null);
    c.currentFamily(null);
    shape(r.last(), "GET", "/v2/family/enduserapi/getCurrentFamily", null, null);
    c.currentFamily("f1");
    shape(r.last(), "GET", "/v2/family/enduserapi/getCurrentFamily?fid=f1", null, null);
    c.addFamily(" Flat ");
    shape(r.last(), "POST", "/v2/family/enduserapi/addFamily", json, "{\"familyName\":\"Flat\"}");
    c.renameFamily("f1", "Home");
    shape(r.last(), "PUT", "/v2/family/enduserapi/setFamily", form, "fid=f1&familyName=Home");
    c.rooms("f1");
    shape(r.last(), "GET", "/v2/family/enduserapi/getFamilyRoomList?fid=f1&page=1&pageSize=100000", null, null);
    c.addRoom("f1", "Kitchen");
    shape(r.last(), "POST", "/v2/family/enduserapi/addFamilyRoom", form, "fid=f1&roomName=Kitchen");
    c.renameRoom("r1", "Den");
    shape(r.last(), "PUT", "/v2/family/enduserapi/setFamilyRoom", form, "frid=r1&roomName=Den");
    c.deleteRooms(Arrays.asList("r1", "r2"));
    shape(r.last(), "DELETE", "/v2/family/enduserapi/deleteFamilyRoom?json=%5B%22r1%22%2C%22r2%22%5D", json, "[\"r1\",\"r2\"]");
    c.sortRooms(Arrays.asList("r2", "r1"));
    shape(r.last(), "PUT", "/v2/family/enduserapi/setFamilyRoomSort", json, "[{\"frid\":\"r2\",\"roomSort\":0},{\"frid\":\"r1\",\"roomSort\":1}]");
    c.familyDevices("f1", 1, 100);
    shape(r.last(), "GET", "/v2/family/enduserapi/getFamilyDeviceList?fid=f1&isAddOwnerDevice=true&isAssociation=false&isGroupDeviceShow=false&page=1&pageSize=100", null, null);
    c.moveDevice("pk1", "dk1", "r1", "r2");
    shape(r.last(), "POST", "/v2/family/enduserapi/addDeviceInFamilyRoom", json, "[{\"dk\":\"dk1\",\"newFrid\":\"r2\",\"oldFrid\":\"r1\",\"pk\":\"pk1\"}]");
    c.moveDevice("pk1", "dk1", null, "r2");
    eq("[{\"dk\":\"dk1\",\"newFrid\":\"r2\",\"pk\":\"pk1\"}]", r.last().body, "no oldFrid when unassigned");
    before = r.calls.size();
    try {
      c.moveDevice("pk1", "dk1", "r2", "r2");
      check(false, "same-room move must not be sent");
    } catch (IllegalArgumentException expected) {
    }
    eq(before, r.calls.size(), "nothing sent for a same-room move");
    try {
      c.addRoom("f1", "x".repeat(31));
      check(false, "room names are capped at 30");
    } catch (IllegalArgumentException expected) {
    }

    // Message centre
    c.messageStats();
    shape(r.last(), "GET", "/v2/mobilepush/enduserapi/v2/getMsgStats", null, null);
    c.messages(QuecHomeClient.LABEL_DEVICE, 1, 20);
    shape(r.last(), "GET", "/v2/mobilepush/enduserapi/userMsgList?page=1&pageSize=20&firstLabelList=3", null, null);
    c.markRead(Arrays.asList("a", "b"), QuecHomeClient.LABEL_SMART);
    shape(r.last(), "POST", "/v2/mobilepush/enduserapi/readMsg", form, "msgIdList=a%2Cb&firstLabelList=2");
    c.markRead(null, QuecHomeClient.LABEL_SYSTEM);
    shape(r.last(), "POST", "/v2/mobilepush/enduserapi/readMsg", form, "firstLabelList=1");
    c.deleteMessage("m1");
    shape(r.last(), "DELETE", "/v2/mobilepush/enduserapi/deleteMsg?msgId=m1", null, null);

    // Run logs
    c.sceneLogs(null, 0, 10);
    shape(r.last(), "POST", "/v2/cep/enduserapi/selectSceneLogList", form, "fid=&lastExecutionId=0&limit=10");
    c.sceneLogs("f1", 99, 10);
    eq("fid=f1&lastExecutionId=99&limit=10", r.last().body, "scene log next page");
    c.sceneLogDetail(99);
    shape(r.last(), "POST", "/v2/cep/enduserapi/selectSceneLogDetail", form, "executionId=99");
    c.clearSceneLogs("f1");
    shape(r.last(), "POST", "/v2/cep/enduserapi/deleteSceneLog", form, "fid=f1");
    c.automationLogs(null, 0);
    shape(r.last(), "GET", "/v2/cep/enduserapi/automation/log/list", null, null);
    c.automationLogs("f1", 7);
    shape(r.last(), "GET", "/v2/cep/enduserapi/automation/log/list?fid=f1&lastLogId=7", null, null);
    c.automationLogDetail("f1", 7);
    shape(r.last(), "GET", "/v2/cep/enduserapi/automation/log/detail?fid=f1&logId=7", null, null);
    c.clearAutomationLogs("f1");
    shape(r.last(), "DELETE", "/v2/cep/enduserapi/automation/log/clear?fid=f1", null, null);

    // Session rules: reads renew and retry once; writes are never replayed.
    r.reply("{\"code\":5032}", "{\"code\":200,\"data\":[]}");
    before = r.calls.size();
    c.shareUsers("pk1", "dk1");
    eq(before + 2, r.calls.size(), "read retried once after renewal");
    eq("t2", r.last().auth, "retry uses renewed token");
    eq(1, renewals[0], "one renewal");
    r.reply("{\"code\":5032}");
    before = r.calls.size();
    try {
      c.unbind("pk1", "dk1");
      check(false, "expired write must throw");
    } catch (TokenSource.SessionExpiredException e) {
      check(e.renewed, "renewed flag set");
    }
    eq(before + 1, r.calls.size(), "write not replayed");
    r.reply("{\"code\":5000,\"msg\":\"nope\"}");
    try {
      c.revokeShare("abc");
      check(false, "refusal must throw");
    } catch (QuecPaas.RejectedException e) {
      eq(5000, e.code, "refusal code");
      eq("nope", e.getMessage(), "refusal message");
    }
    r.reply("{\"code\":200,\"data\":null}");
    try {
      c.createShare("pk1", "dk1", 1L);
      check(false, "missing share code must throw");
    } catch (IOException expected) {
    }

    // ---- Task 2: home management, members, favourites, weather, manual, push, terms, feedback, groups
    String F = "/v2/family/enduserapi/";
    c.deleteFamily("f1");
    shape(r.last(), "DELETE", F + "deleteFamily?fid=f1", null, null);
    c.leaveFamily("f1");
    shape(r.last(), "DELETE", F + "leaveFamily?fid=f1", null, null);
    c.setFamilyMode(true);
    shape(r.last(), "PUT", F + "enabledFamilyMode", form, "enabled=true");
    c.setAutoSwitch(false);
    shape(r.last(), "PUT", F + "enabledAutoSwitch", form, "enabled=false");
    c.setFamilyLocation("f1", " Leeds ", 53.8, -1.55);
    shape(r.last(), "PUT", F + "setFamily", form, "fid=f1&familyLocation=Leeds&familyCoordinates=-1.55%2C53.8");
    before = r.calls.size();
    for (double[] bad : new double[][] {{91, 0}, {0, 181}, {Double.NaN, 0}})
      try {
        c.setFamilyLocation("f1", "x", bad[0], bad[1]);
        check(false, "bad coordinates rejected");
      } catch (IllegalArgumentException expected) {
      }
    eq(before, r.calls.size(), "nothing sent for bad coordinates");

    c.members("f1");
    shape(r.last(), "GET", F + "getFamilyMemberList?fid=f1&page=1&pageSize=100", null, null);
    c.inviteMember("f1", " a@b.co ", "Sam", 3, 1700086400000L);
    shape(r.last(), "POST", F + "inviteFamilyMember", form, "email=a%40b.co&fid=f1&invalidTime=1700086400000&memberName=Sam&memberRole=3");
    before = r.calls.size();
    try {
      c.inviteMember("f1", "a@b.co", "Sam", 1, 0);
      check(false, "cannot invite an owner");
    } catch (IllegalArgumentException expected) {
    }
    try {
      c.inviteMember("f1", "nope", "Sam", 3, 0);
      check(false, "bad email");
    } catch (IllegalArgumentException expected) {
    }
    eq(before, r.calls.size(), "nothing sent for invalid invites");
    c.invites();
    shape(r.last(), "GET", F + "getFamilyInviteList?page=1&pageSize=100", null, null);
    c.answerInvite("f2", true);
    shape(r.last(), "POST", F + "familyMemberInviteHandle", form, "fid=f2&decide=1");
    c.answerInvite("f2", false);
    shape(r.last(), "POST", F + "familyMemberInviteHandle", form, "fid=f2&decide=0");
    c.renameMember("f1", "u2", "Mum");
    shape(r.last(), "PUT", F + "setFamilyMemberName", form, "fid=f1&memberUid=u2&memberName=Mum");
    c.setMemberRole("f1", "u2", 2);
    shape(r.last(), "PUT", F + "setFamilyMemberRole", form, "fid=f1&memberUid=u2&memberRole=2");
    c.removeMember("f1", "u2");
    shape(r.last(), "DELETE", F + "deleteFamilyMember?fid=f1&memberUid=u2", null, null);

    c.commonDevices("f1");
    shape(r.last(), "GET", F + "getCommonUsedDeviceList?fid=f1&page=1&pageSize=100&isGroupDeviceShow=true", null, null);
    String fav = "{\"deviceList\":[{\"dk\":\"dk1\",\"pk\":\"pk1\",\"type\":1}],\"fid\":\"f1\"}";
    c.addFavourite("f1", "pk1", "dk1", 1);
    shape(r.last(), "POST", F + "addCommonUsedDevice", json, fav);
    c.removeFavourite("f1", "pk1", "dk1", 1);
    shape(r.last(), "DELETE", F + "deleteCommonUsedDevice?json=" + java.net.URLEncoder.encode(fav, "UTF-8"), json, fav);

    c.weather("f1", 53.8, -1.55);
    shape(r.last(), "GET", "/v2/quecweather/weather/user/now?fid=f1&lang=en&lat=53.8&lon=-1.55", null, null);
    c.productManual("pk1");
    shape(r.last(), "GET", "/v2/binding/enduserapi/getProductManual?pk=pk1", null, null);
    c.pushTypes();
    shape(r.last(), "GET", "/v2/mobilepush/enduserapi/getRecvMsgPushType", null, null);
    eq("1,2,3", QuecHomeClient.pushTypeValue(true, true, true), "all push types");
    eq("2,", QuecHomeClient.pushTypeValue(false, true, false), "alert only (official trailing comma)");
    eq("4", QuecHomeClient.pushTypeValue(false, false, false), "none");
    c.setPushTypes(true, false, true);
    shape(r.last(), "POST", "/v2/mobilepush/enduserapi/setRecvMsgPushType", form, "recvMsgPushType=1%2C3");
    c.termsLatest("PRIVACY");
    shape(r.last(), "GET", "/v2/contentagreement/enduserapi/terms/latest?type=PRIVACY&appId=1320709666265786&platform=APP", null, null);
    c.feedback(" App crash ", "The app closes when I open the schedule page.");
    shape(r.last(), "POST", "/v2/workorder/enduserapi/feedback", form,
        "feedback=The+app+closes+when+I+open+the+schedule+page.&title=App+crash");
    before = r.calls.size();
    try {
      c.feedback("Hi", "too short");
      check(false, "short feedback rejected");
    } catch (IllegalArgumentException expected) {
    }
    eq(before, r.calls.size(), "nothing sent for short feedback");

    String G = "/v2/groupdevice/enduserapi/";
    c.familyDevicesWithGroups("f1", 1, 100);
    shape(r.last(), "GET", F + "getFamilyDeviceList?fid=f1&isAddOwnerDevice=true&isAssociation=false&isGroupDeviceShow=true&page=1&pageSize=100", null, null);
    c.groupInfo("g1");
    shape(r.last(), "GET", G + "groupDeviceInfo?gdid=g1", null, null);
    c.createGroup("f1", "r1", " Upstairs ", true, Arrays.asList(new String[] {"pk1", "dk1"}, new String[] {"pk1", "dk2"}));
    shape(r.last(), "POST", G + "addGroupDevice", json,
        "{\"deviceList\":[{\"deviceKey\":\"dk1\",\"productKey\":\"pk1\"},{\"deviceKey\":\"dk2\",\"productKey\":\"pk1\"}],\"fid\":\"f1\",\"frid\":\"r1\",\"groupDeviceName\":\"Upstairs\",\"isCommonUsed\":true}");
    c.createGroup("f1", null, "All", false, Arrays.asList(new String[] {"pk1", "dk1"}, new String[] {"pk1", "dk2"}));
    check(!r.last().body.contains("frid"), "no room means no frid");
    c.renameGroup("f1", "r1", "g1", "Down", true);
    shape(r.last(), "PUT", G + "setGroupDeviceBasics", json,
        "{\"fid\":\"f1\",\"frid\":\"r1\",\"gdid\":\"g1\",\"groupDeviceName\":\"Down\",\"isCommonUsed\":true}");
    c.deleteGroups(Arrays.asList("g1", "g2"));
    shape(r.last(), "DELETE", G + "batchDeleteGroupDevice?gdidList=g1%2Cg2", null, null);
    before = r.calls.size();
    try {
      c.createGroup("f1", null, "One", false, Collections.singletonList(new String[] {"pk1", "dk1"}));
      check(false, "a group needs two ACs");
    } catch (IllegalArgumentException expected) {
    }
    eq(before, r.calls.size(), "nothing sent for refused group requests");

    // Group sharing (GroupShareRepository / GroupBaseUrl).
    String GS = "/v2/groupdevice/enduserapi/";
    c.groupSharePreview(" share_gd_ab12 ");
    shape(r.last(), "GET", GS + "getGroupDeviceByShareCode?shareCode=share_gd_ab12", null, null);
    c.acceptGroupShare("share_gd_ab12");
    shape(r.last(), "POST", GS + "acceptanceGroupDeviceShare?shareCode=share_gd_ab12", form, "");
    c.leaveSharedGroup("share_gd_ab12");
    shape(r.last(), "DELETE", GS + "unShareGroupDevice?shareCode=share_gd_ab12", null, null);
    r.reply("{\"code\":200,\"data\":\"share_gd_new\"}");
    eq("share_gd_new", c.createGroupShare("g1", 1700001800000L, 1700604800000L), "group share code");
    shape(r.last(), "POST", GS + "shareGroupDeviceInfo", json, "{\"gdid\":\"g1\",\"acceptingExpireAt\":1700001800000,\"sharingExpireAt\":1700604800000,\"coverMark\":1}");
    c.groupShareUsers("g1");
    shape(r.last(), "GET", GS + "groupDeviceShareUserList?gdid=g1", null, null);
    c.revokeGroupShare("share_gd_ab12");
    shape(r.last(), "DELETE", GS + "ownerUnShareGroupDevice?shareCode=share_gd_ab12", null, null);
    before = r.calls.size();
    for (String bad : new String[] {"share_abc", "share_gd_a&b=c", "share_gd_x?y"})
      try {
        c.acceptGroupShare(bad);
        check(false, "refused group code " + bad);
      } catch (IllegalArgumentException expected) {
      }
    try {
      c.sharePreview("share_gd_ab12");
      check(false, "group code must not go to the device preview");
    } catch (IllegalArgumentException expected) {
    }
    eq(before, r.calls.size(), "nothing sent for bad group codes");

    // Scanned text, classified as RecognizeCodeUtils does.
    eq(QuecHomeClient.ScanKind.SHARE, QuecHomeClient.classifyScan("share_abc123"), "share code");
    eq(QuecHomeClient.ScanKind.GROUP_SHARE, QuecHomeClient.classifyScan("share_gd_abc"), "group share");
    eq(QuecHomeClient.ScanKind.PAIRING, QuecHomeClient.classifyScan("pk=p1&sn=s1&v=1"), "pairing code");
    eq(QuecHomeClient.ScanKind.MATTER, QuecHomeClient.classifyScan("MT:Y.K90"), "matter");
    eq(QuecHomeClient.ScanKind.UNKNOWN, QuecHomeClient.classifyScan(" share_abc"), "leading space is not trimmed");
    eq(QuecHomeClient.ScanKind.UNKNOWN, QuecHomeClient.classifyScan("share_a\nb"), "line break fails ^share_.*");
    eq(QuecHomeClient.ScanKind.UNKNOWN, QuecHomeClient.classifyScan("https://x/?shareCode=share_abc"), "URLs are not unpacked");
    eq(QuecHomeClient.ScanKind.UNKNOWN, QuecHomeClient.classifyScan(""), "empty");

    // Serial-number add (PhilipschScanCodeActivity.handlerQrCode, DeviceRepository.addDeviceBySN, DeviceAddViewModel).
    String[] pc = QuecHomeClient.pairingCode("pk=p1&sn=SN 01&v=1");
    eq("p1", pc[0], "pairing pk");
    eq("SN 01", pc[1], "pairing sn");
    pc = QuecHomeClient.pairingCode("pk=p1&sn=s1&v=1&&");
    check(pc != null && pc[1].equals("s1"), "trailing empty parts are dropped");
    check(QuecHomeClient.pairingCode("pk=p1&sn=s1&v=1&x=2") == null, "four parts: nothing happens");
    check(QuecHomeClient.pairingCode("pk=p1&sn=s1v=1") == null, "two parts: nothing happens");
    check(QuecHomeClient.pairingCode("pk=&sn=s1&v=1") == null, "empty pk");
    check(QuecHomeClient.pairingCode("pk=p1&sn=&v=1") == null, "empty sn");
    check(QuecHomeClient.pairingCode("share_abc") == null, "share codes aren't pairing codes");
    pc = QuecHomeClient.pairingCode("pk=p1&vv=s1&sn=x");
    check(pc != null && pc[1].equals("s1"), "second part read by position, as substring(3)");
    c.bindDeviceSn("p1", "s1", " Bedroom ", "f1");
    shape(r.last(), "POST", "/v2/binding/enduserapi/bindDeviceSn", form, "pk=p1&sn=s1&deviceName=Bedroom&fid=f1");
    c.bindDeviceSn("p1", "SN 01", "Den", null);
    shape(r.last(), "POST", "/v2/binding/enduserapi/bindDeviceSn", form, "pk=p1&sn=SN+01&deviceName=Den");
    c.setDeviceTimeZone("p1", "dk1", "GMT+05:30");
    shape(r.last(), "PUT", "/v2/binding/enduserapi/setDeviceTimeZone", form, "pk=p1&dk=dk1&timeZone=GMT%2B05%3A30");
    before = r.calls.size();
    try {
      c.bindDeviceSn("p1", "s1", "  ", null);
      check(false, "a name is required");
    } catch (IllegalArgumentException expected) {
    }
    eq(before, r.calls.size(), "nothing sent without a name");
    // Post-add page (EditDeviceActivity Save → ISmartHomeServiceImpl.setDeviceInfo, DeviceUtil.getData).
    c.setDeviceInfo("f1", "p1", "dk1", " Bedroom ", "r1", true);
    shape(r.last(), "PUT", F + "setDeviceInfo", json,
        "[{\"deviceName\":\"Bedroom\",\"dk\":\"dk1\",\"fid\":\"f1\",\"isCommonUsed\":true,\"newFrid\":\"r1\",\"pk\":\"p1\",\"type\":1}]");
    c.setDeviceInfo("f1", "p1", "dk1", "Den", null, false);
    shape(r.last(), "PUT", F + "setDeviceInfo", json,
        "[{\"deviceName\":\"Den\",\"dk\":\"dk1\",\"fid\":\"f1\",\"isCommonUsed\":false,\"newFrid\":\"\",\"pk\":\"p1\",\"type\":1}]");
    before = r.calls.size();
    try {
      c.setDeviceInfo("f1", "p1", "dk1", " ", null, true);
      check(false, "setDeviceInfo needs a name");
    } catch (IllegalArgumentException expected) {
    }
    eq(before, r.calls.size(), "nothing sent without a name");
    eq("GMT+08:00", QuecHomeClient.officialTimeZone(480), "tz +8");
    eq("GMT+05:45", QuecHomeClient.officialTimeZone(345), "tz +5:45");
    eq("GMT-03:30", QuecHomeClient.officialTimeZone(-210), "tz -3:30");
    eq("GMT-12:00", QuecHomeClient.officialTimeZone(-720), "tz -12");
    eq("GMT+13:00", QuecHomeClient.officialTimeZone(780), "tz +13");
    eq("GMT+00:00", QuecHomeClient.officialTimeZone(0), "tz 0");
    eq("GMT+00:00", QuecHomeClient.officialTimeZone(-570), "tz missing from the table");
    eq("GMT+00:00", QuecHomeClient.officialTimeZone(840), "tz +14 missing from the table");

    System.out.println("HouseholdOfflineTest: " + checks + " checks passed");
  }
}
