package com.example.openradiofm.ui.main;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import com.example.openradiofm.R;
import com.example.openradiofm.ui.theme.ThemeManager;

/**
 * Additions for the HCN / MT8163 stereo, Layout 2 only:
 * <ul>
 *   <li>The middle box shows the station's built-in logo ({@link StationPack}) left of its number.</li>
 *   <li>The box on the right shows, under the clock, the artist and song the station's text names
 *       and the song's cover ({@link SongArt}); the station's text and logo when it isn't a song.</li>
 *   <li>The top of that box shows the time (12-hour, AM/PM) in the colour of the active skin, with
 *       the car's outside temperature next to it once the stereo has reported one ({@link OutsideTemp}).</li>
 *   <li>Headlights: the HCN firmware switches Settings.System {@code screen_brightness} between
 *       {@code day_screen_brightness} (lights off) and {@code night_screen_brightness} (lights on).
 *       Lights on applies Night Mode (black and blue), lights off applies Day Mode (white).
 *       Only on units that have both keys with different values. When the two levels are equal
 *       the lights move nothing, so the screen is moved one step and the firmware saves that as the
 *       current mode's level ({@link #separateEqualLevels}, needs "Modify system settings").</li>
 * </ul>
 */
public final class StereoPanel {
    private static final String TAG = "StereoPanel";
    private static final long TICK_MS = 500;

    private static final String KEY_BRIGHTNESS = "screen_brightness";
    private static final String KEY_DAY = "day_screen_brightness";
    private static final String KEY_NIGHT = "night_screen_brightness";

