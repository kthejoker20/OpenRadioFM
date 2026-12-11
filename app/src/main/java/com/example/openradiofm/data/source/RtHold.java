package com.example.openradiofm.data.source;

import com.example.openradiofm.ui.main.SongArt;

import java.util.HashMap;
import java.util.Map;

/**
 * Personal build: the station's radio text as the stereo builds it, held steady. The MT8163 fills the
 * text in 4-letter pieces, mixes a new message into the old one, and now and then wipes it back to a
 * scrap ("Mos") before filling it in again. Only a text that has stopped changing is passed on: a whole
 * one (no holes) after {@link #WHOLE_MS}, one with holes the stereo never fills after {@link #HOLES_MS}.
 * A short scrap replaces a text only after {@link #SCRAP_MS}. Until then the last one passed on stays. Blanks are ignored; {@link #reset} on a new station.
 * Each source (radio chip, stereo radio app) is watched on its own so two of them cannot keep it moving.
 */
public final class RtHold {
    public static final long WHOLE_MS = 3_000;
    public static final long HOLES_MS = 15_000;
    /** A scrap ("Mos", under {@link #SCRAP_LEN} letters) only replaces a text after this long (one sat 90 s). */
    public static final long SCRAP_MS = 120_000;
    static final int SCRAP_LEN = 10;
    /**
     * A text still holding pieces of the one before in the same places (the stereo swaps the text
     * 4 letters at a time: "Milwaukee's y Ea For The Holidays") waits this long; one sat 14 s.
     */
    public static final long MIXED_MS = 20_000;

    private static final class Pending {
        String text = "", raw = "";
        long since;
    }

    private final Map<String, Pending> mPending = new HashMap<>();
    private String mShown = "";
    /** The shown text as the stereo sent it (untrimmed: its 4-letter slots line up). */
    private String mShownRaw = "";

    /** The text passed on last ("" before the first one on this station). */
    public synchronized String shown() { return mShown; }

    public synchronized void reset() {
        mPending.clear();
        mShown = "";
        mShownRaw = "";
    }

    /** A text from [source]; returns the text to pass on now, or null (keep what is shown). */
    public synchronized String offer(String source, String raw, long now) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) return null;
        Pending p = mPending.get(source);
        if (p == null) mPending.put(source, p = new Pending());
        if (!t.equals(p.text)) {
            p.text = t;
            p.raw = raw;
            p.since = now;
        }
        return due(now);
    }

    /** A text is waiting that may still be passed on. */
    public synchronized boolean waiting() {
        for (Pending p : mPending.values()) if (!p.text.isEmpty() && !p.text.equals(mShown)) return true;
        return false;
    }

    /** Checks the waiting texts again (the stereo does not always resend); the text to pass on, or null. */
    public synchronized String due(long now) {
        Pending best = null;
        for (Pending p : mPending.values()) {
            if (p.text.isEmpty() || p.text.equals(mShown)) continue;
            long wait = p.text.length() < SCRAP_LEN ? (mShown.isEmpty() ? HOLES_MS : SCRAP_MS)
                    : mixed(p.raw, mShownRaw) ? MIXED_MS
                    : SongArt.incomplete(p.text) ? HOLES_MS : WHOLE_MS;
            if (now - p.since < wait) continue;
            if (best == null || p.since > best.since) best = p;
        }
        if (best == null) return null;
        mShown = best.text;
        mShownRaw = best.raw;
        return mShown;
    }

    /**
     * [text] still has pieces of [before] in the same 4-letter slots after the point where they first
     * differ (a shared front, "B97.3 - ", is the station's own and does not count).
     */
    static boolean mixed(String text, String before) {
        if (text == null || before == null || before.isEmpty() || text.equals(before)) return false;
        int n = Math.min(text.length(), before.length());
        int same = 0;
        while (same < n && text.charAt(same) == before.charAt(same)) same++;
        for (int i = (same / 4 + 1) * 4; i + 4 <= n; i += 4) {
            String a = text.substring(i, i + 4);
            if (a.equals(before.substring(i, i + 4)) && a.replace(" ", "").length() >= 3) return true;
        }
        return false;
    }
}
