package net.coolhome.companion;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.method.PasswordTransformationMethod;
import android.text.style.ClickableSpan;
import android.util.Patterns;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

/** Familiar Coolhome sign-in layout with an independently implemented authorized cloud login. */
public final class LoginActivity extends Activity {
  private static final int BLUE = Color.rgb(33, 131, 124);
  private static final int INK = Ui.INK;
  private static final int GREY = Ui.MUTED;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final Object authLock = new Object();
  private EditText email, password;
  private TextView country, error;
  private CheckBox consent;
  private Button login;
  private Future<?> request;
  private QuecAuthClient activeClient;
  private char[] pendingPassword;
  private int generation;
  private boolean signingIn;

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    SessionHolder.init(getApplicationContext());
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    getWindow().setStatusBarColor(Color.WHITE);
    getWindow().setNavigationBarColor(Color.WHITE);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    if (SessionHolder.hasSession()) {
      openController();
      return;
    }
    build();
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private TextView label(String text, int sp, int color) {
    TextView view = new TextView(this);
    view.setText(text);
    view.setTextSize(sp);
    view.setTextColor(color);
    view.setIncludeFontPadding(true);
    return view;
  }

  private GradientDrawable outline(int fill, int stroke, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    d.setCornerRadius(dp(radius));
    if (stroke != Color.TRANSPARENT) d.setStroke(dp(1), stroke);
    return d;
  }

  private void add(LinearLayout parent, View child, int height, int top) {
    LinearLayout.LayoutParams p =
        new LinearLayout.LayoutParams(-1, height < 0 ? height : dp(height));
    p.topMargin = dp(top);
    parent.addView(child, p);
  }

  private void build() {
    Ui.applyWindow(this);
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.setBackgroundColor(Color.WHITE);
    Ui.insets(scroll);
    LinearLayout content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(28), dp(32), dp(28), dp(28));
    content.setFocusableInTouchMode(true);
    scroll.addView(content);
    setContentView(scroll);

