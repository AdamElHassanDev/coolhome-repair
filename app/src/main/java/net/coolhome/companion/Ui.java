package net.coolhome.companion;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;

/** Shared visual language for the personal Coolhome controller. */
final class Ui {
  static final int TEAL = 0xff21837c,
      INK = 0xff172d2b,
      MUTED = 0xff617570,
      BG = 0xfff5f7f8,
      LINE = 0xffe7edec,
      PALE = 0xffeaf5f2;

  static int dp(Context c, int n) {
    return Math.round(n * c.getResources().getDisplayMetrics().density);
  }

  static TextView text(Context c, String value, int size, boolean bold) {
    TextView t = new TextView(c);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(INK);
    t.setFontFeatureSettings("kern");
    t.setIncludeFontPadding(false);
    t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
    t.setLineSpacing(dp(c, 3), 1f);
    return t;
  }

  static GradientDrawable shape(Context c, int fill, int radius) {
    return outline(c, fill, Color.TRANSPARENT, radius);
  }

  static GradientDrawable outline(Context c, int fill, int stroke, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    d.setCornerRadius(dp(c, radius));
    if (stroke != Color.TRANSPARENT) d.setStroke(dp(c, 1), stroke);
    return d;
  }

  static Drawable ripple(Context c, int fill, int stroke, int radius) {
    return new RippleDrawable(
        ColorStateList.valueOf(0x1821837c),
        outline(c, fill, stroke, radius),
        shape(c, Color.WHITE, radius));
  }

  static LinearLayout card(Context c) {
    LinearLayout card = new LinearLayout(c);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(dp(c, 20), dp(c, 20), dp(c, 20), dp(c, 20));
    card.setBackground(outline(c, Color.WHITE, LINE, 20));
    return card;
  }

  static Button button(Context c, String label, boolean primary) {
    Button b = new Button(c);
    b.setText(label);
    styleButton(b, primary);
    return b;
  }

  static void styleButton(Button b, boolean primary) {
    Context c = b.getContext();
    b.setAllCaps(false);
    b.setTextSize(14);
    b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    b.setMinHeight(dp(c, 48));
    b.setMinimumHeight(dp(c, 48));
    b.setMinWidth(0);
    b.setMinimumWidth(0);
    b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
    b.setStateListAnimator(null);
    b.setElevation(0);
    b.setLetterSpacing(0);
    b.setTextColor(
        new ColorStateList(
            new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
            new int[] {0xff9aa8a5, primary ? Color.WHITE : TEAL}));
    b.setBackground(ripple(c, primary ? TEAL : PALE, Color.TRANSPARENT, 14));
  }

  static void input(EditText e) {
    Context c = e.getContext();
    e.setTextColor(INK);
    e.setHintTextColor(MUTED);
    e.setTextSize(15);
    e.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
    e.setMinHeight(dp(c, 52));
    StateListDrawable bg = new StateListDrawable();
    bg.addState(new int[] {android.R.attr.state_focused}, outline(c, Color.WHITE, TEAL, 12));
    bg.addState(new int[] {}, outline(c, BG, LINE, 12));
    e.setBackground(bg);
  }

  static void applyWindow(Activity a) {
    a.getWindow().setStatusBarColor(BG);
    a.getWindow().setNavigationBarColor(Color.WHITE);
    a.getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
  }

  static void insets(View root) {
    root.setOnApplyWindowInsetsListener(
        (v, i) -> {
          v.setPadding(
              v.getPaddingLeft(),
              i.getSystemWindowInsetTop(),
              v.getPaddingRight(),
              i.getSystemWindowInsetBottom());
          return i;
        });
  }

  static View icon(Context c, String name, int size, int color) {
    return new Symbol(c, name, size, color);
  }

