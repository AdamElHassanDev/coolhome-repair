package net.coolhome.companion;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import net.coolhome.core.*;

/**
 * Native implementation of the vendor's classic dial and four-column controls, backed by reported
 * state.
 */
public final class DeviceActivity extends Activity {
  private static final int TEAL = 0xff21837c, INK = 0xff172d2b, SECONDARY = 0xff748481;
  private DeviceRepository repository;
  private StateStore.Snapshot snapshot;
  private ModelProfile profile;
  private TextView connection, room, notice, last, requested;
  private Switch power;
  private Dial dial;
  private LinearLayout grid, advanced;
  private boolean updating;
  private final TargetTemperatureIntent targetIntent = new TargetTemperatureIntent();
  private String deviceName;

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    Ui.applyWindow(this);
    SessionHolder.init(getApplicationContext());
    if (!SessionHolder.hasSession()) {
      startActivity(new Intent(this, LoginActivity.class));
      finish();
      return;
    }
    deviceName = getIntent().getStringExtra("name");
    build();
    repository =
        new DeviceRepository(
            getApplicationContext(),
            SessionHolder.tokens(SessionHolder.activeId()),
            getIntent().getStringExtra("pk"),
            getIntent().getStringExtra("dk"),
            this::update);
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private TextView label(String s, int sp, int c) {
    TextView t = Ui.text(this, s, sp, false);
    t.setTextColor(c);
    return t;
  }

