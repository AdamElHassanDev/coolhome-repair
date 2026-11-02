package net.coolhome.companion;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.test.*;
import android.view.*;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Optional visual review harness. Opens pages/forms only; never submits a setting or rule. */
@SuppressWarnings("deprecation")
public final class UiGalleryTest extends InstrumentationTestCase {
  private final List<Activity> opened = new ArrayList<>();
  private Instrumentation inst;

  public void testOptionalReadOnlyPageGallery() throws Exception {
    inst = getInstrumentation();
    Bundle args = ((InstrumentationTestRunner) inst).getArguments();
    if (!"true".equals(args.getString("instrumentation.captureUi"))) return;
    if (Build.VERSION.SDK_INT < 29) return;
    Context context = inst.getTargetContext();
    shell("input keyevent 224");
    KeyguardManager keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
    assertFalse(
        "Unlock the test phone before visual review",
        keyguard.isDeviceSecure() && keyguard.isKeyguardLocked());
    if (!keyguard.isDeviceSecure()) shell("wm dismiss-keyguard");
    SessionHolder.init(context);
    assertTrue("A normally authenticated session is required", SessionHolder.hasSession());
    try {
      // Preview the empty login form without clearing or changing the encrypted persisted session.
      Field tokenField = SessionHolder.class.getDeclaredField("accessToken");
      tokenField.setAccessible(true);
      String saved = SessionHolder.getToken();
      Activity login;
      try {
        tokenField.set(null, null);
        login = launch(LoginActivity.class, null);
      } finally {
        tokenField.set(null, saved);
      }
      capture(login, "01-login");
      finish(login);

      ControllerActivity home = (ControllerActivity) launch(ControllerActivity.class, null);
      waitFor(home, "View controls");
      capture(home, "02-home");
      for (String[] page :
          new String[][] {
            {"Scene", "03-scenes"}, {"Statistics", "04-statistics"}, {"Me", "05-account"}
          }) {
        call(home, "render", new Class[] {String.class}, page[0]);
        capture(home, page[1]);
      }
      MainActivity diagnostics = (MainActivity) launch(MainActivity.class, null);
      capture(diagnostics, "06-diagnostics-overview");
      for (String[] page :
          new String[][] {
            {"Devices", "07-diagnostics-devices"},
            {"Rules", "08-diagnostics-rules"},
            {"Advanced", "09-diagnostics-advanced"}
          }) {
        call(diagnostics, "show", new Class[] {String.class}, page[0]);
        capture(diagnostics, page[1]);
      }
      finish(diagnostics);

      AutomationActivity routines = (AutomationActivity) launch(AutomationActivity.class, null);
      long end = SystemClock.elapsedRealtime() + 20000;
      JSONObject snapshot = null;
      while (SystemClock.elapsedRealtime() < end) {
        snapshot = (JSONObject) field(routines, "backup");
        if (snapshot != null) break;
        SystemClock.sleep(150);
      }
      assertNotNull("Routines did not load for review", snapshot);
      capture(routines, "10-automations");
      call(routines, "selectSection", new Class[] {boolean.class}, true);
      capture(routines, "11-tap-scenes");
      call(routines, "selectSection", new Class[] {boolean.class}, false);
      JSONObject scope = snapshot.getJSONArray("scopes").getJSONObject(0);
      String fid = scope.optString("fid");
      JSONArray entries = scope.getJSONObject("automations").getJSONArray("details");
      if (entries.length() > 0) {
        JSONObject entry = entries.getJSONObject(0);
        JSONObject detail = entry.getJSONObject("response").getJSONObject("data");
        call(
            routines,
            "routineDetails",
            new Class[] {String.class, JSONObject.class, boolean.class},
            "Automation details",
            detail,
            false);
        capture(routines, "12-automation-details");
        dismissDialogs();
        call(
            routines,
            "edit",
            new Class[] {String.class, JSONObject.class, boolean.class},
            fid,
            entry,
            false);
        waitForDialog("Edit cloud automation");
        capture(routines, "13-automation-editor");
        dismissDialogs();
        call(
            routines,
            "loadSceneEditor",
            new Class[] {String.class, JSONObject.class, boolean.class},
            fid,
            entry,
            true);
        waitForDialog("New cloud scene");
        capture(routines, "14-scene-editor");
        dismissDialogs();
      }
      finish(routines);

      JSONObject d;
      try (QuecReadClient reads = new QuecReadClient(SessionHolder.getToken())) {
        d = reads.devices(1).getJSONObject("data").getJSONArray("list").getJSONObject(0);
      }
      Intent extras =
          new Intent()
              .putExtra("pk", d.getString("productKey"))
              .putExtra("dk", d.getString("deviceKey"))
              .putExtra("name", d.optString("deviceName", "Air conditioner"));
      DeviceActivity device = (DeviceActivity) launch(DeviceActivity.class, extras);
      waitFor(device, "AC responding");
      capture(device, "15-ac-controls");
      call(device, "choices", new Class[] {String.class}, "mode");
      capture(device, "16-mode-picker");
      dismissDialogs();
      call(device, "choices", new Class[] {String.class}, "fan_speed");
      capture(device, "17-fan-picker");
      dismissDialogs();
      call(device, "more", new Class[] {});
      capture(device, "18-more-controls");
      dismissDialogs();
      call(device, "capabilities", new Class[] {});
      capture(device, "19-advanced-controls");
      dismissDialogs();
      System.out.println(
          "Read-only visual gallery captured. No AC setting, scene or automation was submitted.");
    } finally {
      dismissDialogs();
      for (int i = opened.size() - 1; i >= 0; i--) finish(opened.get(i));
    }
  }