    FrameLayout mark = new FrameLayout(this);
    mark.setBackground(Ui.shape(this, Ui.PALE, 20));
    mark.addView(
        Ui.icon(this, "home", 32, BLUE),
        new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER));
    content.addView(mark, new LinearLayout.LayoutParams(dp(64), dp(64)));
    TextView welcome = label("Welcome to", 17, GREY);
    add(content, welcome, -2, 26);
    TextView name = label("Philips Coolhome", 29, INK);
    name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    add(content, name, -2, 5);
    TextView subtitle = label("A comfortable home starts here.", 14, GREY);
    add(content, subtitle, -2, 10);

    country = label("Select country / region  ▾", 14, INK);
    country.setGravity(Gravity.CENTER_VERTICAL);
    country.setPadding(dp(16), 0, dp(16), 0);
    country.setBackground(Ui.ripple(this, Ui.BG, Ui.LINE, 12));
    country.setContentDescription("Select country or region");
    country.setOnClickListener(v -> selectCountry());
    add(content, country, 52, 30);
    add(content, label("Email address", 12, GREY), -2, 24);
    email = field("you@example.com", false);
    email.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
    email.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS);
    add(content, fieldBox(email, false), 56, 8);
    add(content, label("Password", 12, GREY), -2, 18);
    password = field("Enter your password", true);
    password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
    add(content, fieldBox(password, true), 56, 8);
    TextView forgot = label("Forgot password?", 13, BLUE);
    forgot.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
    forgot.setOnClickListener(v -> recovery());
    add(content, forgot, 44, 2);

    LinearLayout agreement = new LinearLayout(this);
    agreement.setGravity(Gravity.CENTER_VERTICAL);
    consent = new CheckBox(this);
    consent.setButtonTintList(android.content.res.ColorStateList.valueOf(BLUE));
    consent.setContentDescription("Agree to the Privacy Policy and authorize account sign in");
    agreement.addView(consent, new LinearLayout.LayoutParams(dp(38), dp(52)));
    String agreementText =
        "I agree to the Privacy Policy and authorize signing in to my Coolhome account.";
    SpannableString links = new SpannableString(agreementText);
    int start = agreementText.indexOf("Privacy Policy");
    links.setSpan(
        new ClickableSpan() {
          @Override
          public void onClick(View widget) {
            openPrivacy();
          }
        },
        start,
        start + "Privacy Policy".length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    TextView terms = label("", 12, GREY);
    terms.setLineSpacing(dp(3), 1);
    terms.setText(links);
    terms.setLinkTextColor(BLUE);
    terms.setMovementMethod(LinkMovementMethod.getInstance());
    agreement.addView(terms, new LinearLayout.LayoutParams(0, -2, 1));
    add(content, agreement, -2, 6);
    error = label("", 13, Color.rgb(168, 39, 39));
    error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    error.setVisibility(View.GONE);
    add(content, error, -2, 8);
    login = Ui.button(this, "Login", true);
    login.setTextSize(16);
    login.setOnClickListener(v -> signIn());
    add(content, login, 54, 20);
    password.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
    password.setOnEditorActionListener(
        (v, action, event) -> {
          if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
            signIn();
            return true;
          }
          return false;
        });
    TextView build = label("Secure sign in · Personal repair build", 11, GREY);
    build.setGravity(Gravity.CENTER);
    add(content, build, -2, 24);
  }

  private EditText field(String hint, boolean secret) {
    EditText e = new EditText(this);
    e.setTextSize(15);
    e.setTextColor(INK);
    e.setHintTextColor(GREY);
    e.setHint(hint);
    e.setSingleLine(true);
    e.setPadding(0, 0, 0, 0);
    e.setBackgroundColor(Color.TRANSPARENT);
    e.setSaveEnabled(false);
    if (secret) {
      e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
      e.setTransformationMethod(PasswordTransformationMethod.getInstance());
    }
    return e;
  }

  private View fieldBox(EditText edit, boolean secret) {
    LinearLayout box = new LinearLayout(this);
    box.setGravity(Gravity.CENTER_VERTICAL);
    box.setPadding(dp(16), 0, dp(8), 0);
    box.setBackground(Ui.outline(this, Ui.BG, Ui.LINE, 12));
    box.addView(edit, new LinearLayout.LayoutParams(0, -1, 1));
    if (secret) {
      Eye eye = new Eye();
      eye.setOnClickListener(
          v -> {
            eye.visible = !eye.visible;
            edit.setTransformationMethod(
                eye.visible ? null : PasswordTransformationMethod.getInstance());
            edit.setSelection(edit.length());
            eye.setContentDescription(eye.visible ? "Hide password" : "Show password");
            eye.invalidate();
          });
      box.addView(eye, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }
    return box;
  }

  private void selectCountry() {
    if (signingIn) return;
    TreeMap<String, String> names = new TreeMap<>();
    for (String iso : Locale.getISOCountries())
      names.put(new Locale("", iso).getDisplayCountry(Locale.getDefault()), iso);
    String[] choices = names.keySet().toArray(new String[0]);
    new AlertDialog.Builder(this)
        .setTitle("Country / region")
        .setItems(choices, (dialog, index) -> country.setText(choices[index] + "  ▾"))
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void openPrivacy() {
    try {
      startActivity(
          new Intent(Intent.ACTION_VIEW, Uri.parse("https://iot.elboni.net/privacy.html")));
    } catch (ActivityNotFoundException e) {
      showError("No browser is available to open the Privacy Policy.");
    }
  }

  private void recovery() {
    new AlertDialog.Builder(this)
        .setTitle("Forget password")
        .setMessage(
            "Use the Philips Coolhome app’s password recovery to reset your account password.")
        .setPositiveButton(
            "Open Coolhome",
            (d, w) -> {
              Intent official =
                  getPackageManager().getLaunchIntentForPackage("com.philipsch.androidpr");
              if (official != null) startActivity(official);
              else showError("Install the official Philips Coolhome app to use account recovery.");
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void showError(String message) {
    if (error != null) {
      error.setText(message);
      error.setVisibility(View.VISIBLE);
    }
  }

  private void setBusy(boolean value) {
    signingIn = value;
    if (login == null) return;
    login.setEnabled(!value);
    login.setText(value ? "Signing in…" : "Login");
    email.setEnabled(!value);
    password.setEnabled(!value);
    country.setEnabled(!value);
    consent.setEnabled(!value);
  }

  private void signIn() {
    if (signingIn) return;
    final String account = email.getText().toString().trim();
    if (!Patterns.EMAIL_ADDRESS.matcher(account).matches()) {
      email.setError("Enter your email account");
      return;
    }
    if (password.length() == 0) {
      password.setError("Enter your password");
      return;
    }
    if (!consent.isChecked()) {
      showError("Read the Privacy Policy and confirm your consent before signing in.");
      return;
    }
    error.setVisibility(View.GONE);
    setBusy(true);
    InputMethodManager keyboard = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
    if (keyboard != null) keyboard.hideSoftInputFromWindow(password.getWindowToken(), 0);
    final char[] secret = new char[password.length()];
    TextUtils.getChars(password.getText(), 0, password.length(), secret, 0);
    pendingPassword = secret;
    final int attempt = ++generation;
    request =
        worker.submit(
            () -> {
              QuecAuthClient client = null;
              try {
                client = new QuecAuthClient(getApplicationContext());
                synchronized (authLock) {
                  if (Thread.currentThread().isInterrupted()) {
                    client.close();
                    return;
                  }
                  activeClient = client;
                }
                QuecAuthClient.Session session = client.login(account, secret);
                runOnUiThread(
                    () -> {
                      if (attempt != generation || isFinishing() || isDestroyed()) return;
                      try {
                        SessionHolder.set(session.accessToken);
                        password.setText("");
                        setBusy(false);
                        openController();
                      } catch (IllegalStateException ex) {
                        password.setText("");
                        setBusy(false);
                        showError(ex.getMessage());
                      }
                    });
              } catch (Exception e) {
                final String message =
                    e.getMessage() == null
                        ? "Sign in could not be completed. Check your connection and try again."
                        : e.getMessage();
                runOnUiThread(
                    () -> {
                      if (attempt != generation || isFinishing() || isDestroyed()) return;
                      setBusy(false);
                      showError(message);
                    });
              } finally {
                Arrays.fill(secret, '\0');
                if (client != null) client.close();
                synchronized (authLock) {
                  if (activeClient == client) activeClient = null;
                }
              }
            });
  }

  private void openController() {
    Intent destination = new Intent().setClassName(this, getPackageName() + ".ControllerActivity");
    destination.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
    startActivity(destination);
    finish();
  }

  private void cancelSignIn() {
    generation++;
    if (request != null) {
      request.cancel(true);
      request = null;
    }
    synchronized (authLock) {
      if (activeClient != null) {
        activeClient.close();
        activeClient = null;
      }
    }
    if (pendingPassword != null) {
      Arrays.fill(pendingPassword, '\0');
      pendingPassword = null;
    }
    if (password != null) password.setText("");
    setBusy(false);
  }

  @Override
  protected void onStop() {
    cancelSignIn();
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    cancelSignIn();
    worker.shutdownNow();
    super.onDestroy();
  }

  private final class Eye extends View {
    boolean visible;
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    final RectF eyeBounds = new RectF();

    Eye() {
      super(LoginActivity.this);
      setContentDescription("Show password");
      setFocusable(true);
    }

    @Override
    protected void onDraw(Canvas c) {
      super.onDraw(c);
      paint.setColor(GREY);
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth(dp(1));
      float cx = getWidth() / 2f, cy = getHeight() / 2f;
      eyeBounds.set(cx - dp(11), cy - dp(6), cx + dp(11), cy + dp(6));
      c.drawOval(eyeBounds, paint);
      c.drawCircle(cx, cy, dp(3), paint);
      if (!visible) c.drawLine(cx - dp(10), cy + dp(10), cx + dp(10), cy - dp(10), paint);
    }
  }
}
