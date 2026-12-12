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
    /**
     * A whole text that fills in the one shown (every letter of it kept in its place, the holes and
     * the end filled) and held this long is passed on as soon as a different message replaces it: the
     * stereo can move on 1.6 s after finishing one.
     */
    public static final long FILL_MS = 1_000;

    private static final class Pending {
        String text = "", raw = "";
        long since;
    }

    private final Map<String, Pending> mPending = new HashMap<>();
    private String mShown = "";
    /** The shown text as the stereo sent it (untrimmed: its 4-letter slots line up). */
    private String mShownRaw = "";
    /**
     * When the shown text first came. A text that came before it (from the other source) is older news:
     * it is not passed on after it, or two sources holding different texts swapped every second.
     */
    private long mShownSince = Long.MIN_VALUE;

    /** The text passed on last ("" before the first one on this station). */
    public synchronized String shown() { return mShown; }

    public synchronized void reset() {
        mPending.clear();
        mShown = "";
        mShownRaw = "";
        mShownSince = Long.MIN_VALUE;
    }

    /** A text from [source]; returns the text to pass on now, or null (keep what is shown). */
    public synchronized String offer(String source, String raw, long now) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) return null;
        Pending p = mPending.get(source);
        if (p == null) mPending.put(source, p = new Pending());
        String passed = null;
        if (!t.equals(p.text)) {
            // The text being replaced may have waited long enough already: pass it on first. A
            // finished one (it filled in the text shown) replaced by a different message counts too.
            passed = due(now - 1); // due before the new text came, not at the same moment
            if (passed == null && now - p.since >= FILL_MS && !p.text.equals(mShown) && p.since >= mShownSince
                    && fills(p.raw, mShownRaw) && !SongArt.incomplete(p.text) && !fills(raw, p.raw)) {
                mShown = p.text;
                mShownRaw = p.raw;
                mShownSince = p.since;
                passed = mShown;
            }
            p.text = t;
            p.raw = raw;
            p.since = now;
        }
        String now2 = due(now);
        return now2 != null ? now2 : passed;
    }

    /**
     * How long [text] must stay put: a whole one WHOLE_MS; one with holes HOLES_MS, unless its song can
     * be read already (the artist part whole, SongArt.closeGaps): a weak signal keeps wiping such a
     * text before 15 s are up, and the song never showed (97.3, two minutes blank).
     */
    static long holesWait(String text) {
        if (!SongArt.incomplete(text)) return WHOLE_MS;
        return SongArt.closeGaps(text).isEmpty() ? HOLES_MS : WHOLE_MS;
    }

    /** [raw] is not blank and differs from what [source] offered last (so it restarts the wait). */
    public synchronized boolean isNew(String source, String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) return false;
        Pending p = mPending.get(source);
        return p == null || !t.equals(p.text);
    }

        /** A text is waiting that may still be passed on. */
    public synchronized boolean waiting() {
        for (Pending p : mPending.values()) if (!p.text.isEmpty() && !p.text.equals(mShown) && p.since >= mShownSince) return true;
        return false;
    }

    /** Checks the waiting texts again (the stereo does not always resend); the text to pass on, or null. */
    public synchronized String due(long now) {
        Pending best = null;
        for (Pending p : mPending.values()) {
            if (p.text.isEmpty() || p.text.equals(mShown) || p.since < mShownSince) continue;
            long wait = p.text.length() < SCRAP_LEN ? (mShown.isEmpty() ? HOLES_MS : SCRAP_MS)
                    : fills(p.raw, mShownRaw) ? holesWait(p.text)
                    // (A whole text after a patchy one passed on early is its completion, not a mix.)
                    : mixed(p.raw, mShownRaw) && !(SongArt.incomplete(mShown) && !SongArt.incomplete(p.text)) ? MIXED_MS
                    : holesWait(p.text);
            if (now - p.since < wait) continue;
            if (best == null || p.since > best.since) best = p;
        }
        if (best == null) return null;
        mShown = best.text;
        mShownRaw = best.raw;
        mShownSince = best.since;
        return mShown;
    }

    /**
     * [text] keeps every letter of [before] in the same place and adds to it (fills its holes or its
     * end): the same message, more of it.
     */
    static boolean fills(String text, String before) {
        if (text == null || before == null || before.trim().isEmpty() || text.equals(before)) return false;
        String b = before.replaceAll("\\s+$", "");
        if (text.replace(" ", "").length() <= b.replace(" ", "").length()) return false;
        for (int i = 0; i < b.length(); i++) {
            char c = b.charAt(i);
            if (c != ' ' && (i >= text.length() || text.charAt(i) != c)) return false;
        }
        return true;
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