  static View iconButton(Context c, String name, String description, Runnable action) {
    FrameLayout box = new FrameLayout(c);
    box.setContentDescription(description);
    box.setBackground(ripple(c, Color.WHITE, LINE, 16));
    FrameLayout.LayoutParams ip =
        new FrameLayout.LayoutParams(dp(c, 22), dp(c, 22), Gravity.CENTER);
    box.addView(icon(c, name, 22, INK), ip);
    box.setOnClickListener(v -> action.run());
    box.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 48), dp(c, 48)));
    return box;
  }

  static LinearLayout row(Context c) {
    LinearLayout l = new LinearLayout(c);
    l.setGravity(Gravity.CENTER_VERTICAL);
    return l;
  }

  static void gap(LinearLayout l, int height) {
    l.addView(
        new View(l.getContext()), new LinearLayout.LayoutParams(1, dp(l.getContext(), height)));
  }

  static final class Symbol extends View {
    final String name;
    final int color, size;
    final Paint p = new Paint(3);

    Symbol(Context c, String name, int size, int color) {
      super(c);
      this.name = name;
      this.size = size;
      this.color = color;
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    protected void onMeasure(int w, int h) {
      setMeasuredDimension(
          resolveSize(dp(getContext(), size), w), resolveSize(dp(getContext(), size), h));
    }

    protected void onDraw(Canvas c) {
      c.save();
      c.scale(getWidth() / 24f, getHeight() / 24f);
      p.setColor(color);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(1.65f);
      p.setStrokeCap(Paint.Cap.ROUND);
      p.setStrokeJoin(Paint.Join.ROUND);
      Path path = new Path();
      switch (name) {
        case "back":
          path.moveTo(14.5f, 5);
          path.lineTo(7.5f, 12);
          path.lineTo(14.5f, 19);
          c.drawPath(path, p);
          break;
        case "next":
          path.moveTo(9, 6);
          path.lineTo(15, 12);
          path.lineTo(9, 18);
          c.drawPath(path, p);
          break;
        case "plus":
          c.drawLine(12, 5, 12, 19, p);
          c.drawLine(5, 12, 19, 12, p);
          break;
        case "refresh":
          c.drawArc(4, 4, 20, 20, 40, 285, false, p);
          path.moveTo(20, 4);
          path.lineTo(20, 9);
          path.lineTo(15, 9);
          c.drawPath(path, p);
          break;
        case "home":
          path.moveTo(3, 10);
          path.lineTo(12, 3);
          path.lineTo(21, 10);
          path.moveTo(5, 9);
          path.lineTo(5, 21);
          path.lineTo(10, 21);
          path.lineTo(10, 14);
          path.lineTo(14, 14);
          path.lineTo(14, 21);
          path.lineTo(19, 21);
          path.lineTo(19, 9);
          c.drawPath(path, p);
          break;
        case "scene":
          path.moveTo(14, 2);
          path.lineTo(5, 13);
          path.lineTo(11, 13);
          path.lineTo(10, 22);
          path.lineTo(20, 10);
          path.lineTo(14, 10);
          path.close();
          c.drawPath(path, p);
          break;
        case "stats":
          c.drawLine(5, 20, 5, 13, p);
          c.drawLine(12, 20, 12, 5, p);
          c.drawLine(19, 20, 19, 9, p);
          break;
        case "user":
          c.drawCircle(12, 7, 4, p);
          c.drawArc(4, 14, 20, 27, 190, 160, false, p);
          break;
        case "shield":
          path.moveTo(12, 3);
          path.lineTo(20, 6);
          path.lineTo(19, 14);
          path.quadTo(18, 19, 12, 22);
          path.quadTo(6, 19, 5, 14);
          path.lineTo(4, 6);
          path.close();
          c.drawPath(path, p);
          path.reset();
          path.moveTo(8, 12);
          path.lineTo(11, 15);
          path.lineTo(16, 9);
          c.drawPath(path, p);
          break;
        case "info":
          c.drawCircle(12, 12, 9, p);
          c.drawLine(12, 11, 12, 17, p);
          c.drawPoint(12, 7, p);
          break;
        case "mail":
          c.drawRoundRect(3, 5, 21, 19, 3, 3, p);
          path.moveTo(3, 7);
          path.lineTo(12, 13);
          path.lineTo(21, 7);
          c.drawPath(path, p);
          break;
        case "lock":
          c.drawRoundRect(5, 10, 19, 21, 3, 3, p);
          c.drawArc(8, 2, 16, 15, 180, 180, false, p);
          c.drawLine(12, 14, 12, 17, p);
          break;
        case "logout":
          path.moveTo(10, 4);
          path.lineTo(4, 4);
          path.lineTo(4, 20);
          path.lineTo(10, 20);
          path.moveTo(10, 12);
          path.lineTo(21, 12);
          path.moveTo(17, 8);
          path.lineTo(21, 12);
          path.lineTo(17, 16);
          c.drawPath(path, p);
          break;
        case "clock":
          c.drawCircle(12, 12, 9, p);
          path.moveTo(12, 6);
          path.lineTo(12, 12);
          path.lineTo(16, 14);
          c.drawPath(path, p);
          break;
        case "more":
          p.setStyle(Paint.Style.FILL);
          for (int y = 5; y < 21; y += 7) c.drawCircle(12, y, 1.6f, p);
          break;
        default:
          c.drawCircle(12, 12, 9, p);
          c.drawLine(8, 12, 16, 12, p);
      }
      c.restore();
    }
  }
}
