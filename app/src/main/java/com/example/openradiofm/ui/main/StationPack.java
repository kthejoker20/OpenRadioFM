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
 *   <li>FM1 presets 1-6 are put back to these stations, in this order, at every start. Every
 *       other slot (FM1 7-18, the other bands) is left alone for stations added by hand.</li>
 *   <li>Their logos ship inside the app (the online logo service has almost no US stations) and
 *       are written to the logo folder as {@code <kHz>.png}, which the preset buttons and the
 *       background already look for. Matched by frequency, so a station saved in another slot
 *       gets its logo too.</li>
 * </ul>
 */
final class StationPack {
    private static final String TAG = "StationPack";
    private static final int FM1 = 0;

    /** FM1 presets 1..n in kHz. */
    static final int[] FIXED_FM1 = {94100, 94300, 95700, 98300, 102900, 95100};

    private StationPack() {}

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
        if (presets != null) {
            SharedPreferences.Editor e = null;
            for (int i = 0; i < FIXED_FM1.length; i++) {
                String key = "P" + (i + 1) + "_B" + FM1;
                if (presets.getInt(key, 0) != FIXED_FM1[i]) {
                    if (e == null) e = presets.edit();
                    e.putInt(key, FIXED_FM1[i]);
                }
            }
            if (e != null) {
                e.apply();
                Log.i(TAG, "FM1 presets 1-" + FIXED_FM1.length + " put back");
            }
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
