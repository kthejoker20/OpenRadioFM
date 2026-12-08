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
final class SongArt {
    private static final String TAG = "SongArt";
    /** A lookup that failed for want of a network is tried again after this long. */
    private static final long RETRY_MS = 60_000;

    /** What is shown for one radio text. */
    static final class Song {
        final String artist;
        final String title;
        /** Album cover, or the artist's photo; null when nothing matched. */
        final String artUrl;

        Song(String artist, String title, String artUrl) {
            this.artist = artist;
            this.title = title;
            this.artUrl = artUrl;
        }
    }

    interface Listener {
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
    private static final Map<String, Long> FAILED_AT = new LinkedHashMap<>();
    private static String sPending;

    private SongArt() {}

    // ------------------------------------------------------------------ parsing

    /**
     * The two parts of a song in a radio text, as sent ({@code [first, second]}), or null when it
     * does not look like a song (a slogan). Which part is the artist is settled by the lookup.
     */
    static String[] split(String radioText, String stationName) {
        if (radioText == null) return null;
        // Hidden characters (seen on the car's screen as a wide gap), or several spaces, between
        // two parts count as a separator.
        String t = radioText.replaceAll("[\\p{Cntrl}\\u00A0\\u2000-\\u200B\\uFFFD]+", "  ").trim()
                .replaceAll(" {2,}", " | ").replaceAll("\\s+", " ");
        // Prefixes and station tags around the song.
        t = t.replaceAll("(?i)^(now playing|now on air|on air|playing now|you'?re listening to|listening to|currently playing)\\s*[:\\-]?\\s*", "");
        t = t.replaceAll("(?i)\\s+(on|at)\\s+\\d{2,3}(\\.\\d)?\\b.*$", "");
        t = t.replaceAll("(?i)\\s*[|\\-]\\s*\\d{2,3}\\.\\d\\b.*$", "");
        if (stationName != null && stationName.trim().length() >= 3) {
            t = t.replaceAll("(?i)\\s*[|\\-]?\\s*" + java.util.regex.Pattern.quote(stationName.trim()) + "\\s*$", "");
        }
        t = t.trim();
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
        parts[0] = clean(parts[0]);
        parts[1] = clean(parts[1]);
        if (parts[0].length() < 2 || parts[1].length() < 2) return null;
        return parts;
    }

    private static int indexOfSeparator(String t) {
        for (String sep : new String[]{" - ", " – ", " — ", " / ", " : ", " | "}) {
            int i = t.indexOf(sep);
            if (i > 0) return i;
        }
        return -1;
    }

    private static String clean(String s) {
        return s.replaceAll("^[\\s\"'“”]+|[\\s\"'“”.!]+$", "");
    }

    /** Lower case, no accents or punctuation: for comparing names. */
    static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toLowerCase(Locale.ROOT).replace("&", "and").replaceAll("[^a-z0-9]+", " ").trim();
    }

    /** {@code a} and {@code b} name the same thing, allowing one to contain the other. */
    static boolean same(String a, String b) {
        String x = norm(a), y = norm(b);
        if (x.isEmpty() || y.isEmpty()) return false;
        return x.equals(y) || (x.length() >= 3 && y.contains(x)) || (y.length() >= 3 && x.contains(y));
    }

    // ------------------------------------------------------------------ lookup

    /** The song for a radio text, from the cache, or looked up once; the listener runs on the main thread. */
    static void lookup(String radioText, String stationName, Listener listener) {
        final String[] parts = split(radioText, stationName);
        if (parts == null) {
            listener.onSong(radioText, null);
            return;
        }
        final String key = norm(parts[0]) + "|" + norm(parts[1]);
        Song cached;
        synchronized (CACHE) {
            cached = CACHE.get(key);
        }
        if (cached != null) {
            listener.onSong(radioText, cached);
            return;
        }
        // Until the cover arrives: the text as sent, first part as the artist.
        listener.onSong(radioText, new Song(parts[0], parts[1], null));
        synchronized (CACHE) {
            Long failed = FAILED_AT.get(key);
            if (failed != null && System.currentTimeMillis() - failed < RETRY_MS) return;
            if (key.equals(sPending)) return;
            sPending = key;
        }
        IO.execute(() -> {
            Song found = null;
            boolean networkError = false;
            try {
                found = search(parts);
            } catch (Exception e) {
                networkError = true;
                Log.i(TAG, "lookup failed (" + e.getClass().getSimpleName() + "): " + parts[0] + " / " + parts[1]);
            }
            final Song result = found != null ? found : new Song(parts[0], parts[1], null);
            synchronized (CACHE) {
                sPending = null;
                if (networkError) FAILED_AT.put(key, System.currentTimeMillis());
                else CACHE.put(key, result);
            }
            if (!networkError) Log.i(TAG, (found != null ? "found " : "no match ") + result.artist + " / " + result.title);
            synchronized (SongArt.class) {
                if (sMain == null) sMain = new Handler(Looper.getMainLooper());
            }
            sMain.post(() -> listener.onSong(radioText, result));
        });
    }

    private static Song search(String[] parts) throws Exception {
        JSONArray data = query(parts[0] + " " + parts[1]);
        Song best = pick(data, parts);
        if (best != null) return best;
        // Only the artist matched anything: their photo, with the text as sent.
        for (int i = 0; i < 2; i++) {
            String artist = parts[i], title = parts[1 - i];
            JSONArray a = getJson("https://api.deezer.com/search/artist?limit=3&q=" + enc(artist)).optJSONArray("data");
            if (a == null) continue;
            for (int j = 0; j < a.length(); j++) {
                JSONObject o = a.getJSONObject(j);
                if (same(o.optString("name"), artist)) {
                    String pic = o.optString("picture_xl", null);
                    return new Song(o.optString("name"), title, pic);
                }
            }
        }
        return null;
    }

    private static Song pick(JSONArray data, String[] parts) {
        if (data == null) return null;
        for (int i = 0; i < data.length(); i++) {
            JSONObject t = data.optJSONObject(i);
            if (t == null) continue;
            String artist = t.optJSONObject("artist") != null ? t.optJSONObject("artist").optString("name") : "";
            String title = t.optString("title_short", t.optString("title"));
            for (int a = 0; a < 2; a++) {
                if (same(artist, parts[a]) && same(title, parts[1 - a])) {
                    JSONObject album = t.optJSONObject("album");
                    String cover = album != null ? album.optString("cover_xl", null) : null;
                    return new Song(artist, title, cover);
                }
            }
        }
        return null;
    }

    private static JSONArray query(String q) throws Exception {
        return getJson("https://api.deezer.com/search?limit=10&q=" + enc(q)).optJSONArray("data");
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static JSONObject getJson(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(8000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new JSONObject(out.toString("UTF-8"));
        } finally {
            c.disconnect();
        }
    }
}
