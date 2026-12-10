package com.example.openradiofm.ui.main;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Personal build: a step-by-step log of every song cover, from the web lookup to the big background,
 * written to cover_debug_log.txt next to rds_text_log.txt (kept under 500 KB, the older half in
 * cover_debug_log.old.txt). Says whether a missing cover was the network, the web site, or the app.
 */
public final class Forensics {
    private Forensics() {}

    /**
     * Personal build: switched by the power button (green = on), kept between restarts. Off: nothing is
     * written (this log or rds_text_log.txt), no Android log is read, crashes are left to Android.
     */
    private static volatile boolean ENABLED = false;
    private static final String PREFS = "debug_log", KEY = "on";

    public static boolean on() { return ENABLED; }

    /** The saved switch, read once the app's context is known. */
    public static void load(Context context) {
        if (context == null) return;
        sApp = context.getApplicationContext();
        ENABLED = sApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false);
    }

    /** The power button: turns the debug logs on or off and remembers it. */
    public static void setOn(Context context, boolean on) {
        ENABLED = on;
        if (context != null) {
            sApp = context.getApplicationContext();
            sApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply();
        }
        if (on) {
            init(sApp, sDir);
            log("APP", "debug log switched on | net " + net());
        }
    }

    private static volatile File sDir;
    private static volatile Context sApp;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private static volatile boolean sAppLogStarted;

    /**
     * Where to write; set once the logo folder is known. The first call also starts copying the app's
     * own Android warnings and errors into the log, and records any crash with its full stack.
     */
    public static void init(Context context, File dir) {
        if (context != null) sApp = context.getApplicationContext();
        if (dir != null) sDir = dir;
        if (!ENABLED) return;
        if (sAppLogStarted || dir == null) return;
        sAppLogStarted = true;
        catchCrashes();
        copyAppWarnings();
    }

    /** A crash: written at once (the process is about to end), then Android handles it as before. */
    private static void catchCrashes() {
        final Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                File dir = sDir;
                if (dir != null) {
                    try (FileWriter w = new FileWriter(new File(dir, "cover_debug_log.txt"), true)) {
                        w.write(new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                                + "  [CRASH] in thread " + thread.getName() + ": " + sw + "\n");
                    }
                }
            } catch (Throwable ignored) {
            }
            if (before != null) before.uncaughtException(thread, e);
        });
    }

    /** The app's own log lines at warning level and above (an app may read its own), as [ANDROID] lines. */
    private static void copyAppWarnings() {
        Thread t = new Thread(() -> {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-v", "time", "-T", "1",
                        "--pid=" + android.os.Process.myPid(), "*:W"});
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (!line.startsWith("---------")) log("ANDROID", line);
                    }
                }
            } catch (Exception e) {
                log("APP", "could not read the app's Android log: " + why(e));
            }
        }, "forensics-logcat");
        t.setDaemon(true);
        t.start();
    }

    /** One timestamped line: [area] what happened. */
    public static void log(String area, String what) {
        if (!ENABLED) return;
        final File dir = sDir;
        if (dir == null) return;
        final String line = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                + "  [" + area + "] " + what + "\n";
        IO.execute(() -> {
            try {
                File f = new File(dir, "cover_debug_log.txt");
                if (f.length() > 500_000) {
                    File old = new File(dir, "cover_debug_log.old.txt");
                    old.delete();
                    f.renameTo(old);
                }
                try (FileWriter w = new FileWriter(f, true)) {
                    w.write(line);
                }
            } catch (Exception ignored) {
            }
        });
    }

    /** The network as Android sees it now: "wifi validated", "cellular no-internet", "none". */
    public static String net() {
        if (!ENABLED) return "";
        Context c = sApp;
        if (c == null) return "unknown";
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "unknown";
            Network n = cm.getActiveNetwork();
            if (n == null) return "none";
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null) return "connected (no details)";
            String kind = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cellular"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) ? "bluetooth"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "ethernet"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? "vpn" : "other";
            boolean internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            boolean validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            return kind + (validated ? " validated" : internet ? " not-validated" : " no-internet")
                    + " down=" + caps.getLinkDownstreamBandwidthKbps() + "kbps";
        } catch (Exception e) {
            return "unknown (" + e.getClass().getSimpleName() + ")";
        }
    }

    /** A throwable and its causes on one line. */
    public static String why(Throwable t) {
        StringBuilder b = new StringBuilder();
        int depth = 0;
        while (t != null && depth++ < 4) {
            if (b.length() > 0) b.append(" <- ");
            b.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
            t = t.getCause();
        }
        return b.toString();
    }
}
