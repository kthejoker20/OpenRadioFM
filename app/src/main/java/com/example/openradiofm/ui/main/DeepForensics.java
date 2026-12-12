package com.example.openradiofm.ui.main;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Personal build: the deep-dive part of the debug log, running only while it is switched on.
 * <ul>
 *   <li>[START] a header each time the log opens: version, commit, Android, stereo model, settings.</li>
 *   <li>[LIFE] the screen and the service starting, pausing, stopping; memory warnings.</li>
 *   <li>[POWER] display on/off, shutdown, power cable; [NET] the network coming and going.</li>
 *   <li>[SOUND] what is playing on the stereo (navigation voice, phone, media), phone-call mode, volume.</li>
 *   <li>[BUTTON] / [CARLINK] steering-wheel and media keys, and the commands CarLink sends.</li>
 *   <li>[TUNE] each tune or seek with how long the stereo took, and how long until the station name,
 *       song text and stereo arrived; [SIGNAL] signal bars and stereo/mono as they change.</li>
 *   <li>[FREEZE] the screen stuck for over half a second, with where the app was busy.</li>
 *   <li>[HEALTH] once a minute: station, signal, network, memory, threads, temperature.</li>
 *   <li>[SETTING] every settings change, old value and new.</li>
 * </ul>
 */
public final class DeepForensics {
    private DeepForensics() {}

    private static final long FREEZE_MS = 500;
    private static final long HEALTH_EVERY_S = 60;
    /** A stereo frequency change this soon after a request counts as its answer. */
    private static final long ASK_WINDOW_MS = 15_000;

    private static volatile boolean sRunning;
    private static Application sApp;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static ScheduledExecutorService sTimer;
    private static ScheduledFuture<?> sHealth;
    private static Thread sWatchdog;
    private static BroadcastReceiver sReceiver;
    private static ConnectivityManager.NetworkCallback sNetCallback;
    private static Object sPlaybackCallback; // AudioManager.AudioPlaybackCallback (API 26+)
    private static Application.ActivityLifecycleCallbacks sLifecycle;
    private static final List<Object[]> sPrefWatch = new ArrayList<>(); // {prefs, listener, snapshot}

    // ---- what the radio is doing (fed by the service's engine callback) ----
    private static volatile int sFreq;
    private static volatile long sTunedAt;
    private static volatile Boolean sStereo;
    private static volatile int sBars = -1;
    private static volatile boolean sBarsReal;
    private static volatile String sAskedWhat;
    private static volatile long sAskedAt;
    private static volatile boolean sNameSeen, sTextSeen, sStereoSeen;
    private static volatile String sEngine = "not started yet";

    // =====================================================================================
    // Switching
    // =====================================================================================

    /** The log was switched on (or the app started with it on): start watching. */
    static synchronized void start(Context context) {
        if (sRunning || context == null) return;
        Context app = context.getApplicationContext();
        if (!(app instanceof Application)) return;
        sApp = (Application) app;
        sRunning = true;
        header();
        try { watchLifecycle(); } catch (Throwable t) { Forensics.log("APP", "lifecycle watch failed: " + Forensics.why(t)); }
        try { watchBroadcasts(); } catch (Throwable t) { Forensics.log("APP", "broadcast watch failed: " + Forensics.why(t)); }
        try { watchNetwork(); } catch (Throwable t) { Forensics.log("APP", "network watch failed: " + Forensics.why(t)); }
        try { watchPlayback(); } catch (Throwable t) { Forensics.log("APP", "sound watch failed: " + Forensics.why(t)); }
        try { watchSettings(); } catch (Throwable t) { Forensics.log("APP", "settings watch failed: " + Forensics.why(t)); }
        startWatchdog();
        sTimer = Executors.newSingleThreadScheduledExecutor();
        sHealth = sTimer.scheduleAtFixedRate(DeepForensics::health, HEALTH_EVERY_S, HEALTH_EVERY_S, TimeUnit.SECONDS);
    }

