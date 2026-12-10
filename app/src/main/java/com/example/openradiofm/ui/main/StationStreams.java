package com.example.openradiofm.ui.main;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Personal build: finds the internet stream of the local FM station on a frequency, by its call letters.
 * Looks in iHeart's station directory (it lists most US stations, not only iHeart's own), then
 * StreamTheWorld, then Radio Browser, and keeps the leanest good stream (AAC at 48-64 kbps first, to save
 * data). The answer is remembered per frequency, so each station is looked up once. Network work: call
 * {@link #lookup} off the main thread.
 */
final class StationStreams {
    private static final String TAG = "StationStreams";
    private static final String PREFS = "station_streams";
    private static final String UA = "OpenRadioFM";
    private static final long KEEP_FOUND_MS = 30L * 24 * 3600 * 1000;
    private static final long RETRY_NONE_MS = 3L * 24 * 3600 * 1000;

    /** A stream for one station. {@code kbps} is 0 when unknown. */
    static final class Found {
        final String url, codec, source, call;
        final int kbps;

        Found(String url, String codec, int kbps, String source, String call) {
            this.url = url;
            this.codec = codec == null ? "" : codec;
            this.kbps = kbps;
            this.source = source;
            this.call = call;
        }

        String label() {
            String c = codec.isEmpty() ? "" : codec;
            return kbps > 0 ? (c.isEmpty() ? kbps + "k" : c + " " + kbps + "k") : c;
        }
    }

    private StationStreams() {}

    /** The remembered stream for {@code khz}, or null if none is known (yet). */
    static Found cached(Context ctx, int khz) {
        try {
            String s = prefs(ctx).getString("s_" + khz, null);
            if (s == null) return null;
            JSONObject o = new JSONObject(s);
            if (System.currentTimeMillis() - o.optLong("t") > KEEP_FOUND_MS) return null;
            return new Found(o.getString("url"), o.optString("codec"), o.optInt("kbps"), o.optString("src"), o.optString("call"));
        } catch (Exception e) {
            return null;
        }
    }

    /** True if a recent lookup found no stream for {@code khz} (looked up again after a few days). */
    static boolean knownNone(Context ctx, int khz) {
        long t = prefs(ctx).getLong("none_" + khz, 0L);
        return t > 0 && System.currentTimeMillis() - t < RETRY_NONE_MS;
    }

    /** Forget {@code khz}'s stream (it failed to play), so the next try looks it up again. */
    static void forget(Context ctx, int khz) {
        prefs(ctx).edit().remove("s_" + khz).remove("none_" + khz).apply();
    }

    /** Looks the station up on the internet and remembers the answer. Blocking: not on the main thread. */
    static Found lookup(Context ctx, int khz, String ps, String rt) {
        String call = OnlineLogos.callSign(ctx, khz, ps, rt);
        if (call == null || call.isEmpty()) {
            Log.i(TAG, khz + ": no station in the table");
            return null; // not remembered as none: the table may know it later (other band / PS)
        }
        List<Found> all = new ArrayList<>();
        boolean networkOk = false;
        try {
            all.addAll(iheart(call, khz));
            networkOk = true;
        } catch (Exception e) {
            Log.i(TAG, call + " iHeart: " + e.getClass().getSimpleName() + " " + e.getMessage());
        }
        Found best = best(all);
        if (best == null || score(best) >= 1) {
            try {
                all.addAll(streamTheWorld(call));
                networkOk = true;
            } catch (Exception e) {
                Log.i(TAG, call + " StreamTheWorld: " + e.getClass().getSimpleName());
            }
            try {
                all.addAll(radioBrowser(call, khz));
                networkOk = true;
            } catch (Exception e) {
                Log.i(TAG, call + " Radio Browser: " + e.getClass().getSimpleName());
            }
            best = best(all);
        }
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (best != null) {
            try {
                JSONObject o = new JSONObject();
                o.put("url", best.url).put("codec", best.codec).put("kbps", best.kbps)
                        .put("src", best.source).put("call", best.call).put("t", System.currentTimeMillis());
                ed.putString("s_" + khz, o.toString()).remove("none_" + khz);
            } catch (Exception ignored) {}
            Log.i(TAG, khz + " " + call + ": " + best.source + " " + best.label() + " " + best.url);
        } else if (networkOk) {
            ed.putLong("none_" + khz, System.currentTimeMillis());
            Log.i(TAG, khz + " " + call + ": no stream found");
        }
        ed.apply();
        return best;
    }

    // ------------------------------------------------------------------ choosing

    /** Lower is better: lean AAC first, then other AAC, then MP3, unknown last. */
    static double score(Found f) {
        boolean aac = f.codec.startsWith("AAC");
        int k = f.kbps;
        if (aac) {
            if (k >= 40 && k <= 96) return k / 1000.0;
            if (k == 0) return 0.5;
            if (k < 40) return 1 + k / 1000.0;
            return 2 + k / 1000.0;
        }
        if (f.codec.equals("MP3")) return k > 0 && k <= 128 ? 3 + k / 1000.0 : 3.5;
        return 4;
    }

    static Found best(List<Found> list) {
        Found best = null;
        for (Found f : list) if (best == null || score(f) < score(best)) best = f;
        return best;
    }

    // ------------------------------------------------------------------ sources

    private static List<Found> iheart(String call, int khz) throws Exception {
        List<Found> out = new ArrayList<>();
        JSONObject o = new JSONObject(get("https://api.iheart.com/api/v2/content/liveStations?callLetters="
                + URLEncoder.encode(call + "-FM", "UTF-8"), 8000));
        JSONArray hits = o.optJSONArray("hits");
        if (hits == null) return out;
        for (int i = 0; i < hits.length(); i++) {
            JSONObject h = hits.getJSONObject(i);
            String freq = h.optString("freq");
            if (!freq.isEmpty() && !sameFreq(freq, khz)) continue;
            JSONObject streams = h.optJSONObject("streams");
            if (streams == null) continue;
            // Secure variants first; one of each kind is enough.
            String hls = streams.optString("secure_hls_stream", streams.optString("hls_stream", ""));
            String sc = streams.optString("secure_shoutcast_stream", streams.optString("shoutcast_stream", ""));
            if (!hls.isEmpty()) {
                Found f = probeHls(hls, "iHeart", call);
                if (f != null) out.add(f);
            }
            if (!sc.isEmpty()) {
                Found f = probeIcy(sc, "iHeart", call);
                if (f != null) out.add(f);
            }
            if (!out.isEmpty()) break;
        }
        return out;
    }

    private static List<Found> streamTheWorld(String call) {
        List<Found> out = new ArrayList<>();
        for (String mount : new String[]{call + "FMAAC", call + "FM"}) {
            Found f = probeIcy("https://playerservices.streamtheworld.com/api/livestream-redirect/" + mount, "StreamTheWorld", call);
            if (f != null) {
                out.add(f);
                if (f.codec.startsWith("AAC")) break; // the AAC one is the lean one
            }
        }
        return out;
    }

    private static List<Found> radioBrowser(String call, int khz) throws Exception {
        List<Found> out = new ArrayList<>();
        JSONArray arr = new JSONArray(get("https://de1.api.radio-browser.info/json/stations/search?countrycode=US&hidebroken=true&limit=15&name="
                + URLEncoder.encode(call, "UTF-8"), 8000));
        String mhz = String.format(Locale.US, "%.1f", khz / 1000.0);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.getJSONObject(i);
            String name = s.optString("name").toUpperCase(Locale.US);
            // The name search matches inside words: keep only this station (its letters or its dial number).
            if (!name.matches(".*\\b" + call + "\\b.*") && !name.contains(mhz)) continue;
            String url = s.optString("url_resolved", s.optString("url", ""));
            if (url.isEmpty()) continue;
            out.add(new Found(url, codecName(s.optString("codec")), s.optInt("bitrate"), "Radio Browser", call));
        }
        return out;
    }

    // ------------------------------------------------------------------ probes

    /** An HLS playlist: its leanest variant at 32 kbps or more tells the cost (the player keeps to it). */
    private static Found probeHls(String url, String src, String call) {
        try {
            String text = get(url, 8000);
            int bestBw = 0;
            boolean aac = text.contains("mp4a");
            for (String line : text.split("\n")) {
                if (!line.startsWith("#EXT-X-STREAM-INF")) continue;
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("BANDWIDTH=(\\d+)").matcher(line);
                if (m.find()) {
                    int bw = Integer.parseInt(m.group(1));
                    if (bw >= 32000 && (bestBw == 0 || bw < bestBw)) bestBw = bw;
                }
            }
            if (!text.contains("#EXTM3U")) return null;
            return new Found(url, aac ? "AAC" : "", bestBw / 1000, src, call);
        } catch (Exception e) {
            Log.i(TAG, call + " HLS probe: " + e.getClass().getSimpleName());
            return null;
        }
    }

    /** A plain (Icecast / SHOUTcast) stream: its headers tell format and bitrate; no audio is downloaded. */
    private static Found probeIcy(String url, String src, String call) {
        HttpURLConnection c = null;
        try {
            String u = url;
            for (int hop = 0; hop < 5; hop++) {
                c = (HttpURLConnection) new URL(u).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(6000);
                c.setReadTimeout(6000);
                c.setRequestProperty("User-Agent", UA);
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    c = null;
                    if (loc == null) return null;
                    u = new URL(new URL(u), loc).toString();
                    continue;
                }
                if (code != 200) return null;
                String type = c.getContentType() == null ? "" : c.getContentType().toLowerCase(Locale.US);
                int kbps = 0;
                try {
                    String br = c.getHeaderField("icy-br");
                    if (br != null) kbps = Integer.parseInt(br.split(",")[0].trim());
                } catch (Exception ignored) {}
                String codec = type.contains("aacp") ? "AAC+" : type.contains("aac") ? "AAC" : type.contains("mpeg") ? "MP3" : "";
                if (codec.isEmpty() && !type.startsWith("audio")) return null;
                // Keep the original address (the redirect target can be a short-lived server).
                return new Found(url, codec, kbps, src, call);
            }
            return null;
        } catch (Exception e) {
            Log.i(TAG, call + " probe " + src + ": " + e.getClass().getSimpleName());
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ------------------------------------------------------------------ helpers

    static String codecName(String c) {
        String u = c == null ? "" : c.toUpperCase(Locale.US);
        if (u.contains("AAC+") || u.contains("HE")) return "AAC+";
        if (u.contains("AAC")) return "AAC";
        if (u.contains("MP3") || u.contains("MPEG")) return "MP3";
        return "";
    }

    static boolean sameFreq(String freq, int khz) {
        try {
            return Math.abs(Math.round(Double.parseDouble(freq.trim()) * 1000) - khz) < 50;
        } catch (Exception e) {
            return true;
        }
    }

    private static String get(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", UA);
            c.setInstanceFollowRedirects(true);
            if (c.getResponseCode() != 200) throw new java.io.IOException("HTTP " + c.getResponseCode());
            StringBuilder b = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                char[] buf = new char[4096];
                int n;
                while ((n = r.read(buf)) > 0 && b.length() < 400_000) b.append(buf, 0, n);
            }
            return b.toString();
        } finally {
            c.disconnect();
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