  private Activity launch(Class<? extends Activity> type, Intent extras) {
    Intent intent =
        new Intent(inst.getTargetContext(), type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    if (extras != null) intent.putExtras(extras);
    Activity activity = inst.startActivitySync(intent);
    opened.add(activity);
    inst.runOnMainSync(
        () -> activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
    inst.waitForIdleSync();
    return activity;
  }

  private void finish(Activity a) {
    inst.runOnMainSync(a::finish);
    inst.waitForIdleSync();
  }

  private Object field(Object target, String name) throws Exception {
    Field f = target.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(target);
  }

  private void call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
    Method m = target.getClass().getDeclaredMethod(name, types);
    m.setAccessible(true);
    Throwable[] error = {null};
    inst.runOnMainSync(
        () -> {
          try {
            m.invoke(target, args);
          } catch (Throwable e) {
            error[0] = e;
          }
        });
    if (error[0] != null) throw new Exception("Unable to preview " + name, error[0]);
    inst.waitForIdleSync();
  }

  private void waitFor(Activity a, String value) throws Exception {
    long end = SystemClock.elapsedRealtime() + 20000;
    while (SystemClock.elapsedRealtime() < end) {
      boolean[] found = {false};
      inst.runOnMainSync(() -> found[0] = contains(a.getWindow().getDecorView(), value));
      if (found[0]) return;
      SystemClock.sleep(200);
    }
    fail("Page did not become ready: " + value);
  }

  private void waitForDialog(String title) throws Exception {
    long end = SystemClock.elapsedRealtime() + 20000;
    while (SystemClock.elapsedRealtime() < end) {
      boolean[] found = {false};
      inst.runOnMainSync(
          () -> {
            for (View v : WindowInspector.getGlobalWindowViews())
              if (v.hasWindowFocus() && contains(v, title)) found[0] = true;
          });
      if (found[0]) {
        inst.waitForIdleSync();
        return;
      }
      SystemClock.sleep(200);
    }
    fail("Editor did not become ready");
  }

  private boolean contains(View v, String value) {
    if (v instanceof TextView && ((TextView) v).getText().toString().contains(value)) return true;
    if (v instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) v;
      for (int i = 0; i < g.getChildCount(); i++) if (contains(g.getChildAt(i), value)) return true;
    }
    return false;
  }

  private void capture(Activity activity, String name) throws Exception {
    inst.waitForIdleSync();
    SystemClock.sleep(250);
    Throwable[] error = {null};
    inst.runOnMainSync(
        () -> {
          try {
            View root = activity.getWindow().getDecorView();
            for (View v : WindowInspector.getGlobalWindowViews())
              if (v.hasWindowFocus() && v.getVisibility() == View.VISIBLE) root = v;
            Bitmap bitmap =
                Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            root.draw(canvas);
            File dir = new File(activity.getFilesDir(), "ui-gallery");
            if (!dir.isDirectory() && !dir.mkdirs())
              throw new IOException("Gallery directory unavailable");
            try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
              bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            bitmap.recycle();
          } catch (Throwable e) {
            error[0] = e;
          }
        });
    if (error[0] != null) throw new Exception("Screenshot failed", error[0]);
  }

  private void dismissDialogs() {
    if (Build.VERSION.SDK_INT < 29 || inst == null) return;
    inst.runOnMainSync(
        () -> {
          for (View v : WindowInspector.getGlobalWindowViews()) {
            if (v.hasWindowFocus() && v.getContext() instanceof android.view.ContextThemeWrapper) {
              View close = v.findViewById(android.R.id.button2);
              if (close != null && close.getVisibility() == View.VISIBLE) close.performClick();
              else {
                View positive = v.findViewById(android.R.id.button1);
                if (positive instanceof TextView
                    && Arrays.asList("Close", "OK", "Got it", "Done")
                        .contains(((TextView) positive).getText().toString()))
                  positive.performClick();
              }
            }
          }
        });
    inst.waitForIdleSync();
  }

  private void shell(String command) throws Exception {
    try (ParcelFileDescriptor fd = inst.getUiAutomation().executeShellCommand(command);
        FileInputStream input = new FileInputStream(fd.getFileDescriptor())) {
      byte[] bytes = new byte[256];
      while (input.read(bytes) != -1) {}
    }
  }
}
