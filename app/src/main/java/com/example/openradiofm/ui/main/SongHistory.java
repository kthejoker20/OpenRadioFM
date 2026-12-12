package com.example.openradiofm.ui.main;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Personal build: the last five songs the radio identified (artist, title, station, time, cover link),
 * newest first, kept between restarts. Written by the radio service as each song is found; shown by
 * the Recent button on the main screen (see {@link StereoPanel}).
 */
public final class SongHistory {
    public static final int MAX = 30;
    private static final String PREFS = "song_history";
    private static final String KEY = "songs";

    public static final class Entry {
        public final String artist, title, station, coverUrl;
        public final long at;

        Entry(String artist, String title, String station, String coverUrl, long at) {
            this.artist = artist; this.title = title; this.station = station; this.coverUrl = coverUrl; this.at = at;
        }

        String key() { return artist.trim().toLowerCase(Locale.ROOT) + "|" + title.trim().toLowerCase(Locale.ROOT); }
    }

    private SongHistory() {}

    /** Puts a song at the top (once: a song already at the top only gets its cover filled in). */
    public static synchronized void add(Context context, String artist, String title, String station, String coverUrl) {
        if (artist == null || title == null || artist.trim().isEmpty() || title.trim().isEmpty()) return;
        Entry fresh = new Entry(artist.trim(), title.trim(), station == null ? "" : station.trim(),
                coverUrl == null ? "" : coverUrl, System.currentTimeMillis());
        List<Entry> list = list(context);
        if (!list.isEmpty() && list.get(0).key().equals(fresh.key())) {
            Entry top = list.get(0);
            if (!top.coverUrl.isEmpty() || fresh.coverUrl.isEmpty()) return;
            list.set(0, new Entry(top.artist, top.title, top.station, fresh.coverUrl, top.at));
        } else {
            List<Entry> next = new ArrayList<>();
            next.add(fresh);
            for (Entry e : list) if (!e.key().equals(fresh.key()) && next.size() < MAX) next.add(e);
            list = next;
        }
        save(context, list);
        // The small cover is fetched now, while the song plays, so the list shows it at once when opened.
        if (!fresh.coverUrl.isEmpty()) {
            try {
                // After the big cover has had its turn on the phone's connection (they shared it).
                final android.content.Context app = context.getApplicationContext();
                final String small = thumb(fresh.coverUrl);
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    try {
                        com.bumptech.glide.Glide.with(app).downloadOnly().load(small).submit();
                    } catch (Exception ignored) {
                    }
                }, 10_000);
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * The list's small cover: Deezer serves any square size, and 120x120 is about 6 KB where the 500x500
     * the background uses is about 50 KB. Other addresses are used as they are.
     */
    public static String thumb(String url) {
        if (url == null || !url.contains("dzcdn.net")) return url;
        return url.replaceFirst("/\\d+x\\d+-", "/120x120-");
    }

    public static synchronized List<Entry> list(Context context) {
        List<Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(context).getString(KEY, "[]"));
            for (int i = 0; i < a.length() && out.size() < MAX; i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Entry(o.optString("artist"), o.optString("title"), o.optString("station"),
                        o.optString("cover"), o.optLong("at")));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static void save(Context context, List<Entry> list) {
        JSONArray a = new JSONArray();
        try {
            for (Entry e : list) a.put(new JSONObject().put("artist", e.artist).put("title", e.title)
                    .put("station", e.station).put("cover", e.coverUrl).put("at", e.at));
        } catch (Exception ignored) {}
        prefs(context).edit().putString(KEY, a.toString()).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
