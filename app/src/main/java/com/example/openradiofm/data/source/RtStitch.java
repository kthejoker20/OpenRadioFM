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
 * {@link #MIN_RUN} of them in a row, and not one letter different. Then either the text holds every
 * letter the row has there (it is the same message, more of it), or a hole of the text has matched
 * letters on both sides: a front every message of the station shares ("B97.3 - ") is not enough
 * to splice an old song into a new one. Only such holes are filled (never the text's ends), so a new
 * song whose end matches the last one ("... by Van Halen on The HOG!") does not bring its title back.
 * A text that fits no row starts one. The chip drops the spaces at the front, so where a text starts in
 * its message is found by the fit.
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
        // The holes to fill are decided on the row as it was, before this text is laid over it.
        boolean[] fill = fillable(r.letters, t, bestShift);
        boolean[] hole = holes(t);
        StringBuilder out = new StringBuilder(t);
        for (int i = 0; i < t.length(); i++) {
            int j = bestShift + i;
            if (fill[i] && j >= 0 && j < r.letters.length()) out.setCharAt(i, r.letters.charAt(j));
        }
        // Lay the text over the row (the row grows at either end when the text reaches past it).
        int at = bestShift;
        if (at < 0) {
            r.letters.insert(0, spaces(-at));
            at = 0;
        }
        if (at + t.length() > r.letters.length()) r.letters.append(spaces(at + t.length() - r.letters.length()));
        for (int i = 0; i < t.length(); i++) {
            if (!hole[i]) r.letters.setCharAt(at + i, t.charAt(i));
        }
        r.fedAt = now;
        mRows.remove(r);
        mRows.add(0, r);
        mBest = out.toString();
        return mBest;
    }

    /**
     * How well [t] laid at [shift] in [row] fits: the number of letters the same in the same places, or
     * 0 when it does not fit: a letter differs, too few are the same or none MIN_RUN in a row, or the row
     * has letters where [t] has holes and no hole of [t] has matched letters on both sides.
     */
    static int fit(CharSequence row, String t, int shift) {
        boolean[] hole = holes(t);
        int match = 0, run = 0, bestRun = 0;
        boolean covered = true;
        for (int i = 0; i < t.length(); i++) {
            int j = shift + i;
            char c = t.charAt(i);
            if (j < 0 || j >= row.length()) { run = 0; continue; }
            char r = row.charAt(j);
            if (hole[i]) {
                if (r != ' ') covered = false;
                run = 0;
                continue;
            }
            // A space between two words is a real one: a letter of the row there is another message.
            if (c == ' ') { if (r != ' ') return 0; run = 0; continue; }
            // A space in the row is a hole there (or a space of its own): says nothing.
            if (r == ' ') { run = 0; continue; }
            if (Character.toLowerCase(c) != Character.toLowerCase(r)) return 0;
            match++;
            run++;
            if (run > bestRun) bestRun = run;
        }
        if (match < MIN_MATCH || bestRun < MIN_RUN) return 0;
        if (covered) return match;
        for (boolean f : fillable(row, t, shift)) if (f) return match;
        return 0;
    }

    /**
     * The holes of [t] the row may fill: those with a letter matched (the same in the row) before them
     * and after them in [t].
     */
    static boolean[] fillable(CharSequence row, String t, int shift) {
        boolean[] hole = holes(t);
        boolean[] matched = new boolean[t.length()];
        for (int i = 0; i < t.length(); i++) {
            int j = shift + i;
            if (hole[i] || j < 0 || j >= row.length()) continue;
            char c = t.charAt(i), r = row.charAt(j);
            matched[i] = c != ' ' && r != ' ' && Character.toLowerCase(c) == Character.toLowerCase(r);
        }
        boolean[] fill = new boolean[t.length()];
        int i = 0;
        while (i < t.length()) {
            if (!hole[i]) { i++; continue; }
            int end = i;
            while (end < t.length() && hole[end]) end++;
            boolean before = false, after = false;
            for (int k = 0; k < i; k++) if (matched[k]) { before = true; break; }
            for (int k = end; k < t.length(); k++) if (matched[k]) { after = true; break; }
            if (before && after) for (int k = i; k < end; k++) fill[k] = true;
            i = end;
        }
        return fill;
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