    private final MainActivity mActivity;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mRunning;
    /** Last headlight state applied; null until the first reading. */
    private Boolean mLightsOn;

    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            if (!mRunning) return;
            refresh();
            mHandler.postDelayed(this, TICK_MS);
        }
    };

    private final ContentObserver mBrightnessObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange, Uri uri) {
            checkHeadlights();
        }
    };

    /** The day or night level changed: set equal levels apart, then follow the lights. */
    private final ContentObserver mLevelsObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange, Uri uri) {
            separateEqualLevels();
            checkHeadlights();
        }
    };

    public StereoPanel(MainActivity activity) {
        mActivity = activity;
    }

    public void start() {
        if (mRunning) return;
        mRunning = true;
        OutsideTemp.listen(mActivity);
        SongArt.sLog = this::logLine;
        // Personal build: the Recent button (only in the layout that has it).
        android.view.View recent = mActivity.findViewById(com.example.openradiofm.R.id.btnRecent);
        if (recent != null) recent.setOnClickListener(v -> RecentSongsDialog.show(mActivity));
        mLightsOn = null; // apply the current state once on every return to the screen
        if (hasLevelKeys()) {
            separateEqualLevels();
            try {
                ContentResolver cr = mActivity.getContentResolver();
                cr.registerContentObserver(Settings.System.getUriFor(KEY_BRIGHTNESS), false, mBrightnessObserver);
                cr.registerContentObserver(Settings.System.getUriFor(KEY_DAY), false, mLevelsObserver);
                cr.registerContentObserver(Settings.System.getUriFor(KEY_NIGHT), false, mLevelsObserver);
            } catch (Exception e) {
                Log.w(TAG, "brightness observer not registered: " + e.getMessage());
            }
            checkHeadlights();
        }
        mHandler.post(mTick);
    }

    public void stop() {
        mRunning = false;
        mHandler.removeCallbacks(mTick);
        try {
            mActivity.getContentResolver().unregisterContentObserver(mBrightnessObserver);
            mActivity.getContentResolver().unregisterContentObserver(mLevelsObserver);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- panel and clock

    private boolean isLayout2() {
        return !mActivity.mIsV3 && !mActivity.mIsSimpleLayout;
    }

    /** Updates the name/frequency box and the clock colour. Cheap: in-memory prefs and two views. */
    public void refresh() {
        View logo = mActivity.findViewById(R.id.ivMainLogo);
        View box = mActivity.findViewById(R.id.boxStationText);
        if (box == null || logo == null) return;

        boolean on = isLayout2();
        // Scale rather than visibility: LogoManager sets the logo's visibility from many paths.
        float scale = on ? 0f : 1f;
        if (logo.getScaleX() != scale) {
            logo.setScaleX(scale);
            logo.setScaleY(scale);
        }
        MainActivity.setVisibilityIfChanged(box, on ? View.VISIBLE : View.GONE);

        int freq = mActivity.mLastFreq;
        boolean am = mActivity.mCurrentBand >= 3;
        Object stationLogo = (!on || am) ? null : StationPack.logoModel(mActivity.mRepository, freq);
        // The station's logo shows only in the big background (the driver asked): the middle box keeps the number, centred.
        showMiddleLogo(null);
        if (!on) return;

        int color = textColor();
        showSong(freq, stationLogo, color);
        logRadioText(freq);
        if (!am && mActivity.mRepository != null) {
            TextView ps = mActivity.findViewById(R.id.tvRdsName);
            OnlineLogos.maybeFetch(mActivity, mActivity.mRepository.getPreferredLogoDir(), freq, stationLogo != null,
                    ps != null ? ps.getText().toString() : null, mSongText, khz -> {
                        StationPack.invalidate();
                        if (mActivity.mPresetManager != null) mActivity.mPresetManager.refreshButtons(mActivity.mCurrentBand);
                        if (mRunning) refresh();
                    });
        }

        TextView clock = mActivity.findViewById(R.id.tvV2Clock);
        if (clock != null && clock.getCurrentTextColor() != color) clock.setTextColor(color);
        TextView amPm = mActivity.findViewById(R.id.tvV2AmPm);
        if (amPm != null && amPm.getCurrentTextColor() != color) amPm.setTextColor(color);

        TextView temp = mActivity.findViewById(R.id.tvV2Temp);
        if (temp != null) {
            String t = OutsideTemp.last(mActivity);
            MainActivity.setVisibilityIfChanged(temp, t != null ? View.VISIBLE : View.GONE);
            if (t != null) MainActivity.setTextIfChanged(temp, t);
            if (temp.getCurrentTextColor() != color) temp.setTextColor(color);
        }
    }

    // ---------------------------------------------------------------- middle box and song

    /** The station's logo on the left of the middle box, the number moved to the right; null puts it back. */
    private void showMiddleLogo(Object logo) {
        android.widget.ImageView mid = mActivity.findViewById(R.id.ivMidLogo);
        View box = mActivity.findViewById(R.id.boxFrequency);
        TextView number = mActivity.findViewById(R.id.tvFrequency);
        if (mid == null || box == null || number == null) return;
        setLogo(mid, logo);
        int w = box.getWidth(), h = box.getHeight();
        boolean show = logo != null && w > 0 && h > 0;
        MainActivity.setVisibilityIfChanged(mid, show ? View.VISIBLE : View.GONE);
        float dp = mActivity.getResources().getDisplayMetrics().density;
        // Left half: the logo, above the signal / RDS row. Right half: the number.
        int logoW = show ? (int) (w * 0.48f) : 0;
        int logoH = show ? h - (int) (52 * dp) : 0;
        android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) mid.getLayoutParams();
        if (show && (lp.width != logoW || lp.height != logoH || lp.gravity != (android.view.Gravity.TOP | android.view.Gravity.START))) {
            lp.width = logoW;
            lp.height = logoH;
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
            mid.setLayoutParams(lp);
        }
        int left = show ? logoW + (int) (4 * dp) : (int) (8 * dp);
        if (number.getPaddingLeft() != left) {
            number.setPadding(left, number.getPaddingTop(), number.getPaddingRight(), number.getPaddingBottom());
        }
    }

    private int mSongFreq;
    /** The text the box shows (looked up once it was complete), and the song it named, if any. */
    private String mSongText = "";
    private SongArt.Song mSong;
    private String mPending = "";
    private long mPendingSince;
    private String mPsLine = "";
    private long mRtAt;
    private final PsScroll mScroll = new PsScroll();
    /** How long a text must stay the same before it is looked up. */
    private static final long STABLE_MS = 3_000;

    /** The branding and call signs of the stations on [freq] near here, for dropping "on The HOG!". */
    private String stationNames(int freq) {
        StringBuilder b = new StringBuilder();
        for (OnlineLogos.Candidate c : OnlineLogos.candidates(mActivity, freq)) b.append(c.brand).append(' ').append(c.call).append(' ');
        return b.toString();
    }

    /** Top-right box under the clock: artist and song from the station's text, then the cover. */
    private void showSong(int freq, Object stationLogo, int color) {
        TextView tvArtist = mActivity.findViewById(R.id.tvPanelName);
        TextView tvTitle = mActivity.findViewById(R.id.tvPanelFreq);
        android.widget.ImageView art = mActivity.findViewById(R.id.ivPanelLogo);
        TextView rt = mActivity.findViewById(R.id.tvRdsInfo);
        TextView ps = mActivity.findViewById(R.id.tvRdsName);
        String rtNow = rt != null && rt.getText() != null ? rt.getText().toString().trim() : "";
        String psNow = ps != null && ps.getText() != null ? ps.getText().toString() : "";
        long now = android.os.SystemClock.elapsedRealtime();
        if (freq != mSongFreq) {
            mSongFreq = freq;
            mSongText = "";
            mSong = null;
            mPending = "";
            mPsLine = "";
            mRtAt = 0;
            mScroll.reset();
        }
        // Stations that scroll the song through the station name: put it back together.
        String line = mScroll.feed(psNow, now);
        if (line != null) mPsLine = line;
        // The radio text when the station sends one, else the reassembled station name.
        String candidate;
        if (!rtNow.isEmpty()) {
            mRtAt = now;
            candidate = rtNow;
        } else {
            candidate = (mRtAt == 0 || now - mRtAt > 15_000) ? mPsLine : mSongText;
        }
        // The stereo fills the text in pieces over a few seconds: look it up only once it has stayed
        // the same for a while and has no holes left.
        if (!candidate.equals(mPending)) {
            mPending = candidate;
            mPendingSince = now;
        }
        if (!candidate.isEmpty() && !candidate.equals(mSongText) && now - mPendingSince >= STABLE_MS
                && !SongArt.incomplete(candidate)) {
            mSongText = candidate;
            mSong = null;
            final int forFreq = freq;
            final String names = psNow + " " + mScroll.names() + " " + stationNames(freq);
            SongArt.lookup(candidate, names, (forText, song) -> {
                if (forFreq == mSongFreq && forText.equals(mSongText)) {
                    mSong = song;
                    if (mRunning) refresh();
                }
            });
        }
        String text = mSongText;

        String artist, title;
        if (mSong != null) {
            artist = mSong.artist;
            title = mSong.title;
        } else {
            artist = text; // a slogan or anything that isn't a song: shown as sent
            title = "";
        }
        if (tvArtist != null) {
            MainActivity.setTextIfChanged(tvArtist, artist);
            MainActivity.setVisibilityIfChanged(tvArtist, artist.isEmpty() ? View.INVISIBLE : View.VISIBLE);
            if (tvArtist.getCurrentTextColor() != color) tvArtist.setTextColor(color);
        }
        if (tvTitle != null) {
            MainActivity.setTextIfChanged(tvTitle, title);
            MainActivity.setVisibilityIfChanged(tvTitle, title.isEmpty() ? View.GONE : View.VISIBLE);
            if (tvTitle.getCurrentTextColor() != color) tvTitle.setTextColor(color);
        }
        if (art != null) {
            String url = mSong != null ? mSong.artUrl : null;
            if (url != null) {
                String key = "url:" + url;
                if (!key.equals(art.getTag())) {
                    art.setTag(key);
                    final String forUrl = url;
                    com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> req =
                            com.bumptech.glide.Glide.with(art).load(url).dontAnimate()
                                    .timeout(15_000) // over the phone's Bluetooth connection
                                    .listener(new com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>() {
                                        @Override
                                        public boolean onLoadFailed(com.bumptech.glide.load.engine.GlideException e, Object model,
                                                com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, boolean first) {
                                            StringBuilder why = new StringBuilder(String.valueOf(e != null ? e.getMessage() : "unknown"));
                                            if (e != null) for (Throwable c : e.getRootCauses()) why.append(" | ").append(c);
                                            logLine("COVER failed " + forUrl + ": " + why);
                                            return false;
                                        }

                                        @Override
                                        public boolean onResourceReady(android.graphics.drawable.Drawable r, Object model,
                                                com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target,
                                                com.bumptech.glide.load.DataSource source, boolean first) {
                                            logLine("COVER shown " + forUrl + " (" + source + ")");
                                            return false;
                                        }
                                    });
                    req.into(art);
                }
            } else {
                // Only a song's cover here, never the station's logo (that is in the background).
                setLogo(art, null);
            }
            MainActivity.setVisibilityIfChanged(art, url != null ? View.VISIBLE : View.INVISIBLE);
        }
    }

    /** A built-in logo (Integer resource) or a logo file (String path) as Glide takes it. */
    private static Object glideModel(Object logo) {
        return logo instanceof String ? new java.io.File((String) logo) : logo;
    }

    /** Shows a station logo, loading it only when it changed (a file also when it was rewritten). */
    private static void setLogo(android.widget.ImageView v, Object logo) {
        String key = logo == null ? "none"
                : logo instanceof String ? "file:" + logo + "@" + new java.io.File((String) logo).lastModified()
                : "res:" + logo;
        if (key.equals(v.getTag())) return;
        v.setTag(key);
        if (logo == null) {
            com.bumptech.glide.Glide.with(v).clear(v);
            v.setImageDrawable(null);
        } else if (logo instanceof Integer) {
            com.bumptech.glide.Glide.with(v).clear(v);
            v.setImageResource((Integer) logo);
        } else {
            com.bumptech.glide.Glide.with(v).load(glideModel(logo)).dontAnimate()
                    .signature(new com.bumptech.glide.signature.ObjectKey(key)).into(v);
        }
    }

    // ---------------------------------------------------------------- station text log

    private int mLogFreq;
    private String mLogPs = "", mLogRt = "";

    /**
     * What each station sends, appended to rds_text_log.txt in the logo folder (kept under 300 KB),
     * so a song that shows wrongly can be looked at later.
     */
    private void logRadioText(int freq) {
        TextView psView = mActivity.findViewById(R.id.tvRdsName);
        TextView rtView = mActivity.findViewById(R.id.tvRdsInfo);
        String ps = psView != null ? psView.getText().toString() : "";
        String rt = rtView != null ? rtView.getText().toString() : "";
        if (freq == mLogFreq && ps.equals(mLogPs) && rt.equals(mLogRt)) return;
        boolean newFreq = freq != mLogFreq;
        mLogFreq = freq;
        mLogPs = ps;
        mLogRt = rt;
        if (ps.isEmpty() && rt.isEmpty()) return;
        if (mActivity.mRepository == null) return;
        logLine(String.format(java.util.Locale.US, "%.1f", freq / 1000.0)
                + "  PS[" + ps + "]  RT[" + rt + "]" + (newFreq ? "  (tuned)" : ""));
    }

    /** One timestamped line in rds_text_log.txt. */
    private void logLine(String text) {
        if (mActivity.mRepository == null) return;
        final String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date())
                + "  " + text + "\n";
        final java.io.File dir = mActivity.mRepository.getPreferredLogoDir();
        LOG_IO.execute(() -> {
            try {
                java.io.File f = new java.io.File(dir, "rds_text_log.txt");
                if (f.length() > 300_000) {
                    java.io.File old = new java.io.File(dir, "rds_text_log.old.txt");
                    old.delete();
                    f.renameTo(old);
                }
                try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
                    w.write(line);
                }
            } catch (Exception ignored) {
            }
        });
    }

    private static final java.util.concurrent.ExecutorService LOG_IO =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private int textColor() {
        ThemeManager tm = mActivity.mThemeManager;
        ThemeManager.Skin skin = tm != null ? tm.getActiveSkin() : null;
        if (skin == ThemeManager.Skin.NIGHT_MODE) {
            return mActivity.getResources().getColor(R.color.night_blue_primary, null);
        }
        if (skin == ThemeManager.Skin.DAY_MODE || skin == ThemeManager.Skin.CLEAR) return Color.BLACK;
        return Color.WHITE;
    }

    // ---------------------------------------------------------------- headlights

    /** {day, night} levels, or null when this unit doesn't report its headlights this way. */
    private int[] headlightLevels() {
        try {
            ContentResolver cr = mActivity.getContentResolver();
            String day = Settings.System.getString(cr, KEY_DAY);
            String night = Settings.System.getString(cr, KEY_NIGHT);
            if (day == null || night == null) return null;
            int d = Integer.parseInt(day.trim());
            int n = Integer.parseInt(night.trim());
            if (d == n) return null;
            return new int[]{d, n};
        } catch (Exception e) {
            return null;
        }
    }

    private Integer level(String key) {
        try {
            String v = Settings.System.getString(mActivity.getContentResolver(), key);
            return v == null ? null : Integer.parseInt(v.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** The unit keeps a day and a night level (HCN). */
    private boolean hasLevelKeys() {
        return level(KEY_DAY) != null && level(KEY_NIGHT) != null;
    }

    /**
     * Equal day and night levels (the stereo's slider at its floor for both) leave the headlights
     * invisible. Moving screen_brightness one step does what the slider does: the firmware saves it as
     * the level of whichever mode is on (probe log 2026-12-07: 10 -> 9 saved night 9 at once), so the
     * two levels end up one step apart. Asks for "Modify system settings" once if it isn't allowed.
     */
    /** How long the firmware gets to save a nudge before the levels are looked at again. */
    private static final long SETTLE_MS = 3_000;
    /** Shared by every screen start in this process: a start twice in a row nudges once. */
    private static long sNudgedAt = -1;
    /** An equal level the firmware did not save a nudge for: not tried again until the levels change. */
    private static Integer sGaveUpLevel;

    private void separateEqualLevels() {
        Integer day = level(KEY_DAY), night = level(KEY_NIGHT);
        if (day == null || !day.equals(night)) {
            sGaveUpLevel = null; // they differ: a later equal pair is tried afresh
            return;
        }
        if (day.equals(sGaveUpLevel)) return;
        long nowMs = android.os.SystemClock.elapsedRealtime();
        if (sNudgedAt >= 0 && nowMs - sNudgedAt < SETTLE_MS) return;
        if (!Settings.System.canWrite(mActivity)) {
            Log.w(TAG, "day and night levels are equal (" + day + "); Modify system settings is needed to set them apart");
            android.content.SharedPreferences prefs =
                    mActivity.getSharedPreferences("StereoExtras", android.content.Context.MODE_PRIVATE);
            if (!prefs.getBoolean("asked_write_settings", false)) {
                prefs.edit().putBoolean("asked_write_settings", true).apply();
                try {
                    mActivity.startActivity(new android.content.Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + mActivity.getPackageName())));
                } catch (Exception e) {
                    Log.w(TAG, "permission screen: " + e.getMessage());
                }
            }
            return;
        }
        Integer now = level(KEY_BRIGHTNESS);
        int from = now != null ? now : day;
        int to = from > 1 ? from - 1 : from + 1;
        try {
            Settings.System.putInt(mActivity.getContentResolver(), KEY_BRIGHTNESS, to);
            Log.i(TAG, "day and night levels were equal (" + day + "): screen brightness " + from + " -> " + to);
        } catch (Exception e) {
            Log.w(TAG, "could not set the levels apart: " + e.getMessage());
            return;
        }
        sNudgedAt = nowMs;
        final int equal = day;
        // A firmware that does not save it would leave them equal, and every return to the screen
        // would dim it one more step: check once, then leave this pair alone.
        mHandler.postDelayed(() -> {
            Integer d = level(KEY_DAY), n = level(KEY_NIGHT);
            if (d != null && d == equal && d.equals(n)) {
                sGaveUpLevel = equal;
                Log.w(TAG, "the levels are still equal (" + equal + "): the stereo didn't save the step; not trying again until they change");
            }
        }, SETTLE_MS);
    }

    private void checkHeadlights() {
        int[] levels = headlightLevels();
        if (levels == null) return;
        int b;
        try {
            b = Settings.System.getInt(mActivity.getContentResolver(), KEY_BRIGHTNESS);
        } catch (Exception e) {
            return;
        }
        boolean lightsOn = Math.abs(b - levels[1]) < Math.abs(b - levels[0]);
        if (mLightsOn != null && mLightsOn == lightsOn) return;
        mLightsOn = lightsOn;
        Log.d(TAG, "headlights " + (lightsOn ? "on" : "off") + " (brightness " + b
                + ", day " + levels[0] + ", night " + levels[1] + ")");
        mActivity.applyHeadlightSkin(lightsOn);
    }
}
