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
    /** One instance, so stop() can tell whether SongArt.sLog is still this panel's. */
    private final java.util.function.Consumer<String> mLogHook = this::logLine;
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
        // The song this screen found before it was left may be long over: start from the one CarLink
        // shows (the service's) until this screen finds the current one itself.
        mSong = null;
        mHeld = null;
        mCover = null;
        // The text it had settled on goes too: it showed "Y Y Z by RUSH" (4 minutes over) as plain text,
        // and once an ad that had ended, while the station was naming the song.
        mPicker.forget();
        OutsideTemp.listen(mActivity);
        Forensics.load(mActivity);
        if (mActivity.mRepository != null) Forensics.init(mActivity, mActivity.mRepository.getPreferredLogoDir());
        Forensics.log("APP", "screen opened | net " + Forensics.net());
        SongArt.sLog = mLogHook;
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
        // Only the tick: separateEqualLevels()'s one delayed check must still run after a quick exit
        // (it is what stops the screen dimming one more step on every return); it holds no Activity.
        mHandler.removeCallbacks(mTick);
        // SongArt's log hook points at this panel (and through it the Activity): drop it if still ours.
        if (SongArt.sLog == mLogHook) SongArt.sLog = null;
        try {
            mActivity.getContentResolver().unregisterContentObserver(mBrightnessObserver);
            mActivity.getContentResolver().unregisterContentObserver(mLevelsObserver);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- panel and clock

    /** Updates the name/frequency box and the clock colour. Cheap: in-memory prefs and two views. */
    public void refresh() {
        View logo = mActivity.findViewById(R.id.ivMainLogo);
        View box = mActivity.findViewById(R.id.boxStationText);
        if (box == null || logo == null) return;

        // Scale rather than visibility: LogoManager sets the logo's visibility from many paths.
        if (logo.getScaleX() != 0f) {
            logo.setScaleX(0f);
            logo.setScaleY(0f);
        }
        MainActivity.setVisibilityIfChanged(box, View.VISIBLE);

        int freq = mActivity.mLastFreq;
        boolean am = mActivity.mCurrentBand >= 3;
        Object stationLogo = am ? null : StationPack.logoModel(mActivity.mRepository, freq);
        // The station's logo shows only in the big background (the driver asked): the middle box keeps the number, centred.
        showMiddleLogo(null);

        int color = textColor();
        TextView recent = mActivity.findViewById(R.id.btnRecent);
        if (recent != null && recent.getCurrentTextColor() != color) recent.setTextColor(color);
        ButtonLabels.update(mActivity, color);
        // The RDS light: the station's name or text is coming in (AM never sends any).
        TextView rdsLight = mActivity.findViewById(R.id.tvRdsLight);
        if (rdsLight != null) {
            // From the radio service: RDS heard in the last 20 s (the name on screen can be a saved one).
            boolean sending = !am && com.example.openradiofm.service.RadioMediaService.rdsLive();
            float alpha = sending ? 1f : 0.25f;
            if (rdsLight.getAlpha() != alpha) rdsLight.setAlpha(alpha);
            TextView st = mActivity.findViewById(R.id.ivStereoIcon);
            int c = st != null ? st.getCurrentTextColor() : color;
            if (rdsLight.getCurrentTextColor() != c) rdsLight.setTextColor(c);
        }
        showSong(freq, stationLogo, color);
        logRadioText(freq);
        if (!am && mActivity.mRepository != null) {
            TextView ps = mActivity.findViewById(R.id.tvRdsName);
            OnlineLogos.maybeFetch(mActivity, mActivity.mRepository.getPreferredLogoDir(), freq, stationLogo != null,
                    ps != null ? ps.getText().toString() : null, mPicker.songText(), khz -> {
                        StationPack.invalidate();
                        if (mActivity.mPresetManager != null) mActivity.mPresetManager.refreshButtons(mActivity.mCurrentBand);
                        if (mRunning) refresh();
                    });
        }

        TextView clock = mActivity.findViewById(R.id.tvV2Clock);
        if (clock != null && clock.getCurrentTextColor() != color) clock.setTextColor(color);
        TextView amPm = mActivity.findViewById(R.id.tvV2AmPm);
        if (amPm != null) MainActivity.setTextIfChanged(amPm, IdleArt.amPmNow());
        if (amPm != null && amPm.getCurrentTextColor() != color) amPm.setTextColor(color);

        TextView temp = mActivity.findViewById(R.id.tvV2Temp);
        if (temp != null) {
            String t = OutsideTemp.shown(OutsideTemp.last(mActivity));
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
        // Personal build: the number sits in the bottom row beside MHz, so the logo has the whole box above it.
        int logoW = show ? w - (int) (24 * dp) : 0;
        int logoH = show ? h - (int) (78 * dp) : 0;
        android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) mid.getLayoutParams();
        int gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
        if (show && (lp.width != logoW || lp.height != logoH || lp.gravity != gravity)) {
            lp.width = logoW;
            lp.height = logoH;
            lp.gravity = gravity;
            mid.setLayoutParams(lp);
        }
    }

    private int mSongFreq;
    /** When this station came on (for the dimmed words: not in the first seconds, while a good one settles). */
    private long mSongFreqAt;
    /** Dimmed words are shown once a station has had this long to give a settled text. */
    static final long DIM_AFTER_MS = 4_000;
    /** The song the picker's text named, if any. */
    private SongArt.Song mSong;
    private int mSkipLogged;
    /** The cover on the background, kept through ads; and when its song was last seen. */
    private String mCover;
    private long mCoverAt;
    private String mLoggedCover;
    private long mStateLoggedAt;
    private final SongTextPicker mPicker = new SongTextPicker();
    /** The song shown stays through this long of other text (the station switching to an ad mid-song). */
    private static final long HOLD_MS = 30_000;
    /** The last song shown, and when it was last current. */
    private SongArt.Song mHeld;
    private long mHeldAt;

    /** The branding and call signs of the stations on [freq] near here, for dropping "on The HOG!". */
    private String stationNames(int freq) {
        // The table doesn't change while the app runs: build once per frequency, not every 500 ms.
        if (freq == mNamesFreq && mNamesCache != null) return mNamesCache;
        StringBuilder b = new StringBuilder();
        for (OnlineLogos.Candidate c : OnlineLogos.candidates(mActivity, freq)) b.append(c.brand).append(' ').append(c.call).append(' ');
        mNamesFreq = freq;
        mNamesCache = b.toString();
        return mNamesCache;
    }

    private int mNamesFreq = -1;
    private String mNamesCache;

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
            mSongFreqAt = now;
            mSong = null;
            mHeld = null;
            mCover = null;
        }
        mPicker.station(freq);
        final String names = psNow + " " + mPicker.scrollNames() + " " + stationNames(freq);
        // Ads and show promos in the radio text are not shown on the screen (the driver asked); the
        // text is still read here.
        if (rt != null) {
            boolean ad = !rtNow.isEmpty() && SongArt.adLike(rtNow);
            MainActivity.setVisibilityIfChanged(rt, ad ? View.INVISIBLE : View.VISIBLE);
        }
        String settled = mPicker.tick(psNow, rtNow, names, now);
        if (settled == null && mPicker.readyCount() != mSkipLogged && !mPicker.skipped().isEmpty()) {
            mSkipLogged = mPicker.readyCount();
            Forensics.log("SONG", "not looked up (" + mPicker.skipped() + "): " + mPicker.songText());
            mSong = mSong != null && mPicker.skipped().startsWith("part of") ? mSong : null;
        }
        if (settled != null) {
            String candidate = settled;
            mSong = null;
            final int forFreq = freq;
            SongArt.lookup(candidate, names, (forText, song) -> {
                if (forFreq == mSongFreq && forText.equals(mPicker.songText())) {
                    mSong = song;
                    // Personal build: a song only this screen found goes into Recently played too.
                    if (song != null) {
                        String f = forFreq < 2000 ? forFreq + " kHz" : String.format(java.util.Locale.US, "%.1f", forFreq / 1000.0);
                        String name = OnlineLogos.stationName(mActivity, forFreq, null);
                        SongHistory.add(mActivity, song.artist, song.title, name.isEmpty() ? f : f + " " + name, song.artUrl);
                    }
                    if (mRunning) refresh();
                }
            });
        }
        String text = mPicker.songText();

        // The song: this screen's lookup, else the service's (the one CarLink shows; whichever is first),
        // else the last one for HOLD_MS while the station shows something else mid-song.
        // One snapshot read: song, artist, cover and station all from the same moment (no torn reads).
        final com.example.openradiofm.service.RadioMediaService.NowPlayingSnapshot np =
                com.example.openradiofm.service.RadioMediaService.sNowPlaying;
        boolean serviceHere = np.freq == freq && !np.artist.isEmpty();
        SongArt.Song shown = mSong != null ? mSong
                : serviceHere ? new SongArt.Song(np.artist, np.song, np.cover.isEmpty() ? null : np.cover)
                : null;
        if (shown != null) {
            // The service holds its own song; holding it here too would double the wait.
            mHeld = shown;
            mHeldAt = mSong != null ? now : 0;
        } else if (mHeld != null && (now - mHeldAt < HOLD_MS
                || SongArt.fits(mHeld.artist, mHeld.title, com.example.openradiofm.data.source.MT8163Engine.sChipRt))) {
            // Past the hold too while the station's text (however patchy) still names it.
            shown = mHeld;
        } else {
            mHeld = null;
        }
        String artist, title, why;
        boolean dim = false;
        if (shown != null) {
            artist = shown.artist;
            title = shown.title;
            why = mSong != null ? "screen lookup" : serviceHere ? "service lookup"
                    : now - mHeldAt < HOLD_MS ? "held " + (now - mHeldAt) / 1000 + " s of " + HOLD_MS / 1000
                    : "held: the station names it still";
        } else {
            // No song matched: a song-shaped line is shown as sent; ads, show promos and slogans are not
            // (the driver asked).
            boolean shaped = SongArt.songShaped(text, names), ad = SongArt.adLike(text);
            artist = SongTextPicker.unmatchedShown(text, names);
            title = "";
            why = text.isEmpty() ? "blank: no settled text" + (mPicker.pending().isEmpty() ? "" : " (waiting on [" + mPicker.pending() + "])")
                    : ad ? "blank: ad-like [" + text + "]"
                    : !shaped ? "blank: not song-shaped [" + text + "]"
                    : "unmatched text as sent";
            // Personal build: nothing settled yet (a weak station that never sends its text whole, or a
            // patchy song line no search matched): the words caught so far, dimmed, instead of a blank.
            // The song replaces them as soon as one is found; a new station clears them.
            if (artist.isEmpty() && (text.isEmpty() || (shaped && SongArt.incomplete(text)))
                    && now - mSongFreqAt >= DIM_AFTER_MS) {
                String sofar = SongTextPicker.soFar(com.example.openradiofm.data.source.MT8163Engine.sStitchedRt);
                if (!sofar.isEmpty()) {
                    artist = sofar;
                    dim = true;
                    why = "dimmed: words so far";
                }
            }
        }
        int artistColor = dim ? (color & 0x00FFFFFF) | ((((color >>> 24) * 45) / 100) << 24) : color;
        Forensics.logChange("show", "SHOW", (freq < 2000 ? freq + " kHz" : String.format(java.util.Locale.US, "%.1f", freq / 1000.0))
                + "  [" + artist + (title.isEmpty() ? "" : " / " + title) + "]  <- " + why
                + "  | RT now [" + rtNow + "]" + (rt != null && rt.getVisibility() != View.VISIBLE ? " (hidden: ad-like)" : ""));
        if (tvArtist != null) {
            MainActivity.setTextIfChanged(tvArtist, artist);
            MainActivity.setVisibilityIfChanged(tvArtist, artist.isEmpty() ? View.GONE : View.VISIBLE);
            if (tvArtist.getCurrentTextColor() != artistColor) tvArtist.setTextColor(artistColor);
        }
        if (tvTitle != null) {
            MainActivity.setTextIfChanged(tvTitle, title);
            MainActivity.setVisibilityIfChanged(tvTitle, title.isEmpty() ? View.GONE : View.VISIBLE);
            if (tvTitle.getCurrentTextColor() != color) tvTitle.setTextColor(color);
        }
        // The song's album cover goes on the big background (an artist's photo does not); the station's
        // logo shows there otherwise. The small picture in this box is gone (the driver asked).
        if (art != null) MainActivity.setVisibilityIfChanged(art, View.GONE);
        // Between songs the cover is taken away and the station's logo shows until the next song is found.
        // The cover CarLink gets (the service's lookup, which is quicker than this box's) comes first, then
        // this box's own; an artist's photo counts too, as on CarLink.
        String service = np.cover;
        if (mSong == null && serviceHere && service != null && !service.isEmpty()) {
            mCover = service;
            mCoverAt = now;
        } else if (shown != null) {
            mCover = shown.artUrl; // a song with no picture at all: the station's logo
            mCoverAt = now;
        } else {
            // Between songs (no artist and song shown) the cover goes too, until the next song is found.
            mCover = null;
        }
        String cover = mCover;
        String from = (service != null && !service.isEmpty() && np.freq == freq)
                ? "service" : mSong != null ? "screen lookup" : cover != null ? "kept (no song text now)" : "none";
        if (cover == null ? mLoggedCover != null : !cover.equals(mLoggedCover)) {
            mLoggedCover = cover;
            Forensics.log("SCREEN", "cover chosen -> " + cover + " (from " + from + ", " + freq + " kHz, text: " + mPicker.songText() + ")");
        }
        if (now - mStateLoggedAt > 30_000 && mActivity.mLogoManager != null) {
            mStateLoggedAt = now;
            Forensics.log("STATE", mActivity.mLogoManager.backgroundState() + " | service cover "
                    + (np.cover.isEmpty() ? null : np.cover) + " | net " + Forensics.net());
        }
        if (mActivity.mLogoManager != null) mActivity.mLogoManager.setSongCover(cover);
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
     * What each station sends, written to the debug log (radio_debug_log.txt),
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
        // AM (< 2000 kHz) as "720 kHz", not "0.7" (RdsReplayTest reads both forms).
        logLine((freq < 2000 ? freq + " kHz" : String.format(java.util.Locale.US, "%.1f", freq / 1000.0))
                + "  PS[" + ps + "]  RT[" + rt + "]" + (newFreq ? "  (tuned)" : ""));
    }

    /** One [RDS] line in the debug log (the power button's). */
    private void logLine(String text) {
        Forensics.log("RDS", text);
    }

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
        return level(mActivity.getContentResolver(), key);
    }

    private static Integer level(ContentResolver cr, String key) {
        try {
            String v = Settings.System.getString(cr, key);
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
        final android.content.Context app = mActivity.getApplicationContext(); // not the Activity: this outlives stop()
        mHandler.postDelayed(() -> {
            Integer d = level(app.getContentResolver(), KEY_DAY), n = level(app.getContentResolver(), KEY_NIGHT);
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
