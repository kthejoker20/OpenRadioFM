package com.example.openradiofm.ui.main;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;

import java.util.Locale;

/**
 * Personal build: the internet stream row at the bottom of the top middle box.
 * Off: "Internet stream available" + an OFF button. On: the button turns green, the text flashes
 * "Buffering…" until sound starts, then reads "Streaming · AAC 64k · 12 MB", and the band label says
 * "FM off". The row only shows on stations whose stream was found; each station is looked up once,
 * two seconds after the dial settles, and never while the stream is off and there is no internet.
 */
final class StreamRow {
    private static final long TICK_MS = 500L, SETTLE_MS = 2000L;
    private static final int GREEN = 0xFF2E7D32;

    /** True while the stream is on (loading or playing): the band label shows "FM off". */
    static volatile boolean sActive;
    /** A stream song title went down the radio text path: clear it when the stream stops. */
    static volatile boolean sTitleShown;

    private static StreamRow sRow;

    private final MainActivity a;
    private final View row;
    private final TextView status, button;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Stream lookups wait for GPS and websites: one at a time on their own thread, so the shared
     *  workers stay free for logos and song names while the dial is moving. */
    private static final java.util.concurrent.ExecutorService LOOKUPS =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "OpenRadioFM-streams");
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });

    private volatile int khz = -1;
    private long settledAt;
    private boolean lookedUp;
    private StationStreams.Found found;
    private boolean flash;
    /** The station name used by the last lookup, whether its answer is in, and whether it was redone
     *  once the name came in (a shared frequency is guessed without it). */
    private String lookupPs = "";
    private boolean resultIn, psChecked;
    private boolean lastActive;

    private StreamRow(MainActivity a, View row, TextView status, TextView button) {
        this.a = a;
        this.row = row;
        this.status = status;
        this.button = button;
        button.setOnClickListener(v -> toggle());
    }

    /** Wires the row if this layout has it, and starts its half-second tick. */
    static void install(MainActivity a) {
        View row = a.findViewById(com.example.openradiofm.R.id.rowStream);
        TextView status = a.findViewById(com.example.openradiofm.R.id.tvStreamStatus);
        TextView button = a.findViewById(com.example.openradiofm.R.id.btnStreamToggle);
        if (sRow != null) sRow.handler.removeCallbacksAndMessages(null);
        sRow = null;
        if (row == null || status == null || button == null) return;
        sRow = new StreamRow(a, row, status, button);
        sRow.handler.post(sRow.tick);
        askLocationOnce(a);
    }

    /** Activity paused: the half-second tick stops (nothing on screen to update). */
    static void pause(MainActivity a) {
        StreamRow r = sRow;
        if (r != null && r.a == a) r.handler.removeCallbacks(r.tick);
    }

    /** Activity back in front: the tick runs again (one tick, never two). */
    static void resume(MainActivity a) {
        StreamRow r = sRow;
        if (r == null || r.a != a) return;
        r.handler.removeCallbacks(r.tick);
        r.handler.post(r.tick);
    }

    /** Activity destroyed: stop the tick and let go of it (the static would keep it alive). */
    static void release(MainActivity a) {
        StreamRow r = sRow;
        if (r == null || r.a != a) return;
        r.handler.removeCallbacksAndMessages(null);
        sRow = null;
    }

    /** Location tells which station is on a frequency away from home: asked once; a "no" is respected. */
    private static void askLocationOnce(MainActivity a) {
        try {
            if (android.os.Build.VERSION.SDK_INT < 23 || FccStations.canLocate(a)) return;
            android.content.SharedPreferences p = a.getSharedPreferences("station_streams", android.content.Context.MODE_PRIVATE);
            if (p.getBoolean("asked_location", false)) return;
            p.edit().putBoolean("asked_location", true).apply();
            a.requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, 7301);
        } catch (Exception ignored) {}
    }

    /** The LIVE icon and the row's button do the same thing. */
    static boolean toggleFrom(MainActivity a) {
        if (sRow == null || sRow.a != a) return false;
        sRow.toggle();
        return true;
    }

    /** Location was just allowed: look the station on now up again, with the car's position. */
    static void recheck(MainActivity a) {
        StreamRow r = sRow;
        if (r == null || r.a != a || !FccStations.canLocate(a)) return;
        r.lookedUp = false;
        r.resultIn = false;
        r.settledAt = SystemClock.elapsedRealtime() - SETTLE_MS;
    }

    /** The stream address failed: forget it, so the station is looked up again. */
    static void urlFailed(MainActivity a) {
        StreamRow r = sRow;
        if (r == null || r.a != a) return;
        if (r.found != null) StationStreams.forget(a, r.found.call, r.found.url);
        r.found = null;
        r.lookedUp = false;
        r.settledAt = SystemClock.elapsedRealtime();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (a.isFinishing() || a.isDestroyed()) return;
            try {
                follow();
                refresh();
            } catch (Exception ignored) {}
            handler.postDelayed(this, TICK_MS);
        }
    };

    /** Notices a new station, and looks its stream up once the dial has settled. */
    private void follow() {
        int now = a.mLastFreq;
        boolean fm = a.mCurrentBand >= 0 && a.mCurrentBand <= 2 && now >= 87000 && now <= 108100;
        if (now != khz) {
            khz = now;
            settledAt = SystemClock.elapsedRealtime();
            lookedUp = false;
            found = null;
            resultIn = false;
            psChecked = false;
            lookupPs = "";
        }
        // Looked up before the station name came in: once it does, look again (once), in case it
        // names the other station on a shared frequency. Same station = the remembered stream, instant.
        String psNow = a.mLastPs == null ? "" : a.mLastPs.trim();
        if (resultIn && !psChecked && lookupPs.isEmpty() && !psNow.isEmpty()) {
            psChecked = true;
            lookedUp = false;
            resultIn = false;
            settledAt = SystemClock.elapsedRealtime() - SETTLE_MS;
        }
        if (!fm || lookedUp || SystemClock.elapsedRealtime() - settledAt < SETTLE_MS) return;
        lookedUp = true;
        final int want = khz;
        final String ps = psNow;
        lookupPs = psNow;
        final android.content.Context app = a.getApplicationContext();
        LOOKUPS.execute(() -> {
            if (want != khz) { // already tuned away while waiting in line: skip it
                handler.post(() -> { if (want == khz) lookedUp = false; });
                return;
            }
            // Which station (FCC list + position, or the home table), then its remembered stream, then
            // the internet - only when nothing is remembered, not recently found missing, and online.
            String call = StationStreams.callFor(app, want, ps, null);
            StationStreams.Found f = call == null ? null : StationStreams.cached(app, call);
            boolean retryLater = false;
            if (f == null && call != null && !StationStreams.knownNone(app, call)) {
                if (StationStreams.online(app)) f = StationStreams.lookup(app, call, want);
                else retryLater = true;
            }
            final StationStreams.Found ff = f;
            final boolean again = retryLater;
            handler.post(() -> {
                if (want != khz) return;
                resultIn = true;
                // A redo that found nothing keeps the first answer rather than hiding the row.
                if (ff != null || !psChecked) found = ff;
                if (again) { // no internet now: try again in about 30 s
                    lookedUp = false;
                    settledAt = SystemClock.elapsedRealtime() + 28_000L;
                }
            });
        });
    }

    private void refresh() {
        OnlineStreamManager osm = a.mOnlineStreamManager;
        boolean loading = osm != null && osm.isLoading();
        boolean playing = osm != null && osm.isPlaying();
        boolean active = loading || playing;
        sActive = active;
        if (active != lastActive) {
            lastActive = active;
            if (!active && sTitleShown) clearStreamTitle();
            try {
                if (a.getUiController() != null) a.getUiController().updateBandIndicator(a.mCurrentBand);
            } catch (Exception ignored) {}
        }

        int fg = a.ivBandIndicator != null ? a.ivBandIndicator.getCurrentTextColor() : Color.WHITE;
        status.setTextColor(fg);
        if (!active && found == null) {
            row.setVisibility(View.GONE);
            return;
        }
        row.setVisibility(View.VISIBLE);
        if (active) {
            styleButton(true, fg);
            if (loading) {
                flash = !flash;
                MainActivity.setTextIfChanged(status, "Buffering…");
                status.setAlpha(flash ? 1f : 0.25f);
            } else {
                status.setAlpha(1f);
                String fmt = osm.getFormatLabel();
                // The green ON and "FM off" already say it streams: the line is what it costs.
                MainActivity.setTextIfChanged(status, (fmt.isEmpty() ? "" : fmt + " · ")
                        + megabytes(osm.getBytesUsed()) + " used");
            }
        } else {
            styleButton(false, fg);
            status.setAlpha(1f);
            MainActivity.setTextIfChanged(status, "Internet stream available");
        }
    }

    /** Stream off: take its last song off the screen; FM's radio text takes over from here. */
    private void clearStreamTitle() {
        sTitleShown = false;
        try {
            if (a.mEngine instanceof com.example.openradiofm.data.source.MT8163Engine) {
                com.example.openradiofm.data.source.RadioEngineCallback cb =
                        ((com.example.openradiofm.data.source.MT8163Engine) a.mEngine).getCallback();
                if (cb != null) cb.onRdsText("");
            }
        } catch (Exception ignored) {}
    }

    private void toggle() {
        OnlineStreamManager osm = a.mOnlineStreamManager;
        if (osm == null) return;
        if (osm.isPlaying() || osm.isLoading()) {
            osm.stopStream();
        } else if (found != null) {
            osm.setStreamHint(found.codec, found.kbps);
            osm.startStream(found.url);
        } else {
            a.showToast("No internet stream found for this station");
        }
        refresh();
    }

    private Boolean styledOn;
    private int styledFg;

    private void styleButton(boolean on, int fg) {
        if (styledOn != null && styledOn == on && styledFg == fg) return;
        styledOn = on;
        styledFg = fg;
        float dp = a.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(12 * dp);
        if (on) {
            bg.setColor(GREEN);
            button.setTextColor(Color.WHITE);
            MainActivity.setTextIfChanged(button, "ON");
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(Math.round(2 * dp), fg);
            button.setTextColor(fg);
            MainActivity.setTextIfChanged(button, "OFF");
        }
        button.setBackground(bg);
    }

    static String megabytes(long bytes) {
        double mb = bytes / 1_000_000.0;
        return mb < 10 ? String.format(Locale.US, "%.1f MB", mb) : String.format(Locale.US, "%d MB", Math.round(mb));
    }
}
