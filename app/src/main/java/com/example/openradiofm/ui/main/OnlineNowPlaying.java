package com.example.openradiofm.ui.main;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Personal build: the song a station is playing, asked from the internet WITHOUT playing its stream,
 * for stations whose radio text names no song. Three sources, cheapest first:
 * <ol>
 *   <li>iHeart's "current track" answer for its own stations (about 400 bytes),</li>
 *   <li>Triton's now-playing answer for StreamTheWorld stations (about 500 bytes),</li>
 *   <li>the title inside the station's stream: connect, read up to the first title (usually 16 KB of
 *       audio that is thrown away), hang up.</li>
 * </ol>
 * The source that answered for a station is remembered while the app runs. Nothing here decides
 * whether to show the song: the service does (a song from the radio itself always wins).
 */
public final class OnlineNowPlaying {
    private OnlineNowPlaying() {}

    /** The switch in settings ("RadioPresets" prefs). On unless switched off. */
    public static final String PREF_ENABLED = "pref_online_song_enabled";

    private static final String PREFS = "online_now_playing";
    private static final String UA = "Mozilla/5.0 (Linux; Android 9) OpenRadioFM-personal/1.0";
    /** How long a "this station is not on iHeart" answer is kept. */
    private static final long IHEART_NONE_MS = 3L * 24 * 3600 * 1000;
    private static final long CALL_KEPT_MS = 10 * 60_000L;
    /** The stream's title block is not read past this much audio. */
    private static final int ICY_MAX_SKIP = 48 * 1024;

    /** A song as a source named it. {@code endsAtMs} is wall-clock, 0 when the source gives no times. */
    public static final class Track {
        public final String artist, title, artUrl, source;
        public final long startsAtMs, endsAtMs;

        Track(String artist, String title, String artUrl, long startsAtMs, long endsAtMs, String source) {
            this.artist = artist;
            this.title = title;
            this.artUrl = artUrl;
            this.startsAtMs = startsAtMs;
            this.endsAtMs = endsAtMs;
            this.source = source;
        }

        public boolean same(String otherArtist, String otherTitle) {
            return otherArtist != null && otherTitle != null
                    && SongArt.norm(artist).equals(SongArt.norm(otherArtist))
                    && SongArt.norm(title).equals(SongArt.norm(otherTitle));
        }
    }

    /** One poll's answer: the song (null: none known now) and when to ask again. */
    public static final class Answer {
        public final Track track;
        public final long nextMs;

        Answer(Track track, long nextMs) {
            this.track = track;
            this.nextMs = nextMs;
        }
    }

    public interface Listener {
        /** On the main thread. */
        void onAnswer(int khz, Answer answer);
    }

