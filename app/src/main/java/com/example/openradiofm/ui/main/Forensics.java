package com.example.openradiofm.ui.main;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Personal build: the one debug log, radio_debug_log.txt in the logo folder (kept under 1 MB, the older
 * part in radio_debug_log.old.txt). What each station sends ([RDS-IN] by where it came from, [RDS] what
 * the screen read), what the screen shows and why ([SHOW]), and every song cover from the web lookup to
 * the big background. Says whether a missing song or cover was the station, the network, or the app.
 */
public final class Forensics {
    private Forensics() {}

    static final String FILE = "radio_debug_log.txt", OLD_FILE = "radio_debug_log.old.txt";
    /** Personal build: a file this big starts over (the last one kept as OLD_FILE): a whole day's drives. */
    static final long MAX_BYTES = 8_000_000L;

    private static final java.util.Map<String, String> sLast = new java.util.concurrent.ConcurrentHashMap<>();

    /** Like {@link #log}, but only when [what] differs from the last line under the same [key]. */
    public static void logChange(String key, String area, String what) {
        if (!ENABLED) return;
        String v = what == null ? "" : what;
        if (v.equals(sLast.put(key, v))) return;
        log(area, v);
    }

    /**
     * Personal build: switched by the power button (green = on), kept between restarts. Off: nothing is
     * written, no Android log is read, crashes are left to Android.
     */
    private static volatile boolean ENABLED = false;
    private static final String PREFS = "debug_log", KEY = "on";

    public static boolean on() { return ENABLED; }

    /** The saved switch, read once the app's context is known. */
    public static void load(Context context) {
        if (context == null) return;
        sApp = context.getApplicationContext();
        ENABLED = sApp.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false);
        if (sDir == null) sDir = defaultDir(sApp);
    }

    /**
     * Personal build: the same folder the screen uses (/sdcard/RadioLogos, else the app's own), so the
     * service logs too when it runs without the screen.
     */
    private static File defaultDir(Context c) {
        File legacy = new File("/sdcard/RadioLogos/");
        try {
            if ((legacy.exists() || legacy.mkdirs()) && legacy.canWrite()) return legacy;
        } catch (Exception ignored) {
        }
        File ext = c.getExternalFilesDir(null);
        File app = new File(ext != null ? ext : c.getFilesDir(), "RadioLogos");
        try { app.mkdirs(); } catch (Exception ignored) {}
        return app;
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
        else {
            DeepForensics.stop();
            // Off means off: no logcat reader left running, and no remembered lines (a later "on"
            // logs the current state again instead of skipping it as unchanged).
            stopAppWarnings();
            sLast.clear();
            // Personal build: switched off, the file is finished and closed, so a copy of it (an upload
            // to Drive) reads the whole of it; one made while the file was open came back with junk.
            final File dir = sDir;
            IO.execute(() -> {
                if (dir != null) {
                    try {
                        if (sOut == null) sOut = new java.io.FileOutputStream(new File(dir, FILE), true);
                        sOut.write((new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                                + "  [APP] debug log switched off\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    } catch (Exception ignored) {
                    }
                }
                close();
            });
        }
    }

    private static volatile File sDir;
    private static volatile Context sApp;
    private static final java.util.concurrent.ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor();

    /** The open log file (written only on IO), and whether a save to storage is already due. */
    private static java.io.FileOutputStream sOut;
    private static boolean sSyncDue;
    /** At most this long between a line being written and it being safe on storage if the power is cut. */
    private static final long SYNC_MS = 2000;

    private static volatile boolean sAppLogStarted;

    /**
     * Where to write; set once the logo folder is known. The first call also starts copying the app's
     * own Android warnings and errors into the log, and records any crash with its full stack.
     */
    public static void init(Context context, File dir) {
        if (context != null) sApp = context.getApplicationContext();
        if (dir != null) sDir = dir;
        if (!ENABLED || sDir == null) return;
        DeepForensics.start(sApp);
        if (!sAppLogStarted) {
            sAppLogStarted = true;
            catchCrashes(); // once per process: it chains to Android's handler
        }
        copyAppWarnings(); // (re)started on every switch-on; a no-op while one is running
    }

    /** The folder the log files are in, or null before the app's context is known. */
    static File dir() { return sDir; }

    /** Personal build: everything written so far onto storage now (the stereo is shutting down). */
    static void flushNow() {
        try {
            IO.submit(Forensics::sync).get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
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
                    try (java.io.FileOutputStream w = new java.io.FileOutputStream(new File(dir, FILE), true)) {
                        w.write((new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                                + "  [CRASH] in thread " + thread.getName() + ": " + sw + "\n")
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        w.getFD().sync();
                    }
                }
            } catch (Throwable ignored) {
            }
            if (before != null) before.uncaughtException(thread, e);
        });
    }

    /** The app's own log lines at warning level and above (an app may read its own), as [ANDROID] lines. */
    private static synchronized void copyAppWarnings() {
        if (sLogcat != null) return; // already copying
        final Process p;
        try {
            p = Runtime.getRuntime().exec(new String[]{"logcat", "-v", "time", "-T", "1",
                    "--pid=" + android.os.Process.myPid(), "*:W"});
        } catch (Exception e) {
            log("APP", "could not read the app's Android log: " + why(e));
            return;
        }
        sLogcat = p;
        Thread t = new Thread(() -> {
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (!line.startsWith("---------")) log("ANDROID", line);
                }
            } catch (Exception e) {
                log("APP", "could not read the app's Android log: " + why(e)); // (nothing when off)
            } finally {
                synchronized (Forensics.class) {
                    if (sLogcat == p) sLogcat = null;
                }
                try { p.destroy(); } catch (Exception ignored) {}
            }
        }, "forensics-logcat");
        t.setDaemon(true);
        t.start();
    }

    /** The running logcat copy, or null. */
    private static Process sLogcat;

    /** Switched off: end the logcat process (its reader thread then ends too). */
    private static synchronized void stopAppWarnings() {
        Process p = sLogcat;
        sLogcat = null;
        if (p != null) {
            try { p.destroy(); } catch (Exception ignored) {}
        }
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
                File f = new File(dir, FILE);
                if (f.length() > MAX_BYTES) {
                    close();
                    File old = new File(dir, OLD_FILE);
                    old.delete();
                    f.renameTo(old);
                }
                if (sOut != null && !f.exists()) close(); // deleted by hand: start a new file
                if (sOut == null) sOut = new java.io.FileOutputStream(f, true);
                sOut.write(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if (!sSyncDue) {
                    sSyncDue = true;
                    IO.schedule(Forensics::sync, SYNC_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            } catch (Exception e) {
                close();
            }
        });
    }

    /**
     * Pushes what was written onto storage. Without it the stereo can lose the end of the log when the
     * car's power is cut, and the lost part reads back as leftovers of deleted files.
     */
    private static void sync() {
        sSyncDue = false;
        try {
            if (sOut != null) sOut.getFD().sync();
        } catch (Exception e) {
            close();
        }
    }

    private static void close() {
        try {
            if (sOut != null) {
                sOut.getFD().sync();
                sOut.close();
            }
        } catch (Exception ignored) {
        }
        sOut = null;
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
