package com.example.openradiofm.data.source;

import java.util.ArrayList;
import java.util.List;

/**
 * Personal build: the radio text put back together across the stereo's wipes. On a weak station the
 * chip catches a few 4-letter pieces of a message ("B97.             Ste"), wipes it when the station
 * moves to its next message, and catches other pieces the next time round ("Mann     Ste"). Stations
 * repeat their messages, so the pieces seen before fill the holes of the pieces seen now.
 *
 * Each message seen on this station is kept as a row of letters (a space where none came yet). A new
 * text is laid over the row it fits: at least {@link #MIN_MATCH} letters the same in the same places,
 * {@link #MIN_RUN} of them in a row, and not one letter different. Only the holes inside the new text
 * are filled (never added at its ends), so a new song whose end matches the last one ("... by Van
 * Halen on The HOG!") does not bring the last one's title back. A text that fits no row starts one.
 * The chip drops the spaces at the front, so where a text starts in its message is found by the fit.
 */
public final class RtStitch {
    static final int MIN_MATCH = 4;
    static final int MIN_RUN = 3;
    /** Rows kept per station (messages a station turns through). */
    static final int MAX_ROWS = 8;
    /** A row not fed for this long is dropped (the song is long over). */
    static final long ROW_MS = 4 * 60_000L;
    /** Longest radio text (RDS RT is 64 characters). */
    static final int MAX_LEN = 64;

    private static final class Row {
        final StringBuilder letters = new StringBuilder();
        long fedAt;
    }

    private final List<Row> mRows = new ArrayList<>();
    private String mBest = "";

    /** A new station: everything seen goes. */
    public synchronized void reset() {
        mRows.clear();
        mBest = "";
    }

    /** The last text made (holes filled where it could), "" before one on this station. Wipes don't clear it. */
    public synchronized String best() { return mBest; }

    /**
     * A text from the chip; returns it with the holes filled from what this station sent before (the
     * text itself when nothing fits). A blank (the chip's wipe) is returned blank.
     */
    public synchronized String feed(String raw, long now) {
        if (raw == null) return "";
        String t = raw.replaceAll("[\\p{Cntrl}\\uFFFD]", " ").replaceAll("\\s+$", "");
        if (t.trim().isEmpty()) return raw;
        if (t.length() > MAX_LEN) return raw;
        mRows.removeIf(r -> now - r.fedAt > ROW_MS);

        Row bestRow = null;
        int bestShift = 0, bestMatch = 0;
        boolean tie = false;
        for (Row r : mRows) {
            for (int s = -t.length() + 1; s < r.letters.length(); s++) {
                // Together no longer than a radio text can be.
                if (Math.max(r.letters.length(), s + t.length()) - Math.min(0, s) > MAX_LEN) continue;
                int m = fit(r.letters, t, s);
                if (m <= 0) continue;
                if (m > bestMatch) {
                    bestMatch = m;
                    bestRow = r;
                    bestShift = s;
                    tie = false;
                } else if (m == bestMatch && (r != bestRow || s != bestShift)) {
                    tie = true;
                }
            }
        }
        if (bestRow == null || tie) {
            // A text that fits no row, or two equally: a message of its own.
            Row r = new Row();
            r.letters.append(t);
            r.fedAt = now;
            mRows.add(0, r);
            while (mRows.size() > MAX_ROWS) mRows.remove(mRows.size() - 1);
            mBest = t;
            return raw;
        }
        Row r = bestRow;
        // Lay the text over the row (the row grows at either end when the text reaches past it).
        if (bestShift < 0) {
            r.letters.insert(0, spaces(-bestShift));
            bestShift = 0;
        }
        if (bestShift + t.length() > r.letters.length()) r.letters.append(spaces(bestShift + t.length() - r.letters.length()));
        boolean[] hole = holes(t);
        for (int i = 0; i < t.length(); i++) {
            if (!hole[i]) r.letters.setCharAt(bestShift + i, t.charAt(i));
        }
        r.fedAt = now;
        mRows.remove(r);
        mRows.add(0, r);
        // The text with its holes filled: only between its own first and last letters.
        String out = r.letters.substring(bestShift, bestShift + t.length());
        mBest = out;
        return out;
    }

    /**
     * How well [t] laid at [shift] in [row] fits: the number of letters the same in the same places,
     * or 0 when it does not fit (a letter differs, too few the same, or no run of MIN_RUN).
     */
    static int fit(CharSequence row, String t, int shift) {
        boolean[] hole = holes(t);
        int match = 0, run = 0, bestRun = 0;
        for (int i = 0; i < t.length(); i++) {
            int j = shift + i;
            char c = t.charAt(i);
            if (j < 0 || j >= row.length()) { run = 0; continue; }
            char r = row.charAt(j);
            if (hole[i]) { run = 0; continue; }
            // A space between two words is a real one: a letter of the row there is another message.
            if (c == ' ') { if (r != ' ') return 0; run = 0; continue; }
            // A space in the row is a hole there (or a space of its own): says nothing.
            if (r == ' ') { run = 0; continue; }
            if (Character.toLowerCase(c) != Character.toLowerCase(r)) return 0;
            match++;
            run++;
            if (run > bestRun) bestRun = run;
        }
        return match >= MIN_MATCH && bestRun >= MIN_RUN ? match : 0;
    }

    /** The holes in [t]: runs of three spaces or more (one or two spaces are its own). */
    static boolean[] holes(String t) {
        boolean[] h = new boolean[t.length()];
        int i = 0;
        while (i < t.length()) {
            if (t.charAt(i) != ' ') { i++; continue; }
            int j = i;
            while (j < t.length() && t.charAt(j) == ' ') j++;
            if (j - i >= 3) for (int k = i; k < j; k++) h[k] = true;
            i = j;
        }
        return h;
    }

    private static String spaces(int n) {
        StringBuilder b = new StringBuilder(n);
        for (int i = 0; i < n; i++) b.append(' ');
        return b.toString();
    }
}