    /** The log was switched off: stop everything and let go of every listener. */
    static synchronized void stop() {
        if (!sRunning) return;
        sRunning = false;
        Application app = sApp;
        try { if (sLifecycle != null && app != null) app.unregisterActivityLifecycleCallbacks(sLifecycle); } catch (Throwable ignored) {}
        sLifecycle = null;
        try { if (sReceiver != null && app != null) app.unregisterReceiver(sReceiver); } catch (Throwable ignored) {}
        sReceiver = null;
        try {
            if (sNetCallback != null && app != null) {
                ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(sNetCallback);
            }
        } catch (Throwable ignored) {}
        sNetCallback = null;
        try {
            if (sPlaybackCallback != null && app != null && Build.VERSION.SDK_INT >= 26) {
                AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) am.unregisterAudioPlaybackCallback((AudioManager.AudioPlaybackCallback) sPlaybackCallback);
            }
        } catch (Throwable ignored) {}
        sPlaybackCallback = null;
        for (Object[] w : sPrefWatch) {
            try {
                ((SharedPreferences) w[0]).unregisterOnSharedPreferenceChangeListener(
                        (SharedPreferences.OnSharedPreferenceChangeListener) w[1]);
            } catch (Throwable ignored) {}
        }
        sPrefWatch.clear();
        if (sHealth != null) sHealth.cancel(false);
        if (sTimer != null) sTimer.shutdownNow();
        sTimer = null;
        if (sWatchdog != null) sWatchdog.interrupt();
        sWatchdog = null;
    }

    // =====================================================================================
    // [START] header
    // =====================================================================================

    private static void header() {
        Application app = sApp;
        long up = SystemClock.elapsedRealtime();
        long procUp = Build.VERSION.SDK_INT >= 24 ? up - android.os.Process.getStartElapsedRealtime() : -1;
        StringBuilder b = new StringBuilder("===== debug log opened =====");
        b.append(" | OpenRadioFM ").append(com.example.openradiofm.BuildConfig.VERSION_NAME)
                .append(" (code ").append(com.example.openradiofm.BuildConfig.VERSION_CODE)
                .append(", commit ").append(com.example.openradiofm.BuildConfig.GIT_COMMIT)
                .append(", built ").append(com.example.openradiofm.BuildConfig.BUILD_TIME)
                .append(com.example.openradiofm.BuildConfig.DEBUG ? ", debug" : ", release").append(")");
        b.append(" | Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT)
                .append(", ").append(Build.DISPLAY).append(")");
        b.append(" | ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" board ").append(Build.BOARD).append(" hw ").append(Build.HARDWARE);
        try {
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            b.append(" | screen ").append(dm.widthPixels).append('x').append(dm.heightPixels)
                    .append(' ').append(dm.densityDpi).append("dpi");
        } catch (Throwable ignored) {}
        b.append(" | stereo up ").append(dur(up));
        if (procUp >= 0) b.append(", app process up ").append(dur(procUp));
        b.append(" | engine ").append(sEngine);
        b.append(" | net ").append(Forensics.net());
        Forensics.log("START", b.toString());
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) Forensics.log("START", "sound: " + soundState(am));
        } catch (Throwable ignored) {}
        for (String file : new String[]{"RadioPresets", "ThemePrefs"}) {
            try {
                Map<String, ?> all = new TreeMap<>(app.getSharedPreferences(file, Context.MODE_PRIVATE).getAll());
                StringBuilder s = new StringBuilder();
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    if (s.length() > 0) s.append(", ");
                    s.append(e.getKey()).append('=').append(shortValue(e.getValue()));
                }
                Forensics.log("START", "settings " + file + ": " + s);
            } catch (Throwable ignored) {}
        }
    }

    /** The radio engine the screen is using (logged when it changes). */
    public static void engine(String name) {
        if (name == null || name.equals(sEngine)) return;
        sEngine = name;
        Forensics.log("APP", "radio engine: " + name);
    }

    // =====================================================================================
    // [LIFE] screens and the service
    // =====================================================================================

    private static void watchLifecycle() {
        sLifecycle = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle saved) { life(a, saved == null ? "created" : "re-created (Android had closed it)"); }
            @Override public void onActivityStarted(Activity a) { life(a, "started"); }
            @Override public void onActivityResumed(Activity a) { life(a, "on screen"); }
            @Override public void onActivityPaused(Activity a) { life(a, "paused (something covered it)"); }
            @Override public void onActivityStopped(Activity a) { life(a, "stopped (not visible)"); }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle out) { }
            @Override public void onActivityDestroyed(Activity a) {
                life(a, "destroyed" + (a.isChangingConfigurations() ? " (to be rebuilt)" : a.isFinishing() ? " (closed)" : " (by Android)"));
            }
        };
        sApp.registerActivityLifecycleCallbacks(sLifecycle);
    }

    private static void life(Activity a, String what) {
        Forensics.log("LIFE", a.getClass().getSimpleName() + " " + what);
    }

    /** For the service and anything else with its own lifecycle. */
    public static void life(String who, String what) {
        Forensics.log("LIFE", who + " " + what);
    }

    /** Android asking the app to give back memory. */
    public static void trimMemory(String who, int level) {
        String l;
        switch (level) {
            case 5: l = "running, memory moderate"; break;          // TRIM_MEMORY_RUNNING_MODERATE
            case 10: l = "running, memory LOW"; break;               // TRIM_MEMORY_RUNNING_LOW
            case 15: l = "running, memory CRITICAL"; break;          // TRIM_MEMORY_RUNNING_CRITICAL
            case 20: l = "screen hidden"; break;                     // TRIM_MEMORY_UI_HIDDEN
            case 40: l = "in background"; break;                     // TRIM_MEMORY_BACKGROUND
            case 60: l = "background, may be closed soon"; break;    // TRIM_MEMORY_MODERATE
            case 80: l = "background, next to be closed"; break;     // TRIM_MEMORY_COMPLETE
            default: l = "level " + level;
        }
        Forensics.log("LIFE", who + ": Android memory notice: " + l + " | " + memory());
    }

    // =====================================================================================
    // [POWER] [SOUND] broadcasts
    // =====================================================================================

    private static void watchBroadcasts() {
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_SHUTDOWN);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
        f.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
        f.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        f.addAction("android.media.VOLUME_CHANGED_ACTION");
        f.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
        f.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
        sReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String a = intent.getAction();
                if (a == null) return;
                switch (a) {
                    case Intent.ACTION_SCREEN_ON: Forensics.log("POWER", "display on"); break;
                    case Intent.ACTION_SCREEN_OFF: Forensics.log("POWER", "display off (sleep / ignition?)"); break;
                    case Intent.ACTION_USER_PRESENT: Forensics.log("POWER", "unlocked / ready"); break;
                    case Intent.ACTION_SHUTDOWN: Forensics.log("POWER", "the stereo is SHUTTING DOWN"); Forensics.flushNow(); break;
                    case Intent.ACTION_POWER_CONNECTED: Forensics.log("POWER", "power cable connected"); break;
                    case Intent.ACTION_POWER_DISCONNECTED: Forensics.log("POWER", "power cable disconnected"); break;
                    case Intent.ACTION_TIME_CHANGED: Forensics.log("POWER", "clock set"); break;
                    case Intent.ACTION_TIMEZONE_CHANGED: Forensics.log("POWER", "time zone set: " + intent.getStringExtra("time-zone")); break;
                    case Intent.ACTION_AIRPLANE_MODE_CHANGED: Forensics.log("NET", "airplane mode " + (intent.getBooleanExtra("state", false) ? "ON" : "off")); break;
                    case Intent.ACTION_CONFIGURATION_CHANGED: Forensics.logChange("config", "POWER", "display/language setup changed: " + context.getResources().getConfiguration()); break;
                    case AudioManager.ACTION_AUDIO_BECOMING_NOISY: Forensics.log("SOUND", "sound output went away (Bluetooth/headphones off)"); break;
                    case AudioManager.RINGER_MODE_CHANGED_ACTION: Forensics.log("SOUND", "ringer mode " + intent.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1)); break;
                    case "android.media.VOLUME_CHANGED_ACTION": {
                        int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                        int v = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                        int prev = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
                        // One press moves several linked volumes: only the ones that matter in the car.
                        boolean wanted = stream == AudioManager.STREAM_MUSIC || stream == AudioManager.STREAM_VOICE_CALL
                                || stream == 6 || stream == 10;
                        if (wanted && v != prev) Forensics.log("SOUND", "volume " + streamName(stream) + " " + prev + " -> " + v);
                        break;
                    }
                    case "android.media.STREAM_MUTE_CHANGED_ACTION": {
                        int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                        boolean muted = intent.getBooleanExtra("android.media.EXTRA_STREAM_VOLUME_MUTED", false);
                        Forensics.log("SOUND", streamName(stream) + (muted ? " MUTED" : " unmuted") + " (Android)");
                        break;
                    }
                    default: break;
                }
            }
        };
        androidx.core.content.ContextCompat.registerReceiver(sApp, sReceiver, f,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED);
    }

    // =====================================================================================
    // [NET]
    // =====================================================================================

    private static void watchNetwork() {
        if (Build.VERSION.SDK_INT < 24) return;
        ConnectivityManager cm = (ConnectivityManager) sApp.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        sNetCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { Forensics.log("NET", "network up: " + Forensics.net()); }
            @Override public void onLost(Network n) { Forensics.log("NET", "network LOST (now: " + Forensics.net() + ")"); }
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
                Forensics.logChange("net-caps", "NET", "network now: " + Forensics.net());
            }
        };
        cm.registerDefaultNetworkCallback(sNetCallback);
    }

    // =====================================================================================
    // [SOUND] who is playing
    // =====================================================================================

    private static void watchPlayback() {
        if (Build.VERSION.SDK_INT < 26) {
            Forensics.log("SOUND", "Android too old to see what else is playing");
            return;
        }
        final AudioManager am = (AudioManager) sApp.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        AudioManager.AudioPlaybackCallback cb = new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(List<android.media.AudioPlaybackConfiguration> configs) {
                Forensics.logChange("playing", "SOUND", "playing now: " + playing(configs) + " | " + phoneMode(am.getMode()));
            }
        };
        am.registerAudioPlaybackCallback(cb, MAIN);
        sPlaybackCallback = cb;
        Forensics.logChange("playing", "SOUND", "playing now: " + playing(am.getActivePlaybackConfigurations())
                + " | " + phoneMode(am.getMode()));
    }

    private static String playing(List<android.media.AudioPlaybackConfiguration> configs) {
        if (Build.VERSION.SDK_INT < 26 || configs == null || configs.isEmpty()) return "nothing from Android apps";
        TreeSet<String> u = new TreeSet<>();
        for (android.media.AudioPlaybackConfiguration c : configs) {
            try { u.add(usageName(c.getAudioAttributes().getUsage())); } catch (Throwable ignored) {}
        }
        return u.isEmpty() ? "nothing from Android apps" : String.join(", ", u);
    }

    /** Sound state for the header and the health line. */
    private static String soundState(AudioManager am) {
        return phoneMode(am.getMode())
                + " | media vol " + am.getStreamVolume(AudioManager.STREAM_MUSIC) + "/" + am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                + (Build.VERSION.SDK_INT >= 23 && am.isStreamMute(AudioManager.STREAM_MUSIC) ? " MUTED" : "")
                + " | music active " + am.isMusicActive();
    }

    // =====================================================================================
    // [BUTTON] [CARLINK]
    // =====================================================================================

    public static void button(String what) {
        Forensics.log("BUTTON", what);
    }

    public static void key(String where, android.view.KeyEvent ke) {
        if (ke == null) return;
        Forensics.log("BUTTON", where + ": " + android.view.KeyEvent.keyCodeToString(ke.getKeyCode())
                + (ke.getAction() == android.view.KeyEvent.ACTION_DOWN ? " down" : ke.getAction() == android.view.KeyEvent.ACTION_UP ? " up" : " action " + ke.getAction())
                + (ke.getRepeatCount() > 0 ? " repeat " + ke.getRepeatCount() : "")
                + (ke.isLongPress() ? " LONG" : "") + " (scan " + ke.getScanCode() + ", device " + ke.getDeviceId() + ")");
    }

    public static void carLink(Intent intent) {
        if (intent == null) return;
        Forensics.log("CARLINK", "command " + intent.getStringExtra("cmd") + extras(intent.getExtras(), "cmd"));
    }

    // =====================================================================================
    // [TUNE] [SIGNAL]
    // =====================================================================================

    /** Someone asked the stereo for a station ("tune 97.3", "seek up", "band FM2"). */
    public static void asked(String what) {
        if (!Forensics.on()) return;
        sAskedWhat = what;
        sAskedAt = SystemClock.elapsedRealtime();
        Forensics.log("TUNE", "asked the stereo: " + what + " (now on " + freqText(sFreq) + ")");
    }

    /** The stereo reports a frequency (every report; only changes are logged). */
    public static void freq(int khz) {
        if (!Forensics.on() || khz <= 0 || khz == sFreq) return;
        long now = SystemClock.elapsedRealtime();
        String asked = sAskedWhat;
        long askedAt = sAskedAt;
        if (asked != null && now - askedAt < ASK_WINDOW_MS) {
            Forensics.log("TUNE", "stereo now on " + freqText(khz) + " " + (now - askedAt) + " ms after: " + asked);
        } else {
            Forensics.log("TUNE", "stereo now on " + freqText(khz) + " (not asked by this app: stereo's own radio, a seek still running, or startup)");
        }
        sAskedWhat = null;
        sFreq = khz;
        sTunedAt = now;
        sNameSeen = sTextSeen = sStereoSeen = false;
    }

    public static void name(String name) {
        if (!Forensics.on() || sNameSeen || name == null || name.trim().isEmpty() || sTunedAt == 0) return;
        sNameSeen = true;
        Forensics.log("TUNE", "first station name " + since() + ": [" + name.trim() + "]");
    }

    public static void text(String text) {
        if (!Forensics.on() || sTextSeen || text == null || text.trim().isEmpty() || sTunedAt == 0) return;
        sTextSeen = true;
        Forensics.log("TUNE", "first song text " + since() + ": [" + text.trim() + "]");
    }

    public static void stereo(boolean stereo) {
        if (!Forensics.on()) return;
        if (!sStereoSeen && sTunedAt != 0) {
            sStereoSeen = true;
            Forensics.log("TUNE", "first stereo report " + since() + ": " + (stereo ? "stereo" : "mono"));
        }
        if (sStereo == null || sStereo != stereo) {
            sStereo = stereo;
            Forensics.logChange("stereo", "SIGNAL", (stereo ? "STEREO" : "mono") + " on " + freqText(sFreq));
        }
    }

    /** Signal from the chip (real) or the bars estimated from stereo + RDS. */
    public static void bars(int bars, boolean real, String detail) {
        if (!Forensics.on() || bars == sBars) return;
        sBars = bars;
        sBarsReal = real;
        Forensics.log("SIGNAL", bars + "/5 bars " + (real ? "(measured" : "(estimated") + (detail == null ? ")" : ", " + detail + ")")
                + " on " + freqText(sFreq));
    }

    private static String since() {
        return (SystemClock.elapsedRealtime() - sTunedAt) + " ms after reaching " + freqText(sFreq);
    }

    // =====================================================================================
    // [FREEZE]
    // =====================================================================================

    private static volatile long sPong;

    private static void startWatchdog() {
        sWatchdog = new Thread(() -> {
            Thread main = Looper.getMainLooper().getThread();
            while (sRunning && !Thread.currentThread().isInterrupted()) {
                try {
                    final long sent = SystemClock.uptimeMillis();
                    sPong = 0;
                    MAIN.post(() -> sPong = SystemClock.uptimeMillis());
                    Thread.sleep(FREEZE_MS);
                    if (sPong == 0 && sRunning) {
                        StackTraceElement[] stack = main.getStackTrace();
                        long waited = 0;
                        while (sPong == 0 && sRunning && waited < 60_000) {
                            Thread.sleep(50);
                            waited += 50;
                        }
                        long took = (sPong == 0 ? SystemClock.uptimeMillis() : sPong) - sent;
                        Forensics.log("FREEZE", "screen stuck " + took + " ms" + (sPong == 0 ? " (still stuck after 60 s)" : "")
                                + " | busy in: " + stackText(stack));
                    }
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable ignored) {
                }
            }
        }, "forensics-watchdog");
        sWatchdog.setDaemon(true);
        sWatchdog.start();
    }

    private static String stackText(StackTraceElement[] st) {
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (StackTraceElement e : st) {
            if (n++ >= 14) break;
            if (b.length() > 0) b.append(" < ");
            String c = e.getClassName();
            b.append(c.substring(c.lastIndexOf('.') + 1)).append('.').append(e.getMethodName())
                    .append(':').append(e.getLineNumber());
        }
        return b.toString();
    }

    // =====================================================================================
    // [HEALTH]
    // =====================================================================================

    private static void health() {
        if (!sRunning) return;
        try {
            StringBuilder b = new StringBuilder();
            b.append(freqText(sFreq));
            Boolean st = sStereo;
            b.append(st == null ? " stereo?" : st ? " stereo" : " mono");
            if (sBars >= 0) b.append(' ').append(sBars).append("/5").append(sBarsReal ? "" : "~");
            b.append(" | net ").append(Forensics.net());
            b.append(" | ").append(memory());
            b.append(" | threads ").append(threadCount());
            String temp = cpuTemp();
            if (temp != null) b.append(" | cpu ").append(temp);
            String load = readLine("/proc/loadavg");
            if (load != null) b.append(" | load ").append(load.split(" ").length >= 3 ? load.substring(0, nthSpace(load, 3)) : load);
            try {
                AudioManager am = (AudioManager) sApp.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) b.append(" | ").append(soundState(am));
            } catch (Throwable ignored) {}
            b.append(" | stereo up ").append(dur(SystemClock.elapsedRealtime()));
            Forensics.log("HEALTH", b.toString());
        } catch (Throwable t) {
            Forensics.log("HEALTH", "snapshot failed: " + Forensics.why(t));
        }
    }

    public static String memory() {
        Runtime r = Runtime.getRuntime();
        long used = (r.totalMemory() - r.freeMemory()) / (1024 * 1024);
        return "memory java " + used + "/" + r.maxMemory() / (1024 * 1024) + " MB, native "
                + android.os.Debug.getNativeHeapAllocatedSize() / (1024 * 1024) + " MB";
    }

    private static int threadCount() {
        String[] t = new File("/proc/self/task").list();
        return t != null ? t.length : Thread.activeCount();
    }

    private static String cpuTemp() {
        for (int i = 0; i < 4; i++) {
            String v = readLine("/sys/class/thermal/thermal_zone" + i + "/temp");
            if (v == null) continue;
            try {
                long t = Long.parseLong(v.trim());
                if (t > 1000) t /= 1000;
                if (t > 0 && t < 150) return t + "C";
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    /** Files Android would not let us read: not tried again (each refusal is an Android warning). */
    private static final java.util.Set<String> sUnreadable = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static String readLine(String path) {
        if (sUnreadable.contains(path)) return null;
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            return r.readLine();
        } catch (Throwable e) {
            sUnreadable.add(path);
            return null;
        }
    }

    private static int nthSpace(String s, int n) {
        int i = -1;
        for (int k = 0; k < n; k++) {
            i = s.indexOf(' ', i + 1);
            if (i < 0) return s.length();
        }
        return i;
    }

    // =====================================================================================
    // [SETTING]
    // =====================================================================================

    private static void watchSettings() {
        for (final String file : new String[]{"RadioPresets", "ThemePrefs"}) {
            final SharedPreferences p = sApp.getSharedPreferences(file, Context.MODE_PRIVATE);
            final Map<String, Object> snap = new HashMap<>(p.getAll());
            SharedPreferences.OnSharedPreferenceChangeListener l = (prefs, key) -> {
                if (key == null) return;
                Object now = prefs.getAll().get(key);
                Object before = snap.put(key, now);
                if (now == null) snap.remove(key);
                if (key.contains("last_freq") || key.contains("last_band")) return; // every tune: [TUNE] has it
                if (before == null ? now == null : before.equals(now)) return;
                Forensics.log("SETTING", file + ": " + key + " " + shortValue(before) + " -> " + shortValue(now));
            };
            p.registerOnSharedPreferenceChangeListener(l);
            sPrefWatch.add(new Object[]{p, l, snap});
        }
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    public static String freqText(int khz) {
        if (khz <= 0) return "nothing yet";
        return khz < 2000 ? khz + " kHz" : String.format(Locale.US, "%.1f MHz", khz / 1000.0);
    }

    private static String dur(long ms) {
        long s = ms / 1000;
        if (s < 120) return s + " s";
        long m = s / 60;
        if (m < 120) return m + " min";
        return (m / 60) + " h " + (m % 60) + " min";
    }

    private static String shortValue(Object v) {
        if (v == null) return "(none)";
        String s = String.valueOf(v);
        return s.length() > 80 ? s.substring(0, 77) + "..." : s;
    }

    private static String extras(Bundle b, String skip) {
        if (b == null) return "";
        StringBuilder s = new StringBuilder();
        for (String k : new TreeSet<>(b.keySet())) {
            if (k.equals(skip)) continue;
            s.append(s.length() == 0 ? " (" : ", ").append(k).append('=').append(shortValue(b.get(k)));
        }
        return s.length() == 0 ? "" : s.append(')').toString();
    }

    private static String streamName(int s) {
        switch (s) {
            case AudioManager.STREAM_VOICE_CALL: return "call";
            case AudioManager.STREAM_SYSTEM: return "system";
            case AudioManager.STREAM_RING: return "ring";
            case AudioManager.STREAM_MUSIC: return "media";
            case AudioManager.STREAM_ALARM: return "alarm";
            case AudioManager.STREAM_NOTIFICATION: return "notification";
            case 6: return "bluetooth-call";
            case 9: return "accessibility";
            case 10: return "navigation/assistant";
            default: return "stream " + s;
        }
    }

    private static String phoneMode(int m) {
        switch (m) {
            case AudioManager.MODE_NORMAL: return "phone idle";
            case AudioManager.MODE_RINGTONE: return "PHONE RINGING";
            case AudioManager.MODE_IN_CALL: return "IN A CALL";
            case AudioManager.MODE_IN_COMMUNICATION: return "IN A VOICE/VIDEO CALL";
            default: return "phone mode " + m;
        }
    }

    private static String usageName(int u) {
        switch (u) {
            case 1: return "media";
            case 2: return "phone call";
            case 3: return "call tones";
            case 4: return "alarm";
            case 5: case 7: case 8: case 9: case 10: return "notification";
            case 6: return "ringtone";
            case 11: return "accessibility";
            case 12: return "navigation voice";
            case 13: return "system sounds";
            case 14: return "game";
            case 16: return "assistant";
            default: return "usage " + u;
        }
    }
}
