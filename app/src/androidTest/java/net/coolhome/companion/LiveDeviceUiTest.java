package net.coolhome.companion;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.test.ActivityInstrumentationTestCase2;
import android.test.InstrumentationTestRunner;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * OPTIONAL real-account/device read-only smoke test. Default mock suites do not launch a device UI.
 * Explicit opt-in: -e instrumentation.allowLive true -e class
 * net.coolhome.companion.LiveDeviceUiTest Requires an already authenticated encrypted account
 * session. Never enters credentials, clicks a control, changes an automation, publishes a setting
 * or prints account/device identifiers. An enabled successful run establishes that the real UI
 * received responding-device feedback; a default no-op run must never be reported as hardware
 * validation.
 */
@SuppressWarnings("deprecation")
public final class LiveDeviceUiTest extends ActivityInstrumentationTestCase2<DeviceActivity> {
  private static final Pattern ROOM_READING =
      Pattern.compile(".*[-+]?\\p{Nd}+(?:[.,]\\p{Nd}+)?\\s*°C.*");
  private static final Pattern CONFIRMED_TIME =
      Pattern.compile(".*\\p{Nd}{2}:\\p{Nd}{2}:\\p{Nd}{2}.*");

  public LiveDeviceUiTest() {
    super(DeviceActivity.class);
  }

  public void testOptionalLiveDeviceRespondsWithRoomReadingAndConfirmationTime() throws Exception {
    if (!liveEnabled()) return;
    Context context = getInstrumentation().getTargetContext();
    shell("input keyevent 224");
    KeyguardManager keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
    assertFalse(
        "Unlock the authorized test phone before the live UI test; secure lock screens are never"
            + " bypassed",
        keyguard != null && keyguard.isKeyguardLocked() && keyguard.isDeviceSecure());
    if (keyguard != null && !keyguard.isDeviceSecure()) shell("wm dismiss-keyguard");
    SessionHolder.init(context);
    assertTrue(
        "Live UI test requires an existing authenticated account session; sign in normally first.",
        SessionHolder.hasSession());
    JSONObject first;
    try (QuecReadClient reads = new QuecReadClient(SessionHolder.getToken())) {
      JSONObject response = reads.devices(1);
      JSONObject data = response.optJSONObject("data");
      JSONArray devices = data == null ? null : data.optJSONArray("list");
      assertNotNull(
          "Live account device discovery did not return the expected device list.", devices);
      assertTrue(
          "The authenticated account has no device on its first discovery page.",
          devices.length() > 0);
      first = devices.optJSONObject(0);
      assertNotNull("The first account device is malformed.", first);
    }
    String product = first.optString("productKey", ""), device = first.optString("deviceKey", "");
    assertTrue(
        "The discovered device is missing its authorized identity.",
        !product.isEmpty() && !device.isEmpty());
    Intent intent =
        new Intent(context, DeviceActivity.class)
            .putExtra("pk", product)
            .putExtra("dk", device)
            .putExtra("name", first.optString("deviceName", "Air conditioner"));
    setActivityIntent(intent);
    setActivityInitialTouchMode(true);
    final DeviceActivity activity = getActivity();
    assertNotNull("The device screen did not launch.", activity);
    getInstrumentation()
        .runOnMainSync(
            () -> activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
    final Snapshot[] latest = {null};
    long deadline = SystemClock.elapsedRealtime() + 20_000L;
    boolean confirmed = false;
    while (SystemClock.elapsedRealtime() < deadline) {
      getInstrumentation()
          .runOnMainSync(
              () -> {
                View root = activity.getWindow().getDecorView();
                latest[0] =
                    new Snapshot(
                        text(root, "Device connectivity"),
                        text(root, "Room temperature"),
                        text(root, "Last confirmed state"),
                        text(root, "Pending request"),
                        find(root, "Pending request") != null,
                        find(root, "AC power") != null);
              });
      Snapshot s = latest[0];
      if (s != null
          && "AC responding".equals(s.connection)
          && validRoom(s.room)
          && validRoom(s.target)
          && validTime(s.last)
          && s.pendingView
          && s.powerView) {
        confirmed = true;
        break;
      }
      // The instrumentation thread waits; Android's UI thread remains free to receive feedback.
      SystemClock.sleep(200L);
    }
    assertTrue(
        "Real device UI did not show AC responding, a valid measured room temperature and a"
            + " confirmed-state timestamp within 20 seconds. No control was exercised.",
        confirmed);
    Bundle arguments = ((InstrumentationTestRunner) getInstrumentation()).getArguments();
    long observe =
        Math.max(
            0,
            Math.min(
                120000, Long.parseLong(arguments.getString("instrumentation.observeMillis", "0"))));
    long observeUntil = SystemClock.elapsedRealtime() + observe;
    while (SystemClock.elapsedRealtime() < observeUntil) {
      SystemClock.sleep(Math.min(5000, observeUntil - SystemClock.elapsedRealtime()));
      final String[] target = {null};
      final String[] connection = {null};
      getInstrumentation()
          .runOnMainSync(
              () -> {
                View root = activity.getWindow().getDecorView();
                target[0] = text(root, "Pending request");
                connection[0] = text(root, "Device connectivity");
              });
      assertEquals(
          "Device connection disappeared during foreground observation",
          "AC responding",
          connection[0]);
      assertTrue(
          "Unchanged target became stale while partial room reports continued",
          validRoom(target[0]));
    }
    Bundle evidence = new Bundle();
    evidence.putString(
        "stream",
        "Live read-only device UI check passed: responding AC, measured room reading and"
            + " confirmed-state timestamp. No setting or automation was changed.\n");
    getInstrumentation().sendStatus(0, evidence);
  }

  private void shell(String command) throws Exception {
    try (java.io.InputStream in =
        new ParcelFileDescriptor.AutoCloseInputStream(
            getInstrumentation().getUiAutomation().executeShellCommand(command))) {
      byte[] buffer = new byte[256];
      while (in.read(buffer) != -1) {}
    }
  }

  private boolean liveEnabled() {
    if (!(getInstrumentation() instanceof InstrumentationTestRunner)) return false;
    Bundle arguments = ((InstrumentationTestRunner) getInstrumentation()).getArguments();
    if (arguments == null) return false;
    Object flag = arguments.get("instrumentation.allowLive");
    return Boolean.TRUE.equals(flag) || "true".equals(flag);
  }

  private static boolean validRoom(String value) {
    if (value == null) return false;
    String lower = value.toLowerCase(Locale.ROOT);
    return !lower.contains("nan")
        && !lower.contains("undefined")
        && !lower.contains("unavailable")
        && !value.contains("—")
        && ROOM_READING.matcher(value).matches();
  }

  private static boolean validTime(String value) {
    return value != null
        && !value.contains("—")
        && value.startsWith("Last confirmed")
        && CONFIRMED_TIME.matcher(value).matches();
  }

  private static String text(View root, String description) {
    View v = find(root, description);
    return v instanceof TextView ? ((TextView) v).getText().toString() : null;
  }

  private static View find(View root, String description) {
    if (description.contentEquals(
        root.getContentDescription() == null ? "" : root.getContentDescription())) return root;
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        View v = find(group.getChildAt(i), description);
        if (v != null) return v;
      }
    }
    return null;
  }

  private static final class Snapshot {
    final String connection, room, last, target;
    final boolean pendingView, powerView;

    Snapshot(
        String connection,
        String room,
        String last,
        String target,
        boolean pending,
        boolean power) {
      this.target = target;
      this.connection = connection;
      this.room = room;
      this.last = last;
      this.pendingView = pending;
      this.powerView = power;
    }
  }
}
