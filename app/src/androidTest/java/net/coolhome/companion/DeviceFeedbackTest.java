package net.coolhome.companion;

import android.test.AndroidTestCase;
import java.util.*;
import org.json.JSONObject;

/** Synthetic MQTT messages only. No account data, broker subscription or hardware control. */
@SuppressWarnings("deprecation")
public final class DeviceFeedbackTest extends AndroidTestCase {
  private static final long NOW = 1_790_000_000_000L, ID = 12345;
  private static final String PK = "fixture-product", DK = "fixture-device";
  private final Set<Long> pending = Collections.singleton(ID);

  private JSONObject event(String type, String subtype, long timestamp) throws Exception {
    JSONObject e =
        new JSONObject()
            .put("productKey", PK)
            .put("deviceKey", DK)
            .put("type", type)
            .put("createdAt", timestamp)
            .put("_retained", false);
    if (subtype != null) e.put("subtype", subtype);
    e.put("msgId", ID);
    return e.put(
        "data",
        new JSONObject()
            .put(
                "kv",
                new JSONObject()
                    .put("switch", false)
                    .put("temp_set", 19)
                    .put("room_temp", 22)
                    .put("temp_unit", 0)));
  }

  private DeviceFeedback.Feedback parse(JSONObject e) {
    return DeviceFeedback.parse(e, PK, DK, pending, -1, NOW);
  }

  public void testMatchingReadResponseIsActualFeedbackWithoutConsumingCorrelation()
      throws Exception {
    DeviceFeedback.Feedback f = parse(event("MATTR", "READRESP", NOW));
    assertNotNull(f);
    assertTrue(f.propertyReport);
    assertEquals(ID, f.readId);
    assertEquals(Boolean.TRUE, f.online);
    assertEquals(false, f.raw.get("switch"));
    assertEquals(19, f.raw.get("temp_set"));
    assertTrue(pending.contains(ID));
  }

  public void testSendAckNeverConfirmsEvenWhenSuccessfulAndCorrelated() throws Exception {
    JSONObject ack = event("SENDACK", null, NOW).put("status", 200);
    assertNull(parse(ack));
  }

  public void testUncorrelatedMissingOrWrongReadIdRejected() throws Exception {
    JSONObject e = event("MATTR", "READRESP", NOW);
    e.put("msgId", ID + 1);
    assertNull(parse(e));
    e.remove("msgId");
    assertNull(parse(e));
    e.put("msgId", Long.toString(ID));
    assertNull(parse(e));
    assertNull(
        DeviceFeedback.parse(
            event("MATTR", "READRESP", NOW), PK, DK, Collections.<Long>emptySet(), -1, NOW));
  }

  public void testProductAndDeviceIdentityMustMatchExactly() throws Exception {
    JSONObject e = event("MATTR", "REPORT", NOW);
    assertNull(DeviceFeedback.parse(e, "wrong", DK, pending, -1, NOW));
    assertNull(DeviceFeedback.parse(e, PK, "wrong", pending, -1, NOW));
    e.put("deviceKey", DK + " ");
    assertNull(parse(e));
  }

  public void testRetainedEventsNeverBecomeFreshDeviceFeedback() throws Exception {
    JSONObject e = event("MATTR", "REPORT", NOW).put("_retained", true);
    assertNull(parse(e));
    e.put("_retained", false).put("retained", true);
    assertNull(parse(e));
    e.remove("retained");
    e.put("_retained", "false");
    assertNull(parse(e));
  }

  public void testExactDuplicateAndOutOfOrderTimestampRejected() throws Exception {
    JSONObject e = event("MATTR", "REPORT", NOW);
    assertNull(DeviceFeedback.parse(e, PK, DK, pending, NOW, NOW));
    assertNull(DeviceFeedback.parse(e, PK, DK, pending, NOW + 1, NOW));
  }

  public void testUnsolicitedReportsExpireAtNinetySeconds() throws Exception {
    assertNotNull(parse(event("MATTR", "REPORT", NOW - 89_999)));
    assertNull(parse(event("MATTR", "REPORT", NOW - 90_000)));
    assertNull(parse(event("MATTR", "REPORT", NOW + 300_001)));
  }

  public void testCorrelatedReadsPermitBoundedWallClockOffset() throws Exception {
    assertNotNull(parse(event("MATTR", "READRESP", NOW - 299_999)));
    assertNotNull(parse(event("MATTR", "READRESP", NOW + 300_000)));
    assertNull(parse(event("MATTR", "READRESP", NOW - 300_000)));
    assertNull(parse(event("MATTR", "READRESP", NOW + 300_001)));
  }

  public void testOnlineEventIsPresenceOnlyNeverPropertyConfirmation() throws Exception {
    JSONObject e = event("ONLINE", null, NOW).put("data", new JSONObject().put("value", 1));
    DeviceFeedback.Feedback f = parse(e);
    assertNotNull(f);
    assertTrue(f.raw.isEmpty());
    assertFalse(f.propertyReport);
    assertEquals(Boolean.TRUE, f.online);
    e.getJSONObject("data").put("value", 0);
    assertEquals(Boolean.FALSE, parse(e).online);
    e.getJSONObject("data").put("value", 2);
    assertNull(parse(e));
  }

