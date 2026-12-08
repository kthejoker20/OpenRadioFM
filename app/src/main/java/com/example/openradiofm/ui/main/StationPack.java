package com.example.openradiofm.ui.main;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import com.example.openradiofm.R;
import com.example.openradiofm.data.repository.RadioRepository;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Personal build: the owner's stations around Milwaukee / Hartford, WI.
 * <ul>
 *   <li>Their logos ship inside the app (the online logo service has almost no US stations) and
 *       are written to the logo folder as {@code <kHz>.png}, which the preset buttons and the
 *       background already look for. Matched by frequency, so a station saved in another slot
 *       gets its logo too.</li>
 * </ul>
 */
final class StationPack {
    private static final String TAG = "StationPack";
    private StationPack() {}

    private static int sModelFreq = -1;
    private static Object sModel;

    /** Forget the cached logo, e.g. after one was downloaded. */
    static void invalidate() {
        sModelFreq = -1;
    }

    /**
     * What to show for a station: a built-in logo (Integer resource), a logo file in the logo
     * folder (String path, downloaded or added by hand), or null.
     */
    static Object logoModel(RadioRepository repo, int freqKHz) {
        if (freqKHz == sModelFreq) return sModel;
        Object m = null;
        int res = logoRes(freqKHz);
        if (res != 0) {
            m = res;
        } else if (repo != null && freqKHz > 0) {
            try {
                m = repo.getLogoPath(freqKHz, null);
            } catch (Exception ignored) {
            }
        }
        sModelFreq = freqKHz;
        sModel = m;
        return m;
    }

    /** The built-in logo for a frequency in kHz, or 0. */
    static int logoRes(int freqKHz) {
        switch (freqKHz) {
            case 94100: return R.drawable.station_94100;  // WJJO "Solid Rock 94.1 JJO"
            case 94300: return R.drawable.station_94300;  // WYDR "94.3 Jack FM" (Neenah-Menasha)
            case 95100: return R.drawable.station_95100;  // WIIL "95 WIIL Rock"
            case 95700: return R.drawable.station_95700;  // WRIT "95.7 BIG FM"
            case 98300: return R.drawable.station_98300;  // WJMR "Jammin' 98.3"
            case 102900: return R.drawable.station_102900; // WHQG "102.9 The Hog"
            default: return 0;
        }
    }

    static void apply(MainActivity activity, RadioRepository repo, SharedPreferences presets) {
        // Night mode tints preset logos one colour by default; these logos read better in their own
        // colours. Switched off once; the setting in the app still turns it back on.
        if (presets != null && !presets.getBoolean("personal_night_logos_set", false)) {
            presets.edit().putBoolean("pref_night_logos", false)
                    .putBoolean("personal_night_logos_set", true).apply();
        }
        if (repo == null) return;
        File dir = repo.getPreferredLogoDir();
        for (int freq : new int[]{94100, 94300, 95100, 95700, 98300, 102900}) {
            File f = new File(dir, freq + ".png");
            if (f.exists() && f.length() > 0) continue;
            try (FileOutputStream out = new FileOutputStream(f)) {
                Bitmap b = BitmapFactory.decodeResource(activity.getResources(), logoRes(freq));
                b.compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (Exception ex) {
                Log.w(TAG, "logo " + freq + ": " + ex.getMessage());
            }
        }
    }
}
