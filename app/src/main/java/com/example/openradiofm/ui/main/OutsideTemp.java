package com.example.openradiofm.ui.main;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

/**
 * The car's outside temperature on HCN / MT8163 stereos. The stereo's CarInfo app (com.hcn.autocan)
 * broadcasts "hcn.air.outdoor_temp" with the text in "hcn.air.extra.outdoor_temp" (like "41℉", already in
 * the unit the stereo is set to) whenever its CAN box sends a new reading, and an empty one when it starts.
 * There is no way to ask for the current reading, so this listens for as long as the app's process lives
 * (registered from the radio service and the main screen) and keeps the last reading in prefs.
 */
public final class OutsideTemp {
    private static final String TAG = "OutsideTemp";
    private static final String ACTION = "hcn.air.outdoor_temp";
    private static final String EXTRA = "hcn.air.extra.outdoor_temp";
    private static final String PREFS = "StereoExtras";
    private static final String KEY = "outside_temp";
    private static boolean sRegistered;

    private OutsideTemp() { }

    /** Starts listening once per process; safe to call from anywhere, any number of times. */
    public static synchronized void listen(Context context) {
        if (sRegistered) return;
        Context app = context.getApplicationContext();
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String t = i.getStringExtra(EXTRA);
                if (t == null || t.trim().isEmpty()) return; // CarInfo sends "" when it starts
                Log.d(TAG, "outside temp " + t);
                c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, t.trim()).apply();
            }
        };
        try {
            IntentFilter f = new IntentFilter(ACTION);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            else app.registerReceiver(r, f);
            sRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "not listening: " + e.getMessage());
        }
    }

    /** The last reading, like "41℉", or null when none has arrived yet. */
    public static String last(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.getString(KEY, null);
    }

    /**
     * Personal build: [text] as the screen shows it, with a plain degree sign and the unit ("41℉" ->
     * "41°F", "-5 ℃" -> "-5°C", "41" -> "41°"): the screen's font has no ℉ or ℃. Null when
     * there is no number.
     */
    public static String shown(String text) {
        if (text == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("-?\\d+").matcher(text);
        if (!m.find()) return null;
        String unit = text.indexOf('\u2109') >= 0 || text.toUpperCase(java.util.Locale.US).contains("F") ? "F"
                : text.indexOf('\u2103') >= 0 || text.toUpperCase(java.util.Locale.US).contains("C") ? "C" : "";
        return m.group() + "\u00b0" + unit;
    }
}
