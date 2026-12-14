package com.example.openradiofm.ui.main;

import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.example.openradiofm.R;

/**
 * Personal build: after IDLE_MS without a touch, the screen shows only the background art (the song's
 * cover, else the station's logo) over the screen's own background, with the song and artist, the clock top left and the outside temperature top right; a touch brings everything back (the
 * driver asked). That first touch only wakes the screen, so nothing under the finger is pressed.
 * Not while a menu or the number pad is open (the screen has no focus then) or while a scan runs.
 *
 * The art is a copy on a layer above the screen, so the screen's own views and their fades are never
 * touched; the copy follows the art (a new song's cover) while it is up.
 */
final class IdleArt {
    /** Settings: on/off, and the idle delay in seconds (10..300, steps of 10). Default 30 s, on. */
    static final String PREF_ENABLED = "pref_idle_art_enabled";
    static final String PREF_SECS = "pref_idle_art_secs";
    static final int DEFAULT_SECS = 30, MIN_SECS = 10, MAX_SECS = 300, STEP_SECS = 10;
    /** Idle art brightness, as a percent (50..100, steps of 5). Default 90%; brighter than the dimmer menu background. */
    static final String PREF_ALPHA_PCT = "pref_idle_art_alpha_pct";
    static final int DEFAULT_ALPHA_PCT = 90, MIN_ALPHA_PCT = 50, MAX_ALPHA_PCT = 100, STEP_ALPHA_PCT = 5;
    /** How bright the idle screen's words are: clock, temperature, song and artist (the driver sets it in Settings). */
    static final String PREF_CORNER_PCT = "pref_idle_corner_pct";
    static final int DEFAULT_CORNER_PCT = 70, MIN_CORNER_PCT = 10, MAX_CORNER_PCT = 100, STEP_CORNER_PCT = 5;
    private static final long FADE_MS = 500, FOLLOW_MS = 1_000;

    private final MainActivity mActivity;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private FrameLayout mLayer;
    private ImageView mArt;
    private android.widget.TextView mSong, mArtist, mTemp, mClock, mAmPm;
    private Drawable mCopiedFrom;
    /** The root background mLayer's copy was made from. */
    private Drawable mBgCopiedFrom;
    private boolean mShown, mSwallowing, mRunning;

    private final Runnable mIdle = this::idle;
    private final Runnable mFollow = this::follow;

    IdleArt(MainActivity activity) {
        mActivity = activity;
    }

    /** On/off from settings; off means the screen never hides. */
    private boolean enabled() {
        return mActivity.mPrefs == null || mActivity.mPrefs.getBoolean(PREF_ENABLED, true);
    }

    /** The idle delay in ms, read live from settings (clamped to 10..300 s). */
    private long idleMs() {
        int secs = mActivity.mPrefs == null ? DEFAULT_SECS : mActivity.mPrefs.getInt(PREF_SECS, DEFAULT_SECS);
        if (secs < MIN_SECS) secs = MIN_SECS;
        if (secs > MAX_SECS) secs = MAX_SECS;
        return secs * 1000L;
    }

    /** Idle art opacity (0..1), read live from settings (clamped to 50..100%). */
    private float artAlpha() {
        int pct = mActivity.mPrefs == null ? DEFAULT_ALPHA_PCT : mActivity.mPrefs.getInt(PREF_ALPHA_PCT, DEFAULT_ALPHA_PCT);
        if (pct < MIN_ALPHA_PCT) pct = MIN_ALPHA_PCT;
        if (pct > MAX_ALPHA_PCT) pct = MAX_ALPHA_PCT;
        return pct / 100f;
    }

    /** Called when the setting changes, so a new delay or an off-switch takes effect at once. */
    void onSettingChanged() {
        if (!mRunning) return;
        if (!enabled()) {
            if (mShown) hide();
            mHandler.removeCallbacks(mIdle);
        } else {
            restartTimer();
        }
    }

    void start() {
        mRunning = true;
        restartTimer();
    }

    void stop() {
        mRunning = false;
        mHandler.removeCallbacks(mIdle);
        mHandler.removeCallbacks(mFollow);
        if (mLayer != null) {
            mLayer.animate().cancel();
            mLayer.setAlpha(0f);
            mLayer.setVisibility(View.GONE);
        }
        mShown = false;
        mSwallowing = false;
    }

