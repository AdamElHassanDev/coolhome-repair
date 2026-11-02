package net.coolhome.companion;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;
import org.json.*;

/** Classic Coolhome navigation with one consistent presentation across every tab. */
public final class ControllerActivity extends Activity {
  private LinearLayout content;
  private TextView state;
  private String tab = "Home Page";
  private int generation, listPage = 1;
  private Future<?> task;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private QuecReadClient api;

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    Ui.applyWindow(this);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    SessionHolder.init(getApplicationContext());
    String token = SessionHolder.getToken();
    if (token == null) {
      startActivity(new Intent(this, LoginActivity.class));
      finish();
      return;
    }
    api = new QuecReadClient(token);
    render(b == null ? "Home Page" : b.getString("tab", "Home Page"));
  }

  private int dp(int n) {
    return Ui.dp(this, n);
  }

  private TextView text(String s, int size, boolean bold) {
    return Ui.text(this, s, size, bold);
  }

  private void render(String name) {
    cancel();
    tab = name;
    listPage = 1;
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Ui.BG);
    Ui.insets(root);
    LinearLayout header = Ui.row(this);
    header.setPadding(dp(24), dp(18), dp(20), dp(16));
    LinearLayout title = new LinearLayout(this);
    title.setOrientation(LinearLayout.VERTICAL);
    TextView eyebrow = text("PHILIPS COOLHOME", 10, true);
    eyebrow.setLetterSpacing(.13f);
    eyebrow.setTextColor(Ui.TEAL);
    title.addView(eyebrow);
    Ui.gap(title, 7);
    title.addView(
        text(
            name.equals("Home Page")
                ? "My home"
                : name.equals("Scene") ? "Scenes" : name.equals("Me") ? "My account" : name,
            28,
            true));
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    if (name.equals("Home Page"))
      header.addView(Ui.iconButton(this, "refresh", "Refresh", this::refresh));
    else
      header.addView(
          Ui.icon(
              this,
              name.equals("Scene") ? "scene" : name.equals("Me") ? "user" : "stats",
              28,
              Ui.TEAL),
          new LinearLayout.LayoutParams(dp(28), dp(28)));
    root.addView(header);
    state = text("", 12, false);
    state.setTextColor(Ui.MUTED);
    state.setPadding(dp(24), 0, dp(24), dp(12));
    root.addView(state);
    ScrollView scroll = new ScrollView(this);
    scroll.setClipToPadding(false);
    scroll.setFillViewport(true);
    scroll.setVerticalScrollBarEnabled(false);
    content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(20), dp(2), dp(20), dp(24));
    scroll.addView(content);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    root.addView(nav(name));
    setContentView(root);
    refresh();
  }

  private View nav(String active) {
    LinearLayout nav = Ui.row(this);
    nav.setBackgroundColor(Color.WHITE);
    nav.setPadding(dp(8), dp(8), dp(8), dp(6));
    String[] names = {"Home Page", "Scene", "Statistics", "Me"};
    String[] icons = {"home", "scene", "stats", "user"};
    for (int k = 0; k < names.length; k++) {
      String name = names[k];
      boolean selected = name.equals(active);
      LinearLayout item = new LinearLayout(this);
      item.setOrientation(LinearLayout.VERTICAL);
      item.setGravity(Gravity.CENTER);
      FrameLayout badge = new FrameLayout(this);
      badge.setBackground(Ui.shape(this, selected ? Ui.PALE : Color.TRANSPARENT, 14));
      badge.addView(
          Ui.icon(this, icons[k], 22, selected ? Ui.TEAL : Ui.MUTED),
          new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
      item.addView(badge, new LinearLayout.LayoutParams(dp(54), dp(32)));
      Ui.gap(item, 4);
      TextView caption = text(name, 10, selected);
      caption.setTextColor(selected ? Ui.TEAL : Ui.MUTED);
      item.addView(caption);
      item.setContentDescription(name);
      item.setOnClickListener(v -> render(name));
      nav.addView(item, new LinearLayout.LayoutParams(0, dp(58), 1));
    }
    return nav;
  }

  private void refresh() {
    if (tab.equals("Me")) {
      profile();
      return;
    }
    if (tab.equals("Statistics")) {
      statistics();
      return;
    }
    if (tab.equals("Scene")) {
      scenes();
      return;
    }
    read(() -> api.devices(listPage), this::devices);
  }

  private interface Request {
    JSONObject run() throws Exception;
  }

  private interface Result {
    void show(JSONObject value) throws Exception;
  }

  private void read(Request request, Result result) {
    cancel();
    int g = generation;
    state.setText("Refreshing your devices…");
    task =
        worker.submit(
            () -> {
              try {
                JSONObject j = request.run();
                runOnUiThread(
                    () -> {
                      if (g != generation || isDestroyed()) return;
                      try {
                        result.show(j);
                      } catch (Exception e) {
                        error("The device list could not be read. Please try again.");
                      }
                    });
              } catch (Exception e) {
                runOnUiThread(
                    () -> {
                      if (g == generation && !isDestroyed()) error(e.getMessage());
                    });
              }
            });
  }

  private JSONArray items(JSONObject root) {
    Object d = root.opt("data");
    if (d instanceof JSONArray) return (JSONArray) d;
    if (d instanceof JSONObject)
      for (String key : new String[] {"list", "rows", "records"}) {
        JSONArray a = ((JSONObject) d).optJSONArray(key);
        if (a != null) return a;
      }
    return null;
  }

  private void devices(JSONObject j) {
    content.removeAllViews();
    JSONArray rows = items(j);
    if (rows == null) {
      error("The cloud returned an unsupported device list.");
      return;
    }
    state.setText("Your comfort, connected.");
    LinearLayout heading = Ui.row(this);
    heading.addView(text("Your devices", 17, true), new LinearLayout.LayoutParams(0, -2, 1));
    TextView count = text(rows.length() + (rows.length() == 1 ? " device" : " devices"), 12, false);
    count.setTextColor(Ui.MUTED);
    heading.addView(count);
    content.addView(heading);
    Ui.gap(content, 16);
    if (rows.length() == 0) {
      LinearLayout empty = Ui.card(this);
      empty.addView(text("Welcome home", 21, true));
      Ui.gap(empty, 8);
      TextView desc =
          text(
              "Add your air conditioner in Philips Coolhome. It will appear here when it is linked"
                  + " to your account.",
              14,
              false);
      desc.setTextColor(Ui.MUTED);
      empty.addView(desc);
      content.addView(empty);
      Ui.gap(content, 16);
      action("Add a device", this::official, true);
      return;
    }
    for (int i = 0; i < rows.length(); i++) {
      JSONObject d = rows.optJSONObject(i);
      if (d == null) continue;
      LinearLayout card = Ui.card(this);
      card.setBackground(Ui.ripple(this, Color.WHITE, Ui.LINE, 22));
      LinearLayout cardTop = Ui.row(this);
      TextView tag = text("AIR CONDITIONER", 10, true);
      tag.setTextColor(Ui.TEAL);
      tag.setLetterSpacing(.09f);
      cardTop.addView(tag, new LinearLayout.LayoutParams(0, -2, 1));
      cardTop.addView(Ui.icon(this, "next", 20, Ui.MUTED));
      card.addView(cardTop);
      ImageView image = new ImageView(this);
      image.setImageResource(R.drawable.ic_wall_ac);
      image.setScaleType(ImageView.ScaleType.CENTER_CROP);
      image.setPadding(dp(12), dp(8), dp(12), dp(8));
      card.addView(image, new LinearLayout.LayoutParams(-1, dp(148)));
      TextView name =
          text(d.optString("deviceName", d.optString("productName", "Air conditioner")), 21, true);
      name.setMaxLines(2);
      card.addView(name);
      Ui.gap(card, 8);
      TextView desc = text("Open controls for the latest device state", 12, false);
      desc.setTextColor(Ui.MUTED);
      card.addView(desc);
      Ui.gap(card, 18);
      LinearLayout footer = Ui.row(this);
      footer.setPadding(dp(14), dp(11), dp(14), dp(11));
      footer.setBackground(Ui.shape(this, Ui.PALE, 12));
      TextView open = text("View controls", 13, true);
      open.setTextColor(Ui.TEAL);
      footer.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
      footer.addView(Ui.icon(this, "next", 16, Ui.TEAL));
      card.addView(footer);
      card.setOnClickListener(v -> device(d));
      content.addView(card, new LinearLayout.LayoutParams(-1, -2));
      Ui.gap(content, 16);
    }
    rowAction(
        "scene", "Scenes & automations", "Make home work around your day", () -> render("Scene"));
    Ui.gap(content, 12);
    TextView note = text("Device status is confirmed when you open its controls.", 12, false);
    note.setTextColor(Ui.MUTED);
    note.setGravity(Gravity.CENTER);
    content.addView(note);
    JSONObject data = j.optJSONObject("data");
    if (data != null && data.optBoolean("hasNextPage", false))
      action(
          "Next page",
          () -> {
            listPage++;
            refresh();
          },
          false);
  }

  private void scenes() {
    content.removeAllViews();
    state.setText("A little routine. A lot more comfort.");
    LinearLayout hero = Ui.card(this);
    hero.setBackground(Ui.shape(this, Ui.PALE, 22));
    hero.addView(
        Ui.icon(this, "scene", 34, Ui.TEAL), new LinearLayout.LayoutParams(dp(34), dp(34)));
    Ui.gap(hero, 20);
    hero.addView(text("Comfort on your schedule", 23, true));
    Ui.gap(hero, 10);
    TextView desc =
        text(
            "Manage routines that run automatically, or bring your favourite settings together in a"
                + " tap.",
            14,
            false);
    desc.setTextColor(Ui.MUTED);
    hero.addView(desc);
    content.addView(hero);
    Ui.gap(content, 24);
    rowAction(
        "clock",
        "Automations",
        "Schedules, conditions and recurring routines",
        () -> rules("automation"));
    Ui.gap(content, 12);
    rowAction(
        "scene", "Tap-to-run scenes", "Your favourite settings in one place", () -> rules("scene"));
    Ui.gap(content, 24);
    TextView note =
        text(
            "Cloud routines run through your Coolhome account. Review each change before it is"
                + " saved.",
            12,
            false);
    note.setTextColor(Ui.MUTED);
    content.addView(note);
  }

  private void statistics() {
    content.removeAllViews();
    state.setText("Understand your home's energy use.");
    LinearLayout hero = Ui.card(this);
    hero.setGravity(Gravity.CENTER_HORIZONTAL);
    Ui.gap(hero, 16);
    FrameLayout symbol = new FrameLayout(this);
    symbol.setBackground(Ui.shape(this, Ui.PALE, 28));
    symbol.addView(
        Ui.icon(this, "stats", 32, Ui.TEAL),
        new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER));
    hero.addView(symbol, new LinearLayout.LayoutParams(dp(72), dp(72)));
    Ui.gap(hero, 22);
    hero.addView(text("Energy insights", 22, true));
    Ui.gap(hero, 12);
    TextView desc = text("Verified energy readings aren’t available from your AC yet.", 14, false);
    desc.setTextColor(Ui.MUTED);
    desc.setGravity(Gravity.CENTER);
    hero.addView(desc);
    Ui.gap(hero, 24);
    metric(hero, "Power consumption", "— W");
    Ui.gap(hero, 14);
    metric(hero, "Energy usage", "— kWh");
    Ui.gap(hero, 20);
    TextView note = text("Only measured values will appear here.", 12, false);
    note.setTextColor(Ui.MUTED);
    hero.addView(note);
    Ui.gap(hero, 12);
    content.addView(hero);
    Ui.gap(content, 20);
    rowAction(
        "info",
        "About energy data",
        "What your device can report",
        () ->
            new AlertDialog.Builder(this)
                .setTitle("Energy data")
                .setMessage(
                    "This device has not supplied verified live power or energy measurements."
                        + " Placeholder values and product power ratings are never shown as"
                        + " consumption.")
                .setPositiveButton("Got it", null)
                .show());
  }

  private void metric(LinearLayout parent, String label, String value) {
    LinearLayout row = Ui.row(this);
    row.setPadding(dp(14), dp(16), dp(14), dp(16));
    row.setBackground(Ui.shape(this, Ui.BG, 12));
    TextView name = text(label, 13, false);
    name.setTextColor(Ui.MUTED);
    row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    row.addView(text(value, 18, true));
    parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
  }

  private void profile() {
    content.removeAllViews();
    state.setText("Everything you need, in one place.");
    LinearLayout account = Ui.card(this);
    LinearLayout row = Ui.row(this);
    FrameLayout avatar = new FrameLayout(this);
    avatar.setBackground(Ui.shape(this, Ui.PALE, 24));
    avatar.addView(
        Ui.icon(this, "user", 28, Ui.TEAL),
        new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
    row.addView(avatar, new LinearLayout.LayoutParams(dp(58), dp(58)));
    LinearLayout labels = new LinearLayout(this);
    labels.setOrientation(LinearLayout.VERTICAL);
    labels.setPadding(dp(16), 0, 0, 0);
    labels.addView(text("My Coolhome account", 18, true));
    Ui.gap(labels, 6);
    TextView signed = text("Signed in securely", 12, false);
    signed.setTextColor(Ui.MUTED);
    labels.addView(signed);
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    account.addView(row);
    content.addView(account);
    Ui.gap(content, 24);
    rowAction(
        "shield",
        "Backups & diagnostics",
        "Inspect devices and save configurations",
        () -> startActivity(new Intent(this, MainActivity.class)));
    Ui.gap(content, 12);
    rowAction(
        "info",
        "About Coolhome Repair",
        "Version 0.4 · personal build",
        () ->
            new AlertDialog.Builder(this)
                .setTitle("Coolhome Repair")
                .setMessage(
                    "A personal controller with the classic Coolhome controls, confirmed device"
                        + " feedback and restored cloud automation access.\n\n"
                        + "Advanced features appear only when supported by your device. Pairing and"
                        + " account recovery are available in the official Philips Coolhome app.")
                .setPositiveButton("Close", null)
                .show());
    Ui.gap(content, 12);
    rowAction(
        "home", "Open Philips Coolhome", "Pair devices or manage your account", this::official);
    Ui.gap(content, 28);
    action(
        "Sign out",
        () ->
            new AlertDialog.Builder(this)
                .setTitle("Sign out?")
                .setMessage("Your AC settings and cloud routines will stay as they are.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                    "Sign out",
                    (d, w) -> {
                      SessionHolder.clear();
                      api.close();
                      startActivity(new Intent(this, LoginActivity.class));
                      finish();
                    })
                .show(),
        false);
    Ui.gap(content, 20);
    TextView footer = text("Made for a more comfortable home", 12, false);
    footer.setTextColor(Ui.MUTED);
    footer.setGravity(Gravity.CENTER);
    content.addView(footer);
  }

  private void rowAction(String icon, String title, String subtitle, Runnable action) {
    LinearLayout card = Ui.row(this);
    card.setPadding(dp(16), dp(18), dp(14), dp(18));
    card.setBackground(Ui.ripple(this, Color.WHITE, Ui.LINE, 18));
    FrameLayout symbol = new FrameLayout(this);
    symbol.setBackground(Ui.shape(this, Ui.PALE, 13));
    symbol.addView(
        Ui.icon(this, icon, 22, Ui.TEAL),
        new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
    card.addView(symbol, new LinearLayout.LayoutParams(dp(44), dp(44)));
    LinearLayout labels = new LinearLayout(this);
    labels.setOrientation(LinearLayout.VERTICAL);
    labels.setPadding(dp(12), 0, dp(8), 0);
    labels.addView(text(title, 15, true));
    Ui.gap(labels, 5);
    TextView desc = text(subtitle, 12, false);
    desc.setTextColor(Ui.MUTED);
    labels.addView(desc);
    card.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    card.addView(Ui.icon(this, "next", 18, Ui.MUTED));
    card.setOnClickListener(v -> action.run());
    content.addView(card, new LinearLayout.LayoutParams(-1, -2));
  }

  private void action(String label, Runnable r, boolean primary) {
    Button b = Ui.button(this, label, primary);
    b.setOnClickListener(v -> r.run());
    content.addView(b, new LinearLayout.LayoutParams(-1, dp(50)));
  }

  private void rules(String section) {
    Intent i = new Intent(this, AutomationActivity.class);
    i.putExtra("section", section);
    startActivity(i);
  }

  private void device(JSONObject d) {
    Intent i = new Intent(this, DeviceActivity.class);
    i.putExtra("pk", d.optString("productKey"));
    i.putExtra("dk", d.optString("deviceKey"));
    i.putExtra("name", d.optString("deviceName", "Air conditioner"));
    startActivity(i);
  }

  private void official() {
    Intent i = getPackageManager().getLaunchIntentForPackage("com.philipsch.androidpr");
    if (i != null) startActivity(i);
    else
      new AlertDialog.Builder(this)
          .setTitle("Philips Coolhome")
          .setMessage(
              "Install the official Philips Coolhome app to pair a device or manage your account.")
          .setPositiveButton("OK", null)
          .show();
  }

  private void error(String message) {
    state.setText("Couldn’t refresh · try again");
    new AlertDialog.Builder(this)
        .setTitle("Unable to refresh")
        .setMessage(message == null ? "Check your connection and try again." : message)
        .setPositiveButton("OK", null)
        .show();
  }

  private void cancel() {
    generation++;
    if (task != null) task.cancel(true);
    task = null;
    if (api != null) api.cancelRequests();
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    state.putString("tab", tab);
    super.onSaveInstanceState(state);
  }

  @Override
  protected void onStop() {
    cancel();
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    cancel();
    if (api != null) api.close();
    worker.shutdownNow();
    super.onDestroy();
  }
}
