package com.example.openradiofm.data.source;

/** Checks on the station name (PS) as the stereo reports it. */
public final class RdsText {
    private RdsText() {}

    /**
     * A PS that is only zeros (an empty buffer some stereos report, e.g. "00000000"): not a name,
     * never saved or shown.
     */
    public static boolean isGarbageZeroPs(String name) {
        if (name == null) return false;
        String t = name.trim();
        if (t.length() < 4) return false;
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) != '0') return false;
        }
        return true;
    }
}
