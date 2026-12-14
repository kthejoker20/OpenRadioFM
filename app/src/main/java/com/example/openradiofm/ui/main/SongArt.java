package com.example.openradiofm.ui.main;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Personal build: the song a station is playing, from its RDS radio text, and its cover from
 * Deezer's public search (no key). Only the two parts of the song text are sent.
 */
public final class SongArt {
    private static final String TAG = "SongArt";
    /** A lookup that failed for want of a network is tried again after this long. */
    private static final long RETRY_MS = 20_000; // a phone connection blip should not lose the song

    /** What is shown for one radio text. */
    public static final class Song {
        public final String artist;
        public final String title;
        /** Album cover, or the artist's photo; null when nothing matched. */
        public final String artUrl;

        public Song(String artist, String title, String artUrl) {
            this.artist = artist;
            // Personal build: shown without the tags Deezer adds ("King Nothing (Remastered)").
            this.title = plainTitle(title);
            this.artUrl = artUrl;
        }

        /** Where the cover came from, for the log. */
        String source = "";
    }

    public interface Listener {
        void onSong(String radioText, Song song);
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static Handler sMain;
    private static final Map<String, Song> CACHE = new LinkedHashMap<String, Song>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Song> e) {
            return size() > 200;
        }
    };
    /** Capped like CACHE: a long drive through ads and talk would otherwise grow it forever. */
    private static final Map<String, Long> FAILED_AT = new LinkedHashMap<String, Long>(64, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> e) {
            return size() > 200;
        }
    };
    /**
     * Lookups running now, by song key, with everyone waiting for each: the panel and the service (and
     * two texts naming the same song) can ask for one song at once, and every one of them hears the
     * answer (a second ask used to be dropped, so CarLink never got a cover the panel had found).
     */
    private static final java.util.Map<String, java.util.List<Object[]>> PENDING = new java.util.HashMap<>();

    /**
     * How many results a song search asks for. The stereo's log of 2026-12-12/13: the song was result 1
     * in 76 of 78 searches and result 2 in the other two, and 10 results cost 21 KB a search.
     */
    static final int SEARCH_LIMIT = 5;
    /**
     * Answers already fetched, by address: the same search is not sent twice (a station's name was
     * searched as an artist 9 times in one drive, once for every song it was mixed into).
     */
    private static final Map<String, String> ANSWERS = new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> e) {
            return size() > 80;
        }
    };
    /** The song found last: a text that names it again needs no early search. */
    private static volatile Song sLastFound;

    /**
     * [raw] names the song found last ([fits]): the same line again, cut, grown or with the station's
     * name on it ("Teacher by Van Halen", "Hot For Teacher by Van Halen on" after Hot for Teacher was found).
     */
    static boolean namesAgain(Song last, String raw) {
        return last != null && last.artist != null && last.title != null && fits(last.artist, last.title, raw);
    }

    private SongArt() {}

    // ------------------------------------------------------------------ parsing

    /**
     * A radio text still arriving: the stereo fills it in pieces, leaving a run of spaces (or
     * stray control characters) where a piece hasn't come yet ("Motl          ome").
     */
    /**
     * Personal build: what of a text with holes can be looked up: the part before the first hole, when
     * it ends where the station's own tag starts ("My Own Worst Enemy by LIT on      HOG" gives
     * "My Own Worst Enemy by LIT"); "" when the hole is inside the song ("Through Glass by Sto    our")
     * or the rest is pieces (a weak signal). A text without holes is returned as it is.
     */
    public static String closeGaps(String radioText) {
        if (radioText == null) return "";
        String t = radioText.trim();
        if (!incomplete(t)) return t;
        String before = t.split("[\\p{Cntrl}\\uFFFD]| {3,}", 2)[0].trim();
        String cut = before.replaceFirst("(?i)\\s+(on|-)$", "");
        if (cut.equals(before) || split(clean(cut, "")) == null) return joinGaps(t);
        return cut;
    }

    private static final String HOLE = "\u2026";

    /**
     * Personal build: a "Title - Artist" text with holes in one part only, the other part whole
     * ("It's Beginning To Look A Lot Like Christ    - Michael Buble"): the song part with its holes
     * kept (so the lookup knows it is patchy), to search now instead of waiting for a whole copy that
     * a weak signal may never deliver. "" when both parts have holes or a part is too short.
     */
    static String joinGaps(String t) {
        String marked = t.replaceAll("[\\p{Cntrl}\\uFFFD]+", "   ").replaceAll(" {3,}", " " + HOLE + " ");
        String c = clean(songCore(marked), "");
        String[] p = split(c);
        if (p == null) return "";
        boolean h0 = p[0].contains(HOLE), h1 = p[1].contains(HOLE);
        if (h0 == h1) return "";
        if (letters(p[0]) < 4 || letters(p[1]) < 4) return "";
        // The patchy part must still say something: 8 letters, one real word ("The … The" is not a title,
        // "Sto … our" not an artist).
        // A part that is the station's own front ("B97.3", "FM106.1") is no song part.
        if (p[0].matches("(?i).*\\d{2,3}\\.\\d.*") || p[1].matches("(?i).*\\d{2,3}\\.\\d.*")) return "";
        String patchy = h0 ? p[0] : p[1], whole = h0 ? p[1] : p[0];
        // A short patchy part ("Bu … ves" of Burl Ives) is searched too when the whole part says enough
        // on its own (10 letters and a real word): the result must then fit the pieces (holeFits).
        boolean strongWhole = letters(whole) >= 10 && realWord(whole) && saysSomething(patchy);
        if ((letters(patchy) < 8 || !realWord(patchy)) && !strongWhole) return "";
        return c.replaceAll("\\s*" + HOLE + "\\s*", "   ").trim();
    }

    /** Has a word of 4 letters or more that says something (not "the", "with", ...). */
    private static boolean realWord(String s) {
        for (String w : norm(s).split(" ")) if (w.length() >= 4 && !COMMON.contains(w)) return true;
        return false;
    }

    /** Has a piece that is not just a common word ("Bu … ves" does; "The … The" does not). */
    private static boolean saysSomething(String s) {
        for (String w : norm(s).split(" ")) if (w.length() >= 2 && !COMMON.contains(w) && !w.matches(".*\\d.*")) return true;
        return false;
    }

    /** The holes of a text ("   " and more) marked with HOLE, so cleaning it keeps where they were. */
    static String markHoles(String t) {
        return t == null ? "" : t.replaceAll("[\\p{Cntrl}\\uFFFD]+", "   ").replaceAll(" {3,}", " " + HOLE + " ");
    }

    /**
     * Personal build: [field] (an artist or title from the search) is what the patchy [part] was cut
     * from: its pieces come in order, the first at the start ("Bu … ves" fits "Burl Ives", "Sto … our"
     * fits "Stone Sour"), and make up 40% of it at least.
     */
    static boolean holeFits(String field, String part) {
        if (field == null || part == null || !part.contains(HOLE)) return false;
        String f = norm(field);
        if (f.isEmpty()) return false;
        int at = 0, got = 0;
        boolean first = true;
        for (String piece : part.split(HOLE)) {
            String n = norm(piece);
            if (n.isEmpty()) continue;
            int i = f.indexOf(n, at);
            if (i < 0 || (first && i != 0)) return false;
            first = false;
            at = i + n.length();
            got += n.replace(" ", "").length();
        }
        return got >= 3 && got * 10 >= f.replace(" ", "").length() * 4;
    }

    private static int letters(String s) {
        return s.replaceAll("[^\\p{L}\\p{N}]", "").length();
    }

    /** Words that say nothing about which song it is. */
    private static final java.util.Set<String> COMMON = new java.util.HashSet<>(java.util.Arrays.asList(
            "the", "and", "you", "for", "with", "from", "that", "this", "your", "are", "her", "his", "its",
            "not", "but", "all", "out", "one", "now", "who"));

    /**
     * Personal build: the station's text, however patchy, names [artist] / [title]: its pieces hold at
     * least 6 letters and 40% of the title's and 3 of the artist's ("B97.3 - Hark     Herald     ls S
     * - Amy Gr" fits Amy Grant / Hark! The Herald Angels Sing). Used for a song already found on this
     * station, so it comes back as soon as the station names it again, before a whole copy arrives.
     */
    public static boolean fits(String artist, String title, String radioText) {
        String a = norm(artist), ti = norm(plainTitle(title == null ? "" : title));
        if (a.isEmpty() || ti.isEmpty() || radioText == null) return false;
        int titleHit = 0, artistHit = 0;
        for (String piece : radioText.split("[\\p{Cntrl}\\uFFFD]| {2,}")) {
            for (String w : norm(piece).split(" ")) {
                if (w.length() < 3 || COMMON.contains(w)) continue;
                if (ti.contains(w)) titleHit += w.length();
                else if (a.contains(w)) artistHit += w.length();
            }
        }
        int titleLetters = ti.replace(" ", "").length();
        return titleHit >= Math.min(6, titleLetters) && titleHit * 10 >= titleLetters * 4
                && artistHit >= Math.min(3, a.replace(" ", "").length());
    }

    /**
     * Personal build: the song part of "Station - Song - Artist", where some stations change the front
     * every second ("BIG FM - …", "95.7 BIG FM - …", "Milwaukee's - …") while the song stays the same.
     */
    public static String songCore(String radioText) {
        if (radioText == null) return "";
        String t = radioText.trim();
        String[] p = t.split("\\s+-\\s+");
        if (p.length < 3 || p[p.length - 2].trim().isEmpty() || p[p.length - 1].trim().isEmpty()) return t;
        return p[p.length - 2].trim() + " - " + p[p.length - 1].trim();
    }

    /** Personal build: what a text is looked up as, now ("" for nothing yet): see closeGaps and songCore. */
    public static String settled(String radioText) {
        return incomplete(radioText) ? closeGaps(radioText) : songCore(radioText);
    }

    public static boolean incomplete(String radioText) {
        if (radioText == null) return true;
        String t = radioText.trim();
        return t.isEmpty() || t.matches("(?s).*[\\p{Cntrl}\\uFFFD].*") || t.matches("(?s).*\\S {3,}\\S.*");
    }

    /**
     * The text without what stations put around a song: "Now playing:", "on 95.7 …", "- 95.7 BIG FM",
     * "on The HOG!" ([names]: the station's names, branding and call sign, any case).
     */
    static String clean(String radioText, String names) {
        String t = radioText.replaceAll("\\s+", " ").trim();
        t = t.replaceAll("(?i)^(now playing|now on air|on air|playing now|you'?re listening to|listening to|currently playing)\\s*[:\\-]?\\s*", "");
        t = t.replaceAll("(?i)\\s+(on|at)\\s+\\d{2,3}(\\.\\d)?\\b.*$", "");
        t = t.replaceAll("(?i)\\s*[|\\-]\\s*\\d{2,3}\\.\\d\\b.*$", "");
        java.util.regex.Matcher on = java.util.regex.Pattern.compile("(?i)^(.+?)\\s+on\\s+(.{2,30})$").matcher(t);
        if (on.matches() && named(on.group(2), names)) t = on.group(1);
        // "Song by Artist on The HOG!", "… on MKE's Classic Rock": a short "on …" (up to four words) after a
        // "by" names the station, whatever it is.
        // (A hole in the station's name counts as a word of it: "on MKE's Class … ock".)
        t = t.replaceAll("(?i)^(.+\\sby\\s.+?)\\s+on\\s+(the\\s+)?[\\w'&.\u2026]+(\\s+[\\w'&.\u2026]+){0,3}!?$", "$1");
        // A station's frequency tag at the end: "… 95 & 96-1 The Rock", "… 96-1 The Rock", "… 94.3 Jack FM".
        t = t.replaceAll("(?i)\\s+\\d{2,3}([.\\-]\\d)?\\s*(&|and|/)\\s*\\d{2,3}([.\\-]\\d)?\\b.*$", "");
        t = t.replaceAll("(?i)\\s+\\d{2,3}[.\\-]\\d\\b(\\s+[\\w'!&]+){0,3}\\s*$", "");
        // …and at the start: "95.7 BIG FM - Song - Artist", "JACK FM - …" (the station's own name first).
        java.util.regex.Matcher lead = java.util.regex.Pattern.compile("^(.{2,25}?)\\s+[-–—|:]\\s+(.+)$").matcher(t);
        if (lead.matches() && (lead.group(1).matches("(?i)\\d{2,3}[.\\-]\\d\\b.*|.*\\b\\d{2,3}[.\\-]\\d") || named(lead.group(1), names))
                && indexOfSeparator(lead.group(2)) > 0) {
            t = lead.group(2);
        }
        return t.trim();
    }

    /**
     * Personal build: two texts run together (the stereo starts the next one over the last): a station
     * frequency left inside it, or more than one song separator. Not a song yet; the clean one follows.
     */
    static boolean garbled(String cleaned) {
        if (cleaned.matches("(?i).*\\b\\d{2,3}[.\\-]\\d\\b.*")) return true;
        int first = indexOfSeparator(cleaned);
        return first > 0 && indexOfSeparator(cleaned.substring(first + 2)) > 0;
    }

    /**
     * Personal build: an ad or promo, not a song: a web address, a phone number, or the words ads use.
     * Only used to keep such a text off CarLink's bar when no song matched it.
     */
    public static boolean adLike(String radioText) {
        if (radioText == null) return false;
        String l = " " + radioText.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ") + " ";
        if (l.contains("http") || l.contains("www") || l.matches(".*\\.(com|net|org|fm)\\b.*")) return true;
        if (radioText.replaceAll("[^0-9]", "").length() >= 7) return true;
        return l.matches(".*\\b(injured|injury|attorneys?|lawyers?|law firm|visit|download|call now|call today|"
                + "sale|discount|sponsored|presented by|weekdays|mornings|tickets|win|enter to|shop|merch|donate|vip|giveaway|contest)\\b.*");
    }

    /** Personal build: the text, once cleaned, reads as "Song - Artist" or "Song by Artist" (matched or not). */
    public static boolean songShaped(String radioText, String names) {
        return radioText != null && split(clean(radioText, names)) != null;
    }

    /** Every word of [tail] (ignoring "the") is one of the station's [names]. */
    private static boolean named(String tail, String names) {
        String n = " " + norm(names) + " ";
        boolean any = false;
        for (String w : norm(tail).split(" ")) {
            if (w.isEmpty() || w.equals("the")) continue;
            if (!n.contains(" " + w + " ")) return false;
            any = true;
        }
        return any;
    }

    /**
     * The two parts of a song in a cleaned radio text, as sent ({@code [first, second]}), or null
     * when there is no separator. Which part is the artist is settled by the lookup.
     */
    static String[] split(String t) {
        String[] parts = null;
        int dash = indexOfSeparator(t);
        if (dash > 0) {
            parts = new String[]{t.substring(0, dash), t.substring(t.indexOf(' ', dash + 1) + 1)};
        } else {
            // "Title by Artist": the last " by ", so "Stand by Me by Ben E. King" keeps its title.
            java.util.regex.Matcher by = java.util.regex.Pattern.compile("(?i)^(.+)\\s+by\\s+(.+)$").matcher(t);
            if (by.matches()) parts = new String[]{by.group(2), by.group(1)};
        }
        if (parts == null) return null;
        parts[0] = trimQuotes(parts[0]);
        parts[1] = trimQuotes(parts[1]);
        if (parts[0].length() < 2 || parts[1].length() < 2) return null;
        return parts;
    }

    /**
     * Could be "Artist Title" with nothing between: a few words, no web address, question or phone number
     * ("?" only at the end, as in a title: "Are You Gonna Go My Way?").
     */
    static boolean couldBeSong(String t) {
        if (t.length() < 5 || t.length() > 70) return false;
        String l = t.toLowerCase(Locale.ROOT);
        if (l.contains("http") || l.contains("www") || l.matches(".*\\.(com|net|org|fm)\\b.*") || t.matches(".*\\?.*\\S.*")) return false;
        if (t.replaceAll("[^0-9]", "").length() >= 4) return false;
        int words = t.split(" ").length;
        return words >= 2 && words <= 10;
    }

    private static int indexOfSeparator(String t) {
        for (String sep : new String[]{" - ", " – ", " — ", " / ", " : ", " | "}) {
            int i = t.indexOf(sep);
            if (i > 0) return i;
        }
        return -1;
    }

    private static String trimQuotes(String s) {
        return s.replaceAll("^[\\s\"'“”]+|[\\s\"'“”.!]+$", "");
    }

    /** Lower case, no accents or punctuation: for comparing names. */
    static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        // Apostrophes go first (not to a space), so "Don't" and "Dont" both become "dont".
        return n.toLowerCase(Locale.ROOT).replace("&", "and").replaceAll("['’]", "")
                .replaceAll("[^a-z0-9]+", " ").trim();
    }

    /** {@code a} and {@code b} name the same thing, allowing one to contain the other. */
    static boolean same(String a, String b) {
        String x = norm(a), y = norm(b);
        if (x.isEmpty() || y.isEmpty()) return false;
        return x.equals(y) || (x.length() >= 3 && y.contains(x)) || (y.length() >= 3 && x.contains(y));
    }

    // ------------------------------------------------------------------ lookup

    /** Lines for the station text log ("SONG …"); set by the panel. */
    static volatile java.util.function.Consumer<String> sLog;

    private static void log(String line) {
        java.util.function.Consumer<String> l = sLog;
        if (l != null) l.accept(line);
        Log.i(TAG, line);
    }

    /**
     * The song a complete radio text names, from the cache or looked up once; the listener runs on
     * the main thread, with null when the text is not a song (an ad, a slogan) or nothing matched.
     * [names]: the station's names, branding and call sign, to drop "on The HOG!".
     */
    /**
     * True when the last lookup of this text's song failed on the network (no data in the car) under
     * [RETRY_MS] ago, so a null from [lookup] means "try again later", not "not a song".
     */
    public static boolean failedRecently(String radioText, String names) {
        final String t = clean(markHoles(radioText), names); // same key as lookup()
        final String[] parts = garbled(t) ? null : split(t);
        if (parts == null && (garbled(t) || !couldBeSong(t))) return false;
        final String key = parts != null ? norm(parts[0]) + "|" + norm(parts[1]) : "*" + norm(t);
        synchronized (CACHE) {
            Long failed = FAILED_AT.get(key);
            return failed != null && System.currentTimeMillis() - failed < RETRY_MS;
        }
    }

    /** How long after a failed lookup the same song may be tried again. */
    public static long retryMillis() { return RETRY_MS; }

    /** A line for the station text log, from outside this class. */
    public static void note(String line) { log(line); }

    /**
     * What a lookup makes of a text, without looking anything up: "ad", "not a song",
     * "song: Part1 / Part2" (separator found; which part is the artist the lookup settles) or
     * "whole line: Text" (no separator, searched as one). The replay test reports this for every line.
     */
    static String kind(String radioText, String names) {
        final String t = clean(markHoles(radioText), names);
        final String[] parts = garbled(t) ? null : split(t);
        if (adLike(radioText)) return "ad";
        if (parts == null && (garbled(t) || !couldBeSong(t))) return "not a song";
        return parts != null ? "song: " + parts[0] + " / " + parts[1] : "whole line: " + t;
    }

    /**
     * Personal build: searched early, while the text is still being confirmed (the stereo had a clean
     * "Song by Artist" line for half a second): the answer waits in memory and the cover in Glide's
     * cache, so both show at once when the text is confirmed. Never an ad, a line with holes, a line
     * cut at the front ("hing by METALLICA"), or one already searched.
     */
    public static void early(android.content.Context ctx, String chipText, String names) {
        if (chipText == null) return;
        String raw = chipText.trim();
        if (raw.isEmpty() || incomplete(raw) || adLike(raw)) return;
        String core = songCore(raw);
        String t = clean(core, names);
        if (garbled(t)) return;
        String[] p = split(t);
        if (p == null || !startsLikeName(p[0]) || !startsLikeName(p[1]) || letters(p[0]) < 2 || letters(p[1]) < 2) return;
        String key = norm(p[0]) + "|" + norm(p[1]);
        synchronized (CACHE) {
            if (CACHE.containsKey(key) || PENDING.containsKey(key) || FAILED_AT.containsKey(key)) return;
        }
        if (namesAgain(sLastFound, raw)) {
            Forensics.log("SONG", "early search not needed (the song found last, again): " + t);
            return;
        }
        Forensics.log("SONG", "early search (text not confirmed yet): " + t);
        final android.content.Context app = ctx.getApplicationContext();
        lookup(core, names, (text, song) -> {
            if (song == null || song.artUrl == null || !song.artUrl.startsWith("http")) return;
            try {
                com.bumptech.glide.Glide.with(app).downloadOnly().load(song.artUrl)
                        .signature(new com.bumptech.glide.signature.ObjectKey(song.artUrl)).submit();
                Forensics.log("SONG", "early cover download: " + song.artUrl);
            } catch (Exception ignored) {
            }
        });
    }

    public static void lookup(String radioText, String names, Listener listener) {
        final String t = clean(markHoles(radioText), names);
        final String[] parts = garbled(t) ? null : split(t);
        if (adLike(radioText)) {
            // Personal build: an ad is never looked up (an ad "by Injured? Gruber Law" got a band's photo).
            Forensics.log("SONG", "ad (no lookup): " + t);
            listener.onSong(radioText, null);
            return;
        }
        if (parts == null && (garbled(t) || !couldBeSong(t))) {
            Forensics.log("SONG", "not a song (no lookup): " + t);
            listener.onSong(radioText, null);
            return;
        }
        final String key = parts != null ? norm(parts[0]) + "|" + norm(parts[1]) : "*" + norm(t);
        Song cached;
        boolean known;
        synchronized (CACHE) {
            known = CACHE.containsKey(key);
            cached = CACHE.get(key);
        }
        if (known) {
            Forensics.log("SONG", "from memory: " + t + " -> " + (cached != null ? cached.artUrl : "no match"));
            listener.onSong(radioText, cached);
            return;
        }
        synchronized (CACHE) {
            Long failed = FAILED_AT.get(key);
            if (failed != null && System.currentTimeMillis() - failed < RETRY_MS) {
                Forensics.log("SONG", "not asked again yet (failed " + (System.currentTimeMillis() - failed) / 1000 + " s ago): " + t);
                listener.onSong(radioText, null);
                return;
            }
            java.util.List<Object[]> waiting = PENDING.get(key);
            if (waiting != null) {
                waiting.add(new Object[]{radioText, listener});
                Forensics.log("SONG", "joined a lookup already running: " + t);
                return;
            }
            waiting = new java.util.ArrayList<>();
            waiting.add(new Object[]{radioText, listener});
            PENDING.put(key, waiting);
        }
        Forensics.log("SONG", "lookup start: " + t + "  | sent [" + radioText + "]"
                + (parts != null ? " -> split [" + parts[0] + "] / [" + parts[1] + "]" : " -> searched as one line"));
        IO.execute(() -> {
            Song found = null;
            boolean networkError = false;
            try {
                found = parts != null ? search(parts, !incomplete(radioText))
                        : searchWhole(t.replace(HOLE, " ").replaceAll("\\s+", " ").trim());
            } catch (Exception e) {
                networkError = true;
                log("SONG lookup failed (" + e.getClass().getSimpleName() + " " + e.getMessage() + "): " + t);
            }
            final Song result = found;
            if (found != null && found.source != null && found.source.startsWith("artist and ")) sLastFound = found;
            final java.util.List<Object[]> waitingNow;
            synchronized (CACHE) {
                waitingNow = PENDING.remove(key);
                if (networkError) FAILED_AT.put(key, System.currentTimeMillis());
                else CACHE.put(key, result);
            }
            Forensics.log("SONG", networkError ? "lookup FAILED (network): " + t
                    : found != null ? "found " + found.artist + " / " + found.title + " (" + found.source + ") cover " + found.artUrl
                    : "no match: " + t);
            if (!networkError) log(found != null
                    ? "SONG found " + found.artist + " / " + found.title + " (" + found.source + ") cover " + found.artUrl
                    : "SONG no match: " + t);
            synchronized (SongArt.class) {
                if (sMain == null) sMain = new Handler(Looper.getMainLooper());
            }
            final java.util.List<Object[]> all = waitingNow;
            sMain.post(() -> {
                if (all == null) return;
                for (Object[] w : all) ((Listener) w[1]).onSong((String) w[0], result);
            });
        });
    }

    /**
     * A text with no separator ("Motley Crue Home Sweet Home"): searched whole, and a result counts
     * when [wholeMatch] says the text names it.
     */
    private static Song searchWhole(String t) throws Exception {
        JSONArray data = query(t);
        if (data == null) {
            Forensics.log("SONG", "  search [" + t + "]: no answer");
            return null;
        }
        StringBuilder seen = new StringBuilder();
        for (int i = 0; i < data.length(); i++) {
            JSONObject tr = data.optJSONObject(i);
            if (tr == null) continue;
            String artist = tr.optJSONObject("artist") != null ? tr.optJSONObject("artist").optString("name") : "";
            String title = tr.optString("title_short", tr.optString("title"));
            String how = wholeMatch(t, artist, title);
            if (i < 6) seen.append("\n      ").append(i + 1).append(". ").append(artist).append(" / ").append(title)
                    .append(how != null ? "  <- TAKEN (" + how + ")" : "  (not both artist and title in the text)");
            if (how == null) continue;
            Forensics.log("SONG", "  search [" + t + "]: " + data.length() + " results" + seen);
            JSONObject album = tr.optJSONObject("album");
            Song s = new Song(artist, title, album != null ? album.optString("cover_big", null) : null);
            s.source = how;
            return s;
        }
        Forensics.log("SONG", "  search [" + t + "]: " + data.length() + " results, none matched" + seen);
        return null;
    }

    /**
     * How a text with no separator names a search result, or null when it doesn't: "whole line" when
     * the artist and the title are both in it and make up most of it; "cut-off line" when the text is
     * one of them whole and the start or the end of the other, and nothing else. Some stations never
     * send a long line whole ("Nine Inch Nails As Alive As You Need Me", "ils As Alive As You Need Me
     * To Be"), so that song's cover would otherwise never be found.
     */
    static String wholeMatch(String t, String artist, String title) {
        String how = wholeMatchExact(t, artist, title);
        if (how != null) return how;
        // The search bills the band, the station only the singer ("Stevie Ray Vaughan & Double Trouble",
        // "Tom Petty and the Heartbreakers"), and titles carry version tags ("(1985 Version)", "- Remastered").
        String lead = leadArtist(artist), plain = plainTitle(title);
        if (lead.equals(artist) && plain.equals(title)) return null;
        return wholeMatchExact(t, lead, plain);
    }

    /** The first name of a joint billing: the part before "&", "and", "with", "feat." (else the whole). */
    static String leadArtist(String artist) {
        if (artist == null) return "";
        String[] cut = artist.split("(?i)\\s+(?:&|and|with|feat\\.?|featuring|ft\\.?|x)\\s+", 2);
        String lead = cut[0].trim();
        return lead.replaceAll("[^A-Za-z0-9]", "").length() >= 4 ? lead : artist;
    }

    /** The title without a version tag: "(1985 Version)", "[Live]", "- Remastered 2011". */
    static String plainTitle(String title) {
        if (title == null) return "";
        String t = title.replaceAll("(?i)\\s*[(\\[][^)\\]]*(version|live|remaster|mix|edit|mono|stereo|demo|acoustic)[^)\\]]*[)\\]]", "")
                .replaceAll("(?i)\\s+-\\s+[^-]*(version|live|remaster|mix|edit|mono|stereo|demo|acoustic).*$", "").trim();
        return t.isEmpty() ? title : t;
    }

    private static String wholeMatchExact(String t, String artist, String title) {
        String text = norm(t), a = norm(artist), ti = norm(title);
        if (text.isEmpty() || a.isEmpty() || ti.isEmpty()) return null;
        int letters = text.replace(" ", "").length();
        if ((" " + text + " ").contains(" " + a + " ") && (" " + text + " ").contains(" " + ti + " ")
                && (a + ti).replace(" ", "").length() >= letters * 0.7) {
            return "whole line";
        }
        String[][] orders = {{a, ti}, {ti, a}};
        for (String[] o : orders) {
            String full = o[0], part = o[1];
            if (full.replace(" ", "").length() < 4) continue;
            String rest = null;
            if (text.startsWith(full + " ")) {
                rest = text.substring(full.length() + 1);
                if (!part.startsWith(rest)) rest = null;
            } else if (text.endsWith(" " + full)) {
                rest = text.substring(0, text.length() - full.length() - 1);
                if (!part.endsWith(rest)) rest = null;
            }
            if (rest != null && rest.replace(" ", "").length() >= 3) return "cut-off line";
        }
        return null;
    }

    /** [photoOk]: false for a patchy text, whose parts may be cut ("Amy Gr"): no artist photo then. */
    private static Song search(String[] parts, boolean photoOk) throws Exception {
        // A part with holes says little to the search: the whole part alone first, the pieces checked after.
        boolean h0 = parts[0].contains(HOLE), h1 = parts[1].contains(HOLE);
        if (h0 != h1) {
            String q = h0 ? parts[1] : parts[0];
            JSONArray data = query(q);
            Song best = pick(data, parts);
            Forensics.log("SONG", "  search [" + q + "] (the other part has holes): " + (data == null ? "no answer" : data.length() + " results"
                    + (best != null ? "" : ", none matched")) + describe(data, parts));
            if (best != null) return best;
        }
        String q = (parts[0] + " " + parts[1]).replace(HOLE, " ").replaceAll("\\s+", " ").trim();
        JSONArray data = query(q);
        Song best = pick(data, parts);
        Forensics.log("SONG", "  search [" + q + "]: " + (data == null ? "no answer" : data.length() + " results"
                + (best != null ? "" : ", none matched")) + describe(data, parts));
        if (best != null) return best;
        if (!photoOk) {
            Forensics.log("SONG", "  artist photo: not tried (the text had holes: a part may be cut short)");
            return null;
        }
        // Only the artist matched anything: their photo, with the text as sent.
        for (int i = 0; i < 2; i++) {
            String artist = parts[i], title = parts[1 - i];
            // A part starting in lower case is the cut-off end of a word ("ls" of "Holidays" in a text mixed
            // from two lines): never an artist, or "Ls" got a photo and "Natidayg Cole" showed as a song; nor a
            // title ("Whitesnake / ht").
            if (!startsLikeName(artist) || !startsLikeName(title)) {
                Forensics.log("SONG", "  artist photo: not tried for [" + artist + "] / [" + title + "] (starts in lower case: a cut-off piece)");
                continue;
            }
            JSONArray a = getJson("https://api.deezer.com/search/artist?limit=3&q=" + enc(artist)).optJSONArray("data");
            if (a == null) continue;
            for (int j = 0; j < a.length(); j++) {
                JSONObject o = a.getJSONObject(j);
                // The whole part must be the artist's name: a loose match named "artists" after fragments of
                // half-sent text ("Ingsha", "The FMs").
                boolean exact = !norm(o.optString("name")).isEmpty() && norm(o.optString("name")).equals(norm(artist));
                Forensics.log("SONG", "  artist photo for [" + artist + "]: " + o.optString("name") + (exact ? "  <- TAKEN" : "  (not the same name)"));
                if (exact) {
                    String pic = o.optString("picture_big", null);
                    Song s = new Song(o.optString("name"), title, pic);
                    s.source = "artist photo";
                    return s;
                }
            }
        }
        return null;
    }

    /** Starts with a capital letter or a digit, as names do ("U2", "deadmau5" excepted: rare on these stations). */
    static boolean startsLikeName(String part) {
        String p = part == null ? "" : part.trim();
        return !p.isEmpty() && !Character.isLowerCase(p.charAt(0));
    }

    /** The first results and why each was or was not the song, for the log. */
    private static String describe(JSONArray data, String[] parts) {
        if (data == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(6, data.length()); i++) {
            JSONObject t = data.optJSONObject(i);
            if (t == null) continue;
            String artist = t.optJSONObject("artist") != null ? t.optJSONObject("artist").optString("name") : "";
            String title = t.optString("title_short", t.optString("title"));
            boolean artistOk = artistFits(artist, parts[0]) || artistFits(artist, parts[1]);
            boolean titleOk = titleFits(title, parts[1]) || titleFits(title, parts[0]);
            b.append("\n      ").append(i + 1).append(". ").append(artist).append(" / ").append(title).append("  (")
                    .append(artistOk ? "artist ok" : "artist differs").append(", ")
                    .append(titleOk ? "title ok" : "title differs").append(")");
        }
        return b.toString();
    }

    private static Song pick(JSONArray data, String[] parts) {
        if (data == null) return null;
        for (int i = 0; i < data.length(); i++) {
            JSONObject t = data.optJSONObject(i);
            if (t == null) continue;
            String artist = t.optJSONObject("artist") != null ? t.optJSONObject("artist").optString("name") : "";
            String title = t.optString("title_short", t.optString("title"));
            for (int a = 0; a < 2; a++) {
                if (artistFits(artist, parts[a]) && titleFits(title, parts[1 - a])) {
                    JSONObject album = t.optJSONObject("album");
                    String cover = album != null ? album.optString("cover_big", null) : null;
                    Song s = new Song(artist, title, cover);
                    s.source = "artist and title";
                    return s;
                }
            }
        }
        // No result named the title letter for letter. The radio chip sometimes hands over a title with
        // letters of the line before left in it ("Merry Ch Formas, Happy Holidays" for *NSYNC's "Merry
        // Christmas, Happy Holidays"): the same artist's result with nearly that title is the song.
        for (int i = 0; i < data.length(); i++) {
            JSONObject t = data.optJSONObject(i);
            if (t == null) continue;
            String artist = t.optJSONObject("artist") != null ? t.optJSONObject("artist").optString("name") : "";
            String title = t.optString("title_short", t.optString("title"));
            for (int a = 0; a < 2; a++) {
                if (!parts[a].contains(HOLE) && artistFits(artist, parts[a]) && titleNearly(title, parts[1 - a])) {
                    JSONObject album = t.optJSONObject("album");
                    Song s = new Song(artist, title, album != null ? album.optString("cover_big", null) : null);
                    s.source = "artist and nearly the title";
                    return s;
                }
            }
        }
        return null;
    }

    /**
     * The search's [title] is nearly the text's [part]: both at least 10 letters long, and no more than
     * one letter in six wrong, missing or extra (with or without the title's version tag). Short titles
     * are left out: two of them are too easily a few letters apart.
     */
    static boolean titleNearly(String title, String part) {
        if (part == null || part.contains(HOLE)) return false;
        return nearly(norm(title), norm(part)) || nearly(norm(plainTitle(title)), norm(part));
    }

    private static boolean nearly(String x, String y) {
        int longer = Math.max(x.length(), y.length()), shorter = Math.min(x.length(), y.length());
        if (Math.min(x.replace(" ", "").length(), y.replace(" ", "").length()) < 10) return false;
        int allowed = longer / 6;
        if (longer - shorter > allowed) return false;
        int[] prev = new int[y.length() + 1], cur = new int[y.length() + 1];
        for (int j = 0; j <= y.length(); j++) prev[j] = j;
        for (int i = 1; i <= x.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= y.length(); j++) {
                int c = x.charAt(i - 1) == y.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + c);
            }
            int[] sw = prev; prev = cur; cur = sw;
        }
        return prev[y.length()] <= allowed;
    }

    /** The search's [artist] is the text's [part]: the same name, or the pieces of it (holeFits). */
    static boolean artistFits(String artist, String part) {
        if (part.contains(HOLE)) return holeFits(artist, part) || holeFits(leadArtist(artist), part);
        return same(artist, part);
    }

    /** The search's [title] is the text's [part], with or without a version tag, or the pieces of it. */
    static boolean titleFits(String title, String part) {
        if (part.contains(HOLE)) return holeFits(title, part) || holeFits(plainTitle(title), part);
        return same(title, part) || same(plainTitle(title), part);
    }

    private static JSONArray query(String q) throws Exception {
        return getJson("https://api.deezer.com/search?limit=" + SEARCH_LIMIT + "&q=" + enc(q)).optJSONArray("data");
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static JSONObject getJson(String url) throws Exception {
        // CoverNet's client: IPv4 first over the Bluetooth tether, pooled connections, redirects.
        String kept;
        synchronized (ANSWERS) { kept = ANSWERS.get(url); }
        if (kept != null) {
            Forensics.log("WEB", "from memory (not sent again) " + url);
            return new JSONObject(kept);
        }
        long t0 = android.os.SystemClock.elapsedRealtime();
        String net = Forensics.net();
        int code = -1;
        try (okhttp3.Response r = CoverNet.open(url, null, 6000, 8000, true)) {
            code = r.code();
            if (!r.isSuccessful() || r.body() == null) throw new java.io.IOException("HTTP " + code);
            byte[] body = CoverNet.readUpTo(r.body().byteStream(), 4 * 1024 * 1024);
            Forensics.log("WEB", "HTTP " + code + " " + body.length + " bytes in " + (android.os.SystemClock.elapsedRealtime() - t0)
                    + " ms " + url + " | net " + net);
            String text = new String(body, "UTF-8");
            JSONObject json = new JSONObject(text);
            // Deezer answers a busy moment with HTTP 200 and an "error" object: not kept, so it is asked again.
            if (!json.has("error")) synchronized (ANSWERS) { ANSWERS.put(url, text); }
            return json;
        } catch (Exception e) {
            Forensics.log("WEB", "FAILED (HTTP " + code + ") after " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms "
                    + url + " : " + Forensics.why(e) + " | net " + net);
            throw e;
        }
    }
}
