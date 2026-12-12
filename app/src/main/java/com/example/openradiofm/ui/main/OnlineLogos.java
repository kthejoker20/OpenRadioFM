package com.example.openradiofm.ui.main;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Personal build: a logo for a station that has none, from Wikipedia.
 *
 * This stereo's radio service reports no PI code, so a station is found by frequency in
 * {@code assets/stations_near.json} (FM stations within 160 km of Hartford, WI, nearest first,
 * built from Wikipedia's station lists). When several share a frequency, the one whose branding
 * matches the station's own name or text wins, else the nearest full-power one. Its Wikipedia
 * logo, or when the page has none the largest icon of the station's own website, is saved once as {@code <kHz>.png} in the logo folder, where the preset buttons and the
 * station boxes find it, and is never fetched again. Only the station's page name is sent, and
 * the station's website is opened when its page has no logo.
 */
public final class OnlineLogos {
    private static final String TAG = "OnlineLogos";
    private static final String PREFS = "StereoExtras";
    /** Raised when the lookup gets better, so stations that got no logo before are tried again. */
    private static final String DONE = "logo_v2_done_";
    /** When the last try that found no logo ran (wall clock); retried after RETRY_NO_LOGO_MS. */
    private static final String TRIED = "logo_v2_tried_";
    private static final long RETRY_NO_LOGO_MS = 3L * 24 * 3600 * 1000;
    /** Tuned this long before a station is looked up, so its name has arrived. */
    private static final long SETTLE_MS = 8_000;
    /** After a failed download (no network), wait this long before trying the frequency again. */
    private static final long RETRY_MS = 120_000;

    static final class Candidate {
        final int khz;
        final String call, page, brand;
        final int km;

        Candidate(JSONObject o) {
            this(o.optInt("khz"), o.optString("call"), o.optString("page"), o.optString("brand"), o.optInt("km"));
        }

        Candidate(int khz, String call, String page, String brand, int km) {
            this.khz = khz;
            this.call = call;
            this.page = page;
            this.brand = brand;
            this.km = km;
        }
    }

    interface Done {
        void onLogoSaved(int khz);
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    /**
     * stations_near.json indexed by frequency once (file order kept: nearest first). It used to be
     * scanned whole, entry by entry, on every call - and the screen asks every 500 ms.
     */
    private static java.util.Map<Integer, List<Candidate>> sByKhz;
    private static final Object TABLE_LOCK = new Object();
    private static int sFreq;
    private static long sTunedAt;
    private static int sBusyFreq;
    private static final java.util.Map<Integer, Long> FAILED_AT = new java.util.HashMap<>();
    private static final java.util.Set<Integer> NOT_IN_TABLE = new java.util.HashSet<>();

    private OnlineLogos() {}

    /** Called often (every panel refresh); does something at most once per station. */
    static void maybeFetch(Context ctx, File dir, int khz, boolean hasLogo, String ps, String rt, Done done) {
        long now = SystemClock.elapsedRealtime();
        if (khz != sFreq) {
            sFreq = khz;
            sTunedAt = now;
            return;
        }
        if (hasLogo || khz < 87500 || khz > 108000 || dir == null) return;
        if (now - sTunedAt < SETTLE_MS || sBusyFreq == khz) return;
        Long failed = FAILED_AT.get(khz);
        if (failed != null && now - failed < RETRY_MS) return;
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        // Done = a logo was saved. A try that saved none is retried after a few days (a page or the
        // network can answer badly once); stations marked done without a logo before this get one retry.
        if (prefs.getBoolean(DONE + khz, false)) {
            if (new File(dir, khz + ".png").exists()) return;
            long tried = prefs.getLong(TRIED + khz, 0L);
            if (tried > 0 && Math.abs(System.currentTimeMillis() - tried) < RETRY_NO_LOGO_MS) return;
        }

        if (NOT_IN_TABLE.contains(khz)) return;
        Candidate c = pick(candidates(ctx, khz), ps, rt);
        if (c == null) {
            NOT_IN_TABLE.add(khz);
            Log.i(TAG, khz + ": no station in the table");
            return;
        }
        sBusyFreq = khz;
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            boolean saved = false, finished = true;
            try {
                saved = download(c, new File(dir, khz + ".png"));
                Log.i(TAG, khz + " " + c.call + (saved ? ": logo saved" : ": no logo on its page"));
            } catch (Exception e) {
                finished = false;
                Log.i(TAG, khz + " " + c.call + ": " + e.getClass().getSimpleName() + " " + e.getMessage());
            }
            final boolean fSaved = saved, fFinished = finished;
            new Handler(Looper.getMainLooper()).post(() -> {
                sBusyFreq = 0;
                if (fFinished) {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putBoolean(DONE + khz, true)
                            .putLong(TRIED + khz, System.currentTimeMillis())
                            .putString("logo_call_" + khz, c.call).apply();
                } else {
                    FAILED_AT.put(khz, SystemClock.elapsedRealtime());
                }
                if (fSaved) done.onLogoSaved(khz);
            });
        });
    }

    /** Personal build: distinct RDS names heard per frequency this run (a station sending song words shows many). */
    private static final java.util.Map<Integer, java.util.Set<String>> HEARD_PS = new java.util.HashMap<>();
    /** This many different names on one frequency and its RDS name is song words, not the station's. */
    private static final int DYNAMIC_PS_NAMES = 4;

    /**
     * Personal build: notes what a station sends. A table station whose branding or call sign shows up
     * in its name or text is remembered as confirmed; a frequency whose RDS name keeps changing
     * (WYDR's "ROSES", "DAIGLE"…) is remembered as sending song words.
     */
    public static void noteHeard(Context ctx, int khz, String ps, String rt) {
        if (khz <= 0) return;
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String p = ps == null ? "" : ps.trim();
        if (!p.isEmpty() && !prefs.getBoolean("dyn_ps_" + khz, false)) {
            boolean dynamic;
            // The service (main thread) and the screen can both report what they heard.
            synchronized (HEARD_PS) {
                java.util.Set<String> seen = HEARD_PS.get(khz);
                if (seen == null) HEARD_PS.put(khz, seen = new java.util.HashSet<>());
                if (seen.size() < 16) seen.add(p.toUpperCase(java.util.Locale.ROOT));
                dynamic = seen.size() >= DYNAMIC_PS_NAMES;
            }
            if (dynamic) prefs.edit().putBoolean("dyn_ps_" + khz, true).apply();
        }
        if (prefs.getString("brand_ok_" + khz, null) == null) {
            Candidate c = matched(candidates(ctx, khz), ps, rt);
            if (c != null) prefs.edit().putString("brand_ok_" + khz, c.call).apply();
        }
    }

    /**
     * Personal build: the station's name for CarLink: its table branding once the station has
     * confirmed it ("Jack FM"), else [rdsName] unless that frequency sends song words, else "".
     */
    public static String stationName(Context ctx, int khz, String rdsName) {
        if (khz <= 0) return "";
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String call = prefs.getString("brand_ok_" + khz, null);
        if (call != null) {
            for (Candidate c : candidates(ctx, khz)) if (call.equals(c.call)) return cleanBrand(c.brand, c.call, khz);
        }
        if (prefs.getBoolean("dyn_ps_" + khz, false)) return "";
        String r = rdsName == null ? "" : rdsName.trim();
        return r.matches("[\\d.]+") ? "" : r;
    }

    /**
     * Personal build: every name a frequency goes by: [heard] (its RDS name, the name shown), the
     * table's brands and call signs for it, and the frequency itself ("96.1", "96-1").
     */
    public static String allNames(Context ctx, int khz, String heard) {
        StringBuilder b = new StringBuilder(heard == null ? "" : heard);
        if (khz > 0) {
            for (Candidate c : candidates(ctx, khz)) b.append(' ').append(c.brand).append(' ').append(c.call.replaceAll("-(FM|LP|AM)$", ""));
            String f = String.format(java.util.Locale.US, "%.1f", khz / 1000.0);
            b.append(' ').append(f).append(' ').append(f.replace('.', '-'));
        }
        return b.toString();
    }

    /** The table station whose branding or call sign matches what was heard, or null (no nearest fallback). */
    static Candidate matched(List<Candidate> list, String ps, String rt) {
        String heard = SongArt.norm((ps == null ? "" : ps) + " " + (rt == null ? "" : rt));
        if (heard.trim().isEmpty()) return null;
        Candidate best = null;
        int bestScore = 0;
        for (Candidate c : list) {
            int score = 0;
            for (String w : SongArt.norm(c.brand + " " + c.call.replaceAll("-(FM|LP|AM)$", "")).split(" ")) {
                if (w.length() >= 3 && !w.matches("\\d+") && !w.equals("the") && (" " + heard + " ").contains(" " + w + " ")) score++;
            }
            if (score > bestScore) {
                bestScore = score;
                best = c;
            }
        }
        return best;
    }

    /** "94.3 Jack FM" → "Jack FM", "Jammin' 98.3" → "Jammin'"; no brand → the call sign without "-FM". */
    static String cleanBrand(String brand, String call, int khz) {
        String freq = String.format(java.util.Locale.US, "%.1f", khz / 1000.0);
        String b = brand == null ? "" : brand.replace(freq, " ").replaceAll("\\s+", " ").trim();
        b = b.replaceAll("^[^\\p{Alnum}']+|[^\\p{Alnum}'!]+$", "");
        if (!b.isEmpty()) return b;
        return call == null ? "" : call.replaceAll("-(FM|LP|AM)$", "");
    }

    /** The call sign a logo was fetched for, or null. */
    static String callFor(Context ctx, int khz) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("logo_call_" + khz, null);
    }

    static List<Candidate> candidates(Context ctx, int khz) {
        java.util.Map<Integer, List<Candidate>> table;
        synchronized (TABLE_LOCK) {
            if (sByKhz == null) {
                java.util.Map<Integer, List<Candidate>> m = new java.util.HashMap<>();
                try (InputStream in = ctx.getAssets().open("stations_near.json")) {
                    JSONArray arr = new JSONArray(new String(readAll(in), "UTF-8"));
                    for (int i = 0; i < arr.length(); i++) {
                        Candidate c = new Candidate(arr.getJSONObject(i));
                        List<Candidate> l = m.get(c.khz);
                        if (l == null) m.put(c.khz, l = new ArrayList<>());
                        l.add(c);
                    }
                    sByKhz = m;
                } catch (Exception e) {
                    // Not cached: a failed read is tried again next time, as before.
                    Log.w(TAG, "station table: " + e.getMessage());
                    return new ArrayList<>();
                }
            }
            table = sByKhz;
        }
        List<Candidate> l = table.get(khz);
        // A copy: callers may sort or trim it. (Candidates themselves are immutable.)
        return l == null ? new ArrayList<>() : new ArrayList<>(l);
    }

    /**
     * Personal build: the call letters of the station on {@code khz} (no "-FM"), for the internet stream
     * lookup: the one confirmed by its name or text, else the one the logo came from, else the best guess.
     */
    static String callSign(Context ctx, int khz, String ps, String rt) {
        List<Candidate> list = candidates(ctx, khz);
        if (list.isEmpty()) return null;
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String call = prefs.getString("brand_ok_" + khz, null);
        if (call == null) call = prefs.getString("logo_call_" + khz, null);
        if (call == null) {
            Candidate c = pick(list, ps, rt);
            call = c != null ? c.call : null;
        }
        return call == null ? null : call.replaceAll("-(FM|LP|AM)$", "");
    }

    /** Branding that matches the station's name or text first; else the nearest, low-power last. */
    static Candidate pick(List<Candidate> list, String ps, String rt) {
        if (list.isEmpty()) return null;
        String heard = SongArt.norm((ps == null ? "" : ps) + " " + (rt == null ? "" : rt));
        Candidate best = null;
        int bestScore = 0;
        for (Candidate c : list) {
            int score = 0;
            for (String w : SongArt.norm(c.brand + " " + c.call).split(" ")) {
                if (w.length() >= 3 && !w.matches("\\d+") && !w.equals("the") && (" " + heard + " ").contains(" " + w + " ")) score++;
            }
            if (score > bestScore) {
                bestScore = score;
                best = c;
            }
        }
        if (best != null) return best;
        Candidate near = null;
        for (Candidate c : list) {
            int km = c.km + (c.call.endsWith("-LP") ? 80 : 0);
            if (near == null || km < near.km + (near.call.endsWith("-LP") ? 80 : 0)) near = c;
        }
        return near;
    }

    // ------------------------------------------------------------------ Wikipedia

    private static boolean download(Candidate c, File dest) throws Exception {
        JSONObject parse = getJson("https://en.wikipedia.org/w/api.php?action=parse&format=json&redirects=1&prop=wikitext&section=0&page="
                + URLEncoder.encode(c.page, "UTF-8")).optJSONObject("parse");
        if (parse == null) return false;
        String w = parse.getJSONObject("wikitext").optString("*");
        String url = wikipediaLogo(w);
        if (url == null) url = websiteIcon(w);
        if (url == null) return false;
        byte[] img = get(url);
        Bitmap b = BitmapFactory.decodeByteArray(img, 0, img.length);
        if (b == null) return false;
        File tmp = new File(dest.getParentFile(), dest.getName() + ".part");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        return tmp.renameTo(dest);
    }

    /** The infobox logo as a 400 px PNG thumbnail URL, or null. */
    private static String wikipediaLogo(String w) throws Exception {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\|\\s*logo\\s*=[ \\t]*(?:\\[\\[)?(?:File:|Image:)?([^|\\]\\n}]+)").matcher(w);
        if (!m.find()) return null;
        String file = m.group(1).trim();
        if (file.isEmpty()) return null;
        JSONObject pages = getJson("https://en.wikipedia.org/w/api.php?action=query&format=json&prop=imageinfo&iiprop=url&iiurlwidth=400&titles="
                + URLEncoder.encode("File:" + file, "UTF-8")).getJSONObject("query").getJSONObject("pages");
        JSONObject page = pages.getJSONObject(pages.keys().next());
        JSONArray info = page.optJSONArray("imageinfo");
        if (info == null || info.length() == 0) return null;
        JSONObject i0 = info.getJSONObject(0);
        return i0.optString("thumburl", i0.optString("url", null));
    }

    /** The largest app icon the station's website lists (its logo, usually), or null. */
    private static String websiteIcon(String w) {
        java.util.regex.Matcher site = java.util.regex.Pattern
                .compile("\\|\\s*website\\s*=[^\\n]*?((?:https?://)?(?:www\\.)?[a-z0-9][a-z0-9.-]*\\.[a-z]{2,}[^\\s|}\\]]*)",
                        java.util.regex.Pattern.CASE_INSENSITIVE).matcher(w);
        if (!site.find()) return null;
        String home = site.group(1);
        if (!home.startsWith("http")) home = "https://" + home;
        String html;
        try {
            byte[] b = get(home);
            html = new String(b, 0, Math.min(b.length, 400_000), "UTF-8");
        } catch (Exception e) {
            return null;
        }
        java.util.regex.Matcher tag = java.util.regex.Pattern.compile("<link[^>]+>", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html);
        String best = null;
        int bestSize = 0;
        while (tag.find()) {
            String t = tag.group();
            String rel = attr(t, "rel");
            if (rel == null || !(rel.contains("apple-touch-icon") || rel.equalsIgnoreCase("icon"))) continue;
            String href = attr(t, "href");
            if (href == null || href.endsWith(".ico") || href.endsWith(".svg")) continue;
            int size = rel.contains("apple-touch-icon") ? 180 : 0;
            String sizes = attr(t, "sizes");
            if (sizes != null && sizes.matches("\\d+x\\d+")) size = Integer.parseInt(sizes.substring(0, sizes.indexOf('x')));
            if (size > bestSize) {
                bestSize = size;
                best = href;
            }
        }
        if (best == null || bestSize < 96) return null;
        try {
            return new URL(new URL(home), best.replace("&amp;", "&")).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String attr(String tag, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\b" + name + "\\s*=\\s*[\"']([^\"']*)[\"']", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(tag);
        return m.find() ? m.group(1).trim() : null;
    }

    private static JSONObject getJson(String url) throws Exception {
        return new JSONObject(new String(get(url), "UTF-8"));
    }

    private static byte[] get(String url) throws Exception {
        // CoverNet's client: IPv4 first, pooled, follows http -> https redirects (logos up to 8 MB).
        return CoverNet.getBytes(url, "Mozilla/5.0 (Linux; Android 9) OpenRadioFM-personal/1.0",
                8000, 12000, 8 * 1024 * 1024);
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
