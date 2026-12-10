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
 * Personal build: finds the internet stream of the FM station on a frequency, by its call letters.
 * Which station: the FCC's list and the car's position (anywhere in the US), else the home station table.
 * Where its stream is: StreamTheWorld and Radio Browser first (independent of iHeart), iHeart's public
 * directory only when neither has it; the leanest good stream wins (AAC at 48-64 kbps first, to save
 * data). A found stream is remembered for good, by call letters, and looked up again only if it stops
 * working. Everything here may block: call it off the main thread.
 */
final class StationStreams {
    private static final String TAG = "StationStreams";
    private static final String PREFS = "station_streams";
    private static final String UA = "OpenRadioFM";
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

    /**
     * The call letters of the station on {@code khz} where the car is. With a position: the FCC station
     * that can be heard here (the home table's pick when it is one of them, since that one was confirmed
     * by its name); none heard here = null. Without a position: the home table's pick.
     */
    static String callFor(Context ctx, int khz, String ps, String rt) {
        String home = OnlineLogos.callSign(ctx, khz, ps, rt);
        android.location.Location loc = FccStations.carLocation(ctx, 8000L);
        if (loc == null) {
            Log.i(TAG, khz + ": no car position, home table says " + home);
            return home;
        }
        List<FccStations.Station> near = FccStations.near(ctx, khz, loc.getLatitude(), loc.getLongitude());
        Log.i(TAG, khz + String.format(java.util.Locale.US, " at %.2f,%.2f: ", loc.getLatitude(), loc.getLongitude())
                + (near.isEmpty() ? "no station heard here" : near.get(0).call) + " (home table: " + home + ")");
        if (near.isEmpty()) return null;
        if (home != null) for (FccStations.Station st : near) if (st.call.equals(home)) return home;
        return near.get(0).call;
    }

    /** The remembered stream of station {@code call}, or null if none is known (yet). Kept for good. */
    static Found cached(Context ctx, String call) {
        try {
            String s = prefs(ctx).getString("c_" + call, null);
            if (s == null) return null;
            JSONObject o = new JSONObject(s);
            return new Found(o.getString("url"), o.optString("codec"), o.optInt("kbps"), o.optString("src"), o.optString("call"));
        } catch (Exception e) {
            return null;
        }
    }

    /** True if a recent lookup found no stream for {@code call} (looked up again after a few days). */
    static boolean knownNone(Context ctx, String call) {
        long t = prefs(ctx).getLong("none_" + call, 0L);
        return t > 0 && System.currentTimeMillis() - t < RETRY_NONE_MS;
    }

    /**
     * Forget {@code call}'s stream (it failed to play), so the next try looks it up again; the failed
     * address is remembered as bad, so the next lookup picks another source instead of the same one.
     */
    static void forget(Context ctx, String call, String badUrl) {
        if (call == null) return;
        SharedPreferences p = prefs(ctx);
        SharedPreferences.Editor ed = p.edit().remove("c_" + call).remove("none_" + call);
        if (badUrl != null && !badUrl.isEmpty()) {
            java.util.Set<String> bad = new java.util.HashSet<>(p.getStringSet("bad_" + call, new java.util.HashSet<>()));
            bad.add(badUrl);
            ed.putStringSet("bad_" + call, bad);
        }
        ed.apply();
    }

    /** Drops the addresses that already failed to play for {@code call}. */
    private static void dropBad(Context ctx, String call, List<Found> list) {
        java.util.Set<String> bad = prefs(ctx).getStringSet("bad_" + call, null);
        if (bad == null || bad.isEmpty()) return;
        for (java.util.Iterator<Found> it = list.iterator(); it.hasNext(); ) {
            if (bad.contains(it.next().url)) it.remove();
        }
    }

    /** Internet on (any network). */
    static boolean online(Context ctx) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network n = cm.getActiveNetwork();
            android.net.NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
            return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    /** Looks station {@code call} up on the internet and remembers the answer. Blocking. */
    static Found lookup(Context ctx, String call, int khz) {
        List<Found> all = new ArrayList<>();
        boolean networkOk = false;
        Found best = null;
        // Independent sources first; iHeart's directory only if they have nothing good.
        try {
            boolean[] answered = new boolean[1];
            all.addAll(streamTheWorld(call, answered));
            // A failed probe is quiet: count the internet as working only if the server answered.
            if (answered[0]) networkOk = true;
        } catch (Exception e) {
            Log.i(TAG, call + " StreamTheWorld: " + e.getClass().getSimpleName());
        }
        dropBad(ctx, call, all);
        best = best(all);
        if (best == null || score(best) >= 1) {
            try {
                all.addAll(radioBrowser(call, khz));
                networkOk = true;
            } catch (Exception e) {
                Log.i(TAG, call + " Radio Browser: " + e.getClass().getSimpleName());
            }
            dropBad(ctx, call, all);
            best = best(all);
        }
        if (best == null || score(best) >= 1) {
            try {
                all.addAll(iheart(call, khz));
                networkOk = true;
            } catch (Exception e) {
                Log.i(TAG, call + " iHeart: " + e.getClass().getSimpleName() + " " + e.getMessage());
            }
            dropBad(ctx, call, all);
            best = best(all);
        }
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (best != null) {
            try {
                JSONObject o = new JSONObject();
                o.put("url", best.url).put("codec", best.codec).put("kbps", best.kbps)
                        .put("src", best.source).put("call", best.call).put("t", System.currentTimeMillis());
                ed.putString("c_" + call, o.toString()).remove("none_" + call);
            } catch (Exception ignored) {}
            Log.i(TAG, khz + " " + call + ": " + best.source + " " + best.label() + " " + best.url);
        } else if (networkOk) {
            ed.putLong("none_" + call, System.currentTimeMillis());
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
                Found f = probeIcy(sc, "iHeart", call, null);
                if (f != null) out.add(f);
            }
            if (!out.isEmpty()) break;
        }
        return out;
    }

    private static List<Found> streamTheWorld(String call, boolean[] answered) {
        List<Found> out = new ArrayList<>();
        // "_SC" = the plain SHOUTcast form (audio/aacp or audio/mpeg); without it the server sends FLV.
        for (String mount : new String[]{call + "FMAAC_SC", call + "FM_SC"}) {
            Found f = probeIcy("https://playerservices.streamtheworld.com/api/livestream-redirect/" + mount, "StreamTheWorld", call, answered);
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
    private static Found probeIcy(String url, String src, String call, boolean[] answered) {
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
                if (answered != null) answered[0] = true; // the server replied (even "not here")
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
