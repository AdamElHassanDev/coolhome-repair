package net.coolhome.companion;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.util.AtomicFile;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Restored family-scoped automation management. No writes occur during inspection or backup. */
public final class AutomationActivity extends Activity {
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private QuecReadClient reads;
  private QuecAutomationClient writes;
  private QuecSceneClient sceneWrites;
  private AutomationRepository repository;
  private LinearLayout content;
  private TextView status, sectionTitle;
  private Button automationTab, sceneTab;
  private boolean scenesSelected;
  private JSONObject backup;
  private Future<?> task;
  private int generation;
  private volatile boolean changing;
  private File lastBackup;
  private static final int EXPORT = 71;
  private final int blue = Color.rgb(33, 131, 124), ink = Color.rgb(23, 45, 43);

  private static String propertyLabel(JSONObject property) {
    if ("temp_unit".equals(property.optString("code"))) {
      String value = property.optString("value");
      return "0".equals(value)
          ? "Celsius (°C)"
          : "1".equals(value) ? "Fahrenheit (°F)" : "Unavailable";
    }
    return property.optString("subName", property.optString("value"));
  }

  private interface Job {
    void run() throws Exception;
  }

  private interface Binding {
    void apply() throws Exception;
  }

  private interface Success {
    void run() throws Exception;
  }

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    SessionHolder.init(this);
    String token = SessionHolder.getToken();
    if (token == null) {
      finish();
      return;
    }
    TokenSource tokens = SessionHolder.tokens(SessionHolder.activeId());
    reads = new QuecReadClient(tokens);
    writes = new QuecAutomationClient(tokens);
    sceneWrites = new QuecSceneClient(tokens);
    repository = new AutomationRepository(reads);
    scenesSelected = "scene".equals(getIntent().getStringExtra("section"));
    Ui.applyWindow(this);
    layout();
    refresh();
  }

  private int dp(int value) {
    return (int) (getResources().getDisplayMetrics().density * value);
  }

  private TextView text(String value, int size, boolean bold) {
    TextView t = Ui.text(this, value, size, bold);
    t.setPadding(0, dp(5), 0, dp(5));
    return t;
  }

  private void layout() {
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Ui.BG);
    root.setPadding(dp(20), 0, dp(20), 0);
    Ui.insets(root);
    LinearLayout head = Ui.row(this);
    head.setPadding(0, dp(12), 0, dp(14));
    head.addView(Ui.iconButton(this, "back", "Back to Scenes", this::finish));
    LinearLayout title = new LinearLayout(this);
    title.setOrientation(LinearLayout.VERTICAL);
    title.setPadding(dp(12), 0, dp(8), 0);
    TextView heading = text("Scenes & automations", 20, true);
    heading.setMaxLines(2);
    title.addView(heading);
    TextView subtitle = text("Comfort, on your schedule", 12, false);
    subtitle.setTextColor(Ui.MUTED);
    title.addView(subtitle);
    head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    head.addView(Ui.iconButton(this, "more", "Refresh and backup options", this::pageOptions));
    root.addView(head);

    LinearLayout segments = Ui.row(this);
    segments.setPadding(dp(4), dp(4), dp(4), dp(4));
    segments.setBackground(Ui.shape(this, 0xffe7eeec, 16));
    automationTab = button("Automations", () -> selectSection(false));
    sceneTab = button("Tap-to-run scenes", () -> selectSection(true));
    segments.addView(automationTab, new LinearLayout.LayoutParams(0, dp(48), 1));
    segments.addView(sceneTab, new LinearLayout.LayoutParams(0, dp(48), 1));
    root.addView(segments);
    Ui.gap(root, 14);

    LinearLayout note = Ui.row(this);
    note.setPadding(dp(12), dp(9), dp(12), dp(9));
    note.setBackground(Ui.shape(this, Ui.PALE, 14));
    note.addView(Ui.icon(this, "clock", 18, blue), new LinearLayout.LayoutParams(dp(18), dp(18)));
    TextView cloud = text("Runs in the cloud, even when your phone is closed.", 12, false);
    cloud.setTextColor(0xff4b706a);
    cloud.setPadding(dp(10), 0, 0, 0);
    note.addView(cloud, new LinearLayout.LayoutParams(0, -2, 1));
    root.addView(note);
    Ui.gap(root, 18);

    LinearLayout actions = Ui.row(this);
    sectionTitle = text("Your automations", 18, true);
    actions.addView(sectionTitle, new LinearLayout.LayoutParams(0, -2, 1));
    Button add =
        button(
            "+  Add",
            () -> {
              if (scenesSelected) chooseSceneFamily();
              else chooseTemplate();
            });
    Ui.styleButton(add, true);
    actions.addView(add, new LinearLayout.LayoutParams(dp(88), dp(48)));
    root.addView(actions);
    status = text("Loading your saved routines…", 12, false);
    status.setTextColor(Ui.MUTED);
    status.setPadding(0, dp(8), 0, dp(8));
    root.addView(status);

    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setClipToPadding(false);
    scroll.setPadding(0, 0, 0, dp(20));
    content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(content);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    setContentView(root);
    styleSegments();
  }

  private void pageOptions() {
    present(
        new AlertDialog.Builder(this)
            .setTitle("Cloud routines")
            .setItems(
                new String[] {"Refresh routines", "Export private backup", "Inspection details"},
                (d, which) -> {
                  if (changing) {
                    Toast.makeText(this, "A cloud change is being verified", Toast.LENGTH_SHORT)
                        .show();
                    return;
                  }
                  if (which == 0) refresh();
                  else if (which == 1) export();
                  else if (backup == null)
                    message("Loading routines", "Wait for inspection to finish, then try again.");
                  else raw("Inspection details", backup);
                })
            .setNegativeButton("Close", null)
            .create());
  }

  private void selectSection(boolean scenes) {
    scenesSelected = scenes;
    styleSegments();
    try {
      if (backup != null) show();
    } catch (Exception e) {
      error(e);
    }
  }

  private void styleSegments() {
    if (automationTab == null) return;
    Button[] tabs = {automationTab, sceneTab};
    for (int i = 0; i < tabs.length; i++) {
      boolean active = (i == 1) == scenesSelected;
      tabs[i].setTextSize(13);
      tabs[i].setPadding(dp(6), 0, dp(6), 0);
      tabs[i].setMinHeight(dp(48));
      tabs[i].setMinimumHeight(dp(48));
      tabs[i].setBackground(Ui.shape(this, active ? Color.WHITE : Color.TRANSPARENT, 12));
      tabs[i].setTextColor(active ? blue : Ui.MUTED);
      tabs[i].setSelected(active);
    }
    if (sectionTitle != null)
      sectionTitle.setText(scenesSelected ? "Your scenes" : "Your automations");
  }

  private Button button(String title, Runnable click) {
    Button button = Ui.button(this, title, false);
    button.setOnClickListener(
        v -> {
          if (changing) {
            Toast.makeText(this, "A cloud change is being verified", Toast.LENGTH_SHORT).show();
            return;
          }
          click.run();
        });
    return button;
  }

  private LinearLayout card() {
    LinearLayout card = Ui.card(this);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.setMargins(0, dp(6), 0, dp(8));
    content.addView(card, lp);
    return card;
  }

  private TextView chip(String label, boolean active) {
    TextView t = text(label, 11, true);
    t.setTextColor(active ? blue : Ui.MUTED);
    t.setBackground(Ui.shape(this, active ? Ui.PALE : Ui.BG, 9));
    t.setPadding(dp(9), dp(5), dp(9), dp(5));
    return t;
  }

  private void empty(String title, String description) {
    LinearLayout box = card();
    box.setGravity(Gravity.CENTER);
    box.setPadding(dp(24), dp(34), dp(24), dp(34));
    FrameLayout emblem = new FrameLayout(this);
    emblem.setBackground(Ui.shape(this, Ui.PALE, 22));
    emblem.addView(
        Ui.icon(this, scenesSelected ? "scene" : "clock", 28, blue),
        new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
    box.addView(emblem, new LinearLayout.LayoutParams(dp(64), dp(64)));
    Ui.gap(box, 16);
    TextView name = text(title, 18, true);
    name.setGravity(Gravity.CENTER);
    box.addView(name);
    TextView hint = text(description, 13, false);
    hint.setTextColor(Ui.MUTED);
    hint.setGravity(Gravity.CENTER);
    box.addView(hint);
  }

  private void chooseSceneFamily() {
    if (!ready()) return;
    try {
      JSONArray scopes = backup.getJSONArray("scopes");
      List<String> ids = new ArrayList<>(), names = new ArrayList<>();
      for (int i = 0; i < scopes.length(); i++) {
        JSONObject scope = scopes.getJSONObject(i);
        if (scope.isNull("fid")) continue;
        ids.add(scope.getString("fid"));
        JSONObject family = scope.optJSONObject("family");
        names.add(family == null ? "Home" : family.optString("familyName", "Home"));
      }
      if (ids.isEmpty()) {
        message("No home available", "Refresh to load your cloud homes first.");
        return;
      }
      if (ids.size() == 1) {
        chooseSceneTemplate(ids.get(0));
        return;
      }
      present(
          new AlertDialog.Builder(this)
              .setTitle("Choose a home")
              .setItems(names.toArray(new String[0]), (d, i) -> chooseSceneTemplate(ids.get(i)))
              .setNegativeButton("Cancel", null)
              .create());
    } catch (Exception e) {
      error(e);
    }
  }

  private void job(String title, Job work, Success done) {
    if (changing) return;
    cancelRead();
    int g = generation;
    status.setText(title);
    task =
        worker.submit(
            () -> {
              try {
                work.run();
                runOnUiThread(
                    () -> {
                      if (g != generation || isDestroyed()) return;
                      try {
                        done.run();
                      } catch (Exception e) {
                        error(e);
                      }
                    });
              } catch (Exception e) {
                runOnUiThread(
                    () -> {
                      if (g == generation && !isDestroyed()) error(e);
                    });
              }
            });
  }

  private void refresh() {
    job(
        "Backing up cloud configuration…",
        () -> {
          JSONObject fresh = repository.backupAll();
          File saved = save("inspection", fresh);
          backup = fresh;
          lastBackup = saved;
        },
        this::show);
  }

  private void show() throws Exception {
    content.removeAllViews();
    styleSegments();
    if (backup == null) return;
    boolean complete = backup.optBoolean("complete");
    long inspectedAt = backup.optLong("finishedAtEpochMs", 0);
    status.setText(
        complete
            ? inspectedAt > 0
                ? "Backed up · updated "
                    + new java.text.SimpleDateFormat("HH:mm", Locale.getDefault())
                        .format(new Date(inspectedAt))
                : "Cloud configuration backed up"
            : "Some routines are unavailable · refresh before making changes");
    status.setTextColor(complete ? Ui.MUTED : 0xff9a672b);
    JSONArray scopes = backup.optJSONArray("scopes");
    if (scopes == null || scopes.length() == 0) {
      empty(
          "Your routines belong here",
          "No cloud home was returned. Refresh from the menu to try again.");
      return;
    }
    int shown = 0;
    for (int s = 0; s < scopes.length(); s++) {
      JSONObject scope = scopes.getJSONObject(s);
      String fid = scope.isNull("fid") ? null : scope.getString("fid");
      JSONObject family = scope.optJSONObject("family");
      JSONObject group = scope.getJSONObject(scenesSelected ? "scenes" : "automations");
      JSONArray details = group.optJSONArray("details");
      if (scopes.length() > 1) {
        TextView home =
            text(family == null ? "Home" : family.optString("familyName", "Home"), 13, true);
        home.setTextColor(Ui.MUTED);
        home.setPadding(dp(2), dp(14), 0, dp(8));
        content.addView(home);
      }
      if (details == null || details.length() == 0) {
        if (scopes.length() > 1) {
          LinearLayout homeEmpty = card();
          TextView hint =
              text(
                  group.optBoolean("complete")
                      ? scenesSelected ? "No scenes in this home" : "No automations in this home"
                      : "Routines could not be loaded for this home. Refresh to try again.",
                  13,
                  false);
          hint.setTextColor(Ui.MUTED);
          homeEmpty.addView(hint);
          shown++;
        }
        continue;
      }
      for (int i = 0; i < details.length(); i++) {
        JSONObject entry = details.getJSONObject(i);
        if (scenesSelected) sceneCard(fid, entry);
        else automationCard(fid, entry);
        shown++;
      }
    }
    if (shown == 0)
      empty(
          !complete
              ? "Routines couldn't be loaded"
              : scenesSelected ? "No scenes yet" : "No automations yet",
          !complete
              ? "Refresh to try again. Your existing cloud routines have not been changed."
              : scenesSelected
                  ? "Bring your favourite AC settings together in a tap-to-run scene."
                  : "Set a schedule and let your home take care of the rest.");
  }

  private void automationCard(String fid, JSONObject entry) {
    JSONObject summary = entry.optJSONObject("summary");
    JSONObject response = entry.optJSONObject("response");
    JSONObject detail = response == null ? null : response.optJSONObject("data");
    String title = summary == null ? "Automation" : summary.optString("name", "Automation");
    boolean enabled = summary != null && summary.optBoolean("status");
    LinearLayout card = card(), top = Ui.row(this);
    FrameLayout icon = new FrameLayout(this);
    icon.setBackground(Ui.shape(this, Ui.PALE, 13));
    icon.addView(
        Ui.icon(this, "clock", 22, blue),
        new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
    top.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
    LinearLayout heading = new LinearLayout(this);
    heading.setOrientation(LinearLayout.VERTICAL);
    heading.setPadding(dp(12), 0, dp(8), 0);
    TextView name = text(title, 16, true);
    name.setMaxLines(2);
    heading.addView(name);
    heading.addView(
        chip(!knownStatus(summary) ? "Unavailable" : enabled ? "Enabled" : "Disabled", enabled),
        new LinearLayout.LayoutParams(-2, -2));
    top.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
    View more =
        Ui.iconButton(
            this,
            "more",
            "Options for " + title,
            () -> automationOptions(fid, entry, detail, enabled));
    more.setBackgroundColor(Color.TRANSPARENT);
    top.addView(more);
    card.addView(top);
    TextView summaryText =
        text(
            detail == null
                ? "Details could not be loaded. Refresh to try again."
                : describe(detail),
            13,
            false);
    summaryText.setTextColor(Ui.MUTED);
    summaryText.setPadding(0, dp(14), 0, dp(4));
    summaryText.setMaxLines(4);
    summaryText.setEllipsize(android.text.TextUtils.TruncateAt.END);
    card.addView(summaryText);
    if (detail != null) card.setOnClickListener(v -> routineDetails(title, detail, false));
  }

  private boolean knownStatus(JSONObject summary) {
    if (summary == null || summary.isNull("status")) return false;
    Object value = summary.opt("status");
    return value instanceof Boolean
        || "true".equalsIgnoreCase(String.valueOf(value))
        || "false".equalsIgnoreCase(String.valueOf(value));
  }

  private void automationOptions(String fid, JSONObject entry, JSONObject detail, boolean enabled) {
    if (detail == null) {
      message("Routine unavailable", "Refresh to load this routine before making changes.");
      return;
    }
    String[] actions = {
      "View details",
      "Edit automation",
      !knownStatus(entry.optJSONObject("summary"))
          ? "Status unavailable"
          : enabled ? "Disable automation" : "Enable automation",
      "Delete automation",
      "Advanced configuration"
    };
    present(
        new AlertDialog.Builder(this)
            .setTitle(
                entry.optJSONObject("summary") == null
                    ? "Automation"
                    : entry.optJSONObject("summary").optString("name", "Automation"))
            .setItems(
                actions,
                (d, which) -> {
                  if (changing) return;
                  if (which == 0) routineDetails("Automation details", detail, false);
                  else if (which == 1) edit(fid, entry, false);
                  else if (which == 2) {
                    if (knownStatus(entry.optJSONObject("summary")))
                      confirm(fid, entry, null, enabled ? "disable" : "enable");
                    else
                      message(
                          "Status unavailable",
                          "Refresh to confirm this automation's status before enabling or disabling"
                              + " it.");
                  } else if (which == 3) confirm(fid, entry, null, "delete");
                  else raw("Advanced automation configuration", detail);
                })
            .setNegativeButton("Close", null)
            .create());
  }

  private void sceneCard(String fid, JSONObject entry) {
    JSONObject response = entry.optJSONObject("response");
    JSONObject data = response == null ? null : response.optJSONObject("data");
    JSONObject info = data == null ? null : data.optJSONObject("sceneInfo");
    String title = info == null ? "Cloud scene" : info.optString("name", "Cloud scene");
    LinearLayout card = card(), top = Ui.row(this);
    FrameLayout icon = new FrameLayout(this);
    icon.setBackground(Ui.shape(this, Ui.PALE, 13));
    icon.addView(
        Ui.icon(this, "scene", 22, blue),
        new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
    top.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
    LinearLayout heading = new LinearLayout(this);
    heading.setOrientation(LinearLayout.VERTICAL);
    heading.setPadding(dp(12), 0, dp(8), 0);
    TextView name = text(title, 16, true);
    name.setMaxLines(2);
    heading.addView(name);
    heading.addView(chip("Tap-to-run", false), new LinearLayout.LayoutParams(-2, -2));
    top.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
    View more =
        Ui.iconButton(this, "more", "Options for " + title, () -> sceneOptions(fid, entry, data));
    more.setBackgroundColor(Color.TRANSPARENT);
    top.addView(more);
    card.addView(top);
    TextView description =
        text(
            data == null
                ? "Details could not be loaded. Refresh to try again."
                : sceneDescription(data),
            13,
            false);
    description.setTextColor(Ui.MUTED);
    description.setPadding(0, dp(14), 0, dp(10));
    description.setMaxLines(3);
    description.setEllipsize(android.text.TextUtils.TruncateAt.END);
    card.addView(description);
    if (data != null) {
      Button run = button("Run scene", () -> confirmSceneRun(fid, entry));
      Ui.styleButton(run, true);
      card.addView(run, new LinearLayout.LayoutParams(-1, dp(46)));
      card.setOnClickListener(v -> routineDetails(title, data, true));
    }
  }

  private void sceneOptions(String fid, JSONObject entry, JSONObject data) {
    if (data == null) {
      message("Scene unavailable", "Refresh to load this scene before making changes.");
      return;
    }
    present(
        new AlertDialog.Builder(this)
            .setTitle("Scene options")
            .setItems(
                new String[] {
                  "View details", "Edit scene", "Delete scene", "Advanced configuration"
                },
                (d, which) -> {
                  if (changing) return;
                  if (which == 0) routineDetails("Scene details", data, true);
                  else if (which == 1) loadSceneEditor(fid, entry, false);
                  else if (which == 2) confirmScene(fid, entry, null, "delete");
                  else raw("Advanced scene configuration", data);
                })
            .setNegativeButton("Close", null)
            .create());
  }

  private void routineDetails(String title, JSONObject detail, boolean scene) {
    LinearLayout body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(dp(24), dp(4), dp(24), dp(16));
    TextView label = text(scene ? "DEVICE ACTIONS" : "TRIGGERS & ACTIONS", 11, true);
    label.setTextColor(blue);
    body.addView(label);
    TextView description = text(scene ? sceneDescription(detail) : describe(detail), 15, false);
    description.setLineSpacing(dp(6), 1f);
    body.addView(description);
    Ui.gap(body, 12);
    TextView hint =
        text(
            scene
                ? "Running this scene asks the cloud to apply these actions. Device feedback"
                    + " confirms what takes effect."
                : "This routine runs in the vendor cloud. Your phone does not need to remain open.",
            12,
            false);
    hint.setTextColor(Ui.MUTED);
    body.addView(hint);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(body);
    present(
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("Done", null)
            .create());
  }

  private String describe(JSONObject rule) {
    StringBuilder description = new StringBuilder();
    JSONArray conditions = rule.optJSONArray("conditions");
    if (conditions != null)
      for (int i = 0; i < conditions.length(); i++) {
        JSONObject c = conditions.optJSONObject(i),
            timer = c == null ? null : c.optJSONObject("timer");
        if (timer != null)
          description
              .append(timer.optString("time"))
              .append(" · ")
              .append(dayLabel(timer.optString("dayOfWeek")))
              .append(" · UTC")
              .append(timer.optString("timeZone"))
              .append('\n');
        else description.append("Device or compound trigger\n");
      }
    JSONArray actions = rule.optJSONArray("actions");
    if (actions != null)
      for (int i = 0; i < actions.length(); i++) {
        JSONObject a = actions.optJSONObject(i);
        if (a == null) continue;
        description.append(a.optString("name", "Action")).append(": ");
        JSONArray properties = a.optJSONArray("property");
        if (properties != null)
          for (int p = 0; p < properties.length(); p++) {
            JSONObject value = properties.optJSONObject(p);
            if (value != null)
              description
                  .append(value.optString("name", value.optString("code")))
                  .append(" ")
                  .append(propertyLabel(value))
                  .append(" · ");
          }
        else description.append(a.optInt("type") == 1 ? "Delay" : "Scene or other action");
        description.append('\n');
      }
    return description.toString().trim();
  }

  private String dayLabel(String days) {
    if (days.isEmpty()) return "Once";
    if (days.equals("1,2,3,4,5,6,7")) return "Every day";
    String[] names = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    StringBuilder label = new StringBuilder();
    for (String day : days.split(",")) {
      try {
        int index = Integer.parseInt(day) - 1;
        if (index >= 0 && index < 7) {
          if (label.length() > 0) label.append(", ");
          label.append(names[index]);
        }
      } catch (NumberFormatException ignored) {
        return days;
      }
    }
    return label.toString();
  }

  private void chooseTemplate() {
    if (!ready()) return;
    try {
      List<JSONObject> entries = new ArrayList<>();
      List<String> families = new ArrayList<>();
      List<String> names = new ArrayList<>();
      JSONArray scopes = backup.getJSONArray("scopes");
      for (int s = 0; s < scopes.length(); s++) {
        JSONObject scope = scopes.getJSONObject(s);
        if (scope.isNull("fid")) continue;
        JSONArray rows = scope.getJSONObject("automations").getJSONArray("details");
        for (int i = 0; i < rows.length(); i++) {
          JSONObject row = rows.getJSONObject(i);
          if (row.optBoolean("complete")) {
            entries.add(row);
            families.add(scope.getString("fid"));
            names.add(row.getJSONObject("summary").optString("name", "Automation"));
          }
        }
      }
      if (entries.isEmpty()) {
        message(
            "No action template",
            "Creating a rule requires a verified action template. No existing complete rule is"
                + " available in this account.");
        return;
      }
      present(
          new AlertDialog.Builder(this)
              .setTitle("Start from existing settings")
              .setItems(
                  names.toArray(new String[0]),
                  (d, i) -> edit(families.get(i), entries.get(i), true))
              .setNegativeButton("Cancel", null)
              .create());
    } catch (Exception e) {
      error(e);
    }
  }

  private boolean ready() {
    if (backup == null || !backup.optBoolean("complete")) {
      message(
          "Refresh required", "A complete configuration backup is required before a cloud change.");
      return false;
    }
    return true;
  }

  private void edit(String fid, JSONObject entry, boolean creating) {
    if (!ready()) return;
    final Map<String, JSONObject> schemas = new HashMap<>();
    job(
        "Loading verified action capabilities…",
        () -> {
          JSONObject detail = entry.getJSONObject("response").getJSONObject("data");
          JSONArray actions = detail.getJSONArray("actions");
          for (int i = 0; i < actions.length(); i++) {
            String pk = actions.getJSONObject(i).optString("productKey");
            if (!pk.isEmpty() && !schemas.containsKey(pk))
              schemas.put(pk, reads.tsl(pk).getJSONObject("data"));
          }
        },
        () -> editor(fid, entry, creating, schemas));
  }

  private EditText field(LinearLayout parent, String label, String value) {
    parent.addView(text(label, 13, true));
    EditText input = new EditText(this);
    input.setSingleLine(true);
    input.setText(value);
    Ui.input(input);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.setMargins(0, dp(4), 0, dp(14));
    parent.addView(input, params);
    return input;
  }

  private void editor(
      String fid, JSONObject entry, boolean creating, Map<String, JSONObject> schemas)
      throws Exception {
    JSONObject draft =
        new JSONObject(entry.getJSONObject("response").getJSONObject("data").toString());
    if (creating) {
      draft.remove("automationId");
      String copyName = draft.optString("name") + " copy";
      draft.put("name", copyName.length() > 30 ? copyName.substring(0, 30) : copyName);
      JSONArray actions = draft.getJSONArray("actions");
      for (int i = 0; i < actions.length(); i++) actions.getJSONObject(i).remove("id");
      JSONArray sourceConditions = draft.getJSONArray("conditions");
      for (int i = 0; i < sourceConditions.length(); i++)
        sourceConditions.getJSONObject(i).remove("id");
    }
    LinearLayout form = new LinearLayout(this);
    form.setOrientation(LinearLayout.VERTICAL);
    form.setPadding(dp(24), dp(8), dp(24), dp(20));
    List<Binding> bindings = new ArrayList<>();
    EditText name = field(form, "Name (up to 30 characters)", draft.optString("name"));
    name.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(30)});
    bindings.add(
        () -> {
          String n = name.getText().toString().trim();
          if (n.isEmpty() || n.length() > 30)
            throw new IllegalArgumentException("Enter a name of 1–30 characters");
          draft.put("name", n);
        });
    form.addView(
        text(
            "All existing triggers, conditions and actions are retained. Review the complete rule"
                + " before saving.",
            13,
            false));
    JSONArray conditions = draft.getJSONArray("conditions");
    for (int i = 0; i < conditions.length(); i++) {
      JSONObject condition = conditions.getJSONObject(i);
      JSONObject timer = condition.optJSONObject("timer");
      if (timer == null) {
        form.addView(
            text("Trigger " + (i + 1) + ": device / compound condition retained", 14, true));
        continue;
      }
      form.addView(text("Schedule " + (i + 1), 18, true));
      EditText time = field(form, "Time (24-hour HH:mm)", timer.optString("time"));
      form.addView(text("Repeat days · leave all off for once", 13, true));
      LinearLayout daysRow = new LinearLayout(this);
      CheckBox[] days = new CheckBox[7];
      String[] dayNames = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
      Set<String> selected = new HashSet<>(Arrays.asList(timer.optString("dayOfWeek").split(",")));
      for (int k = 0; k < 7; k++) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.addView(text(dayNames[k], 11, false));
        days[k] = new CheckBox(this);
        days[k].setButtonTintList(android.content.res.ColorStateList.valueOf(blue));
        days[k].setContentDescription(dayNames[k]);
        days[k].setChecked(selected.contains(Integer.toString(k + 1)));
        cell.addView(days[k]);
        daysRow.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
      }
      form.addView(daysRow);
      EditText zone =
          field(
              form,
              "UTC offset (fixed; review daylight saving changes)",
              timer.optString("timeZone"));
      bindings.add(
          () -> {
            StringBuilder selectedDays = new StringBuilder();
            for (int k = 0; k < 7; k++)
              if (days[k].isChecked()) {
                if (selectedDays.length() > 0) selectedDays.append(',');
                selectedDays.append(k + 1);
              }
            String t = time.getText().toString(),
                d = selectedDays.toString(),
                z = zone.getText().toString();
            if (!t.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
              throw new IllegalArgumentException("Time must be HH:mm");
            if (!d.isEmpty()
                && (!d.matches("[1-7](,[1-7])*")
                    || new HashSet<>(Arrays.asList(d.split(","))).size() != d.split(",").length))
              throw new IllegalArgumentException("Select unique weekday numbers 1–7");
            java.time.ZoneOffset.of(z);
            timer
                .put("time", t)
                .put("dayOfWeek", d)
                .put("timeZone", z)
                .put("type", d.isEmpty() ? 0 : (d.equals("1,2,3,4,5,6,7") ? 1 : 2));
          });
    }
    JSONArray actions = draft.getJSONArray("actions");
    for (int i = 0; i < actions.length(); i++) {
      JSONObject action = actions.getJSONObject(i);
      form.addView(text(action.optString("name", "Action " + (i + 1)), 18, true));
      JSONArray properties = action.optJSONArray("property");
      if (properties == null) {
        form.addView(text("Delay or scene action retained", 14, false));
        continue;
      }
      JSONObject schema = schemas.get(action.optString("productKey"));
      for (int p = 0; p < properties.length(); p++) {
        JSONObject property = properties.getJSONObject(p);
        JSONObject spec = findProperty(schema, property.optString("code"));
        if (spec == null
            || !"RW".equals(spec.optString("subType"))
            || !AutomationActionPolicy.stable(property.optString("code"))) {
          form.addView(
              text(
                  property.optString("name") + ": " + property.optString("value") + " (retained)",
                  14,
                  false));
          continue;
        }
        JSONArray options = spec.optJSONArray("specs");
        if (options != null) {
          List<String> labels = new ArrayList<>(), values = new ArrayList<>();
          for (int k = 0; k < options.length(); k++) {
            JSONObject option = options.getJSONObject(k);
            labels.add(option.optString("name"));
            values.add(option.optString("value"));
          }
          if (!values.contains(property.optString("value"))) {
            form.addView(text(property.optString("name") + ": unknown value retained", 14, false));
            continue;
          }
          form.addView(text(property.optString("name"), 13, true));
          Spinner choice = new Spinner(this);
          choice.setMinimumHeight(dp(52));
          choice.setPadding(dp(12), dp(6), dp(12), dp(6));
          choice.setBackground(Ui.outline(this, Ui.BG, Ui.LINE, 12));
          choice.setAdapter(
              new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
          choice.setSelection(values.indexOf(property.optString("value")));
          form.addView(choice);
          bindings.add(
              () -> {
                int k = choice.getSelectedItemPosition();
                property.put("value", values.get(k)).put("subName", labels.get(k));
              });
        } else if (spec.optJSONObject("specs") != null) {
          EditText number = field(form, property.optString("name"), property.optString("value"));
          bindings.add(
              () -> {
                String v = number.getText().toString().trim();
                validValue(spec, v);
                if ("temp_set".equals(property.optString("code"))) {
                  boolean f = temperatureUnit(action).equals("1");
                  double n = Double.parseDouble(v);
                  if (n < (f ? 61 : 16) || n > (f ? 88 : 31))
                    throw new IllegalArgumentException(
                        "Target temperature is outside the panel's supported range");
                }
                property.put("value", v).put("subName", v + " " + property.optString("unit", ""));
              });
        } else
          form.addView(
              text(
                  property.optString("name") + ": " + property.optString("value") + " (retained)",
                  14,
                  false));
      }
    }
    ScrollView scroll = new ScrollView(this);
    scroll.addView(form);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(creating ? "New cloud automation" : "Edit cloud automation")
            .setView(scroll)
            .setPositiveButton("Review change", null)
            .setNeutralButton("Advanced JSON", null)
            .setNegativeButton("Cancel", null)
            .create();
    dialog.setOnShowListener(
        v -> {
          dialog
              .getButton(-1)
              .setOnClickListener(
                  b -> {
                    try {
                      for (Binding binding : bindings) binding.apply();
                      validateDraft(
                          draft,
                          schemas,
                          entry.getJSONObject("response").getJSONObject("data"),
                          creating);
                      dialog.dismiss();
                      confirm(fid, entry, draft, creating ? "create" : "edit");
                    } catch (Exception e) {
                      message("Check settings", e.getMessage());
                    }
                  });
          dialog
              .getButton(-3)
              .setOnClickListener(
                  b -> {
                    try {
                      for (Binding binding : bindings) binding.apply();
                      dialog.dismiss();
                      advanced(fid, entry, draft, creating, schemas);
                    } catch (Exception e) {
                      message("Check settings", e.getMessage());
                    }
                  });
        });
    present(dialog);
  }

  private String sceneDescription(JSONObject scene) {
    JSONObject info = scene.optJSONObject("sceneInfo");
    JSONArray devices = info == null ? null : info.optJSONArray("metaDataList");
    if (devices == null) return "Scene details unavailable";
    StringBuilder description = new StringBuilder();
    for (int i = 0; i < devices.length(); i++) {
      JSONObject device = devices.optJSONObject(i);
      if (device == null) continue;
      description.append(device.optString("deviceName", "Device")).append(": ");
      JSONArray properties = device.optJSONArray("actionList");
      if (properties != null)
        for (int k = 0; k < properties.length(); k++) {
          JSONObject property = properties.optJSONObject(k);
          if (property != null)
            description
                .append(property.optString("name", property.optString("code")))
                .append(" ")
                .append(propertyLabel(property))
                .append(" · ");
        }
      description.append('\n');
    }
    return description.toString().trim();
  }

  private void chooseSceneTemplate(String fid) {
    if (!ready()) return;
    try {
      List<JSONObject> templates = new ArrayList<>();
      List<String> names = new ArrayList<>();
      JSONArray scopes = backup.getJSONArray("scopes");
      for (int i = 0; i < scopes.length(); i++) {
        JSONObject scope = scopes.getJSONObject(i);
        if (fid == null || !fid.equals(scope.optString("fid"))) continue;
        JSONArray entries = scope.getJSONObject("automations").getJSONArray("details");
        for (int k = 0; k < entries.length(); k++) {
          JSONObject entry = entries.getJSONObject(k);
          if (entry.optBoolean("complete")) {
            templates.add(entry);
            names.add(entry.getJSONObject("summary").optString("name", "Automation"));
          }
        }
      }
      if (templates.isEmpty()) {
        message(
            "Action template required",
            "Creating a scene requires an existing verified automation's device actions. No"
                + " template is available in this home.");
        return;
      }
      present(
          new AlertDialog.Builder(this)
              .setTitle("Copy device actions to a scene")
              .setMessage(
                  "Schedules and triggers are not copied. No device command is sent when the scene"
                      + " is saved.")
              .setItems(
                  names.toArray(new String[0]),
                  (d, i) -> loadSceneEditor(fid, templates.get(i), true))
              .setNegativeButton("Cancel", null)
              .create());
    } catch (Exception e) {
      error(e);
    }
  }

  private void loadSceneEditor(String fid, JSONObject entry, boolean creating) {
    if (!ready()) return;
    Map<String, JSONObject> schemas = new HashMap<>();
    JSONObject[] draft = new JSONObject[1];
    job(
        "Loading scene action capabilities…",
        () -> {
          JSONObject original = entry.getJSONObject("response").getJSONObject("data");
          JSONArray devices =
              creating
                  ? original.getJSONArray("actions")
                  : original.getJSONObject("sceneInfo").getJSONArray("metaDataList");
          for (int i = 0; i < devices.length(); i++) {
            JSONObject device = devices.getJSONObject(i);
            String pk = device.optString("productKey");
            if (!pk.isEmpty() && !schemas.containsKey(pk))
              schemas.put(pk, reads.tsl(pk).getJSONObject("data"));
          }
          draft[0] =
              creating
                  ? SceneDraft.fromAutomation(original, schemas)
                  : new JSONObject(original.toString());
        },
        () -> sceneEditor(fid, entry, draft[0], creating, schemas));
  }

  private void sceneEditor(
      String fid,
      JSONObject baseline,
      JSONObject draft,
      boolean creating,
      Map<String, JSONObject> schemas)
      throws Exception {
    JSONObject info = draft.getJSONObject("sceneInfo");
    LinearLayout form = new LinearLayout(this);
    form.setOrientation(LinearLayout.VERTICAL);
    form.setPadding(dp(24), dp(8), dp(24), dp(20));
    List<Binding> bindings = new ArrayList<>();
    EditText name = field(form, "Scene name (up to 20 characters)", info.optString("name"));
    name.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(20)});
    bindings.add(() -> info.put("name", name.getText().toString().trim()));
    CheckBox favourite = new CheckBox(this);
    favourite.setText("Show as a favourite scene");
    favourite.setTextColor(ink);
    favourite.setTextSize(14);
    favourite.setButtonTintList(android.content.res.ColorStateList.valueOf(blue));
    favourite.setPadding(0, dp(8), 0, dp(12));
    favourite.setChecked(draft.optBoolean("isCommon"));
    form.addView(favourite);
    bindings.add(() -> draft.put("isCommon", favourite.isChecked()));
    form.addView(
        text(
            "A scene stores device actions. Saving it does not execute them. Existing automations"
                + " may reference a scene, so changes can affect their future actions.",
            13,
            false));
    JSONArray devices = info.getJSONArray("metaDataList");
    for (int i = 0; i < devices.length(); i++) {
      JSONObject device = devices.getJSONObject(i);
      form.addView(text(device.optString("deviceName", "Device"), 18, true));
      JSONArray properties = device.getJSONArray("actionList");
      JSONObject schema = schemas.get(device.optString("productKey"));
      for (int k = 0; k < properties.length(); k++) {
        JSONObject property = properties.getJSONObject(k);
        JSONObject definition = SceneDraft.property(schema, property.optString("code"));
        if (definition == null
            || !"RW".equals(definition.optString("subType"))
            || !AutomationActionPolicy.stable(property.optString("code"))) {
          form.addView(
              text(
                  property.optString("name")
                      + ": "
                      + property.optString("value")
                      + " (unverified; retained)",
                  14,
                  false));
          continue;
        }
        JSONArray options = definition.optJSONArray("specs");
        if (options != null) {
          List<String> labels = new ArrayList<>(), values = new ArrayList<>();
          for (int p = 0; p < options.length(); p++) {
            JSONObject option = options.getJSONObject(p);
            labels.add(option.optString("name"));
            values.add(option.optString("value"));
          }
          String value = String.valueOf(property.opt("value"));
          if (!values.contains(value))
            throw new IllegalArgumentException("Scene contains an unsupported property value");
          form.addView(text(property.optString("name"), 13, true));
          Spinner choice = new Spinner(this);
          choice.setMinimumHeight(dp(52));
          choice.setPadding(dp(12), dp(6), dp(12), dp(6));
          choice.setBackground(Ui.outline(this, Ui.BG, Ui.LINE, 12));
          choice.setAdapter(
              new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
          choice.setSelection(values.indexOf(value));
          form.addView(choice);
          bindings.add(
              () -> {
                int index = choice.getSelectedItemPosition();
                property
                    .put("value", SceneDraft.typedValue(definition, values.get(index)))
                    .put("subName", labels.get(index));
              });
        } else if (definition.optJSONObject("specs") != null) {
          EditText number =
              field(form, property.optString("name"), String.valueOf(property.opt("value")));
          bindings.add(
              () ->
                  property
                      .put(
                          "value",
                          SceneDraft.typedValue(definition, number.getText().toString().trim()))
                      .put("subName", number.getText().toString().trim()));
        } else form.addView(text("This property's value editor is unavailable", 13, false));
      }
    }
    ScrollView scroll = new ScrollView(this);
    scroll.addView(form);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(creating ? "New cloud scene" : "Edit cloud scene")
            .setView(scroll)
            .setPositiveButton("Review scene", null)
            .setNegativeButton("Cancel", null)
            .create();
    dialog.setOnShowListener(
        v ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    b -> {
                      try {
                        for (Binding binding : bindings) binding.apply();
                        SceneDraft.validate(
                            draft,
                            schemas,
                            creating
                                ? null
                                : baseline.getJSONObject("response").getJSONObject("data"));
                        dialog.dismiss();
                        confirmScene(fid, baseline, draft, creating ? "create" : "edit");
                      } catch (Exception e) {
                        message("Check scene settings", e.getMessage());
                      }
                    }));
    present(dialog);
  }

  private void confirmScene(String fid, JSONObject baseline, JSONObject draft, String operation) {
    if (!ready()) return;
    if (fid == null) {
      message("Family required", "Scene management requires a family context.");
      return;
    }
    String name =
        draft == null
            ? baseline.optString("id")
            : draft.optJSONObject("sceneInfo").optString("name");
    String detail =
        draft == null
            ? "Delete this cloud scene permanently? Automations referencing it may stop working."
            : sceneDescription(draft)
                + "\n\n"
                + "Saving this scene does not execute it. Existing automations that reference an"
                + " edited scene may use the new actions.";
    present(
        new AlertDialog.Builder(this)
            .setTitle(
                operation.substring(0, 1).toUpperCase(Locale.ROOT)
                    + operation.substring(1)
                    + " scene "
                    + name
                    + "?")
            .setMessage(
                detail
                    + "\n\n"
                    + "A fresh complete private backup is required before sending. This request is"
                    + " sent once and verified by reading the cloud configuration.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton(
                "Confirm " + operation, (d, w) -> performScene(fid, baseline, draft, operation))
            .create());
  }

  private void confirmSceneRun(String fid, JSONObject baseline) {
    if (!ready()) return;
    if (fid == null) {
      message("Family required", "Scene execution requires a family context.");
      return;
    }
    try {
      JSONObject scene = baseline.getJSONObject("response").getJSONObject("data");
      String name = scene.getJSONObject("sceneInfo").optString("name", "Scene");
      present(
          new AlertDialog.Builder(this)
              .setTitle("Run " + name + " now?")
              .setMessage(
                  "This sends every action below to your air conditioner now. It can change power,"
                      + " operating mode and other settings.\n\n"
                      + sceneDescription(scene)
                      + "\n\n"
                      + "A cloud acknowledgement does not confirm that the AC applied these"
                      + " settings. Check its reported state afterward. No automatic retry is"
                      + " sent.")
              .setNegativeButton("Cancel", null)
              .setPositiveButton("Confirm run now", (d, w) -> runScene(fid, baseline))
              .create());
    } catch (Exception e) {
      error(e);
    }
  }

  private void runScene(String fid, JSONObject baseline) {
    if (changing) return;
    cancelRead();
    changing = true;
    int g = generation;
    status.setText("Requesting scene execution…");
    task =
        worker.submit(
            () -> {
              try {
                if (!SessionHolder.hasSession()) throw new IOException("Session expired");
                JSONObject before = repository.backupAll();
                if (!before.optBoolean("complete"))
                  throw new IOException("Fresh backup is incomplete; no execution request sent");
                String id = baseline.getString("id");
                JSONObject current = findScene(before, fid, id);
                if (current == null
                    || !sceneFingerprint(current).equals(sceneFingerprint(baseline)))
                  throw new IOException(
                      "Scene changed; refresh and review all actions again. No execution"
                          + " requested.");
                JSONObject activeScene = current.getJSONObject("response").getJSONObject("data");
                Map<String, JSONObject> safeSchemas = new HashMap<>();
                JSONArray sceneDevices =
                    activeScene.getJSONObject("sceneInfo").getJSONArray("metaDataList");
                for (int k = 0; k < sceneDevices.length(); k++) {
                  String pk = sceneDevices.getJSONObject(k).getString("productKey");
                  if (!safeSchemas.containsKey(pk))
                    safeSchemas.put(pk, reads.tsl(pk).getJSONObject("data"));
                }
                SceneDraft.validate(activeScene, safeSchemas);
                save("before-scene-run", before);
                if (Thread.currentThread().isInterrupted())
                  throw new IOException("Cancelled before submission");
                JSONObject receipt = sceneWrites.execute(fid, id);
                save("receipt-scene-run", receipt);
                JSONObject result = receipt.optJSONObject("data");
                int failures = result == null ? -1 : result.optInt("failCount", -1);
                String detail =
                    failures > 0
                        ? "The cloud reports "
                            + failures
                            + " failed actions. Inspect the AC's reported state; some actions may"
                            + " have applied."
                        : "The cloud accepted the execution request. This is not device"
                            + " confirmation. Open the AC panel and check its reported state. Do"
                            + " not assume the scene ran successfully.";
                runOnUiThread(
                    () -> {
                      changing = false;
                      if (g == generation && !isDestroyed()) {
                        status.setText("Execution requested; verify AC reported state");
                        message("Execution requested; verify AC reported state", detail);
                      }
                    });
              } catch (Exception e) {
                runOnUiThread(
                    () -> {
                      changing = false;
                      if (g == generation && !isDestroyed()) {
                        status.setText("Execution outcome unknown · no automatic retry");
                        message(
                            "Scene execution not confirmed",
                            (e.getMessage() == null ? "Request failed" : e.getMessage())
                                + "\n"
                                + "Some actions may already have applied. Check the AC before"
                                + " retrying.");
                      }
                    });
              }
            });
  }

  private JSONObject findScene(JSONObject snapshot, String fid, String id) throws Exception {
    JSONArray scopes = snapshot.getJSONArray("scopes");
    for (int i = 0; i < scopes.length(); i++) {
      JSONObject scope = scopes.getJSONObject(i);
      if (!fid.equals(scope.optString("fid"))) continue;
      JSONArray entries = scope.getJSONObject("scenes").getJSONArray("details");
      for (int k = 0; k < entries.length(); k++) {
        JSONObject entry = entries.getJSONObject(k);
        if (id.equals(entry.optString("id"))) return entry;
      }
    }
    return null;
  }

  private String sceneFingerprint(JSONObject entry) throws Exception {
    return AutomationRepository.canonical(entry.getJSONObject("response").getJSONObject("data"));
  }

  private void performScene(String fid, JSONObject baseline, JSONObject draft, String operation) {
    if (changing) return;
    cancelRead();
    changing = true;
    int g = generation;
    status.setText("Backing up and verifying scene change…");
    task =
        worker.submit(
            () -> {
              try {
                if (!SessionHolder.hasSession()) throw new IOException("Session expired");
                JSONObject before = repository.backupAll();
                if (!before.optBoolean("complete"))
                  throw new IOException("Fresh backup incomplete; no change sent");
                String id = baseline.getString("id");
                boolean creating = operation.equals("create");
                JSONObject current = creating ? find(before, fid, id) : findScene(before, fid, id);
                if (current == null
                    || !(creating
                        ? fingerprint(current).equals(fingerprint(baseline))
                        : sceneFingerprint(current).equals(sceneFingerprint(baseline))))
                  throw new IOException(
                      "Source configuration changed; refresh and review again. No change sent.");
                save("before-scene-" + operation, before);
                if (Thread.currentThread().isInterrupted())
                  throw new IOException("Cancelled before submission");
                JSONObject receipt;
                if (creating) receipt = sceneWrites.create(fid, draft);
                else if (operation.equals("edit")) receipt = sceneWrites.edit(fid, id, draft);
                else if (operation.equals("delete")) receipt = sceneWrites.delete(fid, id);
                else throw new IOException("Unknown scene operation");
                save("receipt-scene-" + operation, receipt);
                JSONObject after = repository.backupAll();
                File saved = save("after-scene-" + operation, after);
                boolean verified = after.optBoolean("complete");
                String target = id;
                if (creating) {
                  Object returned = receipt.opt("data");
                  if (returned instanceof String || returned instanceof Number)
                    target = returned.toString();
                  else verified = false;
                }
                JSONObject actual = findScene(after, fid, target);
                if (operation.equals("delete")) verified &= actual == null;
                else if (actual == null) verified = false;
                else
                  verified &=
                      changedValuesMatch(
                          creating
                              ? new JSONObject()
                              : current.getJSONObject("response").getJSONObject("data"),
                          draft,
                          actual.getJSONObject("response").getJSONObject("data"));
                backup = after;
                lastBackup = saved;
                final boolean confirmed = verified;
                runOnUiThread(
                    () -> {
                      changing = false;
                      if (g != generation || isDestroyed()) return;
                      try {
                        show();
                        message(
                            confirmed
                                ? "Scene configuration confirmed"
                                : "Scene change submitted · verification incomplete",
                            confirmed
                                ? "Cloud configuration matches the requested scene change. No scene"
                                    + " execution was requested."
                                : "Refresh and inspect the scene before retrying. Your before-state"
                                    + " backup was saved; no automatic repeat is sent.");
                      } catch (Exception e) {
                        error(e);
                      }
                    });
              } catch (Exception e) {
                runOnUiThread(
                    () -> {
                      changing = false;
                      if (g == generation && !isDestroyed()) {
                        status.setText("Scene change not confirmed");
                        message(
                            "Scene outcome unconfirmed",
                            (e.getMessage() == null ? "Request failed" : e.getMessage())
                                + "\n"
                                + "Refresh before retrying; a submitted request may already have"
                                + " taken effect.");
                      }
                    });
              }
            });
  }

  private JSONObject findProperty(JSONObject schema, String code) {
    JSONArray rows = schema == null ? null : schema.optJSONArray("properties");
    if (rows != null)
      for (int i = 0; i < rows.length(); i++) {
        JSONObject p = rows.optJSONObject(i);
        if (p != null && code.equals(p.optString("code"))) return p;
      }
    return null;
  }

  private String temperatureUnit(JSONObject action) {
    JSONArray props = action.optJSONArray("property");
    if (props != null)
      for (int i = 0; i < props.length(); i++) {
        JSONObject p = props.optJSONObject(i);
        if (p != null && "temp_unit".equals(p.optString("code"))) return p.optString("value");
      }
    return "0";
  }

  private void validValue(JSONObject schema, String value) throws Exception {
    JSONArray enums = schema.optJSONArray("specs");
    if (enums != null) {
      for (int i = 0; i < enums.length(); i++)
        if (value.equals(enums.getJSONObject(i).optString("value"))) return;
      throw new IllegalArgumentException("Unsupported value for " + schema.optString("name"));
    }
    JSONObject bounds = schema.optJSONObject("specs");
    if (bounds == null) throw new IllegalArgumentException("Unsupported value type");
    BigDecimal n = new BigDecimal(value),
        min = new BigDecimal(bounds.getString("min")),
        max = new BigDecimal(bounds.getString("max")),
        step = new BigDecimal(bounds.getString("step"));
    if (n.compareTo(min) < 0
        || n.compareTo(max) > 0
        || step.signum() <= 0
        || n.subtract(min).remainder(step).signum() != 0)
      throw new IllegalArgumentException(
          "Value outside supported range or step for " + schema.optString("name"));
  }

  private void validateDraft(
      JSONObject draft, Map<String, JSONObject> schemas, JSONObject original, boolean creating)
      throws Exception {
    AutomationActionPolicy.validateAutomationActions(draft, original, creating);
    String name = draft.optString("name").trim();
    if (name.isEmpty() || name.length() > 30)
      throw new IllegalArgumentException("Enter a name of 1–30 characters");
    JSONArray conditions = draft.getJSONArray("conditions"),
        actions = draft.getJSONArray("actions");
    if (conditions.length() == 0 || actions.length() == 0)
      throw new IllegalArgumentException("At least one trigger and action is required");
    for (int i = 0; i < conditions.length(); i++) {
      JSONObject timer = conditions.getJSONObject(i).optJSONObject("timer");
      if (timer != null) {
        if (!timer.optString("time").matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
          throw new IllegalArgumentException("Invalid schedule time");
        String days = timer.optString("dayOfWeek");
        if (!days.isEmpty()
            && (!days.matches("[1-7](,[1-7])*")
                || new HashSet<>(Arrays.asList(days.split(","))).size() != days.split(",").length))
          throw new IllegalArgumentException("Invalid weekdays");
        int expectedType = days.isEmpty() ? 0 : (days.equals("1,2,3,4,5,6,7") ? 1 : 2);
        if (timer.optInt("type", -1) != expectedType)
          throw new IllegalArgumentException("Schedule repeat type must match selected weekdays");
        java.time.ZoneOffset.of(timer.getString("timeZone"));
      }
    }
    for (int i = 0; i < actions.length(); i++) {
      JSONObject action = actions.getJSONObject(i);
      if (creating && action.optInt("type", -1) != 2)
        throw new IllegalArgumentException(
            "New rules may only copy verified ordinary-device property actions");
      JSONArray properties = action.optJSONArray("property");
      if (properties == null) {
        if (!creating && equivalent(action, original.getJSONArray("actions").opt(i))) continue;
        throw new IllegalArgumentException("Unverified action structure");
      }
      JSONObject schema = schemas.get(action.optString("productKey"));
      Set<String> codes = new HashSet<>();
      for (int k = 0; k < properties.length(); k++) {
        JSONObject property = properties.getJSONObject(k);
        String code = property.getString("code");
        if (!AutomationActionPolicy.stable(code)) {
          JSONObject prior = originalActionProperty(original, i, code);
          if (!creating && prior != null && equivalent(prior, property)) continue;
          throw new IllegalArgumentException(
              "Unverified maintenance or experimental action is blocked: " + code);
        }
        if (!codes.add(code)) throw new IllegalArgumentException("Duplicate action property");
        JSONObject spec = findProperty(schema, code);
        if (spec == null
            || !"RW".equals(spec.optString("subType"))
            || spec.optInt("id") != property.optInt("id")
            || !spec.optString("dataType").equals(property.optString("dataType")))
          throw new IllegalArgumentException("Unverified action property: " + code);
        validValue(spec, property.getString("value"));
        if ("temp_set".equals(code)) {
          double value = Double.parseDouble(property.getString("value"));
          boolean fahrenheit = "1".equals(temperatureUnit(action));
          if (value < (fahrenheit ? 61 : 16) || value > (fahrenheit ? 88 : 31))
            throw new IllegalArgumentException("Temperature outside the supported panel range");
        }
      }
    }
  }

  private JSONObject originalActionProperty(JSONObject rule, int index, String code)
      throws JSONException {
    JSONArray actions = rule.optJSONArray("actions");
    JSONObject action = actions == null ? null : actions.optJSONObject(index);
    JSONArray properties = action == null ? null : action.optJSONArray("property");
    if (properties != null)
      for (int i = 0; i < properties.length(); i++) {
        JSONObject property = properties.optJSONObject(i);
        if (property != null && code.equals(property.optString("code"))) return property;
      }
    return null;
  }

  private void advanced(
      String fid,
      JSONObject entry,
      JSONObject draft,
      boolean creating,
      Map<String, JSONObject> schemas) {
    EditText input = new EditText(this);
    input.setText(draft.toString());
    Ui.input(input);
    input.setTextSize(12);
    input.setTypeface(Typeface.MONOSPACE);
    input.setMinLines(10);
    input.setGravity(Gravity.TOP);
    ScrollView scroll = new ScrollView(this);
    scroll.addView(input);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("Advanced rule JSON · review required")
            .setMessage(
                "Edit existing values and schedule settings. Device identities and action types"
                    + " must stay the same. Unknown fields are preserved.")
            .setView(scroll)
            .setPositiveButton("Review change", null)
            .setNegativeButton("Cancel", null)
            .create();
    dialog.setOnShowListener(
        v ->
            dialog
                .getButton(-1)
                .setOnClickListener(
                    b -> {
                      try {
                        JSONObject updated = new JSONObject(input.getText().toString());
                        sameTopology(draft, updated);
                        validateDraft(
                            updated,
                            schemas,
                            entry.getJSONObject("response").getJSONObject("data"),
                            creating);
                        dialog.dismiss();
                        confirm(fid, entry, updated, creating ? "create" : "edit");
                      } catch (Exception e) {
                        message("Invalid draft", e.getMessage());
                      }
                    }));
    present(dialog);
  }

  private void sameTopology(JSONObject original, JSONObject updated) throws Exception {
    JSONArray a = original.getJSONArray("actions"), b = updated.getJSONArray("actions");
    if (a.length() != b.length())
      throw new IllegalArgumentException("Retain the existing action structure");
    for (int i = 0; i < a.length(); i++) {
      JSONObject x = a.getJSONObject(i), y = b.getJSONObject(i);
      for (String key : new String[] {"productKey", "deviceKey", "sceneId", "type", "id"})
        if (!equivalent(x.opt(key), y.opt(key)))
          throw new IllegalArgumentException("Action identities and types must stay the same");
      JSONArray xp = x.optJSONArray("property"), yp = y.optJSONArray("property");
      if ((xp == null) != (yp == null) || xp != null && xp.length() != yp.length())
        throw new IllegalArgumentException("Retain existing properties");
      if (xp != null)
        for (int k = 0; k < xp.length(); k++)
          for (String key : new String[] {"code", "id", "dataType"})
            if (!equivalent(xp.getJSONObject(k).opt(key), yp.getJSONObject(k).opt(key)))
              throw new IllegalArgumentException("Property identities must stay the same");
    }
    if (!equivalent(original.opt("automationId"), updated.opt("automationId")))
      throw new IllegalArgumentException("Automation identity must stay the same");
  }

  private void confirm(String fid, JSONObject entry, JSONObject draft, String operation) {
    if (!ready()) return;
    if (fid == null) {
      message("Family required", "This cloud interface requires a family context.");
      return;
    }
    try {
      String name = entry.getJSONObject("summary").optString("name", "Automation");
      String details =
          (operation.equals("create") || operation.equals("edit"))
              ? describe(draft)
              : describe(entry.getJSONObject("response").getJSONObject("data"));
      String warning =
          operation.equals("delete")
              ? "This permanently deletes this cloud automation. Your AC settings are not changed"
                  + " immediately."
              : operation.equals("create")
                  ? "The cloud may enable this new rule immediately. Its actions can operate your"
                      + " AC when triggered."
                  : "This changes a cloud automation that can operate your AC when triggered.";
      present(
          new AlertDialog.Builder(this)
              .setTitle(
                  operation.substring(0, 1).toUpperCase(Locale.ROOT)
                      + operation.substring(1)
                      + " "
                      + (draft == null ? name : draft.optString("name"))
                      + "?")
              .setMessage(
                  warning
                      + "\n\n"
                      + details
                      + "\n\n"
                      + "A fresh private backup will be saved first. The change is sent once and"
                      + " then checked by reading the cloud configuration.")
              .setNegativeButton("Cancel", null)
              .setPositiveButton(
                  "Confirm " + operation, (d, w) -> perform(fid, entry, draft, operation))
              .create());
    } catch (Exception e) {
      error(e);
    }
  }

  private void perform(String fid, JSONObject baseline, JSONObject draft, String operation) {
    if (changing) return;
    cancelRead();
    changing = true;
    int g = generation;
    status.setText("Saving before-state backup, then verifying cloud change…");
    task =
        worker.submit(
            () -> {
              try {
                if (!SessionHolder.hasSession()) throw new IOException("Session expired");
                JSONObject before = repository.backupAll();
                if (!before.optBoolean("complete"))
                  throw new IOException("Fresh backup is incomplete; no change was sent");
                String id = baseline.getString("id");
                JSONObject current = find(before, fid, id);
                if (current == null || !fingerprint(current).equals(fingerprint(baseline)))
                  throw new IOException(
                      "This automation changed since inspection; refresh and review it again. No"
                          + " change sent.");
                File saved = save("before-" + operation, before);
                JSONObject receipt;
                if (Thread.currentThread().isInterrupted())
                  throw new IOException("Cancelled before submission");
                switch (operation) {
                  case "create":
                    receipt = writes.create(fid, draft);
                    break;
                  case "edit":
                    receipt = writes.edit(fid, id, draft);
                    break;
                  case "enable":
                    receipt = writes.status(fid, id, true);
                    break;
                  case "disable":
                    receipt = writes.status(fid, id, false);
                    break;
                  case "delete":
                    receipt = writes.delete(fid, id);
                    break;
                  default:
                    throw new IOException("Unknown operation");
                }
                save("receipt-" + operation, receipt);
                JSONObject after = repository.backupAll();
                File finalFile = save("after-" + operation, after);
                boolean verified = after.optBoolean("complete");
                String target = id;
                if (operation.equals("create")) {
                  Object created = receipt.opt("data");
                  if (created instanceof String || created instanceof Number)
                    target = created.toString();
                  else verified = false;
                }
                JSONObject actual = find(after, fid, target);
                if (operation.equals("delete")) verified &= actual == null;
                else if (actual == null) verified = false;
                else if (operation.equals("enable") || operation.equals("disable"))
                  verified &=
                      actual.getJSONObject("summary").optBoolean("status")
                          == operation.equals("enable");
                else {
                  JSONObject observed = actual.getJSONObject("response").getJSONObject("data");
                  JSONObject old =
                      operation.equals("create")
                          ? new JSONObject()
                          : current.getJSONObject("response").getJSONObject("data");
                  verified &= changedValuesMatch(old, draft, observed);
                }
                backup = after;
                lastBackup = finalFile;
                final boolean confirmed = verified;
                runOnUiThread(
                    () -> {
                      changing = false;
                      if (isDestroyed() || g != generation) return;
                      try {
                        show();
                        message(
                            confirmed
                                ? "Cloud change confirmed"
                                : "Change submitted · verification incomplete",
                            confirmed
                                ? "The cloud configuration now matches the requested change."
                                    + " Physical AC execution is confirmed separately when the"
                                    + " rule runs."
                                : "Do not repeat the change automatically. Refresh and inspect the"
                                    + " cloud rule. Your before-state backup was saved.");
                      } catch (Exception e) {
                        error(e);
                      }
                    });
              } catch (Exception failure) {
                runOnUiThread(
                    () -> {
                      changing = false;
                      if (g == generation && !isDestroyed()) {
                        status.setText("Change not confirmed · refresh before retrying");
                        message(
                            "Cloud change not confirmed",
                            (failure.getMessage() == null ? "Request failed" : failure.getMessage())
                                + "\n"
                                + "A submitted request may have taken effect. Refresh before"
                                + " retrying.");
                      }
                    });
              }
            });
  }

  private JSONObject find(JSONObject snapshot, String fid, String id) throws Exception {
    JSONArray scopes = snapshot.getJSONArray("scopes");
    for (int i = 0; i < scopes.length(); i++) {
      JSONObject scope = scopes.getJSONObject(i);
      if (!fid.equals(scope.optString("fid"))) continue;
      JSONArray rows = scope.getJSONObject("automations").getJSONArray("details");
      for (int k = 0; k < rows.length(); k++) {
        JSONObject row = rows.getJSONObject(k);
        if (id.equals(row.optString("id"))) return row;
      }
    }
    return null;
  }

  private String fingerprint(JSONObject entry) throws Exception {
    return AutomationRepository.canonical(entry.getJSONObject("response").getJSONObject("data"))
        + "|"
        + entry.getJSONObject("summary").get("status");
  }

  private static boolean equivalent(Object a, Object b) throws JSONException {
    if (a == null) a = JSONObject.NULL;
    if (b == null) b = JSONObject.NULL;
    return AutomationRepository.canonical(a).equals(AutomationRepository.canonical(b));
  }

  private boolean changedValuesMatch(Object old, Object desired, Object actual) throws Exception {
    if (equivalent(old, desired)) return true;
    if (desired instanceof JSONObject) {
      if (!(actual instanceof JSONObject)) return false;
      JSONObject d = (JSONObject) desired,
          a = (JSONObject) actual,
          o = old instanceof JSONObject ? (JSONObject) old : new JSONObject();
      Iterator<String> keys = d.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        if (key.equals("fid")
            || key.equals("automationId")
            || key.equals("id")
            || key.equals("subName")) continue;
        if (!changedValuesMatch(o.opt(key), d.opt(key), a.opt(key))) return false;
      }
      Iterator<String> removed = o.keys();
      while (removed.hasNext()) {
        String key = removed.next();
        if (!d.has(key) && a.has(key) && !key.equals("automationId") && !key.equals("fid"))
          return false;
      }
      return true;
    }
    if (desired instanceof JSONArray) {
      if (!(actual instanceof JSONArray)) return false;
      JSONArray d = (JSONArray) desired,
          a = (JSONArray) actual,
          o = old instanceof JSONArray ? (JSONArray) old : new JSONArray();
      if (d.length() != a.length()) return false;
      for (int i = 0; i < d.length(); i++)
        if (!changedValuesMatch(o.opt(i), d.get(i), a.get(i))) return false;
      return true;
    }
    return equivalent(desired, actual);
  }

  private File save(String purpose, JSONObject data) throws IOException {
    // Same per-account folder as the main Routines screen.
    File dir =
        new File(
            new File(new File(getFilesDir(), "accounts"), String.valueOf(SessionHolder.activeId())),
            "automation-backups");
    if (!dir.exists() && !dir.mkdirs())
      throw new IOException("Cannot create private backup folder; no change sent");
    File destination =
        new File(
            dir, System.currentTimeMillis() + "-" + UUID.randomUUID() + "-" + purpose + ".json");
    AtomicFile file = new AtomicFile(destination);
    FileOutputStream stream = null;
    try {
      stream = file.startWrite();
      stream.write(data.toString().getBytes(StandardCharsets.UTF_8));
      file.finishWrite(stream);
      return destination;
    } catch (IOException e) {
      if (stream != null) file.failWrite(stream);
      throw e;
    }
  }

  private void raw(String title, JSONObject data) {
    ScrollView scroll = new ScrollView(this);
    TextView body = text(data == null ? "Unavailable" : data.toString(), 13, false);
    body.setTypeface(Typeface.MONOSPACE);
    body.setTextIsSelectable(true);
    body.setPadding(dp(14), dp(8), dp(14), dp(8));
    scroll.addView(body);
    present(
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("Close", null)
            .create());
  }

  private AlertDialog present(AlertDialog dialog) {
    dialog.show();
    if (dialog.getWindow() != null) {
      dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
      dialog.getWindow().setBackgroundDrawable(Ui.shape(this, Color.WHITE, 24));
      dialog
          .getWindow()
          .setLayout(
              Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(560)), -2);
    }
    for (int which :
        new int[] {
          AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL
        }) {
      Button b = dialog.getButton(which);
      if (b != null) {
        Ui.styleButton(b, which == AlertDialog.BUTTON_POSITIVE);
        b.setTextSize(13);
        b.setBackground(
            new android.graphics.drawable.InsetDrawable(b.getBackground(), dp(3), 0, dp(3), 0));
        b.setPadding(dp(12), dp(10), dp(12), dp(10));
      }
    }
    TextView body = dialog.findViewById(android.R.id.message);
    if (body != null) {
      body.setTextColor(Ui.MUTED);
      body.setTextSize(14);
      body.setLineSpacing(dp(4), 1f);
    }
    ListView list = dialog.getListView();
    if (list != null) {
      list.setDividerHeight(0);
      list.setPadding(dp(8), dp(4), dp(8), dp(12));
    }
    return dialog;
  }

  private void export() {
    if (backup == null || lastBackup == null) {
      message("Backup unavailable", "Refresh the cloud configuration first.");
      return;
    }
    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
    intent.setType("application/json");
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.putExtra(Intent.EXTRA_TITLE, "coolhome-automation-backup.json");
    startActivityForResult(intent, EXPORT);
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (request == EXPORT
        && result == RESULT_OK
        && data != null
        && data.getData() != null
        && backup != null) {
      final byte[] bytes = backup.toString().getBytes(StandardCharsets.UTF_8);
      worker.submit(
          () -> {
            try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
              if (out == null) throw new IOException("No export destination");
              out.write(bytes);
              runOnUiThread(
                  () ->
                      message(
                          "Backup exported",
                          "Contains device and automation configuration. Keep it private."));
            } catch (Exception e) {
              runOnUiThread(() -> error(e));
            }
          });
    }
  }

  private void message(String title, String detail) {
    if (!isFinishing() && !isDestroyed())
      present(
          new AlertDialog.Builder(this)
              .setTitle(title)
              .setMessage(detail)
              .setPositiveButton("OK", null)
              .create());
  }

  private void error(Exception error) {
    status.setText("Inspection unavailable · no values assumed");
    message(
        "Unable to continue",
        error.getMessage() == null ? "Cloud inspection failed" : error.getMessage());
  }

  private void cancelRead() {
    generation++;
    if (task != null) task.cancel(true);
    task = null;
    if (reads != null) reads.cancelRequests();
  }

  @Override
  protected void onStop() {
    if (!changing) cancelRead();
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    generation++;
    if (task != null) task.cancel(true);
    if (reads != null) reads.close();
    if (writes != null) writes.close();
    if (sceneWrites != null) sceneWrites.close();
    worker.shutdownNow();
    super.onDestroy();
  }
}
