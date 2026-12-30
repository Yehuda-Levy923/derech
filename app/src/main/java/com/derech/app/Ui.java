package com.derech.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.InputType;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Colors, text styles and basic views. */
final class Ui {
    static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);

    private static final Pattern STOP_CODE = Pattern.compile(Names.CODE_PREFIX.charAt(0) + "\\(\\d+\\)");

    static String pendingToast;
    private static long toastUntil;
    private static WeakReference<View> toastView;

    final Context context;
    final float density;
    final boolean night;
    final int BG;
    final int SURFACE;
    final int LINE;
    final int INK;
    final int MUTED;
    final int ACCENT;
    final int ON_ACCENT;
    final int LIVE;
    final int WARN;
    final int BAD;

    Ui(Context context) {
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
        night = night(context);
        IsraelTime.twelveHour = !DateFormat.is24HourFormat(context);
        BG = night ? 0xFF101214 : 0xFFFFFFFF;
        SURFACE = night ? 0xFF1C1F23 : 0xFFF1F3F2;
        LINE = night ? 0xFF33383D : 0xFFD8DBD9;
        INK = night ? 0xFFF2F4F5 : 0xFF14181B;
        MUTED = night ? 0xFFA6AEB4 : 0xFF596167;
        ACCENT = night ? 0xFF8BB8FF : 0xFF0B4DA2;
        ON_ACCENT = night ? 0xFF0B1A2E : 0xFFFFFFFF;
        LIVE = night ? 0xFF55D68A : 0xFF0A7A3C;
        WARN = night ? 0xFFFFBC5E : 0xFFA35200;
        BAD = night ? 0xFFFF8379 : 0xFFB3261E;
    }

    static boolean night(Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    int dp(float value) {
        return Math.round(value * density);
    }

    TextView text(CharSequence text, float size, int color, Typeface typeface) {
        TextView label = new TextView(context);
        label.setText(dimStopCodes(leftToRight(text), size, color));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        label.setTextColor(color);
        label.setTypeface(typeface);
        label.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        return label;
    }

    private CharSequence dimStopCodes(CharSequence text, float size, int color) {
        if (!(text instanceof String) || ((String) text).indexOf(Names.CODE_PREFIX) < 0) {
            return text;
        }
        SpannableString styled = new SpannableString(text);
        Matcher matcher = STOP_CODE.matcher(text);
        while (matcher.find()) {
            if (color != ON_ACCENT) {
                styled.setSpan(new ForegroundColorSpan(MUTED), matcher.start(), matcher.end(), 0);
            }
            if (size > 15) {
                styled.setSpan(new RelativeSizeSpan(0.86f), matcher.start(), matcher.end(), 0);
            }
        }
        return styled;
    }

    /** Long names are truncated, but the code always stays visible. */
    View stopLabel(
            String before, Timetable timetable, int stop, String after, float size, int color, Typeface typeface) {
        LinearLayout row = new LinearLayout(context);
        LinearLayout all = column();
        TextView name = oneLine(text(before + Names.stopName(timetable, stop), size, color, typeface));
        row.addView(name, new LinearLayout.LayoutParams(-2, -2, 1));
        TextView code = text(Names.CODE_PREFIX + timetable.stopCode[stop] + ")" + after, size, color, typeface);
        code.setMaxLines(1);
        row.addView(code);
        all.addView(row, new LinearLayout.LayoutParams(-2, -2));
        return all;
    }

    /** The layout runs left to right in both languages, so align Hebrew names left as well. */
    static CharSequence leftToRight(CharSequence text) {
        for (int i = 0; i < text.length(); i++) {
            byte direction = Character.getDirectionality(text.charAt(i));
            if (direction == Character.DIRECTIONALITY_LEFT_TO_RIGHT) {
                return text;
            }
            if (direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT) {
                return "\u200E" + text;
            }
        }
        return text;
    }

    TextView body(CharSequence text) {
        return text(text, 16, INK, REGULAR);
    }

    TextView small(CharSequence text) {
        return text(text, 14, MUTED, REGULAR);
    }

    TextView title(CharSequence text) {
        return text(text, 18, INK, MEDIUM);
    }

    TextView oneLine(TextView label) {
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    LinearLayout column() {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.VERTICAL);
        return row;
    }

    LinearLayout row() {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    static LinearLayout.LayoutParams params(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    static LinearLayout.LayoutParams fillWidth() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams fillWeight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    static LinearLayout.LayoutParams wrapContent() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    LinearLayout.LayoutParams wrapContent(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams margins = wrapContent();
        margins.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return margins;
    }

    LinearLayout.LayoutParams fillWidth(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams margins = fillWidth();
        margins.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return margins;
    }

    View divider() {
        View view = new View(context);
        view.setBackgroundColor(LINE);
        view.setLayoutParams(params(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        return view;
    }

    <T extends View> T pad(T view, int left, int top, int right, int bottom) {
        view.setPadding(dp(left), dp(top), dp(right), dp(bottom));
        return view;
    }

    <T extends View> T tappable(T view, int back, View.OnClickListener onTap) {
        view.setBackground(new RippleDrawable(
                ColorStateList.valueOf(night ? 0x33FFFFFF : 0x22000000),
                new ColorDrawable(back),
                new ColorDrawable(0xFFFFFFFF)));
        view.setOnClickListener(onTap);
        view.setClickable(true);
        return view;
    }

    TextView lineBadge(Timetable timetable, int route, float size) {
        TextView label = text(Names.lineName(timetable, route), size, 0xFFFFFFFF, BOLD);
        label.setBackgroundColor(Names.operatorColor(timetable, route));
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(1);
        label.setMinWidth(dp(size * 2.6f));
        pad(label, 7, 3, 7, 3);
        return label;
    }

    TextView primaryButton(String text, View.OnClickListener onTap) {
        TextView label = text(text, 16, ON_ACCENT, MEDIUM);
        label.setGravity(Gravity.CENTER);
        label.setMinHeight(dp(52));
        pad(label, 16, 8, 16, 8);
        return tappable(label, ACCENT, onTap);
    }

    TextView secondaryButton(String text, View.OnClickListener onTap) {
        TextView label = text(text, 15, ACCENT, MEDIUM);
        label.setGravity(Gravity.CENTER);
        label.setMinHeight(dp(48));
        pad(label, 14, 6, 14, 6);
        return tappable(label, SURFACE, onTap);
    }

    TextView iconButton(String glyph, String label, View.OnClickListener onTap) {
        TextView view = text(glyph, 22, INK, REGULAR);
        view.setGravity(Gravity.CENTER);
        view.setMinWidth(dp(48));
        view.setMinHeight(dp(48));
        view.setContentDescription(label);
        return tappable(view, 0, onTap);
    }

    /** A row of equal cells with one selected. */
    LinearLayout segmented(String[] names, int chosen, PickListener on) {
        LinearLayout row = row();
        for (int i = 0; i < names.length; i++) {
            int n = i;
            TextView label = text(names[i], 15, i == chosen ? ON_ACCENT : INK, MEDIUM);
            label.setGravity(Gravity.CENTER);
            label.setMinHeight(dp(46));
            label.setMaxLines(2);
            label.setEllipsize(TextUtils.TruncateAt.END);
            pad(label, 8, 4, 8, 4);
            label.setSelected(i == chosen);
            tappable(label, i == chosen ? ACCENT : SURFACE, view -> on.onPick(n));
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
            if (i > 0) {
                cell.leftMargin = dp(2);
            }
            row.addView(label, cell);
        }
        return row;
    }

    interface PickListener {
        void onPick(int index);
    }

    TextView sectionHeader(String text) {
        return pad(text(text, 14, MUTED, MEDIUM), 16, 20, 16, 8);
    }

    static final class Page {
        LinearLayout root;
        LinearLayout bar;
        LinearLayout list;
        ScrollView scroll;
        TextView title;
    }

    Page screen(Activity activity, String title) {
        Page screen = new Page();
        screen.root = column();
        screen.root.setBackgroundColor(BG);
        screen.bar = row();
        screen.bar.addView(iconButton("‹", "Back", view -> activity.finish()));
        screen.title = oneLine(text(title, 20, INK, MEDIUM));
        screen.bar.addView(screen.title, fillWeight());
        pad(screen.bar, 4, 4, 4, 4);
        screen.root.addView(screen.bar, fillWidth());
        screen.root.addView(divider());
        screen.scroll = new ScrollView(context);
        screen.scroll.setFillViewport(false);
        screen.list = column();
        pad(screen.list, 0, 0, 0, 24);
        screen.scroll.addView(screen.list);
        screen.root.addView(screen.scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContent(activity, screen.root);
        return screen;
    }

    /** Shows a screen inset from the system bars, with readable bar icons. */
    void setContent(Activity activity, View root) {
        Window window = activity.getWindow();
        window.setStatusBarColor(BG);
        window.setNavigationBarColor(BG);
        window.setBackgroundDrawable(new ColorDrawable(BG));
        int flags = night ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        window.getDecorView().setSystemUiVisibility(flags);
        activity.setContentView(root);
    }

    static void toast(Context context, String text) {
        pendingToast = text;
        toastUntil = SystemClock.uptimeMillis() + 4500;
        if (context instanceof Activity) {
            showPendingToast((Activity) context);
        }
    }

    static void hideToast(Activity activity) {
        pendingToast = null;
        showPendingToast(activity);
    }

    /** Also shows a message from a screen that has just closed. */
    static void showPendingToast(Activity activity) {
        View old = toastView == null ? null : toastView.get();
        if (old != null && old.getParent() != null) {
            ((ViewGroup) old.getParent()).removeView(old);
        }
        long left = toastUntil - SystemClock.uptimeMillis();
        if (pendingToast == null || left <= 0) {
            return;
        }
        Ui ui = new Ui(activity);
        TextView label = ui.text(pendingToast, 16, ui.BG, MEDIUM);
        label.setBackgroundColor(ui.INK);
        ui.pad(label, 16, 14, 16, 14);
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        position.setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(68));
        ((FrameLayout) activity.getWindow().getDecorView().findViewById(android.R.id.content)).addView(label, position);
        toastView = new WeakReference<>(label);
        label.postDelayed(
                () -> {
                    if (label.getParent() != null) {
                        ((ViewGroup) label.getParent()).removeView(label);
                    }
                },
                left);
    }

    EditText editText(String hint, float size) {
        EditText input = new EditText(context);
        input.setHint(hint);
        input.setTextSize(size);
        input.setTextColor(INK);
        input.setHintTextColor(MUTED);
        input.setBackground(null);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pad(input, 14, 12, 14, 12);
        return input;
    }

    /** A square switch. */
    static final class FlipDrawable extends CompoundButton {
        private final Ui ui;
        private final Paint paint = new Paint();

        FlipDrawable(Ui ui, boolean on, String label) {
            super(ui.context);
            this.ui = ui;
            setChecked(on);
            setContentDescription(label);
            setClickable(true);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(ui.dp(50), ui.dp(30));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float height = getHeight();
            float in = ui.dp(3);
            float at = isChecked() ? getWidth() - height : 0;
            paint.setColor(isChecked() ? ui.ACCENT : ui.night ? 0xFF4A5157 : 0xFFAEB5B9);
            canvas.drawRect(0, 0, getWidth(), height, paint);
            paint.setColor(isChecked() ? ui.ON_ACCENT : ui.night ? 0xFFD5DADD : 0xFFFFFFFF);
            canvas.drawRect(at + in, in, at + height - in, height - in, paint);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return "android.widget.Switch";
        }
    }

    static final class ProgressBarDrawable extends View {
        private final Ui ui;
        private final int percent;
        private final Paint paint = new Paint();

        ProgressBarDrawable(Ui ui, int percent) {
            super(ui.context);
            this.ui = ui;
            this.percent = percent;
            setContentDescription(percent + " percent");
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), ui.dp(8));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            paint.setColor(ui.SURFACE);
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
            paint.setColor(ui.ACCENT);
            canvas.drawRect(0, 0, getWidth() * Math.max(2, percent) / 100f, getHeight(), paint);
        }
    }

    TextView walkLabel(long secs, float size) {
        return walkLabel(secs, size, false);
    }

    /** Walking minutes, marked with "~" if they are only a guess from the straight line. */
    TextView walkLabel(long secs, float size, boolean isGuess) {
        String length = Names.formatMinutes(Math.max(60, secs));
        TextView label = text((isGuess ? "~" : "") + length, size, MUTED, MEDIUM);
        Drawable icon = context.getDrawable(R.drawable.walk).mutate();
        icon.setTint(MUTED);
        int iconSize = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, size + 3, context.getResources().getDisplayMetrics()));
        icon.setBounds(0, 0, iconSize, iconSize);
        label.setCompoundDrawables(icon, null, null, null);
        label.setCompoundDrawablePadding(dp(1));
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setMaxLines(1);
        label.setContentDescription((isGuess ? "walk about " : "walk ") + length);
        return label;
    }

    /** Walking minutes for nearby stops, or the distance for others. */
    TextView distanceLabel(Walk walk, float size) {
        return walk.metres <= 3000
                ? walkLabel((long) (walk.metres / Prefs.options(context).speed), size, walk.isGuess)
                : text(Names.formatDistance(walk.metres), size, MUTED, REGULAR);
    }

    int timeColumnWidth(int width) {
        return dp(IsraelTime.twelveHour ? width + 16 : width);
    }
}
