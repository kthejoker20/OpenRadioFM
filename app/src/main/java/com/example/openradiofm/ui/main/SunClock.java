package com.example.openradiofm.ui.main;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;

import java.util.TimeZone;

/**
 * Whether the sun is down where the car is. Used so the headlights only switch to Night Mode after
 * sunset: on the Equinox the stereo reports the lights on whenever the headlight switch is on
 * Automatic, even in daylight.
 *
 * Location: the stereo's last GPS fix when location access is allowed (kept for the next start),
 * else a guess from the time zone (longitude from the UTC offset, latitude 40°N), good to well
 * under an hour across the continental US.
 */
final class SunClock {
    private static final String PREFS = "StereoExtras";
    private static final String KEY_LAT = "sun_lat";
    private static final String KEY_LON = "sun_lon";

    private SunClock() {}

    static boolean sunDown(Context context) {
        double[] where = location(context);
        return elevation(System.currentTimeMillis(), where[0], where[1]) < -0.833;
    }

    private static double[] location(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Location fix = lastFix(context);
        if (fix != null) {
            prefs.edit().putFloat(KEY_LAT, (float) fix.getLatitude()).putFloat(KEY_LON, (float) fix.getLongitude()).apply();
            return new double[]{fix.getLatitude(), fix.getLongitude()};
        }
        if (prefs.contains(KEY_LAT)) {
            return new double[]{prefs.getFloat(KEY_LAT, 40f), prefs.getFloat(KEY_LON, 0f)};
        }
        double offsetHours = TimeZone.getDefault().getRawOffset() / 3_600_000.0;
        return new double[]{40.0, offsetHours * 15.0};
    }

    private static Location lastFix(Context context) {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        try {
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            Location best = null;
            for (String provider : lm.getProviders(false)) {
                Location l = lm.getLastKnownLocation(provider);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** The sun's height above the horizon in degrees (low-precision solar position, about 0.1°). */
    static double elevation(long utcMillis, double latDeg, double lonDeg) {
        double d = utcMillis / 86_400_000.0 + 2440587.5 - 2451545.0;
        double g = Math.toRadians(357.529 + 0.98560028 * d);
        double q = 280.459 + 0.98564736 * d;
        double l = Math.toRadians(q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g));
        double e = Math.toRadians(23.439 - 0.00000036 * d);
        double ra = Math.atan2(Math.cos(e) * Math.sin(l), Math.cos(l));
        double dec = Math.asin(Math.sin(e) * Math.sin(l));
        double gmstDeg = (18.697374558 + 24.06570982441908 * d) * 15.0;
        double ha = Math.toRadians(gmstDeg + lonDeg) - ra;
        double lat = Math.toRadians(latDeg);
        return Math.toDegrees(Math.asin(Math.sin(lat) * Math.sin(dec) + Math.cos(lat) * Math.cos(dec) * Math.cos(ha)));
    }
}
