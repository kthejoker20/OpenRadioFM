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

    /** Frequency whose RDS FrequencyChangeCoordinator just reset (main thread), or -1. */
    private volatile int mRdsResetFreq = -1;

    /**
     * FrequencyChangeCoordinator applied a station change (RDS reset, text cleared). The next full
     * refresh for that frequency must not reset RDS again: by then the new station's PS/RT may be in.
     */
    public void noteRdsResetDone(int freq) {
        mRdsResetFreq = freq;
    }

    /** True once if [freq]'s RDS was just reset by the frequency change (and forgets it). */
    public boolean consumeRdsResetDone(int freq) {
        if (freq <= 0 || mRdsResetFreq != freq) return false;
        mRdsResetFreq = -1;
        return true;
    }
}
