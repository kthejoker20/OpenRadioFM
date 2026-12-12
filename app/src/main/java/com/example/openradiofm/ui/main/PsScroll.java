package com.example.openradiofm.ui.main;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Personal build: a song some stations scroll through the 8-letter station name instead of the
 * radio text (94.1, 2026-12-07: "Tonight", "ight - C", "t - Cole", "- Cole", "Cole Swi",
 * "Swindell"), put back together. Overlapping pieces are joined on their overlap, word-by-word
 * pieces with a space. A name the station shows again and again ("The HOG!") is its own name: it
 * ends a line and is left out of it. A line is complete when its first piece comes round again
 * or the station's name returns.
 */
final class PsScroll {
    /** A pause this long starts a new line. */
    private static final long GAP_MS = 12_000;
    /** Shown this often (not in a row), a piece is the station's own name. */
    private static final int NAME_COUNT = 3;

    private final List<String> seq = new ArrayList<>();
    private final Map<String, Integer> counts = new HashMap<>();
    private String last = "";
    private long lastAt;
    private long countsSince;

    void reset() {
        seq.clear();
        counts.clear();
        last = "";
        lastAt = 0;
        countsSince = 0;
    }

    /** The station's own names seen so far (pieces shown again and again), for dropping "on The HOG!". */
    String names() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Integer> e : counts.entrySet()) if (e.getValue() >= NAME_COUNT) b.append(e.getKey()).append(' ');
        return b.toString();
    }

    /** One station-name reading; returns a completed line, or null. */
    String feed(String ps, long nowMs) {
        String p = ps == null ? "" : ps.trim();
        if (p.isEmpty() || p.equals(last)) return null;
        last = p;
        if (nowMs - countsSince > 300_000) {
            counts.clear();
            countsSince = nowMs;
        }
        if (nowMs - lastAt > GAP_MS) seq.clear();
        lastAt = nowMs;
        int n = counts.merge(p, 1, Integer::sum);
        if (n >= NAME_COUNT) {
            String line = seq.size() >= 2 ? stitch(seq) : null;
            seq.clear();
            return line;
        }
        if (seq.size() >= 2 && p.equals(seq.get(0))) {
            String line = stitch(seq);
            seq.clear();
            seq.add(p);
            return line;
        }
        seq.add(p);
        if (seq.size() > 24) seq.remove(0);
        return null;
    }

    static String stitch(List<String> pieces) {
        String acc = pieces.get(0);
        for (int i = 1; i < pieces.size(); i++) {
            String next = pieces.get(i);
            String tail = acc.length() > 12 ? acc.substring(acc.length() - 12) : acc;
            if (tail.contains(next)) continue;
            int k = Math.min(acc.length(), next.length() - 1);
            while (k >= 2 && !acc.endsWith(next.substring(0, k))) k--;
            acc = k >= 2 ? acc + next.substring(k) : acc + " " + next;
        }
        return acc.replaceAll("\\s+", " ").trim();
    }
}