  private GradientDrawable background(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  private void build() {
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Ui.BG);
    Ui.insets(root);
    LinearLayout bar = Ui.row(this);
    bar.setPadding(dp(16), dp(12), dp(16), dp(12));
    bar.addView(Ui.iconButton(this, "back", "Back", this::finish));
    LinearLayout title = new LinearLayout(this);
    title.setOrientation(LinearLayout.VERTICAL);
    title.setPadding(dp(14), 0, dp(8), 0);
    TextView name = Ui.text(this, deviceName == null ? "Air conditioner" : deviceName, 19, true);
    name.setSingleLine(true);
    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
    title.addView(name);
    TextView caption = label("Climate control", 12, SECONDARY);
    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
    cp.topMargin = dp(4);
    title.addView(caption, cp);
    bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    bar.addView(
        Ui.iconButton(
            this,
            "refresh",
            "Refresh reported device state",
            () -> {
              if (repository != null) repository.refresh();
            }));
    root.addView(bar);

    ScrollView scroll = new ScrollView(this);
    scroll.setClipToPadding(false);
    scroll.setVerticalScrollBarEnabled(false);
    LinearLayout body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(dp(16), dp(2), dp(16), dp(24));
    scroll.addView(body);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

    LinearLayout statusCard = Ui.card(this);
    statusCard.setPadding(dp(18), dp(17), dp(16), dp(17));
    LinearLayout status = Ui.row(this);
    LinearLayout info = new LinearLayout(this);
    info.setOrientation(LinearLayout.VERTICAL);
    room = label("Room temperature  —", 15, INK);
    room.setContentDescription("Room temperature");
    info.addView(room);
    connection = label("Connecting…", 11, SECONDARY);
    connection.setContentDescription("Device connectivity");
    connection.setPadding(dp(8), dp(5), dp(8), dp(5));
    connection.setBackground(background(Ui.BG, 8));
    LinearLayout.LayoutParams connectionSize = new LinearLayout.LayoutParams(-2, -2);
    connectionSize.topMargin = dp(9);
    info.addView(connection, connectionSize);
    status.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
    power = new Switch(this);
    power.setEnabled(false);
    power.setVisibility(View.INVISIBLE);
    power.setText("");
    power.setMinHeight(dp(48));
    power.setMinimumWidth(dp(54));
    power.setPadding(dp(8), 0, 0, 0);
    power.setContentDescription("AC power");
    power.setThumbTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
    power.setTrackTintList(
        new android.content.res.ColorStateList(
            new int[][] {new int[] {android.R.attr.state_checked}, new int[] {}},
            new int[] {TEAL, 0xffc8d6d3}));
    power.setOnCheckedChangeListener(
        (b, on) -> {
          if (!updating) {
            updating = true;
            power.setChecked(Boolean.TRUE.equals(value("switch")));
            updating = false;
            send("switch", on);
          }
        });
    status.addView(power, new LinearLayout.LayoutParams(dp(60), dp(48)));
    statusCard.addView(status);
    body.addView(statusCard);
    Ui.gap(body, 12);

    LinearLayout temperature = Ui.card(this);
    temperature.setPadding(dp(12), dp(4), dp(12), dp(16));
    dial = new Dial();
    temperature.addView(dial, new LinearLayout.LayoutParams(-1, dp(222)));
    requested = label("Target temperature unavailable", 12, SECONDARY);
    requested.setContentDescription("Pending request");
    requested.setGravity(Gravity.CENTER);
    requested.setPadding(dp(6), dp(2), dp(6), dp(4));
    temperature.addView(requested);
    last = label("Last confirmed state  —", 11, SECONDARY);
    last.setContentDescription("Last confirmed state");
    last.setGravity(Gravity.CENTER);
    temperature.addView(last);
    body.addView(temperature);
    Ui.gap(body, 18);

    TextView controls = Ui.text(this, "Comfort controls", 15, true);
    controls.setPadding(dp(4), 0, 0, dp(10));
    body.addView(controls);
    grid = Ui.card(this);
    grid.setPadding(dp(6), dp(6), dp(6), dp(6));
    body.addView(grid);
    buildGrid();
    notice =
        label(
            "Waiting for genuine AC feedback. Requested settings never replace confirmed readings.",
            12,
            SECONDARY);
    notice.setPadding(dp(14), dp(12), dp(14), dp(12));
    notice.setBackground(background(Ui.PALE, 12));
    LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2);
    np.topMargin = dp(14);
    body.addView(notice, np);
    advanced = new LinearLayout(this);
    advanced.setOrientation(LinearLayout.VERTICAL);
    body.addView(advanced);
    setContentView(root);
  }

  private void buildGrid() {
    grid.removeAllViews();
    String[] titles = {"Mode", "Fan speed", "Soft air", "Eco", "U-D", "L-R", "Sleep", "More"};
    String[] icons = {
      "ic_mode_cool",
      "ic_fan_auto",
      "ic_wind_comfort",
      "ic_eco",
      "ic_up_down_swing",
      "ic_left_right_swing",
      "ic_sleep",
      "ic_function_more"
    };
    String mode = String.valueOf(value("mode"));
    icons[0] =
        "2".equals(mode)
            ? "ic_mode_heating"
            : "3".equals(mode)
                ? "ic_mode_dehumidification"
                : "4".equals(mode)
                    ? "ic_mode_winding"
                    : "0".equals(mode) ? "ic_mode_auto" : "ic_mode_cool";
    String fan = String.valueOf(value("fan_speed"));
    icons[1] =
        Boolean.TRUE.equals(value("strong_wind_switch"))
            ? "ic_fan_strong"
            : Boolean.TRUE.equals(value("silent_wind_switch"))
                ? "ic_fan_silent"
                : "5".equals(fan)
                    ? "ic_fan_high"
                    : "3".equals(fan)
                        ? "ic_fan_mid"
                        : "1".equals(fan) ? "ic_fan_low" : "ic_fan_auto";
    String[] codes = {
      "mode", "fan_speed", "fan_type", "eco", "fan_type", "horizontal", "sleep", null
    };
    for (int r = 0; r < 2; r++) {
      LinearLayout row = new LinearLayout(this);
      for (int c = 0; c < 4; c++) {
        final int index = r * 4 + c;
        LinearLayout tile = new LinearLayout(this);
        tile.setGravity(Gravity.CENTER);
        tile.setOrientation(LinearLayout.VERTICAL);
        String airflow = String.valueOf(value("fan_type"));
        String horizontal = String.valueOf(value("horizontal"));
        boolean selected =
            index == 3 && Boolean.TRUE.equals(value("eco"))
                || index == 6 && Boolean.TRUE.equals(value("sleep"))
                || index == 2 && "2".equals(airflow)
                || index == 4 && Arrays.asList("1", "9", "10").contains(airflow)
                || index == 5 && value("horizontal") != null && !"0".equals(horizontal);
        tile.setBackground(
            Ui.ripple(
                this, selected ? TEAL : Color.WHITE, selected ? Color.TRANSPARENT : Ui.LINE, 12));
        ImageView image = new ImageView(this);
        String asset = icons[index] + (index == 7 ? "" : selected ? "_selected" : "_normal");
        int resource = getResources().getIdentifier(asset, "drawable", getPackageName());
        if (resource != 0) image.setImageResource(resource);
        if (selected) image.setColorFilter(Color.WHITE);
        tile.addView(image, new LinearLayout.LayoutParams(dp(23), dp(23)));
        TextView title = label(titles[index], 11, selected ? Color.WHITE : INK);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2);
        tp.topMargin = dp(6);
        tile.addView(title, tp);
        String code = codes[index];
        String detail = index == 7 ? "Settings" : controlValue(code);
        if (index == 2)
          detail =
              "2".equals(String.valueOf(value("fan_type")))
                  ? "On"
                  : value("fan_type") == null ? "—" : "Off";
        TextView valueLabel = label(detail, 10, selected ? 0xffd8f0eb : SECONDARY);
        valueLabel.setGravity(Gravity.CENTER);
        valueLabel.setSingleLine(true);
        valueLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-1, -2);
        vp.topMargin = dp(3);
        tile.addView(valueLabel, vp);
        tile.setPadding(dp(2), dp(8), dp(2), dp(8));
        tile.setContentDescription(titles[index]);
        tile.setOnClickListener(v -> function(index));
        boolean enabled = index == 7 || supported(codes[index]);
        tile.setEnabled(enabled);
        tile.setAlpha(enabled ? 1f : 0.4f);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(86), 1);
        p.setMargins(dp(4), dp(4), dp(4), dp(4));
        row.addView(tile, p);
      }
      grid.addView(row);
    }
  }

  private String controlValue(String code) {
    Object current = value(code);
    if (current == null) return "—";
    if (current instanceof Boolean) return Boolean.TRUE.equals(current) ? "On" : "Off";
    ModelProfile.Property property = profile == null ? null : profile.properties.get(code);
    String key = String.valueOf(current);
    return property != null && property.enums.containsKey(key) ? property.enums.get(key) : key;
  }

  private Object value(String code) {
    if (snapshot == null) return null;
    StateStore.Field f = snapshot.fields.get(code);
    Object result = f != null && f.freshness == StateStore.Freshness.CONFIRMED ? f.value : null;
    if ("temp_set".equals(code) && result instanceof Number) {
      Object unit = value("temp_unit");
      double target = ((Number) result).doubleValue();
      if ("0".equals(unit)) return target >= 16 && target <= 31 ? result : null;
      if ("1".equals(unit)) return target >= 61 && target <= 88 ? result : null;
      return null;
    }
    return result;
  }

  private String display(String code) {
    Object v = value(code);
    if (v == null) return "—";
    if (v instanceof Number) {
      double n = ((Number) v).doubleValue();
      return Double.isFinite(n)
          ? n == Math.rint(n)
              ? Long.toString((long) n)
              : String.format(Locale.getDefault(), "%.1f", n)
          : "—";
    }
    return String.valueOf(v);
  }

  private void update(StateStore.Snapshot state, ModelProfile p, String message) {
    snapshot = state;
    profile = p;
    updating = true;
    power.setEnabled(supported("switch") && state.cloud == StateStore.Cloud.CONNECTED);
    StateStore.Field powerField = state.fields.get("switch");
    Object lastPower = value("switch");
    if (lastPower == null && powerField != null)
      lastPower = powerField.value != null ? powerField.value : powerField.cachedValue;
    power.setVisibility(lastPower instanceof Boolean ? View.VISIBLE : View.INVISIBLE);
    if (lastPower instanceof Boolean) power.setChecked((Boolean) lastPower);
    updating = false;
    room.setText(
        "Room temperature  " + display("room_temp") + (value("room_temp") != null ? "°C" : ""));
    connection.setText(
        state.cloud != StateStore.Cloud.CONNECTED
            ? "Cloud disconnected · last state only"
            : state.connectivity == StateStore.Connectivity.ONLINE
                ? (value("switch") != null || value("room_temp") != null
                    ? "AC responding"
                    : "Online reported · awaiting device feedback")
                : state.connectivity == StateStore.Connectivity.OFFLINE
                    ? "AC offline"
                    : "AC state unavailable");
    boolean responding = "AC responding".contentEquals(connection.getText());
    connection.setTextColor(responding ? TEAL : SECONDARY);
    connection.setBackground(background(responding ? Ui.PALE : Ui.BG, 8));
    String roomText = room.getText().toString();
    int temperatureStart = roomText.indexOf("  ");
    if (temperatureStart >= 0 && value("room_temp") != null) {
      android.text.SpannableString styled = new android.text.SpannableString(roomText);
      styled.setSpan(
          new android.text.style.StyleSpan(Typeface.BOLD),
          temperatureStart + 2,
          roomText.length(),
          android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      styled.setSpan(
          new android.text.style.AbsoluteSizeSpan(19, true),
          temperatureStart + 2,
          roomText.length(),
          android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      room.setText(styled);
    }
    requested.setTextColor(pendingColor(state));
    if (state.lastConfirmedAtMs > 0)
      last.setText(
          "Last confirmed  "
              + new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                  .format(new Date(state.lastConfirmedAtMs)));
    else last.setText("Last confirmed state  —");
    boolean pending = false;
    int pendingCount = 0;
    String pendingText = "";
    for (StateStore.Command command : state.commands)
      if (command.isPending()) {
        pending = true;
        pendingCount++;
        String value =
            command.desiredValue instanceof Boolean
                ? (Boolean.TRUE.equals(command.desiredValue) ? "On" : "Off")
                : String.valueOf(command.desiredValue);
        ModelProfile.Property property =
            profile == null ? null : profile.properties.get(command.field);
        if (property != null && property.enums.containsKey(value))
          value = property.enums.get(value);
        if ("temp_set".equals(command.field)) value += "°C";
        pendingText = settingName(command.field) + ": " + value + " · waiting for AC confirmation";
      }
    if (pendingCount > 1)
      pendingText = "Applying " + pendingCount + " settings · waiting for AC confirmation";
    if (!pending && !state.commands.isEmpty()) {
      StateStore.Command latest = state.commands.get(state.commands.size() - 1);
      if (latest.status == StateStore.CommandStatus.FAILED
          || latest.status == StateStore.CommandStatus.TIMED_OUT
          || latest.status == StateStore.CommandStatus.CANCELLED) pendingText = latest.error;
    }
    Object reportedTarget = value("temp_set");
    targetIntent.reconcile(
        reportedTarget instanceof Number ? ((Number) reportedTarget).doubleValue() : null,
        repository != null && repository.hasOutstanding("temp_set"));
    if (targetIntent.desired() != null && repository != null && repository.isQueued("temp_set")) {
      pending = true;
      pendingText =
          "Target temperature "
              + targetIntent.desired()
              + "°C queued · waiting for the previous setting";
    }
    requested.setText(
        pending
            ? pendingText
            : "Target temperature · "
                + (value("temp_set") == null
                    ? "unavailable"
                    : display("temp_set") + ("1".equals(value("temp_unit")) ? "°F" : "°C")));
    notice.setText(!pendingText.isEmpty() ? pendingText : message);
    dial.invalidate();
    buildGrid();
  }

  private int pendingColor(StateStore.Snapshot state) {
    for (StateStore.Command command : state.commands) if (command.isPending()) return TEAL;
    return SECONDARY;
  }

  private static String settingName(String code) {
    switch (code) {
      case "switch":
        return "Power";
      case "temp_set":
        return "Target temperature";
      case "mode":
        return "Mode";
      case "fan_speed":
        return "Fan speed";
      case "fan_type":
        return "Vertical airflow";
      case "horizontal":
        return "Horizontal airflow";
      case "eco":
        return "Eco";
      case "strong_wind_switch":
        return "Turbo";
      case "silent_wind_switch":
        return "Quiet";
      case "sleep":
        return "Sleep";
      case "display":
        return "Display light";
      default:
        return "Setting";
    }
  }

  private void send(String code, Object v) {
    if (repository != null) repository.command(code, v);
  }

  private void function(int which) {
    switch (which) {
      case 0:
        choices("mode");
        break;
      case 1:
        choices("fan_speed");
        break;
      case 2:
        choices("fan_type");
        break;
      case 3:
        toggle("eco");
        break;
      case 4:
        choices("fan_type");
        break;
      case 5:
        choices("horizontal");
        break;
      case 6:
        toggle("sleep");
        break;
      default:
        more();
    }
  }

  private boolean supported(String code) {
    return profile != null
        && profile.properties.containsKey(code)
        && profile.properties.get(code).controlEnabled
        && snapshot.capabilities.containsKey(code)
        && snapshot.capabilities.get(code).writable
        && value(code) != null
        && (!"temp_set".equals(code) || "0".equals(value("temp_unit")));
  }

  private void toggle(String code) {
    if (!supported(code)) {
      unavailable();
      return;
    }
    send(code, !Boolean.TRUE.equals(value(code)));
  }

  private void choices(String code) {
    if (!supported(code)) {
      unavailable();
      return;
    }
    ModelProfile.Property p = profile.properties.get(code);
    String[] values = p.enums.keySet().toArray(new String[0]);
    String[] names = new String[values.length];
    for (int i = 0; i < values.length; i++) names[i] = p.enums.get(values[i]);
    int selected = -1;
    for (int i = 0; i < values.length; i++)
      if (values[i].equals(String.valueOf(value(code)))) selected = i;
    new AlertDialog.Builder(this)
        .setTitle(settingName(code))
        .setSingleChoiceItems(
            names,
            selected,
            (d, w) -> {
              d.dismiss();
              send(code, values[w]);
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void more() {
    String[] titles = {
      "Turbo  ·  " + controlValue("strong_wind_switch"),
      "Quiet  ·  " + controlValue("silent_wind_switch"),
      "Display light  ·  " + controlValue("display"),
      "Advanced capability details",
      "Automations & schedules"
    };
    new AlertDialog.Builder(this)
        .setTitle("More")
        .setItems(
            titles,
            (d, w) -> {
              if (w == 0) toggle("strong_wind_switch");
              else if (w == 1) toggle("silent_wind_switch");
              else if (w == 2) toggle("display");
              else if (w == 4) startActivity(new Intent(this, AutomationActivity.class));
              else capabilities();
            })
        .setNegativeButton("Close", null)
        .show();
  }

  private void capabilities() {
    LinearLayout body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(dp(24), dp(8), dp(24), dp(20));
    body.addView(Ui.text(this, "Available for this AC", 16, true));
    Ui.gap(body, 10);
    TextView description =
        Ui.text(this, "Controls confirmed by this device’s current reports.", 13, false);
    description.setTextColor(Ui.MUTED);
    body.addView(description);
    Ui.gap(body, 16);
    LinearLayout row = null;
    int count = 0;
    if (profile != null)
      for (ModelProfile.Property property : profile.properties.values()) {
        if (!property.controlEnabled) continue;
        if (count % 2 == 0) {
          row = Ui.row(this);
          body.addView(row);
        }
        TextView item = Ui.text(this, settingName(property.code), 12, true);
        item.setTextColor(TEAL);
        item.setPadding(dp(12), dp(10), dp(12), dp(10));
        item.setBackground(Ui.shape(this, Ui.PALE, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        row.addView(item, lp);
        count++;
      }
    if (count % 2 == 1) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
    Ui.gap(body, 24);
    capabilityNote(
        body,
        "Gear Control",
        "Not available",
        "This AC has not exposed a supported gear or compressor-limit setting.");
    Ui.gap(body, 18);
    capabilityNote(
        body,
        "Energy readings",
        "Not reported",
        "Verified watts, compressor frequency and energy consumption are not available from this"
            + " device.");
    ScrollView scroll = new ScrollView(this);
    scroll.addView(body);
    new AlertDialog.Builder(this)
        .setTitle("Advanced controls")
        .setView(scroll)
        .setPositiveButton("Close", null)
        .show();
  }

  private void capabilityNote(LinearLayout body, String title, String status, String explanation) {
    LinearLayout row = Ui.row(this);
    row.addView(Ui.text(this, title, 14, true), new LinearLayout.LayoutParams(0, -2, 1));
    TextView badge = Ui.text(this, status, 10, true);
    badge.setTextColor(Ui.MUTED);
    badge.setPadding(dp(8), dp(6), dp(8), dp(6));
    badge.setBackground(Ui.shape(this, Ui.BG, 8));
    row.addView(badge);
    body.addView(row);
    Ui.gap(body, 8);
    TextView note = Ui.text(this, explanation, 13, false);
    note.setTextColor(Ui.MUTED);
    body.addView(note);
  }

  private void unavailable() {
    new AlertDialog.Builder(this)
        .setTitle("Control unavailable")
        .setMessage(
            "Wait for current AC feedback and a verified supported capability. No command was"
                + " sent.")
        .setPositiveButton("OK", null)
        .show();
  }

  private void adjust(double delta) {
    Object t = value("temp_set");
    if (!(t instanceof Number) || !supported("temp_set")) {
      unavailable();
      return;
    }
    double confirmed = ((Number) t).doubleValue();
    double base = targetIntent.desired() == null ? confirmed : targetIntent.desired();
    double next = targetIntent.adjust(confirmed, delta, 16, 31);
    if (Math.abs(next - base) < 1e-7) return;
    requested.setText("Requested " + next + "°C · waiting for AC confirmation");
    send("temp_set", next);
  }

  private final class Dial extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final RectF arc = new RectF();
    final RectF minusBounds = new RectF(), plusBounds = new RectF();
    final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    int pressed;

    Dial() {
      super(DeviceActivity.this);
      setContentDescription("Confirmed target temperature, minus on left and plus on right");
      setFocusable(true);
    }

    @Override
    protected void onDraw(Canvas c) {
      super.onDraw(c);
      float cx = getWidth() / 2f, cy = dp(101), r = Math.min(getWidth() / 2f - dp(28), dp(86));
      arc.set(cx - r, cy - r, cx + r, cy + r);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(dp(6));
      p.setStrokeCap(Paint.Cap.ROUND);
      p.setColor(0xffeaf0ee);
      c.drawArc(arc, 135, 270, false, p);
      Object v = value("temp_set");
      boolean fahrenheit = "1".equals(value("temp_unit"));
      float amount =
          v instanceof Number
              ? (float)
                  ((((Number) v).doubleValue() - (fahrenheit ? 61 : 16)) / (fahrenheit ? 27 : 15))
              : 0;
      p.setColor(TEAL);
      c.drawArc(arc, 135, 270 * Math.max(0, Math.min(1, amount)), false, p);
      p.setStyle(Paint.Style.FILL);
      p.setTextAlign(Paint.Align.CENTER);
      p.setTypeface(medium);
      p.setTextSize(dp(10));
      p.setColor(SECONDARY);
      c.drawText("TARGET TEMPERATURE", cx, cy - dp(25), p);
      p.setTextSize(dp(40));
      p.setColor(INK);
      c.drawText(
          display("temp_set") + (v == null ? "" : fahrenheit ? "°F" : "°C"), cx, cy + dp(17), p);
      p.setTextSize(dp(10));
      p.setTypeface(Typeface.DEFAULT);
      p.setColor(SECONDARY);
      c.drawText(v == null ? "Awaiting AC feedback" : "Confirmed setting", cx, cy + dp(37), p);
      float y = cy + dp(78), offset = dp(58), half = dp(24);
      minusBounds.set(cx - offset - half, y - half, cx - offset + half, y + half);
      plusBounds.set(cx + offset - half, y - half, cx + offset + half, y + half);
      drawStep(c, minusBounds, false, pressed == -1);
      drawStep(c, plusBounds, true, pressed == 1);
    }

    private void drawStep(Canvas c, RectF bounds, boolean plus, boolean isPressed) {
      p.setColor(isPressed ? 0xffd6ece6 : Ui.PALE);
      p.setStyle(Paint.Style.FILL);
      c.drawCircle(bounds.centerX(), bounds.centerY(), dp(22), p);
      p.setColor(supported("temp_set") ? TEAL : 0xffa8bbb6);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(dp(2));
      float x = bounds.centerX(), y = bounds.centerY();
      c.drawLine(x - dp(7), y, x + dp(7), y, p);
      if (plus) c.drawLine(x, y - dp(7), x, y + dp(7), p);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
      int hit =
          minusBounds.contains(e.getX(), e.getY())
              ? -1
              : plusBounds.contains(e.getX(), e.getY()) ? 1 : 0;
      if (e.getAction() == MotionEvent.ACTION_DOWN) {
        pressed = hit;
        invalidate();
        return hit != 0;
      }
      if (e.getAction() == MotionEvent.ACTION_UP) {
        int action = pressed;
        pressed = 0;
        invalidate();
        if (action != 0 && action == hit) {
          adjust(action * 0.5);
          performClick();
        }
        return action != 0;
      }
      if (e.getAction() == MotionEvent.ACTION_CANCEL) {
        pressed = 0;
        invalidate();
      }
      return pressed != 0;
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(
        android.view.accessibility.AccessibilityNodeInfo info) {
      super.onInitializeAccessibilityNodeInfo(info);
      if (supported("temp_set")) {
        info.addAction(
            android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
                .ACTION_SCROLL_BACKWARD);
        info.addAction(
            android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
                .ACTION_SCROLL_FORWARD);
      }
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
      if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
        adjust(0.5);
        return true;
      }
      if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
        adjust(-0.5);
        return true;
      }
      return super.performAccessibilityAction(action, arguments);
    }

    @Override
    public boolean performClick() {
      super.performClick();
      return true;
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (repository != null) repository.active(true);
  }

  @Override
  protected void onStop() {
    if (repository != null) repository.active(false);
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    if (repository != null) repository.close();
    super.onDestroy();
  }
}
