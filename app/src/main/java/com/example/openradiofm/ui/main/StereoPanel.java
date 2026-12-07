package com.example.openradiofm.ui.main;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import com.example.openradiofm.R;
import com.example.openradiofm.ui.theme.ThemeManager;

/**
 * Additions for the HCN / MT8163 stereo, Layout 2 only:
 * <ul>
 *   <li>The logo box on the right shows the station's own name (the one saved with "edit name")
 *       and its frequency instead of logo art, so the station is always readable even when the
 *       RDS text scrolls song titles.</li>
 *   <li>The clock in the top bar takes the colour of the active skin, with the car's outside
 *       temperature next to it once the stereo has reported one ({@link OutsideTemp}).</li>
 *   <li>Headlights: the HCN firmware switches Settings.System {@code screen_brightness} between
 *       {@code day_screen_brightness} (lights off) and {@code night_screen_brightness} (lights on).
 *       Lights on applies Night Mode (black and blue), lights off applies Day Mode (white).
 *       Lights on counts only after sunset ({@link SunClock}): with the headlight switch on Automatic
 *       the stereo reports the lights on in daylight too. Only on units that have both keys with
 *       different values.</li>
 * </ul>
 */
public final class StereoPanel {
    private static final String TAG = "StereoPanel";
    private static final long TICK_MS = 500;
    /** How often the headlights are checked again, so sunset switches to night with the lights on. */
    private static final long SUN_CHECK_MS = 60_000;
    private long mLastSunCheck;

    private static final String KEY_BRIGHTNESS = "screen_brightness";
    private static final String KEY_DAY = "day_screen_brightness";
    private static final String KEY_NIGHT = "night_screen_brightness";

