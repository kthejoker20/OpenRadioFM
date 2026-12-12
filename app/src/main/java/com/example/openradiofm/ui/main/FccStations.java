package com.example.openradiofm.ui.main;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Personal build: which FM station is on a frequency where the car is, from the FCC's list of every
 * licensed full-power US FM station (assets/fcc_fm.csv: kHz, lat, lon, call letters, class), built into
 * the app so it works anywhere without internet and without any company's directory.
 */
final class FccStations {
    private static final String TAG = "FccStations";
    /** A position older than this is refreshed (for the next lookup) with one GPS fix. */
    private static final long STALE_MS = 15 * 60 * 1000L;

    static final class Station {
        final int khz;
        final double lat, lon;
        final String call, cls;

        Station(int khz, double lat, double lon, String call, String cls) {
            this.khz = khz;
            this.lat = lat;
            this.lon = lon;
            this.call = call;
            this.cls = cls;
        }
    }

    private static volatile List<Station> sAll;

    private FccStations() {}

    /** Typical service reach by FCC class, km (where the station is normally listenable). */
    static double reachKm(String cls) {
        switch (cls) {
            case "A": case "A1": case "AA": return 28;
            case "B1": return 44;
            case "B": return 65;
            case "C3": return 39;
            case "C2": return 52;
            case "C1": return 72;
            case "C0": return 83;
            case "C": return 92;
            case "D": return 10;
            default: return 30;
        }
    }

    /** Stations on {@code khz} that can be heard at (lat, lon), likeliest first (distance against reach). */
    static List<Station> near(Context ctx, int khz, double lat, double lon) {
        List<Station> out = new ArrayList<>();
        List<double[]> scores = new ArrayList<>();
        for (Station s : all(ctx)) {
            if (Math.abs(s.khz - khz) > 50) continue;
            double d = km(lat, lon, s.lat, s.lon);
            double r = reachKm(s.cls);
            if (d > r * 2.5) continue; // fringe listening at most
            double score = d / r;
            int i = 0;
            while (i < scores.size() && scores.get(i)[0] <= score) i++;
            scores.add(i, new double[]{score});
            out.add(i, s);
        }
        return out;
    }

    static double km(double lat1, double lon1, double lat2, double lon2) {
        double p = Math.PI / 180;
        double a = 0.5 - Math.cos((lat2 - lat1) * p) / 2
                + Math.cos(lat1 * p) * Math.cos(lat2 * p) * (1 - Math.cos((lon2 - lon1) * p)) / 2;
        // Rounding can push [a] a hair outside [0, 1] for (anti)podal points: asin(sqrt) would be NaN.
        a = Math.max(0.0, Math.min(1.0, a));
        return 12742 * Math.asin(Math.sqrt(a));
    }

    static List<Station> all(Context ctx) {
        List<Station> list = sAll;
        if (list != null) return list;
        synchronized (FccStations.class) {
            if (sAll != null) return sAll;
            List<Station> l = new ArrayList<>(12500);
            try (BufferedReader r = new BufferedReader(new InputStreamReader(ctx.getAssets().open("fcc_fm.csv"), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("#") || line.isEmpty()) continue;
                    String[] f = line.split(",");
                    if (f.length < 5) continue;
                    l.add(new Station(Integer.parseInt(f[0]), Double.parseDouble(f[1]), Double.parseDouble(f[2]), f[3], f[4]));
                }
            } catch (Exception e) {
                Log.w(TAG, "FCC table: " + e.getMessage());
            }
            sAll = l;
            return l;
        }
    }

    // ------------------------------------------------------------------ the car's position

    static boolean canLocate(Context ctx) {
        if (android.os.Build.VERSION.SDK_INT < 23) return true; // granted at install
        return ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * The newest known position of the car (GPS or network), or null. When there is none, or it is old,
     * asks for a fresh fix and waits up to {@code waitMs} for it (call off the main thread when waiting).
     */
    @SuppressLint("MissingPermission")
    static Location carLocation(Context ctx, long waitMs) {
        if (!canLocate(ctx)) return null;
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            Location best = newest(lm);
            if (best != null && System.currentTimeMillis() - best.getTime() <= STALE_MS) return best;
            final java.util.concurrent.CountDownLatch got = new java.util.concurrent.CountDownLatch(1);
            final Location[] fresh = new Location[1];
            // A full listener, not a lambda: Android 9 calls onStatusChanged / onProviderEnabled too,
            // and a lambda has no such methods there (AbstractMethodError, the app would close).
            LocationListener listener = new LocationListener() {
                @Override public void onLocationChanged(Location l) {
                    if (fresh[0] == null) fresh[0] = l;
                    got.countDown();
                }
                @Override public void onStatusChanged(String provider, int status, android.os.Bundle extras) {}
                @Override public void onProviderEnabled(String provider) {}
                @Override public void onProviderDisabled(String provider) {}
            };
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                try {
                    if (lm.isProviderEnabled(p)) lm.requestSingleUpdate(p, listener, Looper.getMainLooper());
                } catch (Exception ignored) {}
            }
            if (waitMs > 0 && Looper.myLooper() != Looper.getMainLooper()) {
                try {
                    got.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                } finally {
                    // Always: one provider answering (network) left the other (GPS) still running, and
                    // nothing yet (indoors) would pile GPS requests up on every station change.
                    try { lm.removeUpdates(listener); } catch (Exception ignored) {}
                }
            }
            if (fresh[0] != null) return fresh[0];
            // No fresh fix in time: an old position is still better than the home table far from home.
            return best;
        } catch (Exception e) {
            Log.w(TAG, "location: " + e.getMessage());
            return null;
        }
    }

    @SuppressLint("MissingPermission")
    private static Location newest(LocationManager lm) {
        Location best = null;
        for (String p : lm.getProviders(true)) {
            Location l = lm.getLastKnownLocation(p);
            if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
        }
        return best;
    }
}
