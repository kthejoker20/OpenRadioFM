package com.example.openradiofm.ui.main;

import android.content.SharedPreferences;

import com.example.openradiofm.data.repository.RadioRepository;


/**
 * Personal build: a station's logo is the {@code <kHz>.png} in the logo folder (downloaded or added
 * by hand). No logos are built in any more, so every station's can be replaced or deleted.
 */
final class StationPack {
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
        if (repo != null && freqKHz > 0) {
            try {
                m = repo.getLogoPath(freqKHz, null);
            } catch (Exception ignored) {
            }
        }
        sModelFreq = freqKHz;
        sModel = m;
        return m;
    }

    static void apply(MainActivity activity, RadioRepository repo, SharedPreferences presets) {
        // Night mode tints preset logos one colour by default; these logos read better in their own
        // colours. Switched off once; the setting in the app still turns it back on.
        if (presets != null && !presets.getBoolean("personal_night_logos_set", false)) {
            presets.edit().putBoolean("pref_night_logos", false)
                    .putBoolean("personal_night_logos_set", true).apply();
        }
    }
}