  public void testStaleAndOutOfOrderOfflineEventsRejected() throws Exception {
    JSONObject e =
        event("ONLINE", null, NOW - 90_000).put("data", new JSONObject().put("value", 0));
    assertNull(parse(e));
    e.put("createdAt", NOW - 1);
    assertNull(DeviceFeedback.parse(e, PK, DK, pending, NOW, NOW));
  }

  public void testMalformedTimestampsTypesSubtypesAndBodiesRejected() throws Exception {
    JSONObject e = event("MATTR", "REPORT", NOW);
    e.put("createdAt", Long.toString(NOW));
    assertNull(parse(e));
    e.put("createdAt", 1.5);
    assertNull(parse(e));
    e.put("createdAt", NOW);
    e.put("subtype", "WRITEACK");
    assertNull(parse(e));
    e.put("subtype", "REPORT").put("subType", "READRESP");
    assertNull(parse(e));
    e.remove("subType");
    e.put("data", new JSONObject());
    assertNull(parse(e));
  }

  public void testRawValuesRemainTypedAndSnapshotImmutable() throws Exception {
    DeviceFeedback.Feedback f = parse(event("MATTR", "REPORT", NOW));
    try {
      f.raw.put("switch", true);
      fail("Expected immutable snapshot");
    } catch (UnsupportedOperationException expected) {
    }
    assertTrue(f.raw.get("switch") instanceof Boolean);
    assertTrue(f.raw.get("room_temp") instanceof Number);
  }

  public void testQosDuplicateFlagAloneDoesNotDiscardFirstFreshDelivery() throws Exception {
    JSONObject e = event("MATTR", "REPORT", NOW).put("_dup", true);
    assertNotNull(parse(e));
    assertNull(DeviceFeedback.parse(e, PK, DK, pending, NOW, NOW));
  }

  public void testNestedDiagnosticsNotStringifiedIntoControls() throws Exception {
    JSONObject e = event("MATTR", "REPORT", NOW);
    e.getJSONObject("data").getJSONObject("kv").put("fault", new JSONObject().put("fault", false));
    DeviceFeedback.Feedback f = parse(e);
    assertNotNull(f);
    assertFalse(f.raw.containsKey("fault"));
    assertTrue(f.raw.containsKey("switch"));
  }

  private JSONObject wrapped(JSONObject inner) throws Exception {
    return new JSONObject()
        .put("cmd", "message")
        .put("data", inner)
        .put("_mqttRetained", false)
        .put("_mqttDup", false)
        .put("_topic", "fixture-topic");
  }

  public void testNormalizedMqttWrapperReadResponseAccepted() throws Exception {
    DeviceFeedback.Feedback f = parse(wrapped(event("MATTR", "READRESP", NOW)));
    assertNotNull(f);
    assertTrue(f.propertyReport);
    assertEquals(ID, f.readId);
    assertEquals(false, f.raw.get("switch"));
  }

  public void testNormalizedWrapperRetainedMetadataCannotBeOverridden() throws Exception {
    JSONObject e = wrapped(event("MATTR", "READRESP", NOW));
    e.put("_mqttRetained", true);
    assertNull(parse(e));
    e.put("_mqttRetained", "false");
    assertNull(parse(e));
    e.put("_mqttRetained", false);
    e.getJSONObject("data").put("_retained", true);
    assertNull(parse(e));
  }

  public void testNormalizedWrapperSendAckNeverConfirms() throws Exception {
    assertNull(parse(wrapped(event("SENDACK", null, NOW).put("status", 200))));
  }

  public void testNormalizedWrapperNestedAndOuterIdentityMismatchRejected() throws Exception {
    JSONObject e = wrapped(event("MATTR", "READRESP", NOW));
    e.getJSONObject("data").put("deviceKey", "different");
    assertNull(parse(e));
    e.getJSONObject("data").put("deviceKey", DK);
    e.put("productKey", "different");
    assertNull(parse(e));
    e.put("productKey", PK);
    assertNotNull(parse(e));
  }

  public void testNormalizedWrapperRejectsOtherCommandsAndMalformedData() throws Exception {
    JSONObject e = wrapped(event("MATTR", "READRESP", NOW));
    e.put("cmd", "subscribe_resp");
    assertNull(parse(e));
    e.put("cmd", "message").put("data", "not-an-envelope");
    assertNull(parse(e));
  }

  public void testNormalizedPresenceRemainsSeparateFromPropertyFeedback() throws Exception {
    JSONObject e = event("ONLINE", null, NOW).put("data", new JSONObject().put("value", 1));
    DeviceFeedback.Feedback f = parse(wrapped(e));
    assertNotNull(f);
    assertFalse(f.propertyReport);
    assertTrue(f.raw.isEmpty());
    assertEquals(Boolean.TRUE, f.online);
  }
}
