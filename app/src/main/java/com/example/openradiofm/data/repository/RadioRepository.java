package com.example.openradiofm.data.repository;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.media.MediaScannerConnection;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.example.openradiofm.data.model.RadioStation;
import com.example.openradiofm.data.source.RootRDSSource;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Station names, logos (in /sdcard/RadioLogos) and saved stream addresses, all kept on the stereo.
 * (Personal build: the upstream online mode - Supabase community cloud, Radio Browser logos - is gone.)
 */
public class RadioRepository {
    private static final String TAG = "RadioRepository";

    private final RootRDSSource rootSource;
    private final boolean useRoot;
    private final SharedPreferences mPrefs;
    private final SharedPreferences mGlobalPrefs;
    private final Context mContext;

    private final ExecutorService logoExecutor = Executors.newFixedThreadPool(2);
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private final ConcurrentHashMap<String, String> logoCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> nameLogoCache = new ConcurrentHashMap<>();

    public RadioRepository(Context context, boolean enableRoot) {
        this.useRoot = enableRoot;
        // #1: hold the application context, not the Activity that created us, so we don't pin it.
        this.mContext = context.getApplicationContext();
        this.rootSource = enableRoot ? new RootRDSSource() : null;
        this.mPrefs = context.getSharedPreferences("RadioStationNames", Context.MODE_PRIVATE);
        this.mGlobalPrefs = context.getSharedPreferences("RadioPresets", Context.MODE_PRIVATE);

        ensureRadioLogosFolderExists();
    }

    private File getAppLogoDir() {
        File external = mContext.getExternalFilesDir(null);
        File base = (external != null) ? external : mContext.getFilesDir();
        return new File(base, "RadioLogos");
    }

    private File getLegacyLogoDir() {
        return new File("/sdcard/RadioLogos/");
    }

    public File getPreferredLogoDir() {
        File legacy = getLegacyLogoDir();
        try {
            if ((legacy.exists() || legacy.mkdirs()) && legacy.canWrite()) return legacy;
        } catch (Exception ignored) {}
        File app = getAppLogoDir();
        try { app.mkdirs(); } catch (Exception ignored) {}
        return app;
    }