    /** From dispatchTouchEvent: true when the touch was used to wake the screen (not passed on). */
    boolean onTouch(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (mShown && action == MotionEvent.ACTION_DOWN) {
            hide();
            mSwallowing = true;
        }
        restartTimer();
        if (mSwallowing) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) mSwallowing = false;
            return true;
        }
        return false;
    }

    private void restartTimer() {
        mHandler.removeCallbacks(mIdle);
        if (mRunning && enabled()) mHandler.postDelayed(mIdle, idleMs());
    }

    private void idle() {
        if (!mRunning || mShown || !enabled()) return;
        if (mActivity.isFinishing() || mActivity.isDestroyed()) return;
        // A menu, a dialog or the number pad is open, or a scan runs: look again later.
        if (!mActivity.hasWindowFocus() || mActivity.isUiScanning()) {
            restartTimer();
            return;
        }
        if (!ensureLayer()) return;
        copyArt();
        mShown = true;
        mLayer.animate().cancel();
        mLayer.setVisibility(View.VISIBLE);
        mLayer.animate().alpha(1f).setDuration(FADE_MS).start();
        mHandler.postDelayed(mFollow, FOLLOW_MS);
        Forensics.log("SCREEN", "idle " + idleMs() / 1000 + " s: only the background art shown");
    }

    private void hide() {
        mShown = false;
        mHandler.removeCallbacks(mFollow);
        if (mLayer == null) return;
        mLayer.animate().cancel();
        mLayer.animate().alpha(0f).setDuration(FADE_MS / 2).withEndAction(() -> {
            if (!mShown && mLayer != null) mLayer.setVisibility(View.GONE);
        }).start();
        Forensics.log("SCREEN", "touched: everything back");
    }

    /** While shown: the art follows the screen's (a new song's cover, the logo between songs). */
    private void follow() {
        if (!mShown) return;
        copyArt();
        mHandler.postDelayed(mFollow, FOLLOW_MS);
    }

    private boolean ensureLayer() {
        if (mLayer != null) return true;
        ViewGroup content = mActivity.findViewById(android.R.id.content);
        if (content == null) return false;
        mLayer = new FrameLayout(mActivity);
        mLayer.setAlpha(0f);
        mLayer.setVisibility(View.GONE);
        mLayer.setClickable(true);
        mArt = new ImageView(mActivity);
        mLayer.addView(mArt, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // The song and the artist, as the screen shows them, low in the middle.
        android.widget.LinearLayout text = new android.widget.LinearLayout(mActivity);
        text.setOrientation(android.widget.LinearLayout.VERTICAL);
        text.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        float dp = mActivity.getResources().getDisplayMetrics().density;
        text.setPadding((int) (40 * dp), 0, (int) (40 * dp), (int) (36 * dp));
        mSong = label(46, true);
        mArtist = label(32, false);
        text.addView(mSong);
        text.addView(mArtist);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = android.view.Gravity.BOTTOM;
        mLayer.addView(text, tlp);
        // The clock top left and the car's outside temperature top right (the driver asked). Both are
        // children of this layer, so they go with it when a touch brings the menus back.
        int edge = (int) (28 * dp), top = (int) (18 * dp);
        android.widget.TextClock clock = new android.widget.TextClock(mActivity);
        clock.setFormat12Hour("h:mm");
        clock.setFormat24Hour("h:mm");
        corner(clock);
        mClock = clock;
        // AM or PM after the time, smaller, written by the app (see amPm).
        mAmPm = new android.widget.TextView(mActivity);
        corner(mAmPm);
        mAmPm.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22);
        mAmPm.setPadding((int) (6 * dp), 0, 0, 0);
        mAmPm.setText(amPmNow());
        android.widget.LinearLayout time = new android.widget.LinearLayout(mActivity);
        time.setOrientation(android.widget.LinearLayout.HORIZONTAL); // baseline-aligned, so AM/PM sits on the time's line
        time.addView(clock);
        time.addView(mAmPm);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        clp.setMargins(edge, top, 0, 0);
        mLayer.addView(time, clp);
        mTemp = new android.widget.TextView(mActivity);
        corner(mTemp);
        mTemp.setVisibility(View.GONE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = android.view.Gravity.TOP | android.view.Gravity.END;
        plp.setMargins(0, top, edge, 0);
        mLayer.addView(mTemp, plp);
        content.addView(mLayer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mLayer.setElevation(1000f);
        return true;
    }

    /**
     * "AM" or "PM" for an hour of the day (0..23). The app writes it itself: the stereo's Android left a
     * clock asked for the am/pm marker empty.
     */
    static String amPm(int hourOfDay) {
        return hourOfDay < 12 ? "AM" : "PM";
    }

    /** AM or PM right now. */
    static String amPmNow() {
        return amPm(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY));
    }

    /** White at [pct] percent (kept inside 10..100): the colour of the clock and the temperature. */
    static int cornerColor(int pct) {
        if (pct < MIN_CORNER_PCT) pct = MIN_CORNER_PCT;
        if (pct > MAX_CORNER_PCT) pct = MAX_CORNER_PCT;
        return ((pct * 255 + 50) / 100) << 24 | 0xFFFFFF;
    }

    /** Puts the brightness from Settings on the clock, the temperature, the song and the artist. */
    private void applyCornerBrightness() {
        int pct = mActivity.mPrefs == null ? DEFAULT_CORNER_PCT : mActivity.mPrefs.getInt(PREF_CORNER_PCT, DEFAULT_CORNER_PCT);
        int color = cornerColor(pct);
        if (mClock != null) mClock.setTextColor(color);
        if (mAmPm != null) mAmPm.setTextColor(color);
        if (mTemp != null) mTemp.setTextColor(color);
        // The song and the artist follow the same slider (the driver asked for one control for all four).
        if (mSong != null) mSong.setTextColor(color);
        if (mArtist != null) mArtist.setTextColor(color);
    }

    /** The look of the clock and the temperature in the top corners: the song's size, readable over any cover. */
    private static void corner(android.widget.TextView t) {
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 46);
        t.setTextColor(cornerColor(DEFAULT_CORNER_PCT)); // dimmer than the song text, so it does not glare at night
        t.setShadowLayer(10f, 0f, 2f, 0xE6000000);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        t.setMaxLines(1);
    }

    private android.widget.TextView label(int sp, boolean bold) {
        android.widget.TextView t = new android.widget.TextView(mActivity);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(0xFFFFFFFF);
        t.setShadowLayer(10f, 0f, 2f, 0xE6000000); // readable over any cover
        t.setGravity(android.view.Gravity.CENTER);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    /** The song and artist the screen shows now (none between songs). */
    private void copyText() {
        applyCornerBrightness();
        if (mAmPm != null) MainActivity.setTextIfChanged(mAmPm, amPmNow());
        android.widget.TextView artist = mActivity.findViewById(R.id.tvPanelName);
        android.widget.TextView song = mActivity.findViewById(R.id.tvPanelFreq);
        String a = artist != null && artist.getVisibility() == View.VISIBLE ? String.valueOf(artist.getText()) : "";
        String t = song != null && song.getVisibility() == View.VISIBLE ? String.valueOf(song.getText()) : "";
        MainActivity.setTextIfChanged(mSong, t);
        MainActivity.setVisibilityIfChanged(mSong, t.isEmpty() ? View.GONE : View.VISIBLE);
        MainActivity.setTextIfChanged(mArtist, a);
        MainActivity.setVisibilityIfChanged(mArtist, a.isEmpty() ? View.GONE : View.VISIBLE);
        // The outside temperature as the screen shows it; hidden until the car has reported one.
        String temp = OutsideTemp.shown(OutsideTemp.last(mActivity));
        MainActivity.setVisibilityIfChanged(mTemp, temp != null ? View.VISIBLE : View.GONE);
        if (temp != null) MainActivity.setTextIfChanged(mTemp, temp);
    }

    /** The screen's background and its art, as they are drawn now (same fit, same dimming). */
    private void copyArt() {
        copyText();
        View root = mActivity.findViewById(R.id.rootLayout);
        ImageView bg = mActivity.findViewById(R.id.ivDynamicBackground);
        if (root != null) {
            Drawable d = root.getBackground();
            // Only when the screen's background really changed (this runs every second).
            if (mLayer.getBackground() == null || d != mBgCopiedFrom) {
                mBgCopiedFrom = d;
                Drawable copy = d != null && d.getConstantState() != null ? d.getConstantState().newDrawable() : null;
                if (mLayer.getBackground() == null || copy != null) mLayer.setBackground(copy != null ? copy : new android.graphics.drawable.ColorDrawable(0xFF000000));
            }
        }
        Drawable art = bg != null && bg.getVisibility() == View.VISIBLE ? bg.getDrawable() : null;
        // Idle: show the art brighter than behind the menus (the live background keeps its own, dimmer
        // alpha, so returning to the menus looks unchanged).
        float alpha = artAlpha();
        if (art == mCopiedFrom && mArt.getAlpha() == alpha) return;
        mCopiedFrom = art;
        Drawable copy = art != null && art.getConstantState() != null ? art.getConstantState().newDrawable() : art;
        mArt.setImageDrawable(copy);
        if (bg != null) {
            mArt.setScaleType(bg.getScaleType());
            mArt.setColorFilter(bg.getColorFilter());
        }
        mArt.setAlpha(alpha);
    }
}
