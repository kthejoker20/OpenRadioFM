package com.example.openradiofm.ui.main;

import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.constraintlayout.widget.ConstraintLayout;

import com.example.openradiofm.R;

/**
 * Personal build: a short name under each button's symbol, so every button says what it does (the
 * driver asked). The label sits on top of the button at its bottom edge and is not touchable: a tap
 * still goes to the button. The band button shows the band it is on (FM1, AM1).
 */
final class ButtonLabels {
    private ButtonLabels() {}

    private static final int[] IDS = {
            R.id.btnSeekDown, R.id.btnSeekUp, R.id.btnBand,
            R.id.btnExtra1, R.id.btnExtra2, R.id.btnMute, R.id.btnGps, R.id.btnSettings, R.id.btnPowerOff};
    private static final String[] TEXTS = {
            "TUNE −", "TUNE +", null,
            "OPTIONS", "BACKUP", "MUTE", "MAPS", "EQ", "DEBUG LOG"};

    /** Adds the labels once, then keeps their colour [color] and the band button's text current. */
    static void update(MainActivity a, int color) {
        for (int i = 0; i < IDS.length; i++) {
            View b = a.findViewById(IDS[i]);
            if (b == null || b.getVisibility() != View.VISIBLE) continue;
            String text = TEXTS[i] != null ? TEXTS[i] : bandText(a.mCurrentBand);
            TextView label = label(a, b);
            if (label == null) continue;
            MainActivity.setTextIfChanged(label, text);
            if (label.getCurrentTextColor() != color) label.setTextColor(color);
        }
        TextView scan = a.findViewById(R.id.tvScanLabel);
        if (scan != null && scan.getCurrentTextColor() != color) scan.setTextColor(color);
        TextView loc = a.findViewById(R.id.tvLocDxLabel);
        if (loc != null && loc.getCurrentTextColor() != color) loc.setTextColor(color);
        View dial = a.findViewById(R.id.tuneDial);
        if (dial instanceof TuneDial) ((TuneDial) dial).setColor(color);
        View line = a.findViewById(R.id.dividerScanLocDx);
        if (line != null) line.setBackgroundColor(color);
    }

    private static String bandText(int band) {
        switch (band) {
            case 1: return "FM2";
            case 2: return "FM3";
            case 3: return "AM1";
            case 4: return "AM2";
            default: return "FM1";
        }
    }

    /** The label of button [b], made the first time: only in a ConstraintLayout (the main screen's). */
    private static TextView label(MainActivity a, View b) {
        Object tag = b.getTag(R.id.btnRecent);
        if (tag instanceof TextView) return (TextView) tag;
        ViewGroup parent = (ViewGroup) b.getParent();
        if (!(parent instanceof ConstraintLayout) || b.getId() == View.NO_ID) return null;
        float dp = a.getResources().getDisplayMetrics().density;
        TextView t = new TextView(a);
        t.setId(View.generateViewId());
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);
        t.setClickable(false);
        t.setFocusable(false);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        t.setElevation(b.getElevation() + 40 * dp); // above the button (buttons are raised when pressed)
        ConstraintLayout.LayoutParams lp = new ConstraintLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.startToStart = b.getId();
        lp.endToEnd = b.getId();
        lp.bottomToBottom = b.getId();
        lp.bottomMargin = (int) (6 * dp);
        parent.addView(t, lp);
        // The symbol moves up out of the label's way.
        b.setPadding(b.getPaddingLeft(), Math.max(4, b.getPaddingTop() - (int) (6 * dp)), b.getPaddingRight(),
                b.getPaddingBottom() + (int) (16 * dp));
        b.setTag(R.id.btnRecent, t);
        return t;
    }
}
