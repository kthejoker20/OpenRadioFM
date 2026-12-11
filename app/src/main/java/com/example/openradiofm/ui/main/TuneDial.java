package com.example.openradiofm.ui.main;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Personal build: the TUNE strip, in place of the previous / next preset buttons (the driver asked).
 * Slide a finger left or right: the frequency beside MHz follows, a step (0.2 MHz on FM, 10 kHz on AM)
 * per {@link #STEP_DP}, and the radio tunes when the finger lifts. Tap: a number pad to type one.
 */
public class TuneDial extends View {
    private static final float STEP_DP = 14f;
    private final Paint mTick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int mColor = Color.WHITE;
    private float mDownX;
    private boolean mDragging;
    private int mStartKhz, mPreviewKhz;
    private final int mSlop;
    private final float mDp;

    public TuneDial(Context c) { this(c, null); }

    public TuneDial(Context c, AttributeSet a) {
        super(c, a);
        mDp = getResources().getDisplayMetrics().density;
        mSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        mTick.setStrokeCap(Paint.Cap.ROUND);
        mText.setTextAlign(Paint.Align.CENTER);
        mText.setTypeface(Typeface.DEFAULT_BOLD);
        mText.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13, getResources().getDisplayMetrics()));
        setClickable(true);
        setContentDescription("Tune: slide or tap to type a frequency");
    }

    /** The labels' colour (ButtonLabels). */
    void setColor(int color) {
        if (color != mColor) { mColor = color; invalidate(); }
    }

    private MainActivity activity() {
        Context c = getContext();
        while (c instanceof android.content.ContextWrapper && !(c instanceof MainActivity)) {
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        return c instanceof MainActivity ? (MainActivity) c : null;
    }

    private static boolean am(MainActivity a) { return a != null && a.mCurrentBand >= 3; }

    private static int step(boolean am) { return am ? 10 : 200; }

    private static int clamp(int khz, boolean am) {
        return am ? Math.max(530, Math.min(1710, khz)) : Math.max(87500, Math.min(107900, khz));
    }

    private static String text(int khz, boolean am) {
        return am ? String.valueOf(khz) : String.format(Locale.US, "%.1f", khz / 1000.0);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        float stepPx = STEP_DP * mDp;
        // While dragging the ticks move with the finger, so it feels like turning a dial.
        float offset = mDragging ? (mDownX - lastX) % stepPx : 0;
        float mid = w / 2f, top = h * 0.16f, labelY = h - 9 * mDp;
        mTick.setColor(mColor);
        int n = (int) (w / stepPx) + 2;
        for (int i = -n / 2 - 1; i <= n / 2 + 1; i++) {
            float x = mid + i * stepPx - offset;
            if (x < 10 * mDp || x > w - 10 * mDp) continue;
            float edge = Math.min(x, w - x) / (w / 2f); // fade toward the ends
            mTick.setAlpha((int) (60 + 150 * edge));
            boolean big = Math.floorMod(i + tickPhase(), 5) == 0;
            mTick.setStrokeWidth((big ? 3f : 2f) * mDp);
            float len = (big ? 0.42f : 0.26f) * h;
            c.drawLine(x, top, x, top + len, mTick);
        }
        // The needle in the middle.
        mTick.setAlpha(255);
        mTick.setStrokeWidth(3.5f * mDp);
        c.drawLine(mid, top - 4 * mDp, mid, top + 0.5f * h, mTick);
        mText.setColor(mColor);
        c.drawText(mDragging ? "\u25C0  " + text(mPreviewKhz, am(activity())) + "  \u25B6" : "\u25C0  SLIDE  \u00B7  TAP TO TYPE  \u25B6", mid, labelY, mText);
    }

    private int tickPhase() { return mDragging ? (mPreviewKhz - mStartKhz) / Math.max(1, step(am(activity()))) : 0; }

    private float lastX;

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        MainActivity a = activity();
        if (a == null) return false;
        boolean am = am(a);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mDownX = lastX = e.getX();
                mDragging = false;
                mStartKhz = mPreviewKhz = a.mLastFreq > 0 ? clamp(a.mLastFreq, am) : (am ? 530 : 87500);
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                lastX = e.getX();
                if (!mDragging && Math.abs(lastX - mDownX) > mSlop) mDragging = true;
                if (mDragging) {
                    int steps = (int) ((lastX - mDownX) / (STEP_DP * mDp));
                    int khz = clamp(mStartKhz + steps * step(am), am);
                    if (khz != mPreviewKhz) {
                        mPreviewKhz = khz;
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                        TextView f = a.findViewById(com.example.openradiofm.R.id.tvFrequency);
                        if (f != null) MainActivity.setTextIfChanged(f, text(khz, am));
                    }
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (mDragging) {
                    mDragging = false;
                    invalidate();
                    if (mPreviewKhz != mStartKhz) {
                        Forensics.log("TUNE", "slid to " + text(mPreviewKhz, am));
                        a.gotoFreq(mPreviewKhz);
                    }
                } else {
                    performClick();
                    showKeypad(a);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (mDragging) {
                    mDragging = false;
                    TextView f = a.findViewById(com.example.openradiofm.R.id.tvFrequency);
                    if (f != null) MainActivity.setTextIfChanged(f, text(mStartKhz, am));
                    invalidate();
                }
                return true;
        }
        return super.onTouchEvent(e);
    }

    @Override
    public boolean performClick() { return super.performClick(); }

    /** Typed frequency in kHz, or -1: "1017", "101.7" or "101" on FM; "620" on AM. */
    static int parse(String typed, boolean am) {
        if (typed == null || typed.isEmpty()) return -1;
        try {
            if (am) {
                int k = Integer.parseInt(typed.replace(".", ""));
                return k >= 530 && k <= 1710 ? k : -1;
            }
            double mhz;
            if (typed.contains(".")) mhz = Double.parseDouble(typed);
            else {
                int n = Integer.parseInt(typed);
                mhz = n >= 875 ? n / 10.0 : n; // 1017 -> 101.7, 99 -> 99.0
            }
            int khz = (int) Math.round(mhz * 10) * 100;
            return khz >= 87500 && khz <= 107900 ? khz : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** A big number pad (made for a car screen): the digits, a point, delete, cancel and Go. */
    private void showKeypad(MainActivity a) {
        final boolean am = am(a);
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * mDp);
        root.setPadding(pad, pad, pad, pad);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xF0101820);
        bg.setCornerRadius(18 * mDp);
        root.setBackground(bg);

        final TextView shown = new TextView(a);
        shown.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        shown.setTypeface(Typeface.DEFAULT_BOLD);
        shown.setTextColor(Color.WHITE);
        shown.setGravity(Gravity.CENTER);
        final String hint = am ? "kHz (530 - 1710)" : "MHz (87.5 - 107.9)";
        shown.setText(hint);
        shown.setAlpha(0.5f);
        root.addView(shown, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (64 * mDp)));

        final StringBuilder typed = new StringBuilder();
        final Runnable refresh = () -> {
            boolean empty = typed.length() == 0;
            int k = parse(typed.toString(), am);
            // What Go would tune: "1017" reads as 101.7.
            shown.setText(empty ? hint : (k > 0 ? text(k, am) : typed.toString()) + (am ? " kHz" : " MHz"));
            shown.setAlpha(empty ? 0.5f : 1f);
            shown.setTextColor(!empty && parse(typed.toString(), am) < 0 && typed.length() >= 4 ? 0xFFFF6E6E : Color.WHITE);
        };

        GridLayout grid = new GridLayout(a);
        grid.setColumnCount(4);
        String[] keys = {"1", "2", "3", "⌫", "4", "5", "6", am ? "" : ".", "7", "8", "9", "Cancel", "", "0", "", "Go"};
        int keyW = (int) (96 * mDp), keyH = (int) (62 * mDp), m = (int) (4 * mDp);
        for (String k : keys) {
            Button b = new Button(a);
            b.setText(k);
            b.setAllCaps(false);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, k.length() > 1 ? 20 : 28);
            b.setTextColor(Color.WHITE);
            android.graphics.drawable.GradientDrawable kb = new android.graphics.drawable.GradientDrawable();
            kb.setCornerRadius(12 * mDp);
            kb.setColor(k.equals("Go") ? 0xFF00A86B : k.isEmpty() ? Color.TRANSPARENT : 0xFF26323C);
            b.setBackground(kb);
            b.setEnabled(!k.isEmpty());
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = keyW;
            lp.height = keyH;
            lp.setMargins(m, m, m, m);
            grid.addView(b, lp);
            b.setOnClickListener(v -> {
                switch (k) {
                    case "⌫":
                        if (typed.length() > 0) typed.setLength(typed.length() - 1);
                        break;
                    case "Cancel":
                        d.dismiss();
                        return;
                    case "Go": {
                        int khz = parse(typed.toString(), am);
                        if (khz < 0) {
                            a.showToast(am ? "AM is 530 to 1710 kHz" : "FM is 87.5 to 107.9 MHz");
                            return;
                        }
                        Forensics.log("TUNE", "typed " + typed + " -> " + text(khz, am));
                        d.dismiss();
                        a.gotoFreq(khz);
                        return;
                    }
                    case ".":
                        if (typed.indexOf(".") < 0) typed.append(".");
                        break;
                    default:
                        if (typed.length() < 6) typed.append(k);
                }
                refresh.run();
            });
        }
        root.addView(grid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        d.setContentView(root);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setDimAmount(0.7f);
        }
        d.show();
    }
}
