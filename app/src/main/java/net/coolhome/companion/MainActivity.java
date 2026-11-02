package net.coolhome.companion;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import net.coolhome.core.*;
import org.json.*;

/**
 * Diagnostic companion. Network observations are deliberately never promoted to live device
 * feedback.
 */
public final class MainActivity extends Activity {
  private LinearLayout body;
  private TextView status;
  private LinearLayout section;
  private int sectionButtons;
  private QuecReadClient client;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private int generation = 0;
  private String page = "Home";
  private boolean busy;
  private Future<?> activeRead;
  private String exportText;
  private final Map<String, String> responses = new LinkedHashMap<>();
  private final int ink = Color.rgb(23, 45, 43), teal = Color.rgb(33, 131, 124);
  private final int muted = Color.rgb(97, 117, 112),
      background = Color.rgb(245, 247, 248),
      line = Color.rgb(228, 235, 233);

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    if (SessionHolder.hasSession()) client = new QuecReadClient(SessionHolder.getToken());
    show("Home");
  }

  private int dp(int n) {
    return (int) (n * getResources().getDisplayMetrics().density);
  }

  private GradientDrawable shape(int fill, int border, int radius) {
    GradientDrawable drawable = new GradientDrawable();
    drawable.setColor(fill);
    drawable.setCornerRadius(dp(radius));
    if (border != 0) drawable.setStroke(dp(1), border);
    return drawable;
  }

  private void show(String name) {
    cancelRead();
    page = name;
    section = null;
    sectionButtons = 0;
    getWindow().setStatusBarColor(background);
    getWindow().setNavigationBarColor(background);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(background);
    root.setPadding(dp(20), dp(12), dp(20), dp(12));
    root.setOnApplyWindowInsetsListener(
        (v, i) -> {
          v.setPadding(
              dp(20),
              i.getSystemWindowInsetTop() + dp(12),
              dp(20),
              i.getSystemWindowInsetBottom() + dp(12));
          return i;
        });
    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView back = text("‹", 30);
    back.setGravity(Gravity.CENTER);
    back.setContentDescription("Back to Coolhome");
    back.setPadding(0, 0, 0, dp(3));
    back.setBackground(shape(Color.WHITE, line, 14));
    back.setOnClickListener(v -> finish());
    header.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
    LinearLayout titles = new LinearLayout(this);
    titles.setOrientation(LinearLayout.VERTICAL);
    titles.setPadding(dp(14), 0, 0, 0);
    TextView eyebrow = text("COOLHOME SUPPORT", 10);
    eyebrow.setLetterSpacing(.10f);
    eyebrow.setTextColor(teal);
    eyebrow.setPadding(0, 0, 0, dp(2));
    titles.addView(eyebrow);
    TextView title = text("Diagnostics", 25);
    title.setTypeface(null, Typeface.BOLD);
    title.setPadding(0, 0, 0, 0);
    titles.addView(title);
    header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
    TextView help = text("?", 18);
    help.setGravity(Gravity.CENTER);
    help.setTypeface(null, Typeface.BOLD);
    help.setTextColor(teal);
    help.setPadding(0, 0, 0, 0);
    help.setBackground(shape(Color.WHITE, line, 20));
    help.setContentDescription("About diagnostics");
    help.setOnClickListener(
        v ->
            dialog(
                "Read-only tools",
                "Inspect cloud records, review capability metadata and export captured responses."
                    + " These tools do not send AC commands or change cloud rules."));
    header.addView(help, new LinearLayout.LayoutParams(dp(36), dp(36)));
    root.addView(header);
    status =
        text(
            client == null ? "○  No inspection session" : "●  Inspection session set · read-only",
            12);
    status.setTextColor(muted);
    status.setPadding(dp(12), dp(9), dp(12), dp(9));
    status.setBackground(shape(Color.WHITE, 0, 12));
    LinearLayout.LayoutParams statusLayout = new LinearLayout.LayoutParams(-1, -2);
    statusLayout.setMargins(0, dp(18), 0, dp(4));
    root.addView(status, statusLayout);
    ScrollView scroll = new ScrollView(this);
    scroll.setClipToPadding(false);
    scroll.setFillViewport(false);
    scroll.setVerticalScrollBarEnabled(false);
    body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(0, dp(12), 0, dp(8));
    scroll.addView(body);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout nav = new LinearLayout(this);
    nav.setPadding(dp(5), dp(5), dp(5), dp(5));
    nav.setGravity(Gravity.CENTER_VERTICAL);
    nav.setBackground(shape(Color.WHITE, line, 18));
    String[] keys = {"Home", "Devices", "Rules", "Advanced"},
        labels = {"Overview", "Devices", "Cloud rules", "Advanced"};
    for (int index = 0; index < keys.length; index++) {
      String key = keys[index];
      TextView tab = text(labels[index], 11);
      tab.setGravity(Gravity.CENTER);
      tab.setPadding(dp(2), 0, dp(2), 0);
      tab.setTypeface(null, key.equals(name) ? Typeface.BOLD : Typeface.NORMAL);
      tab.setTextColor(key.equals(name) ? teal : muted);
      tab.setBackground(
          shape(key.equals(name) ? Color.rgb(230, 243, 240) : Color.TRANSPARENT, 0, 13));
      tab.setOnClickListener(v -> show(key));
      nav.addView(tab, new LinearLayout.LayoutParams(0, dp(44), 1));
    }
    LinearLayout.LayoutParams navLayout = new LinearLayout.LayoutParams(-1, -2);
    navLayout.setMargins(0, dp(8), 0, 0);
    root.addView(nav, navLayout);
    setContentView(root);
    if (name.equals("Home")) home();
    else if (name.equals("Devices")) devices();
    else if (name.equals("Rules")) rules();
    else advanced();
  }

  private TextView text(String value, int size) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextColor(ink);
    view.setTextSize(size);
    view.setPadding(0, dp(4), 0, dp(4));
    view.setLineSpacing(dp(2), 1.08f);
    return view;
  }

  private LinearLayout target() {
    return section == null ? body : section;
  }

  private void para(String value) {
    TextView note = text(value, 13);
    note.setTextColor(muted);
    target().addView(note);
  }

  private void card(String title, String description) {
    section = new LinearLayout(this);
    section.setOrientation(LinearLayout.VERTICAL);
    section.setPadding(dp(20), dp(18), dp(20), dp(20));
    section.setBackground(shape(Color.WHITE, 0, 16));
    sectionButtons = 0;
    LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
    layout.setMargins(0, 0, 0, dp(20));
    body.addView(section, layout);
    TextView heading = text(title, 19);
    heading.setTypeface(null, Typeface.BOLD);
    heading.setPadding(0, 0, 0, dp(6));
    section.addView(heading);
    if (description != null && !description.isEmpty()) para(description);
  }

  private void styleButton(Button button, boolean primary) {
    button.setAllCaps(false);
    button.setTextSize(14);
    button.setTypeface(null, Typeface.BOLD);
    button.setTextColor(primary ? Color.WHITE : teal);
    button.setBackground(shape(primary ? teal : Color.WHITE, primary ? 0 : line, 12));
    button.setPadding(dp(12), dp(8), dp(12), dp(8));
    button.setMinHeight(0);
    button.setMinimumHeight(0);
    button.setStateListAnimator(null);
    button.setElevation(0);
  }

  private void button(String label, Runnable action) {
    Button button = new Button(this);
    button.setText(label);
    boolean informational =
        label.startsWith("How ")
            || label.startsWith("About ")
            || label.startsWith("What ")
            || label.startsWith("View discovery")
            || label.startsWith("Cloud and local");
    boolean primary = section != null && !informational && sectionButtons++ == 0;
    styleButton(button, primary);
    if (label.startsWith("Disconnect")) {
      button.setTextColor(Color.rgb(158, 77, 69));
      button.setBackground(shape(Color.WHITE, Color.rgb(234, 214, 210), 12));
    }
    button.setOnClickListener(v -> action.run());
    LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, dp(50));
    layout.setMargins(0, dp(10), 0, 0);
    target().addView(button, layout);
  }

  private EditText input(String hint, boolean secret) {
    EditText input = new EditText(this);
    input.setHint(hint);
    input.setSingleLine(true);
    input.setTextSize(14);
    input.setTextColor(ink);
    input.setHintTextColor(muted);
    input.setPadding(dp(14), dp(12), dp(14), dp(12));
    input.setBackground(shape(background, line, 12));
    input.setSelectAllOnFocus(false);
    input.setInputType(
        secret
            ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
            : hint.toLowerCase(Locale.ROOT).contains("page")
                ? InputType.TYPE_CLASS_NUMBER
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, dp(54));
    layout.setMargins(0, dp(10), 0, 0);
    target().addView(input, layout);
    return input;
  }

  private void home() {
    card(
        "Cloud inspection",
        "Read device details and capability metadata without sending commands.");
    button("Explore devices", () -> show("Devices"));
    button(
        client == null ? "Connect inspection session" : "Inspection session settings",
        this::connection);
    card(
        "Your captured data",
        responses.isEmpty()
            ? "No responses captured yet. Start with a device or cloud rule read."
            : responses.size()
                + " cloud responses captured in this session. Export a private copy when you need"
                + " it.");
    button("Export captured responses", this::export);
    button(
        "What does a capture include?",
        () ->
            dialog(
                "About captured responses",
                "Each successful read is saved with its capture time and original cloud response."
                    + " Captures can include device identifiers and rule details. A collection of"
                    + " captures may be incomplete; it is not automatically a full account backup"
                    + " or live device confirmation."));
    card(
        "State reliability lab",
        "Explore how pending commands, stale reports and invalid readings are handled.");
    button("Open simulated state lab", this::lab);
    card(
        "Official Coolhome",
        "Open the manufacturer's app without changing its installation or data.");
    button(
        "Open official app",
        () -> {
          Intent intent = getPackageManager().getLaunchIntentForPackage("com.philipsch.androidpr");
          if (intent != null) startActivity(intent);
          else
            dialog(
                "Official app not installed",
                "Philips Coolhome is not installed on this phone. You can install it from Google"
                    + " Play.");
        });
  }

  private void connection() {
    showBlank("Connect");
    card(
        "Inspection session",
        "Use your signed-in cloud session, or supply an authorized access token for these read-only"
            + " tools.");
    button(
        "How is this session used?",
        () ->
            dialog(
                "Session privacy",
                "An entered access token is used only in memory by this diagnostic screen and is"
                    + " sent to the vendor's HTTPS service. It is not a password. The diagnostic"
                    + " tool cannot read the official app's private session."));
    EditText token = input("Authorized access token", true);
    button(
        "Connect for inspection",
        () -> {
          String s = token.getText().toString().trim();
          if (s.isEmpty()) {
            token.setError("Token required");
            return;
          }
          try {
            QuecReadClient next = new QuecReadClient(s);
            cancelRead();
            if (client != null) client.close();
            client = next;
            responses.clear();
            exportText = null;
            token.setText("");
            show("Devices");
          } catch (Exception e) {
            dialog("Session rejected", e.getMessage());
          }
        });
    button(
        "Disconnect and clear captures",
        () -> {
          if (client != null) client.close();
          client = null;
          SessionHolder.clear();
          responses.clear();
          exportText = null;
          show("Home");
        });
  }

  private void showBlank(String title) {
    show("Advanced");
    body.removeAllViews();
    section = null;
    sectionButtons = 0;
    TextView heading = text(title, 22);
    heading.setTypeface(null, Typeface.BOLD);
    LinearLayout.LayoutParams headingLayout = new LinearLayout.LayoutParams(-1, -2);
    headingLayout.setMargins(0, dp(4), 0, dp(14));
    body.addView(heading, headingLayout);
  }

  private boolean connected() {
    if (client != null) return true;
    dialog(
        "Session needed",
        "Use Inspection session from Overview. This screen cannot read another app’s private"
            + " session.");
    return false;
  }

  private void devices() {
    card(
        "Device discovery",
        "Browse devices linked to your cloud account. Results describe cloud records, not live"
            + " reachability.");
    EditText pg = input("Page number (default 1)", false);
    button(
        "Refresh devices",
        () -> {
          if (connected())
            try {
              int p = pg.getText().length() == 0 ? 1 : Integer.parseInt(pg.getText().toString());
              query("devices-page-" + p, c -> c.devices(p));
            } catch (Exception e) {
              dialog("Invalid page", "Enter a positive page number.");
            }
        });
    card(
        "Inspect an air conditioner",
        "Enter its product and device identifiers from a discovery response.");
    EditText pk = input("Product key (pk)", false), dk = input("Device key (dk)", false);
    button(
        "View capability metadata",
        () -> {
          String product = pk.getText().toString().trim();
          if (connected()) query("product-schema", c -> c.tsl(product));
        });
    button(
        "View device details",
        () -> {
          String product = pk.getText().toString().trim(), device = dk.getText().toString().trim();
          if (connected()) query("device-metadata", c -> c.device(product, device));
        });
  }

  private void rules() {
    card(
        "Cloud rule captures",
        "Inspect a page of automations or scenes and read individual configurations. These reads do"
            + " not change or run rules.");
    EditText pg = input("Page number (default 1)", false),
        family = input("Family ID (fid, optional scope)", false),
        id = input("Rule / scene ID (detail only)", false);
    button(
        "List automations",
        () -> {
          String fid = family.getText().toString().trim();
          Integer p = validPage(pg);
          if (p != null && connected()) query("automations-page-" + p, c -> c.automations(fid, p));
        });
    button(
        "Read automation detail",
        () -> {
          String fid = family.getText().toString().trim(), rule = id.getText().toString().trim();
          if (connected()) query("automation-detail", c -> c.automation(fid, rule));
        });
    button(
        "List scenes",
        () -> {
          String fid = family.getText().toString().trim();
          Integer p = validPage(pg);
          if (p != null && connected()) query("scenes-page-" + p, c -> c.scenes(fid, p));
        });
    button(
        "Read scene detail",
        () -> {
          String fid = family.getText().toString().trim(), scene = id.getText().toString().trim();
          if (connected()) query("scene-detail", c -> c.scene(fid, scene));
        });
    button("Export captured responses", this::export);
    button(
        "About rule captures",
        () ->
            dialog(
                "Read-only rule inspection",
                "Family-scoped accounts require a family ID. Capture every required page and each"
                    + " rule's detail if you need complete evidence. This diagnostic screen has no"
                    + " mutation operations. The main Scene page separately provides complete"
                    + " backups and user-confirmed rule management."));
  }

  private Integer validPage(EditText e) {
    try {
      int p = e.getText().length() == 0 ? 1 : Integer.parseInt(e.getText().toString().trim());
      if (p < 1 || p > 100000) throw new NumberFormatException();
      return p;
    } catch (NumberFormatException ex) {
      e.setError("Enter a page from 1 to 100000");
      return null;
    }
  }

  private void advanced() {
    card("Capability discovery", "Explore what your model advertises and what has been verified.");
    button(
        "How to review capabilities",
        () ->
            dialog(
                "Model capability metadata",
                "From Devices, read the product schema to inspect identifiers, value types,"
                    + " writable flags, available choices and numeric ranges. Metadata alone does"
                    + " not prove that a control works on the installed firmware."));
    card(
        "Gear & power management",
        "Gear Control remains model-specific and unverified for these diagnostic tools.");
    button(
        "View discovery notes",
        () ->
            dialog(
                "Gear Control",
                "Philips advertises power gear control for some models. Hardware support, accepted"
                    + " levels and API mapping must be verified per device. These diagnostic tools"
                    + " do not send gear commands or estimate live power from rated"
                    + " specifications."));
    card(
        "Telemetry & advanced settings",
        "Energy, compressor and sensor data appear only when supported reports are available.");
    button(
        "What is being investigated?",
        () ->
            dialog(
                "Discovery targets",
                "Live watts and kWh, compressor telemetry, outdoor temperature, humidity, airflow"
                    + " settings and display controls are investigation targets. Missing values"
                    + " stay unavailable. Maintenance or experimental settings are not enabled"
                    + " merely because a schema marks them writable."));
    card("Support tools", "Check state behavior or manage this screen's inspection session.");
    button("State reliability lab", this::lab);
    button("Inspection session settings", this::connection);
    button(
        "Cloud and local scheduling",
        () ->
            dialog(
                "Where schedules run",
                "Vendor cloud rules run in the vendor's environment. This diagnostic screen does"
                    + " not run a local automation engine or change cloud schedules."));
  }

  private interface Read {
    JSONObject run(QuecReadClient session) throws Exception;
  }

  private void cancelRead() {
    generation++;
    busy = false;
    if (activeRead != null) {
      activeRead.cancel(true);
      activeRead = null;
    }
    if (client != null) client.cancelRequests();
  }

  private void query(String label, Read read) {
    if (busy) {
      dialog("Read in progress", "Wait for the current request to finish.");
      return;
    }
    final QuecReadClient session = client;
    if (session == null) {
      connected();
      return;
    }
    busy = true;
    final int g = generation;
    status.setText("Reading cloud records…");
    activeRead =
        worker.submit(
            () -> {
              try {
                if (Thread.currentThread().isInterrupted()) return;
                JSONObject j = read.run(session);
                String result = j.toString(2);
                String captured =
                    new JSONObject()
                        .put(
                            "capturedAt",
                            new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
                                .format(new Date()))
                        .put("evidence", "cloud-response-not-device-confirmation")
                        .put("response", j)
                        .toString(2);
                runOnUiThread(
                    () -> {
                      if (g != generation || session != client || isFinishing() || isDestroyed())
                        return;
                      responses.put(label + "-" + System.currentTimeMillis(), captured);
                      busy = false;
                      activeRead = null;
                      status.setText("✓  Cloud response captured · live state unverified");
                      showResult(label, result);
                    });
              } catch (Exception e) {
                runOnUiThread(
                    () -> {
                      if (g != generation || session != client || isFinishing() || isDestroyed())
                        return;
                      busy = false;
                      activeRead = null;
                      status.setText("Cloud read unavailable · try again when connected");
                      dialog(
                          "Read unavailable",
                          e.getMessage() == null ? "Request failed" : e.getMessage());
                    });
              }
            });
  }

  private void showResult(String label, String value) {
    ScrollView s = new ScrollView(this);
    TextView t = text(value, 13);
    t.setTypeface(Typeface.MONOSPACE);
    t.setTextIsSelectable(true);
    s.setPadding(dp(16), 0, dp(16), 0);
    s.addView(t);
    AlertDialog result =
        new AlertDialog.Builder(this)
            .setTitle(resultTitle(label))
            .setView(s)
            .setPositiveButton("Close", null)
            .setNeutralButton("Export captures", (d, w) -> export())
            .create();
    result.show();
    styleDialog(result);
  }

  private void export() {
    if (responses.isEmpty()) {
      dialog(
          "Nothing captured",
          "Read rule lists and details first. Empty or failed reads are not backups.");
      return;
    }
    try {
      JSONObject j = new JSONObject();
      j.put("format", "coolhome-read-only-backup-v1");
      for (Map.Entry<String, String> e : responses.entrySet())
        j.put(e.getKey(), new JSONObject(e.getValue()));
      exportText = j.toString(2);
      Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
      i.setType("application/json");
      i.addCategory(Intent.CATEGORY_OPENABLE);
      i.putExtra(Intent.EXTRA_TITLE, "coolhome-backup-" + System.currentTimeMillis() + ".json");
      startActivityForResult(i, 41);
    } catch (Exception e) {
      dialog("Backup failed", e.getMessage());
    }
  }

  @Override
  protected void onActivityResult(int req, int result, Intent data) {
    super.onActivityResult(req, result, data);
    if (req == 41
        && result == RESULT_OK
        && data != null
        && data.getData() != null
        && exportText != null) {
      try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
        if (out == null) throw new IOException("No destination");
        out.write(exportText.getBytes("UTF-8"));
        dialog(
            "Backup saved",
            "Captured responses saved. This file can contain device identifiers and rule details;"
                + " keep it private.");
      } catch (Exception e) {
        dialog("Backup failed", e.getMessage());
      } finally {
        exportText = null;
      }
    }
  }

  private String resultTitle(String label) {
    if (label.startsWith("devices-page-"))
      return "Device discovery · page " + label.substring("devices-page-".length());
    if (label.startsWith("automations-page-"))
      return "Automations · page " + label.substring("automations-page-".length());
    if (label.startsWith("scenes-page-"))
      return "Scenes · page " + label.substring("scenes-page-".length());
    if (label.equals("product-schema")) return "Capability metadata";
    if (label.equals("device-metadata")) return "Device details";
    if (label.equals("automation-detail")) return "Automation configuration";
    if (label.equals("scene-detail")) return "Scene configuration";
    return "Captured cloud response";
  }

  private void styleDialog(AlertDialog dialog) {
    if (dialog.getWindow() != null) {
      dialog.getWindow().setBackgroundDrawable(shape(Color.WHITE, 0, 20));
      dialog.getWindow().setDimAmount(.24f);
    }
    for (int action :
        new int[] {
          AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL
        }) {
      Button button = dialog.getButton(action);
      if (button != null) {
        button.setTextColor(teal);
        button.setAllCaps(false);
        button.setTextSize(14);
      }
    }
  }

  private void dialog(String title, String message) {
    TextView content = text(message == null ? "Please try again." : message, 14);
    content.setTextColor(muted);
    content.setPadding(dp(24), dp(10), dp(24), dp(16));
    ScrollView scroll = new ScrollView(this);
    scroll.addView(content);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("OK", null)
            .create();
    dialog.show();
    styleDialog(dialog);
  }

  private void lab() {
    showBlank("State reliability lab");
    card(
        "Simulated device",
        "These controls exercise state handling with test data. They do not contact the cloud or an"
            + " air conditioner.");
    final long[] now = {1000};
    StateStore store = new StateStore(() -> now[0], 30000, 10000);
    Map<String, Capability> caps = new LinkedHashMap<>();
    caps.put("power", Capability.bool(true, "Test fixture only"));
    caps.put("room", Capability.number(false, -20, 60, null, "Test fixture only"));
    store.setCapabilities("simulation", caps);
    store.setCloud(StateStore.Cloud.CONNECTED);
    long session = store.beginSession("simulation");
    final long[] revision = {0};
    TextView view = text("", 15);
    view.setTypeface(Typeface.MONOSPACE);
    view.setTextColor(teal);
    view.setPadding(dp(14), dp(12), dp(14), dp(12));
    view.setBackground(shape(background, 0, 12));
    target().addView(view);
    Runnable refresh =
        () -> {
          StateStore.Snapshot s = store.snapshot("simulation");
          StringBuilder b =
              new StringBuilder("Cloud: " + s.cloud + "\nDevice: " + s.connectivity + "\n");
          for (Map.Entry<String, StateStore.Field> e : s.fields.entrySet()) {
            StateStore.Field f = e.getValue();
            b.append(e.getKey())
                .append(": ")
                .append(f.value == null ? "Unavailable" : f.value)
                .append(" · ")
                .append(f.freshness)
                .append("\n");
          }
          for (StateStore.Command c : s.commands)
            b.append("Power request: ")
                .append(c.desiredValue)
                .append(" · ")
                .append(c.status)
                .append("\n");
          view.setText(b.toString());
        };
    button(
        "Receive device: OFF, room 25°C",
        () -> {
          Map<String, Object> m = new HashMap<>();
          m.put("power", false);
          m.put("room", 25d);
          store.report(
              "simulation",
              session,
              ++revision[0],
              m,
              System.currentTimeMillis(),
              true,
              StateStore.Evidence.DEVICE_REPORTED);
          refresh.run();
        });
    button(
        "Submit ON without device feedback",
        () -> {
          try {
            StateStore.Command c = store.submit("simulation", "power", true);
            store.submitted(c.id);
            refresh.run();
          } catch (Exception e) {
            dialog("Cannot submit", e.getMessage());
          }
        });
    button(
        "Receive device confirmation: ON",
        () -> {
          store.report(
              "simulation",
              session,
              ++revision[0],
              Collections.<String, Object>singletonMap("power", true),
              System.currentTimeMillis(),
              true,
              StateStore.Evidence.DEVICE_REPORTED);
          refresh.run();
        });
    button(
        "Receive invalid room reading",
        () -> {
          store.report(
              "simulation",
              session,
              ++revision[0],
              Collections.<String, Object>singletonMap("room", Double.NaN),
              System.currentTimeMillis(),
              true,
              StateStore.Evidence.DEVICE_REPORTED);
          refresh.run();
        });
    button(
        "Advance clock 31 seconds",
        () -> {
          now[0] += 31000;
          store.tick();
          refresh.run();
        });
    button(
        "Cloud disconnected",
        () -> {
          store.setCloud(StateStore.Cloud.DISCONNECTED);
          refresh.run();
        });
    refresh.run();
  }

  @Override
  protected void onStop() {
    cancelRead();
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    cancelRead();
    worker.shutdownNow();
    if (client != null) client.close();
    client = null;
    responses.clear();
    exportText = null;
    super.onDestroy();
  }
}
