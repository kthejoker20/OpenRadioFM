package com.example.openradiofm.ui.main;

/**
 * Remembers the frequency and band of the last full screen refresh, so the status poll
 * only redraws everything when the station really changed.
 */
public class FrequencyStateManager {

    private volatile int mLastRefreshFreq = -1;
    private volatile int mLastRefreshBand = -1;

    /** @return true when freq/band differ from the last full refresh (and records them). */
    public boolean shouldFullRefresh(int freq, int band) {
        boolean changed = (freq != mLastRefreshFreq || band != mLastRefreshBand);
        if (changed) {
            mLastRefreshFreq = freq;
            mLastRefreshBand = band;
        }
        return changed;
    }
}