    private final MainActivity mActivity;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mRunning;
    /** Last headlight state applied; null until the first reading. */
    private Boolean mLightsOn;

    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            if (!mRunning) return;
            refresh();
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - mLastSunCheck >= SUN_CHECK_MS) {
                mLastSunCheck = now;
                checkHeadlights();
            }
            mHandler.postDelayed(this, TICK_MS);
        }
    };

    private final ContentObserver mBrightnessObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange, Uri uri) {
            checkHeadlights();
        }
    };

    public StereoPanel(MainActivity activity) {
        mActivity = activity;
    }

    public void start() {
        if (mRunning) return;
        mRunning = true;
        OutsideTemp.listen(mActivity);
        askForLocationOnce();
        mLightsOn = null; // apply the current state once on every return to the screen
        if (headlightLevels() != null) {
            try {
                mActivity.getContentResolver().registerContentObserver(
                        Settings.System.getUriFor(KEY_BRIGHTNESS), false, mBrightnessObserver);
            } catch (Exception e) {
                Log.w(TAG, "brightness observer not registered: " + e.getMessage());
            }
            checkHeadlights();
        }
        mHandler.post(mTick);
    }

    public void stop() {
        mRunning = false;
        mHandler.removeCallbacks(mTick);
        try {
            mActivity.getContentResolver().unregisterContentObserver(mBrightnessObserver);
        } catch (Exception ignored) {
        }
    }

    /** Asks once for location, so sunset is worked out where the car is (else from the time zone). */
    private void askForLocationOnce() {
        if (headlightLevels() == null) return;
        if (mActivity.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        android.content.SharedPreferences prefs = mActivity.getSharedPreferences("StereoExtras", android.content.Context.MODE_PRIVATE);
        if (prefs.getBoolean("asked_location", false)) return;
        prefs.edit().putBoolean("asked_location", true).apply();
        mActivity.requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION}, 4711);
    }

    // ---------------------------------------------------------------- panel and clock

    private boolean isLayout2() {
        return !mActivity.mIsV3 && !mActivity.mIsSimpleLayout;
    }

    /** Updates the name/frequency box and the clock colour. Cheap: in-memory prefs and two views. */
    public void refresh() {
        View logo = mActivity.findViewById(R.id.ivMainLogo);
        View box = mActivity.findViewById(R.id.boxStationText);
        if (box == null || logo == null) return;

        boolean on = isLayout2();
        // Scale rather than visibility: LogoManager sets the logo's visibility from many paths.
        float scale = on ? 0f : 1f;
        if (logo.getScaleX() != scale) {
            logo.setScaleX(scale);
            logo.setScaleY(scale);
        }
        MainActivity.setVisibilityIfChanged(box, on ? View.VISIBLE : View.GONE);
        if (!on) return;

        int color = textColor();
        int freq = mActivity.mLastFreq;
        boolean am = mActivity.mCurrentBand >= 3;

        TextView tvName = mActivity.findViewById(R.id.tvPanelName);
        TextView tvFreq = mActivity.findViewById(R.id.tvPanelFreq);
        String name = null;
        if (freq > 0) {
            name = mActivity.getSharedPreferences("RadioStationNames", android.content.Context.MODE_PRIVATE)
                    .getString("CUSTOM_" + freq, null);
        }
        if (tvName != null) {
            boolean hasName = name != null && !name.trim().isEmpty();
            MainActivity.setVisibilityIfChanged(tvName, hasName ? View.VISIBLE : View.GONE);
            if (hasName) MainActivity.setTextIfChanged(tvName, name.trim());
            if (tvName.getCurrentTextColor() != color) tvName.setTextColor(color);
        }
        if (tvFreq != null) {
            String f = freq <= 0 ? ""
                    : am ? freq + " AM"
                    : String.format(java.util.Locale.US, "%.1f FM", freq / 1000.0);
            MainActivity.setTextIfChanged(tvFreq, f);
            if (tvFreq.getCurrentTextColor() != color) tvFreq.setTextColor(color);
        }

        TextView clock = mActivity.findViewById(R.id.tvV2Clock);
        if (clock != null && clock.getCurrentTextColor() != color) clock.setTextColor(color);

        TextView temp = mActivity.findViewById(R.id.tvV2Temp);
        if (temp != null) {
            String t = OutsideTemp.last(mActivity);
            MainActivity.setVisibilityIfChanged(temp, t != null ? View.VISIBLE : View.GONE);
            if (t != null) MainActivity.setTextIfChanged(temp, t);
            if (temp.getCurrentTextColor() != color) temp.setTextColor(color);
        }
    }

    private int textColor() {
        ThemeManager tm = mActivity.mThemeManager;
        ThemeManager.Skin skin = tm != null ? tm.getActiveSkin() : null;
        if (skin == ThemeManager.Skin.NIGHT_MODE) {
            return mActivity.getResources().getColor(R.color.night_blue_primary, null);
        }
        if (skin == ThemeManager.Skin.DAY_MODE || skin == ThemeManager.Skin.CLEAR) return Color.BLACK;
        return Color.WHITE;
    }

    // ---------------------------------------------------------------- headlights

    /** {day, night} levels, or null when this unit doesn't report its headlights this way. */
    private int[] headlightLevels() {
        try {
            ContentResolver cr = mActivity.getContentResolver();
            String day = Settings.System.getString(cr, KEY_DAY);
            String night = Settings.System.getString(cr, KEY_NIGHT);
            if (day == null || night == null) return null;
            int d = Integer.parseInt(day.trim());
            int n = Integer.parseInt(night.trim());
            if (d == n) return null;
            return new int[]{d, n};
        } catch (Exception e) {
            return null;
        }
    }

    private void checkHeadlights() {
        int[] levels = headlightLevels();
        if (levels == null) return;
        int b;
        try {
            b = Settings.System.getInt(mActivity.getContentResolver(), KEY_BRIGHTNESS);
        } catch (Exception e) {
            return;
        }
        boolean lightsReported = Math.abs(b - levels[1]) < Math.abs(b - levels[0]);
        boolean lightsOn = lightsReported && SunClock.sunDown(mActivity);
        if (mLightsOn != null && mLightsOn == lightsOn) return;
        mLightsOn = lightsOn;
        Log.d(TAG, "headlights " + (lightsOn ? "on" : "off") + (lightsReported && !lightsOn ? " (reported on, sun up)" : "") + " (brightness " + b
                + ", day " + levels[0] + ", night " + levels[1] + ")");
        mActivity.applyHeadlightSkin(lightsOn);
    }
}