    /** What is known about one station (by call letters) while the app runs. Used on IO only. */
    private static final class Station {
        String source;      // "iheart", "triton", "icy": the one that named a song; null: none yet
        int emptyRounds;    // polls in a row without a song
        int icyEmpty;       // stream reads in a row without a title
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "OpenRadioFM-online-song");
        t.setDaemon(true);
        return t;
    });
    /** Made on first use: the class is also loaded by plain unit tests, where there is no Looper. */
    private static Handler sMain;
    private static final Map<String, Station> STATIONS = new HashMap<>();
    private static int sCallKhz;
    private static String sCall;
    private static long sCallAt;

    /** Asks for the song on {@code khz}; answers on the main thread. Never throws. */
    public static void fetch(Context context, final int khz, final String ps, final Listener listener) {
        final Context app = context.getApplicationContext();
        if (sMain == null) sMain = new Handler(Looper.getMainLooper());
        final Handler main = sMain;
        IO.execute(() -> {
            Answer a;
            try {
                a = poll(app, khz, ps);
            } catch (Throwable t) {
                Forensics.log("ONLINE", "song lookup failed (" + khz + " kHz): " + t);
                a = new Answer(null, 60_000L);
            }
            final Answer done = a;
            main.post(() -> listener.onAnswer(khz, done));
        });
    }

    private static Answer poll(Context app, int khz, String ps) {
        if (!StationStreams.online(app)) return new Answer(null, 30_000L);
        long nowUp = android.os.SystemClock.elapsedRealtime();
        if (khz != sCallKhz || sCall == null || nowUp - sCallAt > CALL_KEPT_MS) {
            sCall = StationStreams.callFor(app, khz, ps, null);
            sCallKhz = khz;
            sCallAt = nowUp;
        }
        final String call = sCall;
        if (call == null) {
            Forensics.logChange("online-" + khz, "ONLINE", khz + " kHz: which station this is isn't known; no online song");
            return new Answer(null, 5 * 60_000L);
        }
        Station st = STATIONS.get(call);
        if (st == null) STATIONS.put(call, st = new Station());

        Track t = null;
        boolean failed = false;
        String[] order = st.source != null ? new String[]{st.source} : new String[]{"iheart", "triton", "icy"};
        for (String src : order) {
            try {
                if ("iheart".equals(src)) t = fromIheart(app, call, khz);
                else if ("triton".equals(src)) t = fromTriton(app, call);
                else t = fromIcy(app, call, st);
            } catch (Exception e) {
                failed = true;
                Forensics.logChange("online-err-" + call, "ONLINE", call + ": " + src + " did not answer: " + e);
            }
            if (t != null) {
                st.source = src;
                break;
            }
        }
        long nowMs = System.currentTimeMillis();
        if (t != null && !current(t, nowMs)) {
            Forensics.logChange("online-" + khz, "ONLINE", call + ": " + t.source + " still names a song that has ended ("
                    + t.artist + " / " + t.title + ")");
            t = null;
        }
        if (t == null) {
            st.emptyRounds++;
            // A source that worked before but names nothing for a long while: look at the others again.
            if (st.source != null && st.emptyRounds >= 6) st.source = null;
            Forensics.logChange("online-" + khz, "ONLINE", call + ": no song online now"
                    + (failed ? " (a source did not answer)" : ""));
            return new Answer(null, Math.min(10 * 60_000L, 30_000L << Math.min(5, st.emptyRounds - 1)));
        }
        st.emptyRounds = 0;
        Forensics.logChange("online-" + khz, "ONLINE", call + ": " + t.artist + " / " + t.title + " (from " + t.source + ")");
        return new Answer(t, nextPollMs(t, nowMs));
    }

    /** After a song's stated end it still counts for this long (clocks differ by a few seconds). */
    public static final long END_MARGIN_MS = 5_000L;

    /** The source's times can be used: it gave both, and the stereo's clock is not far off them. */
    public static boolean timed(Track t, long nowMs) {
        return t.endsAtMs > 0 && t.startsAtMs > 0 && Math.abs(nowMs - t.startsAtMs) <= 12L * 3600 * 1000;
    }

    /** A song with times counts while it runs (plus a margin); a clock far off the source's is not trusted. */
    static boolean current(Track t, long nowMs) {
        return !timed(t, nowMs) || nowMs <= t.endsAtMs + END_MARGIN_MS;
    }

    /** Ask again just after the song ends when the source says when; else every 30 s (60 s for a stream read). */
    static long nextPollMs(Track t, long nowMs) {
        if (timed(t, nowMs)) {
            // Just after the end margin, so the ended song is no longer named as current.
            return Math.max(15_000L, Math.min(240_000L, t.endsAtMs - nowMs + END_MARGIN_MS + 3_000L));
        }
        return "icy".equals(t.source) ? 60_000L : 30_000L;
    }

    // ------------------------------------------------------------------ iHeart

    private static Track fromIheart(Context app, String call, int khz) throws Exception {
        SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long id = p.getLong("ih_" + call, 0L);
        if (id < 0 && System.currentTimeMillis() - p.getLong("ih_at_" + call, 0L) < IHEART_NONE_MS) return null;
        if (id <= 0) {
            id = -1;
            JSONObject o = new JSONObject(text("https://api.iheart.com/api/v2/content/liveStations?callLetters="
                    + URLEncoder.encode(call + "-FM", "UTF-8"), 200_000));
            JSONArray hits = o.optJSONArray("hits");
            for (int i = 0; hits != null && i < hits.length(); i++) {
                JSONObject h = hits.getJSONObject(i);
                String freq = h.optString("freq");
                if (!freq.isEmpty() && !StationStreams.sameFreq(freq, khz)) continue;
                if (h.optLong("id") > 0) {
                    id = h.optLong("id");
                    break;
                }
            }
            p.edit().putLong("ih_" + call, id).putLong("ih_at_" + call, System.currentTimeMillis()).apply();
            Forensics.log("ONLINE", call + ": " + (id > 0 ? "iHeart station " + id : "not an iHeart station"));
            if (id <= 0) return null;
        }
        try (okhttp3.Response r = CoverNet.open("https://us.api.iheart.com/api/v3/live-meta/stream/" + id
                + "/currentTrackMeta", UA, 6000, 8000, true)) {
            if (!r.isSuccessful() || r.body() == null) { // 410: nothing playing (talk, ads)
                Forensics.log("WEB", "online song check HTTP " + r.code() + " iHeart station " + id);
                return null;
            }
            byte[] body = CoverNet.readUpTo(r.body().byteStream(), 50_000);
            Forensics.log("WEB", "online song check " + body.length + " bytes iHeart station " + id);
            return parseIheart(new String(body, "UTF-8"));
        }
    }

    static Track parseIheart(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String title = o.optString("title").trim(), artist = o.optString("artist").trim();
            if (title.isEmpty() || artist.isEmpty()) return null;
            String img = o.optString("imagePath").trim();
            if (img.startsWith("http://")) img = "https://" + img.substring(7);
            return new Track(artist, title, img.isEmpty() ? null : img, o.optLong("startTime"), o.optLong("endTime"), "iheart");
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ Triton (StreamTheWorld)

    private static Track fromTriton(Context app, String call) throws Exception {
        String mount = call + "FM";
        StationStreams.Found f = StationStreams.cached(app, call);
        if (f != null && f.url != null) {
            Matcher m = Pattern.compile("streamtheworld\\.com(?::\\d+)?/(?:api/livestream-redirect/)?([A-Z0-9_]+?)(?:_SC)?(?:[./?].*)?$")
                    .matcher(f.url);
            if (m.find()) mount = m.group(1);
        }
        return parseTriton(text("https://np.tritondigital.com/public/nowplaying?mountName="
                + URLEncoder.encode(mount, "UTF-8") + "&numberToFetch=1&eventType=track", 50_000));
    }

    private static final Pattern TRITON_PROP =
            Pattern.compile("<property name=\"([a-z_]+)\">\\s*(?:<!\\[CDATA\\[(.*?)\\]\\]>|([^<]*))\\s*</property>", Pattern.DOTALL);

    static Track parseTriton(String xml) {
        if (xml == null) return null;
        Map<String, String> props = new HashMap<>();
        Matcher m = TRITON_PROP.matcher(xml);
        while (m.find()) {
            String v = m.group(2) != null ? m.group(2) : m.group(3);
            if (!props.containsKey(m.group(1))) props.put(m.group(1), v == null ? "" : v.trim());
        }
        String title = props.get("cue_title"), artist = props.get("track_artist_name");
        if (title == null || artist == null || title.isEmpty() || artist.isEmpty()) return null;
        long start = 0, end = 0;
        try {
            start = Long.parseLong(props.get("cue_time_start"));
            end = start + Long.parseLong(props.get("cue_time_duration"));
        } catch (Exception ignored) {
        }
        return new Track(artist, title, null, start, end, "triton");
    }

    // ------------------------------------------------------------------ the title inside the stream

    private static Track fromIcy(Context app, String call, Station st) throws Exception {
        if (st.icyEmpty >= 2) return null; // this stream carries no titles: don't spend data on it again
        StationStreams.Found f = StationStreams.cached(app, call);
        if (f == null || f.url == null || f.url.contains(".m3u8")) return null; // none remembered, or HLS
        try (okhttp3.Response r = CoverNet.open(f.url, UA, 6000, 8000, true, "Icy-MetaData", "1")) {
            int every;
            try {
                every = Integer.parseInt(r.header("icy-metaint", "0").trim());
            } catch (Exception e) {
                every = 0;
            }
            if (!r.isSuccessful() || r.body() == null || every <= 0 || every > ICY_MAX_SKIP) {
                st.icyEmpty = 2;
                return null;
            }
            InputStream in = r.body().byteStream();
            skipFully(in, every);
            int len = in.read() * 16;
            Track t = len > 0 ? parseIcy(new String(readFully(in, len), "UTF-8")) : null;
            Forensics.log("ONLINE", call + ": read " + (every + 1 + Math.max(0, len)) + " bytes of the stream for its title");
            st.icyEmpty = t == null ? st.icyEmpty + 1 : 0;
            return t;
        }
    }

    private static final Pattern ICY_TITLE = Pattern.compile("StreamTitle='(.*?)';", Pattern.DOTALL);

    /** "StreamTitle='Artist - Song';..." -> the song; a title with no " - ", or an ad, is not a song. */
    static Track parseIcy(String meta) {
        if (meta == null) return null;
        Matcher m = ICY_TITLE.matcher(meta);
        if (!m.find()) return null;
        String s = m.group(1).replace('\u0000', ' ').trim();
        int cut = s.indexOf(" - ");
        if (cut <= 0 || SongArt.adLike(s)) return null;
        String artist = s.substring(0, cut).trim(), title = s.substring(cut + 3).trim();
        if (artist.isEmpty() || title.isEmpty()) return null;
        return new Track(artist, title, null, 0, 0, "icy");
    }

    // ------------------------------------------------------------------ helpers

    private static String text(String url, int maxBytes) throws Exception {
        byte[] body = CoverNet.getBytes(url, UA, 6000, 8000, maxBytes);
        Forensics.log("WEB", "online song check " + body.length + " bytes " + url);
        return new String(body, "UTF-8");
    }

    private static void skipFully(InputStream in, int n) throws java.io.IOException {
        byte[] buf = new byte[8192];
        while (n > 0) {
            int got = in.read(buf, 0, Math.min(buf.length, n));
            if (got < 0) throw new java.io.EOFException("stream ended before its title");
            n -= got;
        }
    }

    private static byte[] readFully(InputStream in, int n) throws java.io.IOException {
        byte[] out = new byte[n];
        int at = 0;
        while (at < n) {
            int got = in.read(out, at, n - at);
            if (got < 0) throw new java.io.EOFException("stream ended inside its title");
            at += got;
        }
        return out;
    }
}