    private void ensureRadioLogosFolderExists() {
        try {
            File dir = getPreferredLogoDir();
            if (!dir.exists()) {
                dir.mkdirs();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error creando carpeta RadioLogos", e);
        }
    }

    public interface LogoCallback {
        void onLogoFound(String logoPath);
    }

    public void setCustomName(int freqKHz, String name) {
        if (name == null || name.trim().isEmpty()) {
            mPrefs.edit().remove("CUSTOM_" + freqKHz).apply();
        } else {
            mPrefs.edit().putString("CUSTOM_" + freqKHz, name.trim()).apply();
        }
        clearCacheForFrequency(freqKHz);
    }

    public void clearMemoryCacheForFrequency(int freqKHz) {
        String prefix = freqKHz + "_";
        logoCache.keySet().removeIf(key -> key.startsWith(prefix));
    }

    public void clearCacheForFrequency(int freqKHz) {
        clearMemoryCacheForFrequency(freqKHz);

        String customName = mPrefs.getString("CUSTOM_" + freqKHz, null);
        String rdsPsName = mPrefs.getString("RDS_" + freqKHz, null);
        String rootName = null;
        if (useRoot && rootSource != null) {
            rootName = rootSource.getRdsName(freqKHz);
        }

        String finalName = "";
        if (customName != null && !customName.isEmpty()) {
            finalName = customName;
        } else if (rdsPsName != null && !rdsPsName.isEmpty()) {
            finalName = rdsPsName;
        } else if (rootName != null && !rootName.isEmpty()) {
            finalName = rootName;
        }

        String normName = normalizeStationName(finalName);
        if (!normName.isEmpty()) {
            nameLogoCache.remove(normName);
        }
    }

    public void saveRdsName(int freqKHz, String name) {
        if (name == null || name.trim().isEmpty() || isGarbageZeroPs(name)) {
            return;
        }
        String currentRds = mPrefs.getString("RDS_" + freqKHz, null);
        if (!name.equals(currentRds)) {
            mPrefs.edit().putString("RDS_" + freqKHz, name).apply();
            clearMemoryCacheForFrequency(freqKHz);
        }
    }

    public void saveRdsPty(int freqKHz, String pty) {
        if (pty == null || pty.trim().isEmpty()) {
            return;
        }
        String currentPty = mPrefs.getString("PTY_" + freqKHz, null);
        if (!pty.equals(currentPty)) {
            mPrefs.edit().putString("PTY_" + freqKHz, pty).apply();
        }
    }

    public void saveRdsPi(int freqKHz, String pi) {
        if (pi == null || pi.trim().isEmpty()) {
            return;
        }
        String currentPi = mPrefs.getString("PI_" + freqKHz, null);
        if (!pi.equals(currentPi)) {
            mPrefs.edit().putString("PI_" + freqKHz, pi).apply();
            clearMemoryCacheForFrequency(freqKHz);
        }
    }

    public RadioStation getStationInfo(int freqKHz, LogoCallback callback) {
        return getStationInfo(freqKHz, callback, null);
    }

    public RadioStation getStationInfo(int freqKHz, LogoCallback callback, String liveRdsPsOverride) {
        final boolean onUi = Looper.getMainLooper().getThread() == Thread.currentThread();
        if (callback != null && onUi) {
            if (logoExecutor != null && !logoExecutor.isShutdown()) {
                // #2: the work runs on logoExecutor; marshal onLogoFound back to the main thread so a
                // UI caller touching views can't hit CalledFromWrongThreadException.
                final LogoCallback uiCallback = callback;
                final LogoCallback mainThreadCallback =
                        path -> mMainHandler.post(() -> uiCallback.onLogoFound(path));
                logoExecutor.execute(() -> getStationInfoImpl(freqKHz, mainThreadCallback, liveRdsPsOverride));
            }
            return new RadioStation(freqKHz, "");
        }
        return getStationInfoImpl(freqKHz, callback, liveRdsPsOverride);
    }

    private RadioStation getStationInfoImpl(int freqKHz, LogoCallback callback, String liveRdsPsOverride) {
        String customName = mPrefs.getString("CUSTOM_" + freqKHz, null);
        String rdsPsName = mPrefs.getString("RDS_" + freqKHz, null);
        if (rdsPsName != null && isGarbageZeroPs(rdsPsName)) {
            rdsPsName = null;
        }
        if (liveRdsPsOverride != null && !liveRdsPsOverride.trim().isEmpty()) {
            String live = liveRdsPsOverride.trim();
            if (!isGarbageZeroPs(live)) {
                rdsPsName = live;
            }
        }
        String ptyStored = mPrefs.getString("PTY_" + freqKHz, null);
        String piCode = mPrefs.getString("PI_" + freqKHz, null);
        String streamUrlStored = mPrefs.getString("STREAM_" + freqKHz, null);

        String rootName = null;
        if (useRoot && rootSource != null) {
            rootName = rootSource.getRdsName(freqKHz);
        }

        String finalName = "";
        if (customName != null && !customName.isEmpty()) {
            finalName = customName;
        } else if (rdsPsName != null && !rdsPsName.isEmpty()) {
            finalName = rdsPsName;
        } else if (rootName != null && !rootName.isEmpty()) {
            finalName = rootName;
        }

        RadioStation station = new RadioStation(freqKHz, finalName);
        if (ptyStored != null) {
            station.setPty(ptyStored);
        }
        if (streamUrlStored != null) {
            station.setStreamUrl(streamUrlStored);
        }

        // Revisar si el usuario quitó explícitamente el logo para esta frecuencia
        if (mPrefs.getBoolean("NO_LOGO_" + freqKHz, false)) {
            String cacheKey = freqKHz + "_" + (piCode != null ? piCode : "") + "_" + normalizeStationName(finalName);
            logoCache.put(cacheKey, "NO_LOGO");
            return station;
        }

        // Revisar Caché en Memoria (Por Frecuencia + Metadata)
        String cacheKey = freqKHz + "_" + (piCode != null ? piCode : "") + "_" + normalizeStationName(finalName);
        if (logoCache.containsKey(cacheKey)) {
            String cachedPath = logoCache.get(cacheKey);
            if (!"NO_LOGO".equals(cachedPath)) {
                station.setLogoUrl(cachedPath);
                if (callback != null)
                    callback.onLogoFound(cachedPath);
            }

            return station;
        }

        // Revisar Caché en Memoria (Por Nombre Sanitizado)
        String normName = normalizeStationName(finalName);
        String sanitizedNameKey = !normName.isEmpty() ? normName : null;
        if (sanitizedNameKey != null && nameLogoCache.containsKey(sanitizedNameKey)) {
            String cachedPath = nameLogoCache.get(sanitizedNameKey);
            station.setLogoUrl(cachedPath);
            logoCache.put(cacheKey, cachedPath);
            if (callback != null)
                callback.onLogoFound(cachedPath);
            return station;
        }

        // Búsqueda de logo local (PNG, JPG, JPEG)
        String logoPath = getLogoPath(freqKHz, finalName);
        if (logoPath != null) {
            Log.d(TAG, "FOUND LOCAL LOGO: " + logoPath);
            station.setLogoUrl(logoPath);
            logoCache.put(cacheKey, logoPath);
            if (sanitizedNameKey != null) nameLogoCache.put(sanitizedNameKey, logoPath);
            if (callback != null)
                callback.onLogoFound(logoPath);

        } else {
            logoCache.put(cacheKey, "NO_LOGO");
        }

        return station;
    }

    public String getLogoPath(int freqKHz, String rdsName) {
        if (mPrefs.getBoolean("NO_LOGO_" + freqKHz, false)) {
            return null;
        }

        String sanitizedName = (rdsName != null && !rdsName.isEmpty())
                ? rdsName.replaceAll("[^a-zA-Z0-9]", "").toUpperCase(Locale.ROOT)
                : null;

        String[] extensions = new String[] { ".png", ".jpg", ".jpeg", ".PNG", ".JPG", ".JPEG" };
        // #2: check preferred, legacy AND app dirs, but never scan the same directory twice
        // (getPreferredLogoDir() is usually the legacy dir). Dedupe by canonical/absolute path.
        java.util.LinkedHashSet<String> seenDirs = new java.util.LinkedHashSet<>();
        java.util.List<File> dirs = new java.util.ArrayList<>();
        for (File d : new File[] { getPreferredLogoDir(), getLegacyLogoDir(), getAppLogoDir() }) {
            if (d == null) continue;
            String key;
            try { key = d.getCanonicalPath(); } catch (Exception e) { key = d.getAbsolutePath(); }
            if (seenDirs.add(key)) dirs.add(d);
        }

        for (File dir : dirs) {
            if (dir == null || !dir.exists()) continue;

            if (sanitizedName != null && !sanitizedName.isEmpty()) {
                for (String ext : extensions) {
                    File f = new File(dir, freqKHz + "_" + sanitizedName + ext);
                    if (f.exists()) return f.getAbsolutePath();
                }
            }

            for (String ext : extensions) {
                File f = new File(dir, freqKHz + ext);
                if (f.exists()) return f.getAbsolutePath();
            }

            for (String ext : extensions) {
                File f = new File(dir, (freqKHz / 10) + ext);
                if (f.exists()) return f.getAbsolutePath();
            }
        }

        return null;
    }

    public void removeCustomStationLogo(int freqKHz) {
        mPrefs.edit().putBoolean("NO_LOGO_" + freqKHz, true).apply();
        // #2: clearCacheForFrequency() drops both the per-frequency logoCache entries AND the
        // name-keyed nameLogoCache entry for this station, so a removed logo doesn't linger by name.
        clearCacheForFrequency(freqKHz);
    }

    public String saveCustomStationLogo(int freqKHz, String rdsName, Bitmap sourceBitmap) {
        if (sourceBitmap == null) return null;
        try {
            ensureRadioLogosFolderExists();
            mPrefs.edit().remove("NO_LOGO_" + freqKHz).apply();

            int srcW = sourceBitmap.getWidth();
            int srcH = sourceBitmap.getHeight();
            int maxDim = 300;
            Bitmap scaledBitmap;
            if (srcW > maxDim || srcH > maxDim) {
                float ratio = Math.min((float) maxDim / srcW, (float) maxDim / srcH);
                int targetW = Math.max(1, Math.round(srcW * ratio));
                int targetH = Math.max(1, Math.round(srcH * ratio));
                scaledBitmap = Bitmap.createScaledBitmap(sourceBitmap, targetW, targetH, true);
            } else {
                scaledBitmap = sourceBitmap;
            }

            String sanitizedName = (rdsName != null && !rdsName.trim().isEmpty())
                    ? rdsName.replaceAll("[^a-zA-Z0-9]", "").toUpperCase(Locale.ROOT)
                    : null;
            String fileName = (sanitizedName != null && !sanitizedName.isEmpty())
                    ? freqKHz + "_" + sanitizedName + ".png"
                    : freqKHz + ".png";

            File destFile = new File(getPreferredLogoDir(), fileName);
            try (FileOutputStream out = new FileOutputStream(destFile)) {
                scaledBitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
                out.flush();
            }

            MediaScannerConnection.scanFile(
                    mContext,
                    new String[] { destFile.getAbsolutePath() },
                    null,
                    null);

            clearMemoryCacheForFrequency(freqKHz);
            String savedPath = destFile.getAbsolutePath();
            String piCode = mPrefs.getString("PI_" + freqKHz, "");
            // #2: key the caches with the SAME normalization as getStationInfoImpl() (spaces/dots kept),
            // not the stripped file-name form, so a later lookup for "96.5 WKLH" hits.
            String normName = normalizeStationName(rdsName);
            String cacheKey = freqKHz + "_" + (piCode != null ? piCode : "") + "_" + normName;
            logoCache.put(cacheKey, savedPath);
            if (!normName.isEmpty()) nameLogoCache.put(normName, savedPath);

            Log.i(TAG, "Logo guardado exitosamente (max 300x300): " + savedPath);
            return savedPath;
        } catch (Exception e) {
            Log.e(TAG, "Error guardando logo local", e);
            return null;
        }
    }

    public String resolveStreamUrlForFrequency(int freqKHz) {
        if (freqKHz < 30000) return null;
        String streamUrlStored = mPrefs.getString("STREAM_" + freqKHz, null);
        if (streamUrlStored != null && !streamUrlStored.trim().isEmpty()) {
            return streamUrlStored;
        }
        return null;
    }

    public void shutdown() {
        if (rootSource != null) {
            rootSource.shutdown();
        }
        if (logoExecutor != null) {
            logoExecutor.shutdownNow();
        }
    }

    /**
     * #2: one normalization for logoCache/nameLogoCache keys, used by getStationInfoImpl(),
     * clearCacheForFrequency(), removeCustomStationLogo() and saveCustomStationLogo(), so a name with
     * spaces or dots ("96.5 WKLH") keys the same way everywhere and does not miss the cache. (The logo
     * FILE name still uses the stricter [^a-zA-Z0-9] sanitization - file names can't hold spaces/dots.)
     */
    private static String normalizeStationName(String name) {
        if (name == null) return "";
        return name.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean isGarbageZeroPs(String ps) {
        if (ps == null) return true;
        String t = ps.trim();
        return t.isEmpty() || t.replace("0", "").replace(" ", "").isEmpty();
    }
}
