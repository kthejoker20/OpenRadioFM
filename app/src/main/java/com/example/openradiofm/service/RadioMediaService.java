package com.example.openradiofm.service;

import android.content.Context;
import android.content.ComponentName;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.SystemClock;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.media.MediaBrowserServiceCompat;
import androidx.media.app.NotificationCompat.MediaStyle;
import androidx.media.session.MediaButtonReceiver;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.content.ContentUris;
import android.database.Cursor;
import android.provider.MediaStore;
import android.view.KeyEvent;

import com.example.openradiofm.R;
import com.example.openradiofm.AppConstants;
import com.example.openradiofm.data.source.RadioEngine;
import com.example.openradiofm.data.source.K706RadioManager;
import com.example.openradiofm.ui.main.PlaybackManager;
import com.example.openradiofm.ui.main.RadioServiceController;
import com.example.openradiofm.ui.main.RadioSessionController;
import com.example.openradiofm.ui.main.RadioSessionState;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * V16: Servicio para compatibilidad con Android Auto y controles de medios.
 * Permite que el sistema y el coche interactúen con la radio como una app de medios estándar.
 */
public class RadioMediaService extends MediaBrowserServiceCompat {
    private static final String TAG = "RadioMediaService";
    /** Launchers OEM que deben poder leer logos vía content:// (FileProvider). */
    private static final String[] OEM_LOGO_URI_GRANT_PACKAGES = new String[] {
            // QuickFish / K706 themes/launchers
            "com.android.launcher.gradient.black",
            "com.android.launcher.movablecell",
            "com.android.auto.autohome",
            "com.android.launcher.city",
            "com.android.launcher.star.blue",
            "com.android.launcher3",
            // Car launchers comunes que consumen MediaSession metadata/artwork
            "altergames.carlauncher",
            "hu.carlauncher",
    };
    /** Start command from UI to force PLAYING MediaSession state. */
    public static final String ACTION_FORCE_PLAY = "com.example.openradiofm.action.FORCE_PLAY";
    /**
     * QS6/K706: mantener MediaSession "activa" para mandos en segundo plano SIN reactivar audio.
     * En algunos OEM, si la sesión no está en PLAYING/FGS, NEXT/PREV/SEEK se enrutan a la radio nativa.
     */
    public static final String ACTION_FORCE_SESSION_ACTIVE = "com.example.openradiofm.action.FORCE_SESSION_ACTIVE";
    /** Widget escritorio: memorias (no sigue el ajuste del volante seek vs preset). */
    public static final String ACTION_WIDGET_PREV_PRESET = "com.example.openradiofm.action.WIDGET_PREV_PRESET";
    public static final String ACTION_WIDGET_NEXT_PRESET = "com.example.openradiofm.action.WIDGET_NEXT_PRESET";
    /** Widget escritorio: seek directo (sin presets). */
    public static final String ACTION_WIDGET_SEEK_DOWN = "com.example.openradiofm.action.WIDGET_SEEK_DOWN";
    public static final String ACTION_WIDGET_SEEK_UP = "com.example.openradiofm.action.WIDGET_SEEK_UP";
    /** Widget escritorio: mute/unmute (play/pause). */
    public static final String ACTION_WIDGET_TOGGLE_MUTE = "com.example.openradiofm.action.WIDGET_TOGGLE_MUTE";

    /**
     * Personal build: now-playing broadcast so CarLink's floating panel can show the station,
     * song, cover and signal while CarPlay / Android Auto is projecting. Plain broadcast (no
     * package) so a dynamic receiver in CarLink can catch it; the cover is a Deezer URL string.
     */
    public static final String ACTION_NOW_PLAYING = "com.example.openradiofm.NOW_PLAYING";
    /** Personal build: CarLink's preset tiles — tune to the frequency in {@link #EXTRA_REMOTE_FREQ_KHZ}. */
    public static final String ACTION_REMOTE_TUNE = "com.example.openradiofm.action.REMOTE_TUNE";
    public static final String EXTRA_REMOTE_FREQ_KHZ = "freq_khz";
    /**
     * MT8163: al pasar de streaming online a FM, SourceService puede force-stop si nuestra
     * sesión sigue como “reproductor activo” y el mux entrega audio a com.hcn.autoradio.
     * Pausamos la sesión antes de reconectar el servicio FM.
     */
    public static final String ACTION_MT8163_FM_HANDOFF = "com.example.openradiofm.action.MT8163_FM_HANDOFF";
    /**
     * Tras {@link #ACTION_MT8163_FM_HANDOFF}, liberar ExoPlayer y conmutar FM HAL; cuando el audio FM
     * está estable, volver a marcar la sesión como PLAYING (sin crear AudioTrack: solo metadata).
     */
    /** HANDOFF_COMPLETE extras: true when sent after a plain HCN reconnect (not stream -> FM). */
    public static final String EXTRA_HANDOFF_RECONNECT = "com.example.openradiofm.extra.HANDOFF_RECONNECT";
    /** With EXTRA_HANDOFF_RECONNECT: FM was muted/paused before the reconnect. */
    public static final String EXTRA_HANDOFF_FM_MUTED = "com.example.openradiofm.extra.HANDOFF_FM_MUTED";
    public static final String ACTION_MT8163_FM_HANDOFF_COMPLETE =
            "com.example.openradiofm.action.MT8163_FM_HANDOFF_COMPLETE";
    private static final String MEDIA_ROOT_ID = "radio_root";
    private static final String BAND_PREFIX = "band:"; // band:<idx>
    private static final String PRESET_PREFIX = "preset:"; // preset:<band>:<slot>:<freqKhz>
    private static final String RECENTS_ID = "recent";
    private static final String SUGGESTED_ID = "suggested";
    private static final String RECENT_PREFIX = "recent:"; // recent:<freqKhz>
    private static final String SUGGEST_PREFIX = "suggest:"; // suggest:<freqKhz>
    private static final String FAVORITES_ID = "favorites"; // Requerido por Zlink/Android Auto

    private static final String CHANNEL_ID = "radio_channel";
    private static final int NOTIFICATION_ID = 101;

    private MediaSessionCompat mMediaSession;
    private PlaybackStateCompat.Builder mStateBuilder;
    private NotificationManager mNotificationManager;

    // Reproducción (hardware) controlada desde el servicio para que Android Auto funcione sin UI
    private RadioServiceController mRadioServiceController;
    private RadioEngine mEngine;
    private PlaybackManager mPlaybackManager;
    private RadioSessionController mSessionController;
    private boolean mIsPlaying = false;

    // Personal build: last now-playing snapshot, broadcast to CarLink's floating panel.
    private volatile int mNpFreqKhz = 0;
    private volatile String mNpStation = "";
    /** The station's logo as a small PNG for CarLink (shown between songs); re-encoded only when the file changes. */
    private volatile byte[] mNpLogoPng = null;
    private volatile String mNpRt = "";
    /** The radio text the station sends now and the station it came on (see onRdsText). */
    private volatile String mNpLiveRt = "";
    private volatile int mNpLiveRtFreq;
    private volatile String mNpArtist = null;
    private volatile String mNpSong = null;
    private volatile String mNpCoverUrl = null;
    /**
     * Personal build: what the service last sent CarLink (song, cover, station), for OpenRadioFM's own
     * screen in the same process. One immutable object, swapped whole, so a reader never sees the cover
     * of one song with the artist of another. Never null; fields are never null (empty instead).
     */
    public static final class NowPlayingSnapshot {
        public static final NowPlayingSnapshot EMPTY = new NowPlayingSnapshot(0, null, null, null);
        public final int freq;
        public final String artist, song, cover;

        NowPlayingSnapshot(int freq, String artist, String song, String cover) {
            this.freq = freq;
            this.artist = artist == null ? "" : artist;
            this.song = song == null ? "" : song;
            this.cover = cover == null ? "" : cover;
        }
    }

    public static volatile NowPlayingSnapshot sNowPlaying = NowPlayingSnapshot.EMPTY;
    /** Personal build: a song stays this long through other text mid-song (an ad), then clears. */
    private static final long SONG_HOLD_MS = 30_000L;
    private final Runnable mNpClearSong = this::npClearSong;
    private void npClearSong() {
        // Personal build: the station's text names the song still (it came back after an ad a moment
        // before the hold ran out): kept, looked at again in 5 s.
        String chip = com.example.openradiofm.data.source.MT8163Engine.sChipRt;
        if (mNpArtist != null && mNpSong != null
                && com.example.openradiofm.ui.main.SongArt.fits(mNpArtist, mNpSong, chip)) {
            com.example.openradiofm.ui.main.Forensics.logChange("svc-keep", "SERVICE", "song kept past "
                    + SONG_HOLD_MS / 1000 + " s: the station names it again [" + chip.trim() + "]");
            mMainHandler.postDelayed(mNpClearSong, 5_000);
            return;
        }
        mNpArtist = null; mNpSong = null; mNpCoverUrl = null;
        mNpOnline = false;
        emitNowPlaying();
    }

    // ----------------------------------------------------------------- the song from the internet

    /** The song showing now came from the internet (OnlineNowPlaying), not from the station's text. */
    private volatile boolean mNpOnline = false;
    /**
     * No song from the radio for this long (and the switch on): the internet is asked. Long enough
     * for a station that does name its songs to do so first after a tune (10-15 s).
     */
    private static final long ONLINE_SONG_WAIT_MS = 15_000L;
    /** The radio sends text but no song comes of it (pieces, a weak signal): asked sooner. */
    private static final long ONLINE_PATCHY_WAIT_MS = 10_000L;
    private int mOnlineFreq;
    /** Since when this station has had no song from the radio itself. */
    private long mOnlineQuietSince;
    private long mOnlineNextAt;
    private boolean mOnlineBusy;

    private boolean onlineSongAllowed(int f) {
        return mPresetPrefs != null
                && mPresetPrefs.getBoolean(com.example.openradiofm.ui.main.OnlineNowPlaying.PREF_ENABLED, true)
                && mIsPlaying && !mUserPaused
                && f >= 30000; // FM only
    }

    /**
     * One tick: a station that has named no song over the air for a short while gets its song from
     * the internet (no audio is played); sooner when the radio does send text that makes no song
     * (pieces of one on a weak signal). An online song that fits those pieces is the one on air now.
     * A song from the radio itself always wins: it replaces an online one at once (lookupSong), and
     * while it shows nothing is asked.
     */
    private void maybeOnlineSong(final int f) {
        long now = android.os.SystemClock.elapsedRealtime();
        boolean radioSong = mNpArtist != null && !mNpOnline;
        if (f != mOnlineFreq) {
            mOnlineFreq = f;
            mOnlineQuietSince = now;
            mOnlineNextAt = 0;
        }
        if (radioSong) {
            mOnlineQuietSince = now;
            return;
        }
        if (!onlineSongAllowed(f)) {
            if (mNpOnline) clearOnlineSong("switched off, paused or not FM");
            return;
        }
        String chipNow = com.example.openradiofm.data.source.MT8163Engine.sChipRt;
        boolean someText = (mNpRt != null && !mNpRt.trim().isEmpty()) || (chipNow != null && !chipNow.trim().isEmpty());
        long wait = someText ? ONLINE_PATCHY_WAIT_MS : ONLINE_SONG_WAIT_MS;
        if (mOnlineBusy || now < mOnlineNextAt || now - mOnlineQuietSince < wait) return;
        mOnlineBusy = true;
        com.example.openradiofm.ui.main.OnlineNowPlaying.fetch(this, f, mNpPs, (khz, answer) -> {
            mOnlineBusy = false;
            if (sInstance != RadioMediaService.this) return;
            if (khz != mNpFreqKhz) { // tuned away meanwhile: the new station asks for itself
                mOnlineNextAt = 0;
                return;
            }
            mOnlineNextAt = android.os.SystemClock.elapsedRealtime() + answer.nextMs;
            if (mNpArtist != null && !mNpOnline) return; // the radio named a song meanwhile: it wins
            if (!onlineSongAllowed(khz)) return;
            com.example.openradiofm.ui.main.OnlineNowPlaying.Track t = answer.track;
            if (t == null) {
                if (mNpOnline) clearOnlineSong("nothing online now");
                return;
            }
            if (mNpOnline && t.same(mNpArtist, mNpSong)) return; // still the same song
            // The pieces the radio has sent agree with it: this is the song on air now.
            String chip = com.example.openradiofm.data.source.MT8163Engine.sChipRt;
            boolean confirmed = com.example.openradiofm.ui.main.SongArt.fits(t.artist, t.title, chip)
                    || com.example.openradiofm.ui.main.SongArt.fits(t.artist, t.title, mNpRt);
            // A stream's title has no times and runs behind the air: the song the radio just dropped
            // is not brought back from it (unless the radio's text names it again).
            if (!confirmed && t.endsAtMs <= 0 && !mNpOnline && khz == mNpLastFreq
                    && t.same(mNpLastArtist, mNpLastSong)) return;
            showOnlineSong(khz, t, confirmed);
        });
    }

    private void showOnlineSong(final int khz, final com.example.openradiofm.ui.main.OnlineNowPlaying.Track t,
                                boolean confirmedByRadioText) {
        mMainHandler.removeCallbacks(mNpClearSong);
        mMainHandler.removeCallbacks(mOnlineSongEnded);
        mNpArtist = t.artist;
        mNpSong = t.title;
        mNpCoverUrl = null;
        mNpOnline = true;
        // Between songs the station's logo shows: the song goes when the source says it ends.
        long nowMs = System.currentTimeMillis();
        if (com.example.openradiofm.ui.main.OnlineNowPlaying.timed(t, nowMs)) {
            mMainHandler.postDelayed(mOnlineSongEnded, Math.max(1_000L,
                    t.endsAtMs - nowMs + com.example.openradiofm.ui.main.OnlineNowPlaying.END_MARGIN_MS + 1_000L));
        }
        com.example.openradiofm.ui.main.Forensics.log("SERVICE", "song from the internet (" + t.source
                + (confirmedByRadioText ? ", fits the radio's text" : "") + "): "
                + t.artist + " / " + t.title + " (" + khz + " kHz)");
        emitNowPlaying();
        // The cover the usual way (same covers as songs from the radio); the source's own picture if none.
        try {
            com.example.openradiofm.ui.main.SongArt.lookup(t.artist + " - " + t.title, mNpNames, (text, song) -> {
                if (!mNpOnline || khz != mNpFreqKhz || !t.same(mNpArtist, mNpSong)) return; // moved on
                String cover = song != null && song.artUrl != null ? song.artUrl : t.artUrl;
                mNpCoverUrl = cover;
                String freq = formatFrequency(khz);
                String name = mNpStation == null ? "" : mNpStation.trim();
                String where = name.isEmpty() || name.replaceAll("[^0-9]", "").equals(freq.replaceAll("[^0-9]", ""))
                        ? freq : freq + " " + name;
                com.example.openradiofm.ui.main.SongHistory.add(RadioMediaService.this, t.artist, t.title, where, cover);
                emitNowPlaying();
            });
        } catch (Exception e) {
            Log.w(TAG, "online song cover lookup failed", e);
        }
    }

    /** The online song's stated end has passed: back to the station (its logo) until the next song. */
    private final Runnable mOnlineSongEnded = () -> {
        if (mNpOnline) clearOnlineSong("the song ended");
    };

    private void clearOnlineSong(String why) {
        mMainHandler.removeCallbacks(mOnlineSongEnded);
        com.example.openradiofm.ui.main.Forensics.log("SERVICE", "song from the internet cleared (" + why + ")");
        mNpArtist = null; mNpSong = null; mNpCoverUrl = null;
        mNpOnline = false;
        emitNowPlaying();
    }
    /** Personal build: the last song found on this station (kept after it clears), and the station. */
    private String mNpLastArtist, mNpLastSong, mNpLastCover;
    private int mNpLastFreq;
    /** Personal build: the chip's text on the last tick, and the last one searched early. */
    private String mNpEarlySeen = "", mNpEarlyDone = "";
    private int mNpEarlyHeld;

    /** Personal build: the song goes after SONG_HOLD_MS unless another is found first. */
    private void clearSongLater() {
        mMainHandler.removeCallbacks(mNpClearSong);
        if (mNpArtist == null && mNpSong == null && mNpCoverUrl == null) return;
        if (mNpOnline) return; // a song from the internet comes and goes with its own polls
        mMainHandler.postDelayed(mNpClearSong, SONG_HOLD_MS);
    }
    private volatile int mNpSignalBars = 0;
    private volatile String mNpLookedUpRt = null;
    /** Personal build: the radio text was an ad or an unmatched song line: not sent to CarLink. */
    private volatile boolean mNpRtHidden = false;
    /** Personal build: the RDS name last heard, for [OnlineLogos.allNames]. */
    private volatile String mNpPs = null;
    /** Personal build: the running service, so CarLink can ask for now-playing without starting the radio. */
    private static volatile RadioMediaService sInstance;

    /**
     * Runs a command on the already-running service, in-process on its main thread: a media button
     * (accessibility bridge) or a widget / CarLink remote action. The same handlers onStartCommand
     * uses, without a service start (refused as an FGS start in the background on Android 12+).
     * Returns false when the service is not running or the action is not one handled here.
     */
    /** onStartCommand has run: the service is started, not only bound. */
    private volatile boolean mStarted = false;

    public static boolean deliverCommandIfRunning(Intent cmd) {
        final RadioMediaService s = sInstance;
        if (s == null || cmd == null || cmd.getAction() == null) return false;
        // Only bound so far (the radio screen's media browser): the caller must start it properly, so
        // it becomes a started (sticky) service and outlives that binding.
        if (!s.mStarted) return false;
        final String a = cmd.getAction();
        if (!(Intent.ACTION_MEDIA_BUTTON.equals(a) || ACTION_WIDGET_SEEK_UP.equals(a)
                || ACTION_WIDGET_SEEK_DOWN.equals(a) || ACTION_WIDGET_PREV_PRESET.equals(a)
                || ACTION_WIDGET_NEXT_PRESET.equals(a) || ACTION_WIDGET_TOGGLE_MUTE.equals(a)
                || ACTION_REMOTE_TUNE.equals(a))) {
            return false;
        }
        final Intent copy = new Intent(cmd);
        s.mMainHandler.post(() -> {
            if (sInstance != s) return;
            try {
                s.maybeStartEngine();
                if (Intent.ACTION_MEDIA_BUTTON.equals(a)) {
                    MediaButtonReceiver.handleIntent(s.mMediaSession, copy);
                } else if (ACTION_WIDGET_SEEK_UP.equals(a)) {
                    s.handleWidgetSeek(1);
                } else if (ACTION_WIDGET_SEEK_DOWN.equals(a)) {
                    s.handleWidgetSeek(-1);
                } else if (ACTION_WIDGET_PREV_PRESET.equals(a)) {
                    s.handleWidgetPresetSkip(-1);
                } else if (ACTION_WIDGET_NEXT_PRESET.equals(a)) {
                    s.handleWidgetPresetSkip(1);
                } else if (ACTION_WIDGET_TOGGLE_MUTE.equals(a)) {
                    s.handleWidgetToggleMute();
                } else if (ACTION_REMOTE_TUNE.equals(a)) {
                    int freq = copy.getIntExtra(EXTRA_REMOTE_FREQ_KHZ, 0);
                    if (freq > 0 && s.mMediaSession != null) {
                        // Same path as Android Auto's preset list (and onStartCommand).
                        s.mMediaSession.getController().getTransportControls().playFromMediaId(RECENT_PREFIX + freq, null);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "in-process command " + a + " failed", e);
            }
        });
        return true;
    }

    /** The service is alive in this process (commands can go to it with plain startService()). */
    public static boolean isRunning() {
        return sInstance != null;
    }

    /** Personal build: CarLink started and asks what is playing: answered only when the service already runs. */
    public static void emitNowPlayingIfRunning() {
        RadioMediaService s = sInstance;
        if (s != null) s.mMainHandler.post(s::emitNowPlaying);
    }

    /**
     * #3: deliver the MT8163 FM handoff to an already-running service IN-PROCESS (no Intent, no
     * startForegroundService(), which throws ForegroundServiceStartNotAllowedException on Android 12+
     * when OpenRadioFM is backgrounded behind CarLink/Z-Link). Returns false when the service is not
     * running, so the caller can decide whether to start it as an FGS.
     */
    public static boolean deliverMt8163FmHandoff() {
        final RadioMediaService s = sInstance;
        if (s == null) return false;
        s.mMainHandler.post(s::handleMt8163FmHandoff);
        return true;
    }

    /** #3: as {@link #deliverMt8163FmHandoff()}, for the "handoff complete" (reconnected) step. */
    public static boolean deliverMt8163FmHandoffComplete(boolean reconnect, boolean fmMuted) {
        final RadioMediaService s = sInstance;
        if (s == null) return false;
        s.mMainHandler.post(() -> s.handleMt8163FmHandoffComplete(reconnect && (s.mUserPaused || fmMuted)));
        return true;
    }
    /** Personal build: the engine sends real signal levels (most do; the MT8163's HCN service never does). */
    private volatile boolean mNpRealSignal = false;
    /** Personal build: stereo lock as last reported (null: not reported on this frequency yet). */
    private volatile Boolean mNpStereo = null;
    /** Personal build: when this frequency's station name or text last arrived (elapsedRealtime). */
    private volatile long mNpRdsAt = 0L;

    /**
     * Personal build: the station on now has sent RDS (a name or text) since it was tuned; the screen's RDS
     * light. Not "in the last 20 s": the stereo only reports text when it changes, so a station keeping the
     * same text for a whole song looked like it had lost RDS and the light flickered. Cleared on a new station.
     */
    public static boolean rdsLive() {
        RadioMediaService s = sInstance;
        return s != null && s.mNpRdsAt > 0;
    }
    /**
     * Personal build: which text names the song and when it is ready, by the same rules as the radio
     * screen (SongTextPicker), checked every PICK_TICK_MS while the service runs.
     */
    private final com.example.openradiofm.ui.main.SongTextPicker mNpPicker = new com.example.openradiofm.ui.main.SongTextPicker();
    private static final long PICK_TICK_MS = 500L;
    private String mNpNames = "", mNpNamesHeard = null;
    private int mNpNamesFreq, mNpSkipSeen;
    private final Runnable mNpPickTick = new Runnable() {
        @Override
        public void run() {
            try {
                pickSong();
            } catch (Exception e) {
                Log.w(TAG, "pickSong() failed", e);
            }
            mMainHandler.postDelayed(this, PICK_TICK_MS);
        }
    };
    private static final long RDS_FRESH_MS = 20_000L;

    // Preferencias y datos para nombres/presets (sin depender del repositorio/UI)
    private android.content.SharedPreferences mPresetPrefs; // "RadioPresets"
    private android.content.SharedPreferences mStationNamePrefs; // "RadioStationNames"

    /**
     * Evita doble seek/play cuando el OEM manda KEY_DOWN (lo gestiona super) y luego KEY_UP con el mismo {@link KeyEvent#getDownTime()}.
     */
    private long mLastHandledMediaKeyDownTime = Long.MIN_VALUE;

    // OEM cold start: cola mínima de comandos hasta que el engine esté listo
    private final Object mCommandLock = new Object();
    private boolean mPendingPlay = false;
    private boolean mPendingPause = false;
    private int mPendingTuneFreqKhz = -1;
    private int mPendingSkip = 0; // -1 prev, +1 next
    private boolean mPendingSkipPresetMode = false; // true=presets, false=seek
    private final AtomicBoolean mEngineInitStarted = new AtomicBoolean(false);
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    // Estado OEM para restaurar tras pérdidas de foco en K706
    private boolean mUserPaused = false;
    /** Personal build: startForeground already called for MT8163 FM (cleared whenever it leaves). */
    private boolean mMt8163InForeground = false;
    private boolean mWasPlayingBeforeFocusLoss = false;
    
    // V2.6: State guards for notification to avoid Binder flood
    private String mLastNotifiedTitle = "";
    private String mLastNotifiedArtist = "";
    // (Logo change check: mMetadataLogoKey vs mLastNotifiedLogoKey, below.)

    // K706/QS6 OEM widgets: suelen usar albumArt/art como "carátula" en el widget multimedia.
    // Cacheamos el bitmap para no decodificar continuamente bajo ráfagas de eventos.
    private String mLastMetadataLogoPath = null;
    private long mLastMetadataLogoMtime = -1L;
    private Bitmap mLastMetadataLogo = null;

    /**
     * K706/QuickFish: el routing de teclas del widget depende del "last audio source" OEM,
     * que se actualiza al pedir AudioFocus (vía MediaFocusControl + requestCustomAudioFocus).
     * Pedimos foco desde el servicio para ganar propiedad incluso con launcher al frente.
     */
    private static final String K706_STEERING_FOCUS_TAG = "OpenRadioFM-K706-SteeringFocus";
    private AudioManager mK706SteeringAudioManager;
    private AudioManager.OnAudioFocusChangeListener mK706SteeringFocusListener;
    private AudioFocusRequest mK706SteeringFocusRequest;
    private boolean mK706SteeringFocusHeld = false;

    /**
     * QS6 (NWD): segundo {@link AudioManager#requestAudioFocus} desde este servicio en foreground.
     * Algunas unidades enlazan el bus de audio al cliente de medios activo, no solo al proceso de la Activity.
     */
    private static final String QS6_SVC_FOCUS_TAG = "OpenRadioFM-MediaSvc-Focus";
    private AudioManager mQs6ServiceAudioManager;
    private AudioManager.OnAudioFocusChangeListener mQs6ServiceFocusListener;
    private AudioFocusRequest mQs6ServiceFocusRequest;

    // ------------------------------------------------------------
    // QS6 / NWD OEM: ACTION_KEY_VALUE y ACTION_TEST_KEY bridge
    // Captura eventos de volante emitidos por MCU/KernelService NWD
    // cuando la app está en segundo plano.
    // ------------------------------------------------------------
    private boolean mQs6NwdKeyReceiverRegistered = false;
    private long mQs6LastKeyUptimeMs = 0L;
    private byte mQs6LastKeyValue = (byte) -1;

    private final BroadcastReceiver mQs6NwdKeyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            final String action = intent.getAction();
            if (!"com.nwd.action.ACTION_KEY_VALUE".equals(action)
                    && !"com.nwd.action.ACTION_TEST_KEY".equals(action)) {
                return;
            }
            if (!shouldApplyQs6KeyBridge()) return;

            byte keyValue = 0;
            if (intent.hasExtra("extra_key_value")) {
                Object extra = intent.getExtras().get("extra_key_value");
                if (extra instanceof Byte) {
                    keyValue = (Byte) extra;
                } else if (extra instanceof Integer) {
                    keyValue = ((Integer) extra).byteValue();
                } else {
                    keyValue = intent.getByteExtra("extra_key_value", (byte) 0);
                }
            } else {
                return;
            }

            // Anti-rebote / ráfagas repetidas idénticas
            final long now = SystemClock.uptimeMillis();
            if (keyValue == mQs6LastKeyValue && (now - mQs6LastKeyUptimeMs) < 200L) {
                return;
            }
            mQs6LastKeyValue = keyValue;
            mQs6LastKeyUptimeMs = now;

            Log.i(TAG, "QS6 NWD Key Broadcast recibido: 0x" + Integer.toHexString(keyValue & 0xFF) + " (" + keyValue + ")");

            // Mapeo verificado con SprdRadioManager.handlePanelKey / BaseInterface:
            // 0x10 (16), 0x05 (5), 0x3c (60): Seek/Next up
            // 0x11 (17), 0x06 (6), 0x3b (59): Seek/Prev down
            // 0x3e (62): Preset Up
            // 0x3f (63): Preset Down
            // 0x04 (4): Change Band
            // 0x2e (46): AMS
            switch (keyValue) {
                case 0x10:
                case 0x05:
                case 0x3c:
                    handleSteeringSkip(+1);
                    break;
                case 0x11:
                case 0x06:
                case 0x3b:
                    handleSteeringSkip(-1);
                    break;
                case 0x3e:
                    handleWidgetPresetSkip(+1);
                    break;
                case 0x3f:
                    handleWidgetPresetSkip(-1);
                    break;
                case 0x04:
                    if (mEngine != null) {
                        try {
                            mEngine.bandCycle();
                        } catch (Exception e) {
                            Log.w(TAG, "Error alternando banda en QS6 NWD key", e);
                        }
                    }
                    break;
                case 0x2e:
                    if (mEngine != null) {
                        try {
                            if (mEngine.isScanning()) {
                                mEngine.stopScan();
                            } else {
                                mEngine.scan();
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "Error ejecutando scan en QS6 NWD key", e);
                        }
                    }
                    break;
            }
        }
    };

    // ------------------------------------------------------------
    // K706 / QuickFish OEM: util_service (UtilEventManager) key bridge
    // (canal OEM de KeyEvents en algunas ROMs)
    // ------------------------------------------------------------
    private Object mQfUtilEventManager;          // android.qf.util.UtilEventManager (hidden)
    private Object mQfUtilEventListenerProxy;    // android.qf.util.UtilEventListener (Proxy)
    private boolean mQfUtilKeyBridgeRegistered = false;
    // Anti-stress: el util_service puede emitir ráfagas de KeyEvents; limitamos por keyCode.
    private long mQfLastUtilKeyUptimeMs = 0L;
    private int mQfLastUtilKeyCode = -1;

    private boolean usePresetModeForSteering() {
        return mPresetPrefs != null && mPresetPrefs.getInt("pref_steering_next_prev_mode", 0) == 1;
    }

    @Override
    public void onCreate() {
        sInstance = this; // personal build: CarLink's "status" request reaches a running service only
        super.onCreate();
        com.example.openradiofm.ui.main.Forensics.load(this); // personal build: the debug log switch (power button)
        com.example.openradiofm.ui.main.Forensics.init(this, null); // logs even when only the service runs
        com.example.openradiofm.ui.main.DeepForensics.life("RadioMediaService", "created");
        com.example.openradiofm.ui.main.CoverNet.install(this); // personal build: covers download IPv4 first
        mMainHandler.postDelayed(mNpPickTick, PICK_TICK_MS); // personal build: the song picker (same rules as the screen)
        com.example.openradiofm.ui.main.OutsideTemp.listen(this); // keep catching it while the radio plays in the background
        mNotificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createNotificationChannel();

        // Preferencias utilizadas por la app (mismo naming que MainActivity/RadioRepository)
        mPresetPrefs = getSharedPreferences("RadioPresets", MODE_PRIVATE);
        mStationNamePrefs = getSharedPreferences("RadioStationNames", MODE_PRIVATE);
        writeOemStateToPrefs("BOOT");

        // K706 OEM: escuchar eventos reales de AudioFocus del SoC para sincronizar MediaSession
        try {
            IntentFilter f = new IntentFilter(K706RadioManager.ACTION_OEM_AUDIO_FOCUS);
            // Sent only by this app (K706RadioManager): not exported.
            ContextCompat.registerReceiver(this, mOemFocusReceiver, f, ContextCompat.RECEIVER_NOT_EXPORTED);
        } catch (Exception e) {
            Log.w(TAG, "No se pudo registrar mOemFocusReceiver", e);
        }

        // Inicializar motor de radio (hardware) dentro del servicio para no depender de MainActivity
        try {
            mRadioServiceController = new RadioServiceController(this, mPresetPrefs, new RadioServiceController.ServiceListener() {
                @Override
                public void onModeDetected(com.example.openradiofm.ui.main.MainActivity.FmMode mode) {
                    // No-op: el servicio no necesita la UI
                }

                @Override
                public void onEngineReady(RadioEngine engine) {
                    mEngine = engine;
                    if (mPlaybackManager == null) {
                        mPlaybackManager = new PlaybackManager(RadioMediaService.this);
                        mPlaybackManager.init(mEngine, null);
                    } else {
                        mPlaybackManager.setEngine(mEngine);
                    }
                    // Inicializar controlador de sesión compartido (estado lógico de radio)
                    try {
                        mSessionController = com.example.openradiofm.ui.main.RadioServiceController
                                .getOrCreateSharedSessionController(
                                        RadioMediaService.this,
                                        mEngine,
                                        mPresetPrefs,
                                        mStationNamePrefs
                                );
                    } catch (Exception e) {
                        Log.w(TAG, "No se pudo inicializar RadioSessionController en el servicio", e);
                    }
                    try {
                        // El servicio también necesita callbacks para actualizar metadata/estado a Android Auto.
                        // Si MainActivity ya registró callback en el motor compartido (QS6/K706), combinar (no pisar la UI).
                        com.example.openradiofm.data.source.RadioEngineCallback uiCb = null;
                        if (mEngine instanceof com.example.openradiofm.data.source.QS6Engine) {
                            uiCb = ((com.example.openradiofm.data.source.QS6Engine) mEngine).getCallback();
                        } else if (mEngine instanceof com.example.openradiofm.data.source.K706Engine) {
                            uiCb = ((com.example.openradiofm.data.source.K706Engine) mEngine).getCallback();
                        } else if (mEngine instanceof com.example.openradiofm.data.source.MT8163Engine) {
                            uiCb = ((com.example.openradiofm.data.source.MT8163Engine) mEngine).getCallback();
                        }
                        // combine(): no duplica el callback del servicio si el motor se re-entrega.
                        mEngine.setCallback(com.example.openradiofm.data.source.CompositeRadioEngineCallback.combine(
                                uiCb, mEngineCallback, false));
                    } catch (Exception e) {
                        Log.w(TAG, "No se pudo setear callback al engine desde el servicio", e);
                    }
                    Log.d(TAG, "Engine listo dentro del servicio: " + (engine != null ? engine.getEngineName() : "null"));

                    // K706 / QuickFish: registrar bridge OEM de KeyEvents (util_service) cuando el engine está listo.
                    // Esto permite recibir KEYCODE_MEDIA_* incluso con el launcher al frente.
                    try {
                        ensureK706UtilEventKeyBridgeRegistered();
                    } catch (Exception e) {
                        Log.w(TAG, "No se pudo registrar util_service key bridge", e);
                    }

                    // QS6 / NWD: registrar bridge de broadcasts para teclas de volante OEM en segundo plano
                    try {
                        ensureQs6NwdKeyBridgeRegistered();
                    } catch (Exception e) {
                        Log.w(TAG, "No se pudo registrar QS6 NWD key bridge", e);
                    }

                    // Aplicar comandos pendientes (si llegaron antes de inicializar el engine)
                    flushPendingCommands();

                    if (engine instanceof com.example.openradiofm.data.source.QS6Engine) {
                        ensureQs6ServiceAudioFocus();
                    }

                    // Importante para launchers (AGAMA, etc.): algunos motores no emiten un
                    // primer onFrequencyChanged al arrancar si la frecuencia ya está fijada.
                    // Si no publicamos metadata inicial, el launcher ve la sesión pero sin datos (metadata=null).
                    try {
                        new Handler(Looper.getMainLooper()).postDelayed(() -> {
                            int f = getLiveFreqKhzOrDefault(0);
                            updateMetadataFromPrefs(f);
                        }, 450);
                    } catch (Exception ignored) {}
                }

                @Override
                public void onServiceConnected(com.hcn.autoradio.IRadioServiceAPI service) {
                    // No-op: el motor MT8163 se inicializa desde MainActivity vía callback onEngineReady
                }

                @Override
                public void onServiceDisconnected() {
                    // No-op
                }
            });
            // Iniciamos bajo demanda (botones/Auto). Evita trabajo innecesario si nadie controla medios.
            // El arranque en frío se dispara desde maybeStartEngine().
        } catch (Throwable t) {
            Log.e(TAG, "No se pudo inicializar RadioServiceController en el servicio", t);
        }

        // 1. Inicializar MediaSession
        mMediaSession = new MediaSessionCompat(this, TAG);

        // 1b. Enrutado explícito de MEDIA_BUTTON (Android 8+ / OEM): sin esto el sistema
        // puede no enviar volante/teclas cuando la app está en segundo plano.
        try {
            ComponentName mbr = new ComponentName(this, MediaButtonBootstrapReceiver.class);
            PendingIntent mbrPi = PendingIntent.getBroadcast(this, 0,
                    new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(mbr),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            mMediaSession.setMediaButtonReceiver(mbrPi);
        } catch (Exception e) {
            Log.w(TAG, "setMediaButtonReceiver falló", e);
        }

        // 2. Definir los flags: Soporta comandos de transporte y botones de medios
        mMediaSession.setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS |
                MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
        );
        
        // V18.x: Muy importante: Activar la sesión para que el sistema le envíe comandos
        mMediaSession.setActive(true);

        // 3. Inicializar el estado de reproducción (Radio siempre "Playing" si está encendida)
        mStateBuilder = new PlaybackStateCompat.Builder()
                .setActions(
                        PlaybackStateCompat.ACTION_PLAY |
                        PlaybackStateCompat.ACTION_PAUSE |
                        PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID |
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS |
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT |
                        PlaybackStateCompat.ACTION_PLAY_PAUSE |
                        PlaybackStateCompat.ACTION_FAST_FORWARD |
                        PlaybackStateCompat.ACTION_REWIND
                );
        setPlaybackState(false);

        // V18.6: Registrar cambios de estado para actualizar la notificación
        mMediaSession.getController().registerCallback(new MediaControllerCompat.Callback() {
            @Override
            public void onPlaybackStateChanged(PlaybackStateCompat state) {
                updateNotification();
            }

            @Override
            public void onMetadataChanged(MediaMetadataCompat metadata) {
                updateNotification();
            }
        });

        // 4. Establecer el Callback (será conectado a MainActivity / RadioEngine)
        // Por ahora se queda vacío, se gestiona vía MediaSessionManager
        mMediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onPlay() {
                Log.i(TAG, "MediaSession.onPlay()");
                com.example.openradiofm.ui.main.DeepForensics.button("media session: play");
                handlePlay();
            }

            @Override
            public void onPause() {
                Log.i(TAG, "MediaSession.onPause()");
                com.example.openradiofm.ui.main.DeepForensics.button("media session: pause");
                handlePause();
            }

            @Override
            public void onSkipToNext() {
                Log.i(TAG, "MediaSession.onSkipToNext()");
                handleSteeringSkip(+1);
            }

            @Override
            public void onSkipToPrevious() {
                Log.i(TAG, "MediaSession.onSkipToPrevious()");
                handleSteeringSkip(-1);
            }

            @Override
            public void onFastForward() {
                // Algunas cabeceras OEM mapean NEXT del volante a FAST_FORWARD.
                handleSteeringSkip(+1);
            }

            @Override
            public void onRewind() {
                handleSteeringSkip(-1);
            }

            @Override
            public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                KeyEvent ke = extractMediaKeyEvent(mediaButtonIntent);
                com.example.openradiofm.ui.main.DeepForensics.key("media session key", ke);
                try {
                    Log.i(TAG, "MediaSession.onMediaButtonEvent action=" + (mediaButtonIntent != null ? mediaButtonIntent.getAction() : "null")
                            + " key=" + (ke != null ? (ke.getKeyCode() + "/" + ke.getAction()) : "null")
                            + " extras=" + (mediaButtonIntent != null ? mediaButtonIntent.getExtras() : null));
                } catch (Exception ignored) {}

                // OEM/K706: a veces el framework "consume" el evento (superHandled=true) pero el
                // callback que nos llega acaba siendo PLAY/PAUSE en vez de NEXT/PREV. Para los seek,
                // si vemos el KEYCODE explícito, lo ejecutamos nosotros.
                if (ke != null && ke.getAction() == KeyEvent.ACTION_DOWN && !ke.isCanceled()) {
                    int code = ke.getKeyCode();
                    if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                            || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND) {
                        if (code == KeyEvent.KEYCODE_MEDIA_PREVIOUS || code == KeyEvent.KEYCODE_MEDIA_REWIND) {
                            handleSteeringSkip(-1);
                        } else {
                            handleSteeringSkip(+1);
                        }
                        mLastHandledMediaKeyDownTime = ke.getDownTime();
                        return true;
                    }
                }

                boolean superHandled = super.onMediaButtonEvent(mediaButtonIntent);
                if (superHandled) {
                    if (ke != null && ke.getAction() == KeyEvent.ACTION_DOWN) {
                        mLastHandledMediaKeyDownTime = ke.getDownTime();
                    }
                    return true;
                }
                if (ke == null) {
                    return false;
                }
                // Algunos launchers/widgets (p. ej. SYU/K706) solo entregan ACTION_UP.
                if (ke.getAction() == KeyEvent.ACTION_UP
                        && ke.getDownTime() != mLastHandledMediaKeyDownTime
                        && !ke.isCanceled()
                        && dispatchMediaKeyFromOemKeyEvent(ke)) {
                    mLastHandledMediaKeyDownTime = ke.getDownTime();
                    return true;
                }
                return false;
            }

            @Override
            public void onPlayFromMediaId(String mediaId, Bundle extras) {
                com.example.openradiofm.ui.main.DeepForensics.button("picked from Android Auto / launcher list: " + mediaId);
                try {
                    int freq = parseFreqFromMediaId(mediaId);
                    if (freq > 0 && mEngine != null) {
                        handlePlay();
                        mEngine.tune(freq);
                    } else {
                        if (freq > 0) {
                            enqueueTune(freq);
                        } else {
                            enqueuePlay();
                        }
                        maybeStartEngine();
                        handlePlay(); // estado/notification inmediata
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Error en onPlayFromMediaId(" + mediaId + ")", e);
                    handlePlay();
                }
            }

            @Override
            public void onCustomAction(String action, Bundle extras) {
                // Seguridad/consistencia: ignorar updates externos de metadata.
                // La fuente de verdad es el propio servicio vía callbacks del engine/prefs.
                if ("ACTION_UPDATE_METADATA".equals(action)) {
                    Log.d(TAG, "Ignorado ACTION_UPDATE_METADATA (source of truth = RadioMediaService)");
                }
            }
        });

        // 5. Vincular el token a la sesión
        setSessionToken(mMediaSession.getSessionToken());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        mStarted = true;
        com.example.openradiofm.ui.main.DeepForensics.life("RadioMediaService", "start request: " + (intent == null ? "restart by Android (no intent)" : intent.getAction())
                + ((flags & START_FLAG_REDELIVERY) != 0 ? " (redelivered)" : "") + ((flags & START_FLAG_RETRY) != 0 ? " (retry)" : ""));
        if (intent != null) {
            android.view.KeyEvent fk = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if (fk != null) com.example.openradiofm.ui.main.DeepForensics.key("media key to service", fk);
        }
        try {
            android.view.KeyEvent ke = intent != null ? intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) : null;
            Log.i(TAG, "onStartCommand action=" + (intent != null ? intent.getAction() : "null")
                    + " keyEvent=" + (ke != null ? (ke.getKeyCode() + "/" + ke.getAction()) : "null")
                    + " flags=" + flags + " startId=" + startId);
        } catch (Exception ignored) {}

        // OEM safety (Android 8+): si nos arrancan con startForegroundService(),
        // debemos llamar a startForeground() rápidamente o Android mata el proceso.
        // Entramos en foreground con una notificación "pausada" y salimos si procede.
        try {
            startForeground(NOTIFICATION_ID, buildNotification(getSafeTitle(), getSafeArtist(), getSafeLogo()));
            // K706 / QS6: si la FM sigue “al aire” (!userPaused + playing), mantener FGS aunque onStartCommand
            // se dispare con intent vacío; si no, Android no enruta MEDIA_BUTTON al volante en segundo plano.
            boolean steeringKeepFg = mRadioServiceController != null
                    && mRadioServiceController.isSteeringWheelMediaBridgeMode()
                    && !mUserPaused && mIsPlaying;
            if (!mIsPlaying && !steeringKeepFg) {
                leaveForegroundUnlessMt8163Fm(); // mantener notificación visible
            }
        } catch (Exception e) {
            // Fallback: al menos publicar notificación
            ensureNotificationVisible();
        }

        // Motor antes que MEDIA_BUTTON: si el volante dispara skip en el mismo
        // onStartCommand, el engine ya debe existir o la cola cold-start debe poder vaciarse.
        // MT8163: NO — el bind a com.hcn.autoradio lo gestiona solo MainActivity; duplicar
        // bind aquí dispara mux/SourceService y puede force-stop la app.
        maybeStartEngine();

        // Procesar botones de medios (notificación, Android Auto, volante)
        try {
            MediaButtonReceiver.handleIntent(mMediaSession, intent);
        } catch (Exception e) {
            Log.w(TAG, "MediaButtonReceiver.handleIntent falló", e);
        }

        // Arranque desde UI: asegurar sesión en PLAYING para que volante/media keys
        // se enruten a esta app también cuando MainActivity está en segundo plano.
        if (intent != null && ACTION_FORCE_PLAY.equals(intent.getAction())) {
            handlePlay();
        }
        // Bridge silencioso: solo activar sesión/FGS para capturar MEDIA_BUTTON; no tocar mute/audio route.
        if (intent != null && ACTION_FORCE_SESSION_ACTIVE.equals(intent.getAction())) {
            forceSessionActiveForSteering();
        }

        if (intent != null && ACTION_MT8163_FM_HANDOFF.equals(intent.getAction())) {
            handleMt8163FmHandoff();
        }

        if (intent != null && ACTION_MT8163_FM_HANDOFF_COMPLETE.equals(intent.getAction())) {
            boolean reconnect = intent.getBooleanExtra(EXTRA_HANDOFF_RECONNECT, false);
            boolean fmMuted = intent.getBooleanExtra(EXTRA_HANDOFF_FM_MUTED, false);
            handleMt8163FmHandoffComplete(reconnect && (mUserPaused || fmMuted));
        }

        if (intent != null && ACTION_WIDGET_PREV_PRESET.equals(intent.getAction())) {
            handleWidgetPresetSkip(-1);
        }
        if (intent != null && ACTION_WIDGET_NEXT_PRESET.equals(intent.getAction())) {
            handleWidgetPresetSkip(1);
        }
        if (intent != null && ACTION_REMOTE_TUNE.equals(intent.getAction())) {
            int freq = intent.getIntExtra(EXTRA_REMOTE_FREQ_KHZ, 0);
            if (freq > 0 && mMediaSession != null) {
                // Same path as Android Auto's preset list.
                mMediaSession.getController().getTransportControls().playFromMediaId(RECENT_PREFIX + freq, null);
            }
        }
        if (intent != null && ACTION_WIDGET_SEEK_DOWN.equals(intent.getAction())) {
            handleWidgetSeek(-1);
        }
        if (intent != null && ACTION_WIDGET_SEEK_UP.equals(intent.getAction())) {
            handleWidgetSeek(1);
        }
        if (intent != null && ACTION_WIDGET_TOGGLE_MUTE.equals(intent.getAction())) {
            handleWidgetToggleMute();
        }

        // K706/QS6: si el sistema mata el proceso tras “cerrar” la app (task swipe / memory trim),
        // un servicio START_NOT_STICKY no vuelve y el widget OEM pierde el target de control.
        // Mantenerlo sticky cuando el dispositivo requiere MediaSession activa en background
        // o cuando nos arrancan desde widget/medios.
        boolean keepSticky =
                isSteeringMediaBackgroundPlatform()
                        || mIsPlaying
                        || (intent != null && (
                                ACTION_FORCE_SESSION_ACTIVE.equals(intent.getAction())
                                        || ACTION_FORCE_PLAY.equals(intent.getAction())
                                        || ACTION_WIDGET_PREV_PRESET.equals(intent.getAction())
                                        || ACTION_WIDGET_NEXT_PRESET.equals(intent.getAction())
                                        || ACTION_WIDGET_SEEK_DOWN.equals(intent.getAction())
                                        || ACTION_WIDGET_SEEK_UP.equals(intent.getAction())
                                        || ACTION_WIDGET_TOGGLE_MUTE.equals(intent.getAction())
                                        || ACTION_REMOTE_TUNE.equals(intent.getAction())
                        ));
        return keepSticky ? START_STICKY : START_NOT_STICKY;
    }

    /**
     * Activa la sesión en modo "captura" (PLAYING) para que el OEM enrute MEDIA_BUTTON a esta app,
     * pero sin desmutear ni forzar recuperación de audio.
     */
    private void forceSessionActiveForSteering() {
        try {
            // No cambiar mUserPaused: solo queremos routing de teclas.
            mIsPlaying = true;
            setPlaybackState(true);
            ensureNotificationVisible();
            startForeground(NOTIFICATION_ID, buildNotification(getSafeTitle(), getSafeArtist(), getSafeLogo()));
            // K706 OEM: asegurar que el sistema nos marca como "audio source" actual.
            ensureK706OemSteeringAudioFocus();
            if (isQs6EngineActive()) {
                ensureQs6ServiceAudioFocus();
            }
        } catch (Exception e) {
            Log.w(TAG, "forceSessionActiveForSteering falló", e);
        }
    }

    private void handleWidgetSeek(int direction) {
        try {
            Log.i(TAG, "handleWidgetSeek direction=" + direction + " engine=" + (mEngine != null));
            // K706 OEM widget: asegurar FGS + sesión activa antes del comando.
            // Evita timeouts de startForegroundService() y mejora routing como "last audio source".
            try { forceSessionActiveForSteering(); } catch (Exception ignored) {}
            maybeStartEngine();
            if (mEngine != null) {
                if (direction > 0) mEngine.seekUp();
                else mEngine.seekDown();
                // Importante (K706): tras un SEEK NO forzar enforceAudioRecovery, porque algunas ROM
                // re-ejecutan el “ritual” (LOC/focus/channel/params) y vuelven a la frecuencia previa.
                ensureAudibleWithoutRecovery();
                // QS/OEM: el callback de frecuencia puede llegar tarde; refresco diferido por si la Activity no está viva.
            } else {
                Log.w(TAG, "handleWidgetSeek: motor null tras maybeStartEngine (arranque en cola)");
                // Cold start: queue the seek; flushPendingCommands() runs it once the engine is ready.
                enqueueSkip(direction > 0 ? +1 : -1, false);
            }
        } catch (Exception e) {
            Log.w(TAG, "handleWidgetSeek(" + direction + ") falló", e);
        }
    }

    private void handleWidgetToggleMute() {
        try {
            try { forceSessionActiveForSteering(); } catch (Exception ignored) {}
            // Reutilizar semántica de PLAY/PAUSE: PLAY=unmute, PAUSE=mute.
            if (mUserPaused) {
                handlePlay();
            } else {
                handlePause();
            }
        } catch (Exception e) {
            Log.w(TAG, "handleWidgetToggleMute falló", e);
        }
    }

    private void handleMt8163FmHandoff() {
        try {
            Log.i(TAG, "MT8163 FM handoff: sesión STOPPED (antes de soltar ExoPlayer/audio web)");
            mIsPlaying = false;
            applyOemStreamingHandoffPlaybackState();
            try {
                leaveForegroundUnlessMt8163Fm();
            } catch (Exception ignored) {}
            ensureNotificationVisible();
        } catch (Exception e) {
            Log.w(TAG, "handleMt8163FmHandoff falló", e);
        }
    }

    /**
     * STATE_STOPPED + velocidad 0: menos “reproductor activo” que PAUSED en algunos OEM (SourceService).
     */
    private void applyOemStreamingHandoffPlaybackState() {
        if (mMediaSession == null || mStateBuilder == null) return;
        mStateBuilder.setState(PlaybackStateCompat.STATE_STOPPED, 0L, 0f);
        mMediaSession.setPlaybackState(mStateBuilder.build());
    }

    private void handleMt8163FmHandoffComplete(boolean restorePaused) {
        try {
            if (restorePaused) {
                // Plain HCN reconnect while the user had paused/muted FM: restore PAUSED, not
                // PLAYING, or the notification/widget/steering play-pause would be inverted.
                Log.d(TAG, "MT8163 FM handoff complete: restaurando sesión PAUSED (FM en pausa)");
                mIsPlaying = false;
                setPlaybackState(false);
                ensureNotificationVisible();
                return;
            }
            Log.d(TAG, "MT8163 FM handoff complete: restaurando sesión PLAYING (solo FM, sin AudioTrack de stream)");
            mIsPlaying = true;
            setPlaybackState(true);
            ensureNotificationVisible();
        } catch (Exception e) {
            Log.w(TAG, "handleMt8163FmHandoffComplete falló", e);
        }
    }

    private final com.example.openradiofm.data.source.RadioEngineCallback mEngineCallback =
            new com.example.openradiofm.data.source.RadioEngineCallback() {
                @Override
                public void onFrequencyChanged(int freqKhz) {
                    // Mantener sesión alineada antes de metadata (MainActivity suele ir primero en el Composite,
                    // pero si el servicio es la única fuente del callback, esto evita freq/RDS obsoletos).
                    if (mSessionController != null) {
                        mSessionController.onFrequencyChanged(freqKhz);
                    }
                    com.example.openradiofm.ui.main.DeepForensics.freq(freqKhz);
                    // Personal build: a new station's stereo and RDS are not known yet (signal estimate).
                    mNpStereo = null;
                    mNpRdsAt = 0L;
                    updateMetadataFromPrefs(freqKhz);
                    saveRecentFrequency(freqKhz);
                }

                @Override
                public void onBandChanged(int band) {
                    if (mSessionController != null) {
                        mSessionController.onBandChanged(band);
                    }
                }

                @Override
                public void onStereoChanged(boolean stereo) {
                    if (mSessionController != null) {
                        mSessionController.onStereoChanged(stereo);
                    }
                    mNpStereo = stereo;
                    com.example.openradiofm.ui.main.DeepForensics.stereo(stereo);
                    emitNowPlaying();
                }

                @Override
                public void onRdsName(String name) {
                    // Se persistirá por RadioRepository en UI normalmente.
                    // Importante: no basta con cambiar TITLE; hay que volver a publicar bitmap/URI
                    // (p. ej. 90100_RNECLAS.png) o el widget OEM solo verá texto.
                    if (mSessionController != null) {
                        mSessionController.onRdsName(name);
                    }
                    if (name != null && !name.trim().isEmpty()) mNpRdsAt = android.os.SystemClock.elapsedRealtime();
                    com.example.openradiofm.ui.main.DeepForensics.name(name);
                    updateMetadataFromPrefs(getLiveFreqKhzOrDefault(0));
                }

                @Override
                public void onRdsText(String text) {
                    // Personal build: the text the station sends now, for the song lookup (never the one
                    // saved from the last visit).
                    mNpLiveRt = text == null ? "" : text.trim();
                    com.example.openradiofm.ui.main.DeepForensics.text(text);
                    mNpLiveRtFreq = getLiveFreqKhzOrDefault(0);
                    persistRtForCurrentFreq(text);
                    if (text != null && !text.trim().isEmpty()) mNpRdsAt = android.os.SystemClock.elapsedRealtime();
                    updateMetadataFromPrefs(getLiveFreqKhzOrDefault(0));
                    if (mSessionController != null) {
                        mSessionController.onRdsText(text);
                    }
                }

                @Override
                public void onRdsPty(String pty) {
                    persistPtyForCurrentFreq(pty);
                    updateMetadataFromPrefs(getLiveFreqKhzOrDefault(0));
                    if (mSessionController != null) {
                        mSessionController.onRdsPty(pty);
                    }
                }

                @Override
                public void onRdsStatus(boolean afEnabled, boolean taEnabled, boolean tpEnabled) {
                    if (mSessionController != null) {
                        mSessionController.onRdsStatus(afEnabled, taEnabled, tpEnabled);
                    }
                }
                @Override
                public void onRdsPi(String piCode) {
                    persistPiForCurrentFreq(piCode);
                    updateMetadataFromPrefs(getLiveFreqKhzOrDefault(0));
                    if (mSessionController != null) {
                        mSessionController.onRdsPi(piCode);
                    }
                }
                @Override
                public void onDxLocalChanged(boolean isLocal) {
                    if (mSessionController != null) {
                        mSessionController.onDxLocalChanged(isLocal);
                    }
                }

                @Override
                public void onScanStatusChanged(boolean scanning) {
                    if (mSessionController != null) {
                        mSessionController.onScanStatusChanged(scanning);
                    }
                }

                @Override
                public void onRawEvent(int code, String data) {
                    if (mSessionController != null) {
                        mSessionController.onRawEvent(code, data);
                    }
                }

                @Override
                public void onSignalUpdate(int rssi, int snr) {
                    if (mSessionController != null) {
                        mSessionController.onSignalUpdate(rssi, snr);
                    }
                    mNpRealSignal = true;
                    int bars = signalBars(rssi);
                    com.example.openradiofm.ui.main.DeepForensics.bars(bars, true, "rssi " + rssi + " snr " + snr);
                    if (bars != mNpSignalBars) {
                        mNpSignalBars = bars;
                        emitNowPlaying();
                    }
                }

                @Override
                public void onHwAutomationEvent(int type, boolean active) {
                    com.example.openradiofm.ui.main.Forensics.log("POWER", (type == 125 ? "ACC (ignition)" : "stereo hardware event " + type) + (active ? " ON" : " OFF"));
                    if (mSessionController == null) return;
                    if (type == 125) { // ACC
                        mSessionController.onAccChanged(active);
                    }
                }
            };

    private void handlePlay() {
        if (mEngine == null) {
            enqueuePlay();
            maybeStartEngine();
            mIsPlaying = true;
            setPlaybackState(true);
            ensureNotificationVisible();
            return;
        }
        mUserPaused = false;
        mIsPlaying = true;
        setPlaybackState(true);
        writeOemStateToPrefs("PLAY");

        // Control de hardware centralizado (si existe session controller, lo usa; si no, fallback legacy)
        try {
            if (mSessionController != null) {
                mSessionController.play();
            } else if (mPlaybackManager != null) {
                mPlaybackManager.setMute(false);
            } else if (mEngine != null) {
                mEngine.setMute(false);
                mEngine.enforceAudioRecovery();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error al ejecutar PLAY (unmute)", e);
        }

        // En PLAY sí somos foreground (media playback)
        startForeground(NOTIFICATION_ID, buildNotification(getSafeTitle(), getSafeArtist(), getSafeLogo()));

        if (mEngine instanceof com.example.openradiofm.data.source.QS6Engine) {
            ensureQs6ServiceAudioFocus();
        }
    }

    private void handlePause() {
        final boolean wasPlaying = mIsPlaying;
        if (mEngine == null) {
            enqueuePause();
            maybeStartEngine();
            mIsPlaying = false;
            setPlaybackState(false);
            ensureNotificationVisible();
            return;
        }
        mUserPaused = true;
        mIsPlaying = false;
        setPlaybackState(false);
        writeOemStateToPrefs("PAUSE");

        // OEM: Pausa = silenciar radio SOLO si realmente estaba sonando.
        // Algunos clientes (Android Auto/Zlink) pueden enviar PAUSE al conectar/sondear la sesión.
        if (wasPlaying) {
            try {
                if (mSessionController != null) {
                    mSessionController.pause();
                } else if (mPlaybackManager != null) {
                    mPlaybackManager.setMute(true);
                } else if (mEngine != null) {
                    mEngine.setMute(true);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error al ejecutar PAUSE (mute)", e);
            }
        }

        // Salimos del modo foreground, pero mantenemos la notificación visible (paused)
        try {
            stopForeground(false);
            mMt8163InForeground = false;
        } catch (Exception ignored) {}
        updateNotification();
        ensureNotificationVisible();

        if (wasPlaying && mEngine instanceof com.example.openradiofm.data.source.QS6Engine) {
            abandonQs6ServiceAudioFocus();
        }
    }

    private void handlePlayPause() {
        if (mIsPlaying) {
            handlePause();
        } else {
            handlePlay();
        }
    }

    private void ensureQs6ServiceAudioFocus() {
        try {
            if (mQs6ServiceAudioManager == null) {
                mQs6ServiceAudioManager = (AudioManager) getApplicationContext().getSystemService(AUDIO_SERVICE);
                mQs6ServiceFocusListener = focusChange ->
                        Log.d(TAG, "QS6 MediaSvc onAudioFocusChange=" + focusChange);
            }
            if (mQs6ServiceAudioManager == null) return;

            int result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (mQs6ServiceFocusRequest == null) {
                    AudioAttributes aa = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build();
                    mQs6ServiceFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(aa)
                            .setWillPauseWhenDucked(false)
                            .setOnAudioFocusChangeListener(mQs6ServiceFocusListener, new Handler(Looper.getMainLooper()))
                            .build();
                }
                result = mQs6ServiceAudioManager.requestAudioFocus(mQs6ServiceFocusRequest);
            } else {
                result = mQs6ServiceAudioManager.requestAudioFocus(mQs6ServiceFocusListener,
                        AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
            Log.i(QS6_SVC_FOCUS_TAG, "requestAudioFocus result=" + result + " (RadioMediaService)");
        } catch (Exception e) {
            Log.w(TAG, "ensureQs6ServiceAudioFocus falló", e);
        }
    }

    private void abandonQs6ServiceAudioFocus() {
        try {
            if (mQs6ServiceAudioManager == null || mQs6ServiceFocusListener == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && mQs6ServiceFocusRequest != null) {
                mQs6ServiceAudioManager.abandonAudioFocusRequest(mQs6ServiceFocusRequest);
            } else {
                mQs6ServiceAudioManager.abandonAudioFocus(mQs6ServiceFocusListener);
            }
            Log.i(QS6_SVC_FOCUS_TAG, "abandonAudioFocus (RadioMediaService)");
        } catch (Exception e) {
            Log.w(TAG, "abandonQs6ServiceAudioFocus falló", e);
        }
    }

    private void enqueuePlay() {
        synchronized (mCommandLock) {
            mPendingPlay = true;
            mPendingPause = false;
        }
    }

    private void enqueuePause() {
        synchronized (mCommandLock) {
            mPendingPause = true;
            mPendingPlay = false;
        }
    }

    private void enqueueTune(int freqKhz) {
        synchronized (mCommandLock) {
            mPendingTuneFreqKhz = freqKhz;
        }
    }

    private void enqueueSkip(int direction, boolean presetMode) {
        synchronized (mCommandLock) {
            mPendingSkip += direction;
            if (mPendingSkip > 3) mPendingSkip = 3;
            if (mPendingSkip < -3) mPendingSkip = -3;
            // Guardar el modo más reciente; si el usuario cambia el ajuste, la siguiente pulsación lo actualizará.
            mPendingSkipPresetMode = presetMode;
        }
    }

    private void maybeStartEngine() {
        try {
            if (mEngine != null) return;
            if (mRadioServiceController == null) return;
            if (mRadioServiceController.isFmMt8163Mode()) {
                if (RadioServiceController.getSharedMt8163EngineForService() == null) {
                    Log.d(TAG, "maybeStartEngine: MT8163 sin motor compartido (abre OpenRadioFM para enlazar HCN)");
                    return;
                }
            }
            if (mEngineInitStarted.compareAndSet(false, true)) {
                Log.d(TAG, "Iniciando RadioServiceController.start() (cold start o MT8163 compartido)");
                mRadioServiceController.start();
            } else if (mEngine == null) {
                Log.d(TAG, "maybeStartEngine: reintento (motor aún null)");
                mRadioServiceController.start();
            }
        } catch (Exception e) {
            Log.w(TAG, "maybeStartEngine() falló", e);
        }
    }

    /**
     * Volante / notificación / Auto: siguiente/anterior según ajuste seek vs preset.
     * @param direction +1 siguiente, -1 anterior.
     */
    /** Widget: siempre memorias (preset), con fallback a seek si no hay siguiente/previa. */
    private void handleWidgetPresetSkip(int direction) {
        if (direction == 0) return;
        try {
            try { forceSessionActiveForSteering(); } catch (Exception ignored) {}
            if (mEngine != null) {
                boolean moved = direction > 0 ? playSequentialPreset(+1) : playSequentialPreset(-1);
                if (!moved) {
                    if (direction > 0) mEngine.seekUp();
                    else mEngine.seekDown();
                }
                handlePlay();
            } else {
                enqueueSkip(direction > 0 ? +1 : -1, true);
                maybeStartEngine();
                mIsPlaying = true;
                setPlaybackState(true);
                ensureNotificationVisible();
            }
        } catch (Exception e) {
            Log.w(TAG, "handleWidgetPresetSkip(" + direction + ") falló", e);
        }
    }

    private void handleSteeringSkip(int direction) {
        if (direction == 0) return;
        com.example.openradiofm.ui.main.DeepForensics.button("steering/media " + (direction > 0 ? "NEXT" : "PREV") + " -> " + (usePresetModeForSteering() ? "next preset" : "seek"));
        try {
            boolean presetMode = usePresetModeForSteering();
            if (mEngine != null) {
                if (presetMode) {
                    boolean moved = direction > 0 ? playSequentialPreset(+1) : playSequentialPreset(-1);
                    if (!moved) {
                        if (direction > 0) mEngine.seekUp();
                        else mEngine.seekDown();
                    }
                } else {
                    if (direction > 0) mEngine.seekUp();
                    else mEngine.seekDown();
                }
                // Igual que en widget SEEK: no disparar recovery justo después del seek/skip.
                ensureAudibleWithoutRecovery();
            } else {
                enqueueSkip(direction > 0 ? +1 : -1, presetMode);
                maybeStartEngine();
                mIsPlaying = true;
                setPlaybackState(true);
                ensureNotificationVisible();
            }
        } catch (Exception e) {
            Log.w(TAG, "handleSteeringSkip(" + direction + ") falló", e);
        }
    }

    /**
     * Dejar el estado como PLAYING + unmute, pero sin llamar a enforceAudioRecovery().
     * (K706: evita que el recovery “pise” cambios de frecuencia tras SEEK/NEXT/PREV).
     */
    private void ensureAudibleWithoutRecovery() {
        try {
            mUserPaused = false;
            mIsPlaying = true;
            setPlaybackState(true);
            writeOemStateToPrefs("PLAY_SEEK");
            ensureNotificationVisible();
            try {
                startForeground(NOTIFICATION_ID, buildNotification(getSafeTitle(), getSafeArtist(), getSafeLogo()));
            } catch (Exception ignored) {}

            // Importante: PlaybackManager.setMute(false) llama a enforceAudioRecovery() en K706,
            // lo que bajo stress provoca tormentas de recovery (y puede colgar la radio).
            boolean isK706 = false;
            try {
                isK706 = mEngine != null && "K706".equals(mEngine.getEngineName());
            } catch (Exception ignored) {}

            if (isK706 && mEngine != null) {
                // No llamar a mEngine.enforceAudioRecovery() aquí.
                mEngine.setMute(false);
            } else if (mPlaybackManager != null) {
                mPlaybackManager.setMute(false);
            } else if (mEngine != null) {
                mEngine.setMute(false);
            }
        } catch (Exception e) {
            Log.w(TAG, "ensureAudibleWithoutRecovery falló", e);
        }
    }

    private void flushPendingCommands() {
        if (mEngine == null) return;

        boolean doPlay;
        boolean doPause;
        int tune;
        int skip;
        boolean skipPresetMode;
        synchronized (mCommandLock) {
            doPlay = mPendingPlay;
            doPause = mPendingPause;
            tune = mPendingTuneFreqKhz;
            skip = mPendingSkip;
            skipPresetMode = mPendingSkipPresetMode;

            mPendingPlay = false;
            mPendingPause = false;
            mPendingTuneFreqKhz = -1;
            mPendingSkip = 0;
            mPendingSkipPresetMode = false;
        }

        try {
            if (tune > 0) {
                mEngine.tune(tune);
                updateMetadataFromPrefs(tune);
                doPlay = true;
                doPause = false;
            }

            if (skip != 0) {
                int times = Math.abs(skip);
                for (int i = 0; i < times; i++) {
                    if (skipPresetMode) {
                        boolean moved = playSequentialPreset(skip > 0 ? +1 : -1);
                        if (!moved) {
                            if (skip > 0) mEngine.seekUp();
                            else mEngine.seekDown();
                        }
                    } else {
                        if (skip > 0) mEngine.seekUp();
                        else mEngine.seekDown();
                    }
                }
                doPlay = true;
                doPause = false;
            }

            if (doPlay) handlePlay();
            else if (doPause) handlePause();
        } catch (Exception e) {
            Log.w(TAG, "flushPendingCommands() falló", e);
        }
    }

    private boolean isSteeringMediaBackgroundPlatform() {
        try {
            if (mEngine != null) {
                String n = mEngine.getEngineName();
                if (n != null) {
                    if ("K706".equals(n)) return true;
                    if (n.toUpperCase(Locale.US).contains("QS6")) return true;
                }
            }
        } catch (Exception ignored) {}
        return mRadioServiceController != null && mRadioServiceController.isSteeringWheelMediaBridgeMode();
    }

    /**
     * K706 / QS6: al ir a launcher el SoC puede emitir LOSS; si la sesión queda PAUSED, el sistema
     * envía KEYCODE_MEDIA al launcher / OEM en lugar de ACTION_MEDIA_BUTTON aquí.
     */
    private void refreshSteeringMediaSessionAndForeground() {
        if (!isSteeringMediaBackgroundPlatform() || mUserPaused || mMediaSession == null) return;
        try {
            mIsPlaying = true;
            setPlaybackState(true);
            startForeground(NOTIFICATION_ID, buildNotification(getSafeTitle(), getSafeArtist(), getSafeLogo()));
            ensureK706OemSteeringAudioFocus();
            if (isQs6EngineActive()) {
                ensureQs6ServiceAudioFocus();
            }
            Log.d(TAG, "Steering: sesión PLAYING+FGS mantenida para mandos en segundo plano (K706/QS6)");
        } catch (Exception e) {
            Log.w(TAG, "refreshSteeringMediaSessionAndForeground", e);
        }
    }

    private boolean isK706PlatformForOemSteering() {
        try {
            if (mEngine != null) {
                String n = mEngine.getEngineName();
                return "K706".equals(n);
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Pide AudioFocus (sin tocar mute) para que QuickFish actualice sys.qf.last_audio_src.
     * Esto hace que el puente OEM que hoy entrega los KEYCODE_MEDIA_* a la radio de fábrica
     * los rerutee hacia el "lastAudioSource" (nuestra app).
     */
    private void ensureK706OemSteeringAudioFocus() {
        if (!isK706PlatformForOemSteering()) return;
        // Si el motor ya está activo (caso normal cuando venimos desde UI),
        // NO pidamos un segundo AudioFocus con otro clientId: en algunas ROMs K706
        // eso genera AUDIOFOCUS_LOSS al request del engine y termina abandonándolo.
        if (mEngine != null) return;
        if (mK706SteeringFocusHeld) return;
        try {
            if (mK706SteeringAudioManager == null) {
                mK706SteeringAudioManager =
                        (AudioManager) getApplicationContext().getSystemService(AUDIO_SERVICE);
                mK706SteeringFocusListener = focusChange ->
                        Log.d(K706_STEERING_FOCUS_TAG, "onAudioFocusChange=" + focusChange);
            }
            if (mK706SteeringAudioManager == null) return;

            int result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (mK706SteeringFocusRequest == null) {
                    AudioAttributes aa = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build();
                    mK706SteeringFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(aa)
                            .setWillPauseWhenDucked(false)
                            .setOnAudioFocusChangeListener(mK706SteeringFocusListener,
                                    new Handler(Looper.getMainLooper()))
                            .build();
                }
                result = mK706SteeringAudioManager.requestAudioFocus(mK706SteeringFocusRequest);
            } else {
                result = mK706SteeringAudioManager.requestAudioFocus(
                        mK706SteeringFocusListener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN
                );
            }
            mK706SteeringFocusHeld = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
            Log.i(K706_STEERING_FOCUS_TAG, "requestAudioFocus result=" + result
                    + " held=" + mK706SteeringFocusHeld);
        } catch (Exception e) {
            Log.w(TAG, "ensureK706OemSteeringAudioFocus falló", e);
        }
    }

    private void abandonK706OemSteeringAudioFocus() {
        try {
            if (!mK706SteeringFocusHeld || mK706SteeringAudioManager == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && mK706SteeringFocusRequest != null) {
                mK706SteeringAudioManager.abandonAudioFocusRequest(mK706SteeringFocusRequest);
            } else if (mK706SteeringFocusListener != null) {
                mK706SteeringAudioManager.abandonAudioFocus(mK706SteeringFocusListener);
            }
            mK706SteeringFocusHeld = false;
            Log.i(K706_STEERING_FOCUS_TAG, "abandonAudioFocus (K706 steering)");
        } catch (Exception e) {
            Log.w(TAG, "abandonK706OemSteeringAudioFocus falló", e);
        }
    }

    private final BroadcastReceiver mOemFocusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context context, Intent intent) {
            if (intent == null) return;
            String event = intent.getStringExtra(K706RadioManager.EXTRA_FOCUS_EVENT);
            if (event == null) return;

            switch (event) {
                case K706RadioManager.EVENT_LOSS_TRANSIENT:
                    // K706/QS6: en algunos launchers, al ir a HOME o al overlay de widgets se emite LOSS_TRANSIENT.
                    // Si reflejamos PAUSED aquí, el widget genérico de "música" deja de considerar nuestra sesión
                    // como "Now Playing" y el control se pierde aunque el motor siga vivo.
                    //
                    // Para plataformas que dependen de MediaSession en background (K706/QS6), mantenemos la sesión
                    // en PLAYING pero SIN forzar audio focus extra ni reactivar hardware: solo routing/visibilidad.
                    if (isSteeringMediaBackgroundPlatform() && !mUserPaused) {
                        mIsPlaying = true;
                        setPlaybackState(true);
                        writeOemStateToPrefs(event);
                        ensureNotificationVisible();
                        break;
                    }

                    // Voz de navegación / Android Auto (Zlink): comportamiento estándar fuera de K706/QS6.
                    if (mIsPlaying && !mUserPaused) {
                        mWasPlayingBeforeFocusLoss = true;
                    }
                    mIsPlaying = false;
                    setPlaybackState(false);
                    writeOemStateToPrefs(event);
                    ensureNotificationVisible();
                    break;

                case K706RadioManager.EVENT_LOSS:
                    if (isSteeringMediaBackgroundPlatform() && !mUserPaused) {
                        if (mIsPlaying) mWasPlayingBeforeFocusLoss = true;
                        writeOemStateToPrefs(event);
                        refreshSteeringMediaSessionAndForeground();
                        ensureNotificationVisible();
                        break;
                    }
                    // Si estaba sonando y el usuario NO había pausado, recordamos y reflejamos PAUSE
                    if (mIsPlaying && !mUserPaused) {
                        mWasPlayingBeforeFocusLoss = true;
                    }
                    // Reflejar estado pausado en el sistema (sin forzar mute extra; K706 ya gestiona canal/mute)
                    mIsPlaying = false;
                    setPlaybackState(false);
                    writeOemStateToPrefs(event);
                    ensureNotificationVisible();
                    break;

                case K706RadioManager.EVENT_GAIN:
                    // Restaurar solo si fue interrupción (no pausa del usuario)
                    if (mWasPlayingBeforeFocusLoss && !mUserPaused) {
                        mWasPlayingBeforeFocusLoss = false;
                        handlePlay();
                    } else {
                        mWasPlayingBeforeFocusLoss = false;
                        writeOemStateToPrefs(event);
                    }
                    break;
            }
        }
    };

    private void writeOemStateToPrefs(String lastEvent) {
        try {
            if (mPresetPrefs == null) return;
            mPresetPrefs.edit()
                    .putString("oem_last_focus_event", lastEvent != null ? lastEvent : "N/A")
                    .putBoolean("oem_user_paused", mUserPaused)
                    .putBoolean("oem_was_playing_before_focus_loss", mWasPlayingBeforeFocusLoss)
                    .putBoolean("oem_is_playing", mIsPlaying)
                    .apply();
        } catch (Exception ignored) {}
    }

    /**
     * Algunas ROM bloquean notificaciones (log "Not allowed show notification"); evitar spam de {@code notify}.
     * {@link #startForeground(int, Notification)} sigue llamándose donde la política del servicio lo exige.
     */
    private boolean mayPostNotifications() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
            }
            if (mNotificationManager != null) {
                return mNotificationManager.areNotificationsEnabled();
            }
        } catch (Exception ignored) {}
        return true;
    }

    private void ensureNotificationVisible() {
        if (!mayPostNotifications()) {
            return;
        }
        try {
            mNotificationManager.notify(NOTIFICATION_ID, buildNotification(getSafeTitle(), getSafeArtist(), getSafeLogo()));
            // MT8163: once the engine is up and FM is on, be (or stay) a foreground service.
            if (keepForegroundForMt8163Fm() && !mMt8163InForeground) {
                startForeground(NOTIFICATION_ID, buildNotification(getSafeTitle(), getSafeArtist(), getSafeLogo()));
                mMt8163InForeground = true;
                Log.i(TAG, "MT8163: FM on, service kept in the foreground");
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo publicar notificación", e);
        }
    }

    private void setPlaybackState(boolean playing) {
        int state = playing ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED;
        long position = PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN;
        mStateBuilder.setState(state, position, playing ? 1.0f : 0.0f);
        mMediaSession.setPlaybackState(mStateBuilder.build());
        emitNowPlaying(); // personal build: keep CarLink's play/pause in step
    }

    /**
     * Personal build: broadcast the current station/song/cover/signal for CarLink's floating panel.
     * Cheap and null-safe; called whenever any of those change.
     */
    private void emitNowPlaying() {
        try {
            Intent i = new Intent(ACTION_NOW_PLAYING);
            i.putExtra("freq", formatFrequency(mNpFreqKhz));
            i.putExtra("freq_khz", mNpFreqKhz);
            i.putExtra("band", mNpFreqKhz > 0 && mNpFreqKhz < 30000 ? "AM" : "FM");
            i.putExtra("station", mNpStation == null ? "" : mNpStation);
            i.putExtra("rt", mNpRt == null || mNpRtHidden ? "" : mNpRt);
            i.putExtra("artist", mNpArtist == null ? "" : mNpArtist);
            i.putExtra("song", mNpSong == null ? "" : mNpSong);
            i.putExtra("song_source", mNpOnline ? "online" : "radio");
            i.putExtra("cover", mNpCoverUrl == null ? "" : mNpCoverUrl);
            String before = sNowPlaying.cover.isEmpty() ? null : sNowPlaying.cover;
            sNowPlaying = new NowPlayingSnapshot(mNpFreqKhz, mNpArtist, mNpSong, mNpCoverUrl);
            com.example.openradiofm.ui.main.Forensics.logChange("service-song", "SERVICE", "song for CarLink: ["
                    + (mNpArtist == null ? "" : mNpArtist) + " / " + (mNpSong == null ? "" : mNpSong) + "] (" + mNpFreqKhz + " kHz)");
            if (mNpCoverUrl == null ? before != null : !mNpCoverUrl.equals(before)) {
                com.example.openradiofm.ui.main.Forensics.log("SERVICE", "cover sent to CarLink -> " + mNpCoverUrl
                        + " (" + mNpFreqKhz + " kHz, " + mNpArtist + " / " + mNpSong + ")");
            }
            byte[] logo = mNpLogoPng;
            if (logo != null) i.putExtra("logo", logo);
            i.putExtra("signal", mNpRealSignal ? mNpSignalBars : estimatedSignalBars());
            if (!mNpRealSignal) com.example.openradiofm.ui.main.DeepForensics.bars(estimatedSignalBars(), false, "from stereo " + mNpStereo + " and RDS");
            i.putExtra("playing", mIsPlaying);
            putNowPlayingPresets(i);
            i.setFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            sendBroadcast(i);
        } catch (Exception e) {
            Log.w(TAG, "emitNowPlaying() failed", e);
        }
    }

    /** Personal build: the current band's saved presets for CarLink's tiles, in slot order ("presets_khz" + "preset_names"). */
    private void putNowPlayingPresets(Intent i) {
        if (mPresetPrefs == null) return;
        int band = getCurrentBandOrDefault(0);
        ArrayList<Integer> freqs = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        for (int slot = 0; slot < AppConstants.PRESETS_COUNT; slot++) {
            int freq = mPresetPrefs.getInt("P" + (slot + 1) + "_B" + band, 0);
            if (freq <= 0) continue;
            String name = stationNameForCarLink(freq, getStoredName(freq));
            freqs.add(freq);
            names.add(name == null || name.isEmpty() || name.matches("\\d+") ? "" : name.trim());
        }
        int[] khz = new int[freqs.size()];
        for (int k = 0; k < khz.length; k++) khz[k] = freqs.get(k);
        i.putExtra("presets_khz", khz);
        i.putExtra("preset_names", names.toArray(new String[0]));
    }

    /** Personal build: the station's logo for CarLink, scaled to at most 160 px; null when the station has none. */
    /** The station logo for CarLink's panel: at most 160 px, as PNG bytes. Off the main thread. */
    @Nullable
    private static byte[] carLinkLogoPng(@Nullable Bitmap stationArt) {
        if (stationArt == null) return null;
        try {
            Bitmap b = stationArt;
            int max = Math.max(b.getWidth(), b.getHeight());
            if (max > 160) {
                float f = 160f / max;
                b = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * f)),
                        Math.max(1, Math.round(b.getHeight() * f)), true);
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            return out.toByteArray();
        } catch (Exception e) {
            Log.w(TAG, "now-playing logo failed", e);
            return null;
        }
    }

    // ----------------------------------------------------------------- station logo, off the main thread

    /** How often a cached logo is checked again on disk (a logo saved or removed meanwhile). */
    private static final long LOGO_RECHECK_MS = 30_000L;

    /** Everything a station's logo needs from disk and MediaStore; built on AppIoExecutor. */
    private static final class LogoInfo {
        final String key;             // freq|name|noLogo
        final int freq;
        @Nullable final java.io.File file;
        final long mtime;
        @Nullable final String artUri;
        @Nullable final Bitmap stationArt; // the station's own logo (null: none)
        @Nullable final Bitmap art;        // what the metadata shows: the station's logo, else the app's
        @Nullable final byte[] carLinkPng;
        final long checkedAt;

        LogoInfo(String key, int freq, @Nullable java.io.File file, long mtime, @Nullable String artUri,
                 @Nullable Bitmap stationArt, @Nullable Bitmap art, @Nullable byte[] carLinkPng, long checkedAt) {
            this.key = key; this.freq = freq; this.file = file; this.mtime = mtime; this.artUri = artUri;
            this.stationArt = stationArt; this.art = art; this.carLinkPng = carLinkPng; this.checkedAt = checkedAt;
        }

        /** Same picture: same file and mtime (or both none). */
        String artKey() {
            return file != null ? file.getAbsolutePath() + ":" + mtime : (art != null ? "app" : "none");
        }
    }

    private volatile LogoInfo mLogoInfo;
    /** The logo key the latest metadata update asked for; older resolves are dropped. */
    private volatile String mLogoWantedKey;
    private final java.util.Set<String> mLogoResolving =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private volatile Bitmap mAppLogoArt;
    /** The logo of the metadata published last (path+mtime), for the notification's change check. */
    private volatile String mMetadataLogoKey;
    private String mLastNotifiedLogoKey;

    private void requestLogoResolve(final int freq, @Nullable final String name, final String key) {
        if (!mLogoResolving.add(key)) return; // already on its way
        final LogoInfo prev = mLogoInfo;
        com.example.openradiofm.util.AppIoExecutor.execute(() -> {
            LogoInfo info = null;
            try {
                info = resolveLogoInfo(freq, name, key, prev);
            } catch (Throwable t) {
                Log.w(TAG, "station logo lookup failed", t);
            }
            if (info == null) {
                info = new LogoInfo(key, freq, null, 0L, null, null, appLogoArt(), null,
                        android.os.SystemClock.elapsedRealtime());
            }
            final LogoInfo done = info;
            mMainHandler.post(() -> {
                mLogoResolving.remove(key);
                if (sInstance != RadioMediaService.this) return; // destroyed meanwhile
                if (!key.equals(mLogoWantedKey)) return;          // the station moved on: not ours any more
                LogoInfo cur = mLogoInfo;
                boolean changed = cur == null || !cur.key.equals(done.key)
                        || !cur.artKey().equals(done.artKey())
                        || (cur.artUri == null ? done.artUri != null : !cur.artUri.equals(done.artUri));
                mLogoInfo = done;
                if (changed) updateMetadataFromPrefs(freq);
            });
        });
    }

    /** Disk + MediaStore + decoding for one station's logo. Background thread only. */
    private LogoInfo resolveLogoInfo(int freq, @Nullable String name, String key, @Nullable LogoInfo prev) {
        long now = android.os.SystemClock.elapsedRealtime();
        java.io.File file = resolveStationLogoFile(freq, name);
        long mtime = file != null ? file.lastModified() : 0L;
        // Same picture as before (a scrolling PS changes the key, rarely the file): reuse the decoded art.
        if (prev != null && (file == null ? prev.file == null
                : prev.file != null && file.getAbsolutePath().equals(prev.file.getAbsolutePath()) && mtime == prev.mtime)) {
            return new LogoInfo(key, freq, file, mtime, prev.artUri, prev.stationArt, prev.art, prev.carLinkPng, now);
        }
        String artUri = file != null ? stationLogoUriStringForMetadata(file) : null;
        Bitmap stationArt = decodeStationLogoBitmap(file);
        Bitmap art = stationArt != null ? stationArt : appLogoArt();
        return new LogoInfo(key, freq, file, mtime, artUri, stationArt, art, carLinkLogoPng(stationArt), now);
    }

    @Nullable
    private Bitmap appLogoArt() {
        Bitmap b = mAppLogoArt;
        if (b == null) {
            try {
                b = BitmapFactory.decodeResource(getResources(), R.drawable.ic_app_logo);
                mAppLogoArt = b;
            } catch (Exception ignored) {}
        }
        return b;
    }

    /** 0-5 signal bars from the engine's RSSI, best-effort across tuners. */
    /**
     * Personal build: an engine with no signal reading (the MT8163's HCN service) gets bars from what
     * it does report: stereo lock needs a decent signal, readable RDS a clean one. Stereo + RDS 5,
     * stereo 4, mono + RDS 3, mono 2 (stereo not reported yet: RDS 4, else 2).
     */
    private int estimatedSignalBars() {
        boolean rds = mNpRdsAt > 0 && android.os.SystemClock.elapsedRealtime() - mNpRdsAt < RDS_FRESH_MS;
        Boolean stereo = mNpStereo;
        if (stereo == null) return rds ? 4 : 2;
        return stereo ? (rds ? 5 : 4) : (rds ? 3 : 2);
    }

    private static int signalBars(int rssi) {
        // RSSI scales vary by chip; clamp a rough dBµV-ish range to 0..5.
        if (rssi <= 0) return 0;
        if (rssi >= 60) return 5;
        return Math.max(0, Math.min(5, (rssi * 5) / 60));
    }

    /** Personal build: one tick of the song picker; a text ready to look up is looked up. */
    private void pickSong() {
        int f = mNpFreqKhz;
        if (f <= 0) return;
        mNpPicker.station(f);
        String heard = (mNpStation == null ? "" : mNpStation) + " " + (mNpPs == null ? "" : mNpPs);
        if (f != mNpNamesFreq || !heard.equals(mNpNamesHeard)) {
            // Every name the station goes by, so its own tags ("on The HOG!", "95.7 BIG FM -") come off the text.
            mNpNamesFreq = f;
            mNpNamesHeard = heard;
            mNpNames = com.example.openradiofm.ui.main.OnlineLogos.allNames(this, f, heard);
        }
        String names = mNpNames + " " + mNpPicker.scrollNames();
        if (f != mNpLastFreq) {
            mNpLastFreq = f;
            mNpLastArtist = mNpLastSong = mNpLastCover = null;
        }
        // Personal build: the song went (an ad, the hold ran out), and the station names it again, however
        // patchy ("B97.3 - Hark     Herald     ls S    - Amy Gr"): back at once, not after a whole copy.
        String chip = com.example.openradiofm.data.source.MT8163Engine.sChipRt;
        if (mNpArtist == null && mNpLastArtist != null
                && com.example.openradiofm.ui.main.SongArt.fits(mNpLastArtist, mNpLastSong, chip)) {
            com.example.openradiofm.ui.main.Forensics.log("SERVICE", "song back: " + mNpLastArtist + " / " + mNpLastSong
                    + " (the station names it again [" + chip.trim() + "])");
            mNpArtist = mNpLastArtist;
            mNpSong = mNpLastSong;
            mNpCoverUrl = mNpLastCover;
            mNpOnline = false;
            mNpRtHidden = false;
            clearSongLater();
            emitNowPlaying();
        }
        // Personal build: a clean song line the chip has held for a tick is searched early (SongArt.early).
        if (chip.equals(mNpEarlySeen)) {
            // Unchanged for three ticks (1.5 s), not one: a line still arriving sat still for a tick between
            // pieces and each piece was searched ("Jessie's Gi", then "Jessie's Girl"): 90 of 135 lookups in one day's log.
            if (++mNpEarlyHeld >= 3 && !chip.equals(mNpEarlyDone)) {
                mNpEarlyDone = chip;
                com.example.openradiofm.ui.main.SongArt.early(this, chip, names);
            }
        } else {
            mNpEarlySeen = chip;
            mNpEarlyHeld = 0;
        }
        maybeOnlineSong(f);
        String text = mNpPicker.tick(mNpPs, mNpRt, names, android.os.SystemClock.elapsedRealtime());
        if (text != null) {
            lookupSong(text, names);
        } else if (mNpPicker.readyCount() != mNpSkipSeen) {
            mNpSkipSeen = mNpPicker.readyCount();
            String why = mNpPicker.skipped();
            if (!why.isEmpty() && !why.startsWith("part of")) {
                // Not a song (the station's slogan): the song stays a while, then goes.
                com.example.openradiofm.ui.main.Forensics.log("SERVICE", "not looked up (" + why + "): " + mNpPicker.songText());
                mNpLookedUpRt = null;
                mNpRtHidden = false;
                clearSongLater();
                emitNowPlaying();
            }
        }
    }

    private void lookupSong(final String text, final String names) {
        mNpSkipSeen = mNpPicker.readyCount();
        mNpRtHidden = false;
        mNpLookedUpRt = text;
        // The station this lookup is for: a result coming back after a tune belongs to the last station.
        final int forFreq = mNpFreqKhz;
        try {
            com.example.openradiofm.ui.main.SongArt.lookup(text, names,
                    (radioText, song) -> {
                        if (forFreq != mNpFreqKhz) {
                            if (song != null) com.example.openradiofm.ui.main.SongArt.note("SONG result came after a tune ("
                                    + forFreq + " -> " + mNpFreqKhz + " kHz), dropped: " + song.artist + " / " + song.title);
                            return;
                        }
                        // Ignore a stale result if the station has moved on to another text.
                        if (radioText == null || !radioText.equals(mNpPicker.songText())) {
                            if (song != null) com.example.openradiofm.ui.main.SongArt.note("SONG result came after the text moved on: "
                                    + song.artist + " / " + song.title);
                            return;
                        }
                        if (song == null && com.example.openradiofm.ui.main.SongArt.failedRecently(radioText, names)) {
                            // No data for a moment: try this song again while it is still on, instead of never.
                            mMainHandler.postDelayed(() -> {
                                if (forFreq == mNpFreqKhz && text.equals(mNpLookedUpRt)
                                        && text.equals(mNpPicker.songText())) {
                                    com.example.openradiofm.ui.main.SongArt.note("SONG retrying after a failed lookup: " + text);
                                    lookupSong(text, names);
                                }
                            }, com.example.openradiofm.ui.main.SongArt.retryMillis() + 500);
                        }
                        if (song == null) {
                            clearSongLater(); // stays a while: the station may be showing an ad mid-song
                            // No song matched: an ad or a garbled song line stays off CarLink's bar
                            // (the station shows instead); other text (a show's name) still shows.
                            mNpRtHidden = com.example.openradiofm.ui.main.SongArt.adLike(radioText)
                                    || com.example.openradiofm.ui.main.SongArt.songShaped(radioText, names);
                        } else {
                            mMainHandler.removeCallbacks(mNpClearSong);
                            if (mNpOnline) com.example.openradiofm.ui.main.Forensics.log("SERVICE",
                                    "the radio named a song: it replaces the one from the internet");
                            mNpOnline = false; // the song from the radio itself always wins
                            mNpArtist = song.artist;
                            mNpSong = song.title;
                            mNpCoverUrl = song.artUrl;
                            mNpLastArtist = song.artist;
                            mNpLastSong = song.title;
                            mNpLastCover = song.artUrl;
                            mNpLastFreq = forFreq;
                            // Personal build: the Recent list (station as CarLink shows it: "96.1 The Rock").
                            String freq = formatFrequency(forFreq);
                            String name = mNpStation == null ? "" : mNpStation.trim();
                            String where = name.isEmpty() || name.replaceAll("[^0-9]", "").equals(freq.replaceAll("[^0-9]", ""))
                                    ? freq : freq + " " + name;
                            com.example.openradiofm.ui.main.SongHistory.add(RadioMediaService.this, song.artist, song.title,
                                    where, song.artUrl);
                        }
                        emitNowPlaying();
                    });
        } catch (Exception e) {
            Log.w(TAG, "lookupSong() failed", e);
        }
    }

    private void updateMetadataFromPrefs(int freqKhz) {
        try {
            // Preferimos el estado vivo de sesión si está disponible, y hacemos fallback a prefs/cache legacy.
            RadioSessionState live = null;
            try {
                if (mSessionController != null) {
                    live = mSessionController.getCurrentState();
                }
            } catch (Exception ignored) {}

            String name = null;
            if (mStationNamePrefs != null) {
                name = mStationNamePrefs.getString("CUSTOM_" + freqKhz, null);
                if (name == null || name.isEmpty()) name = mStationNamePrefs.getString("RDS_" + freqKhz, null);
                if (name == null || name.isEmpty()) name = "";
            }

            String title;
            if (live != null && live.rdsName != null && !live.rdsName.trim().isEmpty()
                    && (live.freqKhz <= 0 || live.freqKhz == freqKhz)) {
                title = live.rdsName.trim();
            } else if (name != null && !name.isEmpty() && !name.matches("\\d+")) {
                title = name;
            } else {
                int f = (live != null && live.freqKhz > 0 && live.freqKhz == freqKhz) ? live.freqKhz : freqKhz;
                title = formatFrequency(f);
            }

            String pty = (mStationNamePrefs != null) ? mStationNamePrefs.getString("PTY_" + freqKhz, null) : null;
            String pi = (mStationNamePrefs != null) ? mStationNamePrefs.getString("PI_" + freqKhz, null) : null;
            String rt = (mStationNamePrefs != null) ? mStationNamePrefs.getString("RT_" + freqKhz, null) : null;

            // Preferir estado vivo si coincide con la frecuencia actual
            if (live != null && (live.freqKhz <= 0 || live.freqKhz == freqKhz)) {
                if ((rt == null || rt.isEmpty()) && live.rdsText != null && !live.rdsText.trim().isEmpty()) {
                    rt = live.rdsText.trim();
                }
                if ((pty == null || pty.isEmpty()) && live.pty != null && !live.pty.trim().isEmpty()) {
                    pty = live.pty.trim();
                }
                if ((pi == null || pi.isEmpty()) && live.pi != null && !live.pi.trim().isEmpty()) {
                    pi = live.pi.trim();
                }
            }

            // Fallback legacy eliminado: si el dato no está vivo, depender de prefs persistidas.

            MediaMetadataCompat.Builder builder = new MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "OpenRadioFM")
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                    // Muchos launchers muestran DISPLAY_SUBTITLE como "frecuencia" aunque TITLE sea el RDS (PS).
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE,
                            (freqKhz > 0 || (live != null && live.freqKhz > 0))
                                    ? formatFrequency((live != null && live.freqKhz > 0) ? live.freqKhz : freqKhz)
                                    : "Radio FM");

            // OEM-like enrichment: RT como "álbum"/descripción, PTY como género, PI como id/extra
            if (rt != null && !rt.trim().isEmpty()) {
                builder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM, rt.trim());
                builder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION, rt.trim());
            }
            if (pty != null && !pty.trim().isEmpty()) {
                builder.putString(MediaMetadataCompat.METADATA_KEY_GENRE, pty.trim());
            }
            if (pi != null && !pi.trim().isEmpty()) {
                builder.putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, pi.trim());
            }

            // Artwork para widget OEM / notificación (si existe en RadioLogos).
            // Preferimos el nombre RDS vivo o el nombre persistido, no el título si es solo frecuencia.
            String nameForLogo = null;
            if (live != null && live.rdsName != null && !live.rdsName.trim().isEmpty()
                    && (live.freqKhz <= 0 || live.freqKhz == freqKhz)) {
                nameForLogo = live.rdsName.trim();
            } else if (name != null && !name.trim().isEmpty() && !name.trim().matches("\\d+")) {
                nameForLogo = name.trim();
            }
            // The logo comes from the cache filled on AppIoExecutor: no disk, MediaStore or decoding on
            // this (usually main) thread, so RDS text updates never stall the screen.
            final boolean noLogo = mStationNamePrefs != null && mStationNamePrefs.getBoolean("NO_LOGO_" + freqKhz, false);
            final String logoKey = freqKhz + "|" + (nameForLogo == null ? "" : nameForLogo) + "|" + noLogo;
            mLogoWantedKey = logoKey;
            LogoInfo li = mLogoInfo;
            if (li == null || !li.key.equals(logoKey)) {
                requestLogoResolve(freqKhz, nameForLogo, logoKey);
                // A new station: publish once its logo is ready (the resolve posts this update back).
                // Same station, other name (a scrolling PS): keep its last logo until the check answers.
                if (li == null || li.freq != freqKhz) return;
            } else if (android.os.SystemClock.elapsedRealtime() - li.checkedAt > LOGO_RECHECK_MS) {
                requestLogoResolve(freqKhz, nameForLogo, logoKey); // re-check in the background
            }
            java.io.File logoFile = li.file;
            String artUri = li.artUri;
            if (artUri != null && !artUri.isEmpty()) {
                builder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, artUri);
                builder.putString(MediaMetadataCompat.METADATA_KEY_ART_URI, artUri);
                builder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, artUri);
            }
            // (The app's logo stands in when the station has none, so the widget isn't blank.)
            Bitmap art = li.art;
            if (art != null) {
                builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art);
                builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, art);
                builder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, art);
            }
            mMediaSession.setMetadata(builder.build());
            mMetadataLogoKey = li.artKey();

            // QuickFish / K706 launcher: el widget multimedia suele ignorar la carátula estándar y
            // depende de broadcasts OEM (ej. com.qf.musicplayer.action.UPDATE_ACTION).
            // Emitimos compatibilidad best-effort con múltiples acciones/keys para que el launcher
            // pueda renderizar título + carátula.
            try {
                broadcastQfMediaWidgetUpdate(title,
                        (freqKhz > 0 || (live != null && live.freqKhz > 0))
                                ? formatFrequency((live != null && live.freqKhz > 0) ? live.freqKhz : freqKhz)
                                : "Radio FM",
                        logoFile,
                        artUri,
                        mIsPlaying);
            } catch (Exception ignored) {}

            // Personal build: feed CarLink's floating panel.
            try {
                int newFreq = (live != null && live.freqKhz > 0) ? live.freqKhz : freqKhz;
                if (newFreq != mNpFreqKhz) {
                    // Another station: the last one's song goes at once (no hold).
                    mMainHandler.removeCallbacks(mNpClearSong);
                    mNpArtist = null; mNpSong = null; mNpCoverUrl = null;
                    mNpOnline = false;
                }
                mNpFreqKhz = newFreq;
                com.example.openradiofm.ui.main.OnlineLogos.noteHeard(this, mNpFreqKhz,
                        live != null ? live.rdsName : null, rt);
                mNpPs = live != null ? live.rdsName : null;
                mNpStation = stationNameForCarLink(mNpFreqKhz, nameForLogo);
                // Only the text this station sends now: the one saved from the last visit brought back a song
                // from 8 minutes before (95.7, 12-11 12:16).
                String newRt = mNpLiveRtFreq == mNpFreqKhz && mNpLiveRt != null ? mNpLiveRt : "";
                // A new text: an obvious ad stays off CarLink's bar at once; the rest waits for its lookup.
                if (!newRt.equals(mNpRt)) mNpRtHidden = com.example.openradiofm.ui.main.SongArt.adLike(newRt);
                mNpRt = newRt;
                mNpLogoPng = li.carLinkPng;
                emitNowPlaying();
            } catch (Exception ignored) {}
        } catch (Exception e) {
            Log.w(TAG, "updateMetadataFromPrefs() falló", e);
        }
    }

    private void broadcastQfMediaWidgetUpdate(@NonNull String title,
                                              @NonNull String subtitle,
                                              @Nullable java.io.File logoFile,
                                              @Nullable String logoUri,
                                              boolean isPlaying) {
        // 1) Path/uri de carátula: ya resueltos fuera del hilo principal (LogoInfo); sin I/O aquí.
        String artPath = logoFile != null ? logoFile.getAbsolutePath() : null;
        String artUri = logoFile != null ? logoUri : null;

        // 2) Intent compat: el launcher gradient.black registra dinámicamente estos receivers.
        // En logcat se ve CustomMusicWidget escuchando com.qf.musicplayer.action.UPDATE_ACTION.
        android.content.Intent[] intents = new android.content.Intent[] {
                new android.content.Intent("com.qf.musicplayer.action.UPDATE_ACTION"),
                new android.content.Intent("com.qf.action.UPDATE_MEDIA_INFO"),
                new android.content.Intent("com.qf.action.UPDATE_MEDIA_STATE"),
        };

        for (android.content.Intent i : intents) {
            // Campos "típicos" (probados por compatibilidad; varios OEM cambian nombres)
            i.putExtra("packageName", getPackageName());
            i.putExtra("pkg", getPackageName());
            i.putExtra("app", getPackageName());

            i.putExtra("trackName", title);
            i.putExtra("title", title);
            i.putExtra("name", title);
            i.putExtra("song", title);

            i.putExtra("artistName", "OpenRadioFM");
            i.putExtra("artist", "OpenRadioFM");
            i.putExtra("subTitle", subtitle);
            i.putExtra("subtitle", subtitle);

            i.putExtra("isPlaying", isPlaying);
            i.putExtra("playing", isPlaying);
            i.putExtra("playState", isPlaying ? 1 : 0);
            i.putExtra("state", isPlaying ? 1 : 0);

            if (artPath != null) {
                i.putExtra("coverPath", artPath);
                i.putExtra("artPath", artPath);
                i.putExtra("picPath", artPath);
                i.putExtra("imagePath", artPath);
            }
            if (artUri != null) {
                i.putExtra("coverUri", artUri);
                i.putExtra("artUri", artUri);
                i.putExtra("picUri", artUri);
                i.putExtra("imageUri", artUri);
            }

            // En K706/QuickFish, muchos com.qf.* están protegidos y dan "Permission Denial".
            // El módulo Magisk ya envía estos broadcasts como root (bridge) para evitar prompts/toasts continuos de su.
            try {
                sendBroadcast(i);
            } catch (SecurityException ignored) {}
        }

        Log.d(TAG, "QF media widget broadcast: title=" + title + " artPath=" + (artPath != null));
    }

    private static void suAmBroadcast(@NonNull android.content.Intent i,
                                      @NonNull String title,
                                      @NonNull String subtitle,
                                      @Nullable String artPath,
                                      @Nullable String artUri,
                                      boolean isPlaying) throws Exception {
        String action = i.getAction();
        if (action == null || action.isEmpty()) return;

        // Algunos parsers OEM/`am` se rompen si los valores contienen espacios y terminan interpretando
        // el último token como "COMPONENT"/package. Para compatibilidad, usar valores sin espacios.
        String safeTitle = qfSafeValue(title);
        String safeSubtitle = qfSafeValue(subtitle);

        // Construir comando am broadcast con extras mínimos (evitar romper por comillas).
        StringBuilder cmd = new StringBuilder();
        cmd.append("am broadcast -a ").append(shQuote(action));
        cmd.append(" --es ").append(shQuote("trackName")).append(" ").append(shQuote(safeTitle));
        cmd.append(" --es ").append(shQuote("title")).append(" ").append(shQuote(safeTitle));
        cmd.append(" --es ").append(shQuote("currentTrack")).append(" ").append(shQuote("com.example.openradiofm"));
        cmd.append(" --es ").append(shQuote("packageName")).append(" ").append(shQuote("com.example.openradiofm"));
        cmd.append(" --es ").append(shQuote("artistName")).append(" ").append(shQuote("OpenRadioFM"));
        cmd.append(" --es ").append(shQuote("subTitle")).append(" ").append(shQuote(safeSubtitle));
        cmd.append(" --ez ").append(shQuote("isPlaying")).append(" ").append(isPlaying ? "true" : "false");
        cmd.append(" --ei ").append(shQuote("playState")).append(" ").append(isPlaying ? "1" : "0");
        if (artPath != null && !artPath.isEmpty()) {
            cmd.append(" --es ").append(shQuote("coverPath")).append(" ").append(shQuote(artPath));
        }
        if (artUri != null && !artUri.isEmpty()) {
            cmd.append(" --es ").append(shQuote("coverUri")).append(" ").append(shQuote(artUri));
        }

        new ProcessBuilder("su", "-c", cmd.toString()).start();
    }

    private static String shQuote(@NonNull String s) {
        // Single-quote safe for sh: ' -> '\''.
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String qfSafeValue(@NonNull String s) {
        // Reducir a tokens para evitar ambigüedad en algunos parsers OEM.
        // Mantener ASCII simple; el widget solo necesita un label.
        String out = s.trim();
        out = out.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
        while (out.contains("  ")) out = out.replace("  ", " ");
        out = out.replace(' ', '_');
        if (out.isEmpty()) return "OpenRadioFM";
        return out;
    }

    private String radioLogoFileProviderAuthority() {
        return getPackageName() + ".radio_logo";
    }

    private void grantLogoUriToOemLaunchers(@Nullable Uri uri) {
        if (uri == null) return;
        for (String pkg : OEM_LOGO_URI_GRANT_PACKAGES) {
            try {
                grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * URI para metadata: content:// con permiso de lectura al launcher OEM; si falla, file:// en almacenamiento público.
     */
    @Nullable
    private String stationLogoUriStringForMetadata(@NonNull java.io.File file) {
        // Preferir MediaStore si el archivo fue escaneado (más compatible con launchers; evita problemas de AppsFilter
        // al conceder permisos de FileProvider a paquetes terceros).
        try {
            String ms = mediaStoreImageUriStringForPath(file.getAbsolutePath());
            if (ms != null && !ms.isEmpty()) {
                return ms;
            }
        } catch (Exception ignored) {}
        try {
            String content = stationLogoContentUriString(file);
            if (content != null && !content.isEmpty()) {
                grantLogoUriToOemLaunchers(Uri.parse(content));
                return content;
            }
        } catch (Exception ignored) {
        }
        try {
            String ap = file.getAbsolutePath();
            if (ap.startsWith("/sdcard/") || ap.contains("/emulated/0/") || ap.contains("/RadioLogos/")) {
                return Uri.fromFile(file).toString();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @Nullable
    private String mediaStoreImageUriStringForPath(@NonNull String absolutePath) {
        try {
            // 1) Buscar por DATA (legacy). Muchos headunits siguen exponiéndolo.
            Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] proj = new String[]{ MediaStore.Images.Media._ID };
            Cursor c = null;
            try {
                c = getContentResolver().query(
                        base,
                        proj,
                        MediaStore.Images.Media.DATA + "=?",
                        new String[]{ absolutePath },
                        null
                );
                if (c != null && c.moveToFirst()) {
                    long id = c.getLong(0);
                    return ContentUris.withAppendedId(base, id).toString();
                }
            } finally {
                if (c != null) c.close();
            }
        } catch (Throwable ignored) {
        }
        // 2) Fallback: buscar por nombre (cuando DATA no está disponible).
        try {
            String name = null;
            try {
                name = new java.io.File(absolutePath).getName();
            } catch (Exception ignored) {}
            if (name == null || name.isEmpty()) return null;
            Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] proj = new String[]{ MediaStore.Images.Media._ID };
            Cursor c = null;
            try {
                c = getContentResolver().query(
                        base,
                        proj,
                        MediaStore.Images.Media.DISPLAY_NAME + "=?",
                        new String[]{ name },
                        MediaStore.Images.Media.DATE_ADDED + " DESC"
                );
                if (c != null && c.moveToFirst()) {
                    long id = c.getLong(0);
                    return ContentUris.withAppendedId(base, id).toString();
                }
            } finally {
                if (c != null) c.close();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Nullable
    private String stationLogoContentUriString(@NonNull java.io.File file) {
        try {
            Uri u = FileProvider.getUriForFile(this, radioLogoFileProviderAuthority(), file);
            return u != null ? u.toString() : null;
        } catch (Exception e) {
            Log.w(TAG, "No se pudo publicar URI de logo (FileProvider)", e);
            return null;
        }
    }

    @Nullable
    private final Object mLogoDecodeLock = new Object();

    private Bitmap decodeStationLogoBitmap(@Nullable java.io.File f) {
        // Background resolves may overlap: one decode at a time (the last-logo cache below is shared).
        synchronized (mLogoDecodeLock) {
        try {
            if (f == null || !f.isFile()) return null;
            final String path = f.getAbsolutePath();
            final long mtime = f.lastModified();
            if (path.equals(mLastMetadataLogoPath) && mtime == mLastMetadataLogoMtime && mLastMetadataLogo != null) {
                return mLastMetadataLogo;
            }

            Bitmap bmp = decodeBitmapMaxEdge(path, 320);
            if (bmp == null) {
                // Algunos headunits bloquean decodeFile directo sobre /sdcard (scoped storage / FUSE).
                // Fallback: intentar leer por content:// (MediaStore o FileProvider) si se puede resolver.
                try {
                    String uriStr = stationLogoUriStringForMetadata(f);
                    if (uriStr != null && !uriStr.isEmpty()) {
                        bmp = decodeBitmapMaxEdgeFromUriString(uriStr, 320);
                    }
                } catch (Exception ignored) {}
            }
            if (bmp != null) {
                mLastMetadataLogoPath = path;
                mLastMetadataLogoMtime = mtime;
                mLastMetadataLogo = bmp;
            }
            return bmp;
        } catch (Exception ignored) {
            return null;
        }
        }
    }

    @Nullable
    private Bitmap decodeBitmapMaxEdgeFromUriString(@NonNull String uriStr, int maxEdgePx) {
        if (maxEdgePx <= 0) return null;
        android.net.Uri uri = null;
        try { uri = android.net.Uri.parse(uriStr); } catch (Exception ignored) {}
        if (uri == null) return null;
        java.io.InputStream is = null;
        try {
            is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            // Decodificar sin arriesgar memoria: como fallback, escala aproximada post-decode.
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap raw = BitmapFactory.decodeStream(is, null, o);
            if (raw == null) return null;
            int w = raw.getWidth();
            int h = raw.getHeight();
            int max = Math.max(w, h);
            if (max <= maxEdgePx) return raw;
            float scale = (float) maxEdgePx / (float) max;
            int nw = Math.max(1, Math.round(w * scale));
            int nh = Math.max(1, Math.round(h * scale));
            Bitmap scaled = Bitmap.createScaledBitmap(raw, nw, nh, true);
            if (scaled != raw) {
                try { raw.recycle(); } catch (Exception ignored) {}
            }
            return scaled;
        } catch (Exception ignored) {
            return null;
        } finally {
            try { if (is != null) is.close(); } catch (Exception ignored) {}
        }
    }

    @Nullable
    private java.io.File resolveStationLogoFile(int freqKhz, @Nullable String rdsName) {
        if (freqKhz <= 0) return null;
        // The user took this station's logo away (RadioRepository.removeCustomStationLogo): none here either.
        if (mStationNamePrefs != null && mStationNamePrefs.getBoolean("NO_LOGO_" + freqKhz, false)) return null;
        try {
            java.io.File preferred = getPreferredRadioLogosDir();
            java.io.File legacy = new java.io.File("/sdcard/RadioLogos/");
            java.io.File[] dirs = preferred.getAbsolutePath().equals(legacy.getAbsolutePath())
                    || (preferred.getAbsolutePath() + "/").equals(legacy.getAbsolutePath())
                    ? new java.io.File[] { preferred } : new java.io.File[] { preferred, legacy };
            // Same names and order as RadioRepository.getLogoPath(): png, jpg, jpeg (either case).
            String[] exts = { ".png", ".jpg", ".jpeg", ".PNG", ".JPG", ".JPEG" };

            String sanitizedName = (rdsName != null && !rdsName.isEmpty())
                    ? rdsName.replaceAll("[^a-zA-Z0-9]", "").toUpperCase()
                    : null;

            // 1) Frecuencia + RDS, 2) solo frecuencia, 3) frecuencia corta
            java.util.List<String> bases = new java.util.ArrayList<>();
            if (sanitizedName != null && !sanitizedName.isEmpty()) bases.add(freqKhz + "_" + sanitizedName);
            bases.add(String.valueOf(freqKhz));
            bases.add(String.valueOf(freqKhz / 10));
            for (String base : bases) {
                for (java.io.File dir : dirs) {
                    for (String ext : exts) {
                        java.io.File f = new java.io.File(dir, base + ext);
                        if (f.isFile()) return f;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private java.io.File getPreferredRadioLogosDir() {
        java.io.File legacy = new java.io.File("/sdcard/RadioLogos/");
        try {
            if ((legacy.exists() || legacy.mkdirs()) && legacy.canRead()) return legacy;
        } catch (Exception ignored) {}
        java.io.File external = getExternalFilesDir(null);
        java.io.File base = (external != null) ? external : getFilesDir();
        java.io.File appDir = new java.io.File(base, "RadioLogos");
        try { appDir.mkdirs(); } catch (Exception ignored) {}
        return appDir;
    }

    @Nullable
    private static Bitmap decodeBitmapMaxEdge(@NonNull String path, int maxEdgePx) {
        if (maxEdgePx <= 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            int w = o.outWidth;
            int h = o.outHeight;
            if (w <= 0 || h <= 0) return null;

            int inSampleSize = 1;
            int max = Math.max(w, h);
            while ((max / inSampleSize) > maxEdgePx) {
                inSampleSize *= 2;
            }

            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inJustDecodeBounds = false;
            o2.inSampleSize = Math.max(inSampleSize, 1);
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(path, o2);
        } catch (Exception ignored) {
            return null;
        }
    }

    private String formatFrequency(int freqKhz) {
        // FM típico: 87500 -> 87.5; AM (< 2000 kHz): 720 -> "720", not "0.7"
        if (freqKhz <= 0) return "---";
        if (freqKhz < 2000) return String.valueOf(freqKhz);
        return String.format(java.util.Locale.US, "%.1f", freqKhz / 1000.0);
    }

    private int parseFreqFromMediaId(String mediaId) {
        if (mediaId == null) return -1;
        // preset:<band>:<slot>:<freqKhz>
        if (mediaId.startsWith(PRESET_PREFIX)) {
            String[] parts = mediaId.substring(PRESET_PREFIX.length()).split(":");
            if (parts.length >= 3) {
                try { return Integer.parseInt(parts[2]); } catch (NumberFormatException ignored) {}
            }
        }
        // recent:<freqKhz>
        if (mediaId.startsWith(RECENT_PREFIX)) {
            try { return Integer.parseInt(mediaId.substring(RECENT_PREFIX.length())); }
            catch (NumberFormatException ignored) {}
        }
        // suggest:<freqKhz>
        if (mediaId.startsWith(SUGGEST_PREFIX)) {
            try { return Integer.parseInt(mediaId.substring(SUGGEST_PREFIX.length())); }
            catch (NumberFormatException ignored) {}
        }
        return -1;
    }

    private void persistRtForCurrentFreq(String rt) {
        try {
            if (mStationNamePrefs == null) return;
            int f = getLiveFreqKhzOrDefault(-1);
            if (f <= 0) return;
            if (rt == null) return;
            String cleaned = rt.trim();
            if (cleaned.isEmpty()) return;
            mStationNamePrefs.edit().putString("RT_" + f, cleaned).apply();
        } catch (Exception ignored) {}
    }

    private void persistPtyForCurrentFreq(String pty) {
        try {
            if (mStationNamePrefs == null) return;
            int f = getLiveFreqKhzOrDefault(-1);
            if (f <= 0) return;
            if (pty == null) return;
            String cleaned = pty.trim();
            if (cleaned.isEmpty()) return;
            mStationNamePrefs.edit().putString("PTY_" + f, cleaned).apply();
        } catch (Exception ignored) {}
    }

    private void persistPiForCurrentFreq(String pi) {
        try {
            if (mStationNamePrefs == null) return;
            int f = getLiveFreqKhzOrDefault(-1);
            if (f <= 0) return;
            if (pi == null) return;
            String cleaned = pi.trim();
            if (cleaned.isEmpty()) return;
            mStationNamePrefs.edit().putString("PI_" + f, cleaned).apply();
        } catch (Exception ignored) {}
    }

    private int getLiveFreqKhzOrDefault(int defaultValue) {
        try {
            if (mSessionController != null) {
                RadioSessionState s = mSessionController.getCurrentState();
                if (s != null && s.freqKhz > 0) return s.freqKhz;
            }
        } catch (Exception ignored) {}
        try {
            if (mEngine != null) {
                int f = mEngine.getCurrentFreq();
                if (f > 0) return f;
            }
        } catch (Exception ignored) {}
        return defaultValue;
    }

    private void saveRecentFrequency(int freqKhz) {
        try {
            if (mPresetPrefs == null) return;
            if (freqKhz <= 0) return;

            // Guardamos como CSV "freq1,freq2,...", más reciente primero
            String csv = mPresetPrefs.getString("recent_freqs", "");
            java.util.ArrayList<Integer> list = new java.util.ArrayList<>();
            if (csv != null && !csv.trim().isEmpty()) {
                String[] parts = csv.split(",");
                for (String p : parts) {
                    try {
                        int f = Integer.parseInt(p.trim());
                        if (f > 0 && f != freqKhz) list.add(f);
                    } catch (Exception ignored) {}
                }
            }
            list.add(0, freqKhz);
            while (list.size() > 12) list.remove(list.size() - 1);

            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append(list.get(i));
            }
            mPresetPrefs.edit().putString("recent_freqs", sb.toString()).apply();
        } catch (Exception ignored) {}
    }

    /**
     * Navegación de presets consistente con MainActivity/PresetManager para mandos del volante
     * cuando la app está en segundo plano.
     *
     * @param direction +1 siguiente, -1 anterior.
     * @return true si se pudo sintonizar un preset válido.
     */
    private boolean playSequentialPreset(int direction) {
        try {
            if (mEngine == null || mPresetPrefs == null) return false;
            final int currentBand = getCurrentBandOrDefault(0);
            final int currentFreq = getLiveFreqKhzOrDefault(0);
            final int target = resolveSequentialPreset(currentBand, currentFreq, direction);
            if (target <= 0) return false;
            mEngine.tune(target);
            updateMetadataFromPrefs(target);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "playSequentialPreset() falló", e);
            return false;
        }
    }

    private int getCurrentBandOrDefault(int defaultBand) {
        try {
            if (mSessionController != null) {
                RadioSessionState s = mSessionController.getCurrentState();
                if (s != null && s.band >= 0) return s.band;
            }
        } catch (Exception ignored) {}
        try {
            if (mEngine != null) {
                int b = mEngine.getCurrentBand();
                if (b >= 0) return b;
            }
        } catch (Exception ignored) {}
        return defaultBand;
    }

    private int resolveSequentialPreset(int band, int currentFreq, int direction) {
        if (mPresetPrefs == null || direction == 0) return -1;
        final int count = AppConstants.PRESETS_COUNT;
        if (count <= 0) return -1;

        final int[] presets = new int[count];
        for (int i = 0; i < count; i++) {
            String key = "P" + (i + 1) + "_B" + band;
            presets[i] = mPresetPrefs.getInt(key, 0);
        }

        final int tolerance = 50; // 0.05 MHz
        int currentIndex = -1;
        for (int i = 0; i < count; i++) {
            if (presets[i] > 0 && Math.abs(presets[i] - currentFreq) <= tolerance) {
                currentIndex = i;
                break;
            }
        }

        if (direction > 0) {
            if (currentIndex == -1) {
                for (int s = 0; s < count; s++) {
                    if (presets[s] > 0) return presets[s];
                }
                return -1;
            }
            for (int step = 1; step < count; step++) {
                int nextIdx = (currentIndex + step) % count;
                if (presets[nextIdx] > 0) return presets[nextIdx];
            }
        } else {
            if (currentIndex == -1) {
                for (int s = count - 1; s >= 0; s--) {
                    if (presets[s] > 0) return presets[s];
                }
                return -1;
            }
            for (int step = 1; step < count; step++) {
                int prevIdx = (currentIndex - step + count) % count;
                if (presets[prevIdx] > 0) return presets[prevIdx];
            }
        }
        return -1;
    }

    private void updateNotification() {
        // Preferimos la misma fuente que usa foreground/ensureNotificationVisible:
        // RadioSessionState (si existe) -> metadata de MediaSession.
        String title = getSafeTitle();
        String artist = getSafeArtist();
        Bitmap logo = getSafeLogo();

        // V2.6: Master Guard for System IPC
        // Logo: compare the published logo's path+mtime, not the pixels (sameAs() walked every pixel,
        // and the controller hands back a fresh copy of the bitmap each time anyway).
        String logoKey = logo == null ? null : mMetadataLogoKey;
        if (title != null && title.equals(mLastNotifiedTitle) &&
            artist != null && artist.equals(mLastNotifiedArtist) &&
            (logoKey == null ? mLastNotifiedLogoKey == null : logoKey.equals(mLastNotifiedLogoKey))) {
            return;
        }

        mLastNotifiedTitle = title;
        mLastNotifiedArtist = artist;
        mLastNotifiedLogoKey = logoKey;

        if (!mayPostNotifications()) {
            return;
        }
        mNotificationManager.notify(NOTIFICATION_ID, buildNotification(title, artist, logo));
    }

    private String getSafeTitle() {
        try {
            if (mSessionController != null) {
                RadioSessionState s = mSessionController.getCurrentState();
                if (s != null && s.rdsName != null && !s.rdsName.trim().isEmpty()) {
                    return s.rdsName.trim();
                }
                if (s != null && s.freqKhz > 0) {
                    // Fallback simple a frecuencia formateada si no hay nombre (AM: "720 kHz")
                    return s.freqKhz < 2000 ? s.freqKhz + " kHz" : formatFrequency(s.freqKhz);
                }
            }
        } catch (Exception ignored) {}
        MediaMetadataCompat metadata = mMediaSession.getController().getMetadata();
        if (metadata == null) return "OpenRadioFM";
        String t = metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE);
        return (t == null || t.isEmpty()) ? "OpenRadioFM" : t;
    }

    private String getSafeArtist() {
        try {
            if (mSessionController != null) {
                RadioSessionState s = mSessionController.getCurrentState();
                if (s != null && s.rdsText != null && !s.rdsText.trim().isEmpty()) {
                    // Mostramos RT como subtítulo (más útil que un "Radio FM" fijo)
                    return s.rdsText.trim();
                }
                if (s != null && s.pty != null && !s.pty.trim().isEmpty()) {
                    return s.pty.trim();
                }
            }
        } catch (Exception ignored) {}
        MediaMetadataCompat metadata = mMediaSession.getController().getMetadata();
        if (metadata == null) return "Radio FM";
        String a = metadata.getString(MediaMetadataCompat.METADATA_KEY_ARTIST);
        return (a == null || a.isEmpty()) ? "Radio FM" : a;
    }

    private Bitmap getSafeLogo() {
        MediaMetadataCompat metadata = mMediaSession.getController().getMetadata();
        if (metadata == null) return null;
        return metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "OpenRadioFM Playback",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Radio playback controls");
            mNotificationManager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String title, String subtitle, Bitmap logo) {
        try {
            PendingIntent contentIntent = PendingIntent.getActivity(this, 0,
                    new Intent(this, com.example.openradiofm.ui.main.MainActivity.class),
                    PendingIntent.FLAG_IMMUTABLE);

            NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(subtitle)
                    .setLargeIcon(logo)
                    .setContentIntent(contentIntent)
                    .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                    .setOnlyAlertOnce(true)
                    .setOngoing(mIsPlaying)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setStyle(new MediaStyle()
                            .setMediaSession(mMediaSession.getSessionToken())
                            .setShowActionsInCompactView(0, 1, 2)); // Corregido: Prev (0), Play/Pause (1), Next (2)

            // Acción 0: Anterior
            builder.addAction(new NotificationCompat.Action(R.drawable.radio_seekdown_n, "Anterior",
                    MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS)));
            
            // Acción 1: Play/Pause (con validación de nulo)
            PlaybackStateCompat state = mMediaSession.getController().getPlaybackState();
            boolean isPlaying = (state != null && state.getState() == PlaybackStateCompat.STATE_PLAYING);
            
            if (isPlaying) {
                builder.addAction(new NotificationCompat.Action(R.drawable.radio_mute_n, "Pausar",
                        MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_PAUSE)));
            } else {
                builder.addAction(new NotificationCompat.Action(R.drawable.radio_mute_p, "Reproducir",
                        MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_PLAY)));
            }

            // Acción 2: Siguiente
            builder.addAction(new NotificationCompat.Action(R.drawable.radio_seekup_n, "Siguiente",
                    MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_SKIP_TO_NEXT)));

            return builder.build();
        } catch (Exception e) {
            Log.e(TAG, "Error building notification", e);
            // Fallback básico para evitar que el servicio muera
            return new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .build();
        }
    }

    @Nullable
    @Override
    public BrowserRoot onGetRoot(@NonNull String clientPackageName, int clientUid, @Nullable Bundle rootHints) {
        // OEM hardening: permitimos Android Auto y sistema. Evitamos exponer el catálogo
        // a apps arbitrarias (reduce abuso de intents/escucha de presets).
        if (!isTrustedMediaClient(clientPackageName)) {
            Log.w(TAG, "Cliente MediaBrowser no confiable rechazado: " + clientPackageName);
            return null;
        }
        Bundle extras = new Bundle();
        extras.putBoolean(BrowserRoot.EXTRA_OFFLINE, true);
        extras.putBoolean(BrowserRoot.EXTRA_RECENT, true);
        extras.putBoolean(BrowserRoot.EXTRA_SUGGESTED, true);
        return new BrowserRoot(MEDIA_ROOT_ID, extras);
    }

    private boolean isTrustedMediaClient(String pkg) {
        if (pkg == null) return false;
        // Android Auto y componentes del sistema suelen estar en estas familias.
        if (pkg.startsWith("com.google.android.projection")) return true; // Android Auto (projection)
        if (pkg.contains("android.auto") || pkg.contains("projection.gearhead")) return true; // variantes
        if (pkg.startsWith("com.google.android.gms")) return true; // Servicios Google (Auto)
        if (pkg.startsWith("com.google.android.")) return true; // otros componentes de Auto/Car en OEMs
        if (pkg.startsWith("com.android.")) return true; // sistema / launcher coche (p. ej. autohome)
        if (pkg.startsWith("android")) return true;

        // K706 / Topway / QuickFish: stack SYU y broadcasts QF no usan prefijo com.android.*
        if (pkg.startsWith("com.syu.")) return true;
        if (pkg.startsWith("com.qf.")) return true;
        
        // V21.1: Incluir Zlink (cliente común en hardware OEM para Android Auto por cable/inalámbrico)
        if (pkg.equals("com.zjinnova.zlink")) return true;
        if (pkg.contains("zlink")) return true;
        if (pkg.contains("carlink") || pkg.contains("tlink") || pkg.contains("easyconn")) return true;

        // Agama Launcher / widgets: necesita acceder a MediaBrowser/MediaSession para mostrar
        // texto y controles. No siempre es app de sistema, así que lo permitimos explícitamente.
        // Ejemplos habituales: com.agama.carlauncher, com.agama.* (varía por versión/skin).
        if (pkg.contains("agama")) return true;
        
        // Permitir también la propia app
        if (pkg.equals(getPackageName())) return true;

        // Resto de launchers / IVI preinstalados (paquetes de sistema)
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(pkg, 0);
            int f = ai.flags;
            if ((f & ApplicationInfo.FLAG_SYSTEM) != 0) return true;
            if ((f & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) return true;
        } catch (PackageManager.NameNotFoundException ignored) {}
        return false;
    }

    @Nullable
    private static KeyEvent extractMediaKeyEvent(@Nullable Intent intent) {
        if (intent == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent.class);
        }
        return intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
    }

    private boolean dispatchMediaKeyFromOemKeyEvent(KeyEvent ke) {
        switch (ke.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                handleSteeringSkip(+1);
                return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                handleSteeringSkip(-1);
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                handlePlay();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                handlePause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                if (mIsPlaying) {
                    handlePause();
                } else {
                    handlePlay();
                }
                return true;
            default:
                return false;
        }
    }

    @Override
    public void onLoadChildren(@NonNull String parentId, @NonNull Result<List<MediaBrowserCompat.MediaItem>> result) {
        if (MEDIA_ROOT_ID.equals(parentId)) {
            List<MediaBrowserCompat.MediaItem> items = new ArrayList<>();
            items.add(makeBrowsable(FAVORITES_ID, "Favorites", "My stations"));
            items.add(makeBrowsable(RECENTS_ID, "Recent", "Last stations"));
            items.add(makeBrowsable(SUGGESTED_ID, "Suggested", "Recommended"));
            // Bandas como raíz (OEM-like)
            items.add(makeBrowsable("band:0", "FM1", "Presets"));
            items.add(makeBrowsable("band:1", "FM2", "Presets"));
            items.add(makeBrowsable("band:2", "FM3", "Presets"));
            items.add(makeBrowsable("band:3", "AM1", "Presets"));
            items.add(makeBrowsable("band:4", "AM2", "Presets"));
            result.sendResult(items);
        } else if (RECENTS_ID.equals(parentId)) {
            result.sendResult(loadRecents());
        } else if (SUGGESTED_ID.equals(parentId)) {
            result.sendResult(loadSuggested());
        } else if (FAVORITES_ID.equals(parentId) || "Favorites".equals(parentId)) {
            result.sendResult(loadAllFavorites());
        } else if (parentId.startsWith(BAND_PREFIX)) {
            int band = parseBand(parentId);
            result.sendResult(loadPresetsForBand(band));
        } else {
            result.sendResult(new ArrayList<>());
        }
    }

    private List<MediaBrowserCompat.MediaItem> loadAllFavorites() {
        List<MediaBrowserCompat.MediaItem> items = new ArrayList<>();
        if (mPresetPrefs == null) return items;

        // Recorrer todas las bandas y slots para buscar frecuencias guardadas
        // BAND_FM1 a BAND_AM2 (0 a 4), AppConstants.PRESETS_COUNT (18) slots por banda
        for (int b = 0; b < 5; b++) {
            for (int s = 0; s < AppConstants.PRESETS_COUNT; s++) {
                String key = "P" + (s + 1) + "_B" + b;
                int f = mPresetPrefs.getInt(key, 0);
                if (f > 0) {
                    String name = getStoredName(f);
                    String vId = PRESET_PREFIX + b + ":" + s + ":" + f;
                    
                    // Solo añadir si no hemos añadido esta frecuencia exacta ya para evitar duplicados en la lista global de favoritos
                    boolean exists = false;
                    for (MediaBrowserCompat.MediaItem item : items) {
                        if (item.getDescription().getMediaId() != null && item.getDescription().getMediaId().endsWith(":" + f)) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) {
                        Bundle extras = new Bundle();
                        extras.putInt("freqKhz", f);
                        extras.putInt("band", b);
                        items.add(new MediaBrowserCompat.MediaItem(
                                new MediaDescriptionCompat.Builder()
                                        .setMediaId(vId)
                                        .setTitle(name != null && !name.isEmpty() ? name
                                                : f < 2000 ? f + " kHz" // AM: 720 kHz, not 0.7 MHz
                                                : String.format(Locale.US, "%.1f MHz", f / 1000.0f))
                                        .setSubtitle("Favorite")
                                        .setExtras(extras)
                                        .build(),
                                MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
                        ));
                    }
                }
            }
        }
        return items;
    }

    private List<MediaBrowserCompat.MediaItem> loadRecents() {
        List<MediaBrowserCompat.MediaItem> items = new ArrayList<>();
        if (mPresetPrefs == null) return items;
        String csv = mPresetPrefs.getString("recent_freqs", "");
        if (csv == null || csv.trim().isEmpty()) return items;

        String[] parts = csv.split(",");
        for (String p : parts) {
            try {
                int f = Integer.parseInt(p.trim());
                if (f <= 0) continue;
                String name = getStoredName(f);
                String title = (name != null && !name.isEmpty() && !name.matches("\\d+")) ? name : formatFrequency(f);
                items.add(new MediaBrowserCompat.MediaItem(
                        new MediaDescriptionCompat.Builder()
                                .setMediaId(RECENT_PREFIX + f)
                                .setTitle(title)
                                .setSubtitle("Recent")
                                .build(),
                        MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
                ));
            } catch (Exception ignored) {}
        }
        return items;
    }

    private List<MediaBrowserCompat.MediaItem> loadSuggested() {
        // Estrategia simple OEM-like:
        // - Si hay recents, sugerimos los 3 primeros.
        // - Si no, sugerimos presets FM1.
        List<MediaBrowserCompat.MediaItem> items = new ArrayList<>();
        List<MediaBrowserCompat.MediaItem> rec = loadRecents();
        for (int i = 0; i < rec.size() && i < 3; i++) {
            MediaDescriptionCompat d = rec.get(i).getDescription();
            String id = d != null ? d.getMediaId() : null;
            int f = parseFreqFromMediaId(id);
            if (f > 0) {
                items.add(new MediaBrowserCompat.MediaItem(
                        new MediaDescriptionCompat.Builder()
                                .setMediaId(SUGGEST_PREFIX + f)
                                .setTitle(d.getTitle())
                                .setSubtitle("Suggested")
                                .build(),
                        MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
                ));
            }
        }

        if (!items.isEmpty()) return items;

        // Fallback: FM1 (band 0)
        List<MediaBrowserCompat.MediaItem> fm1 = loadPresetsForBand(0);
        for (int i = 0; i < fm1.size() && i < 6; i++) {
            MediaDescriptionCompat d = fm1.get(i).getDescription();
            String id = d != null ? d.getMediaId() : null;
            int f = parseFreqFromMediaId(id);
            if (f > 0) {
                items.add(new MediaBrowserCompat.MediaItem(
                        new MediaDescriptionCompat.Builder()
                                .setMediaId(SUGGEST_PREFIX + f)
                                .setTitle(d.getTitle())
                                .setSubtitle("Suggested")
                                .build(),
                        MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
                ));
            }
        }
        return items;
    }

    private int parseBand(String parentId) {
        try {
            String idx = parentId.substring(BAND_PREFIX.length());
            return Integer.parseInt(idx);
        } catch (Exception ignored) {
            return 0;
        }
    }

    private MediaBrowserCompat.MediaItem makeBrowsable(String mediaId, String title, String subtitle) {
        return new MediaBrowserCompat.MediaItem(
                new MediaDescriptionCompat.Builder()
                        .setMediaId(mediaId)
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .build(),
                MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
        );
    }

    private List<MediaBrowserCompat.MediaItem> loadPresetsForBand(int band) {
        List<MediaBrowserCompat.MediaItem> items = new ArrayList<>();
        if (mPresetPrefs == null) return items;

        final int presetsCount = AppConstants.PRESETS_COUNT;
        for (int slot = 0; slot < presetsCount; slot++) {
            String key = "P" + (slot + 1) + "_B" + band;
            int freq = mPresetPrefs.getInt(key, 0);
            if (freq <= 0) continue;

            String displayName = getStoredName(freq);
            String title = (displayName != null && !displayName.isEmpty() && !displayName.matches("\\d+"))
                    ? displayName
                    : formatFrequency(freq);

            String mediaId = PRESET_PREFIX + band + ":" + slot + ":" + freq;

            Bundle extras = new Bundle();
            extras.putInt("freqKhz", freq);
            extras.putInt("band", band);
            extras.putInt("slot", slot);

            items.add(new MediaBrowserCompat.MediaItem(
                    new MediaDescriptionCompat.Builder()
                            .setMediaId(mediaId)
                            .setTitle(title)
                            .setSubtitle("Preset P" + (slot + 1))
                            .setExtras(extras)
                            .build(),
                    MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
            ));
        }
        return items;
    }

    /**
     * Personal build: the station's name for CarLink: the driver's own name for it, else the bundled
     * table's once the station confirmed it ("Jack FM"), else the RDS name unless the station puts song
     * words there (then none: CarLink shows the frequency).
     */
    private String stationNameForCarLink(int freqKhz, @Nullable String rdsName) {
        String custom = mStationNamePrefs == null ? null : mStationNamePrefs.getString("CUSTOM_" + freqKhz, null);
        if (custom != null && !custom.trim().isEmpty()) return custom.trim();
        return com.example.openradiofm.ui.main.OnlineLogos.stationName(this, freqKhz, rdsName);
    }

    private String getStoredName(int freqKhz) {
        if (mStationNamePrefs == null) return "";
        String custom = mStationNamePrefs.getString("CUSTOM_" + freqKhz, null);
        if (custom != null && !custom.isEmpty()) return custom;
        String rds = mStationNamePrefs.getString("RDS_" + freqKhz, null);
        if (rds != null && !rds.isEmpty()) return rds;
        return "";
    }

    private boolean isK706EngineActive() {
        try {
            return mEngine != null && "K706".equals(mEngine.getEngineName());
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Personal build (MT8163): the stereo's own radio service plays the FM, so this app never "plays"
     * in Android's eyes; left in the background it was stopped after a minute ("app idle") and then
     * killed, and CarLink's bar and the notification lost the station and song. While FM is on (not
     * paused by the user) the service stays in the foreground.
     */
    private boolean keepForegroundForMt8163Fm() {
        try {
            return !mUserPaused && mEngine != null && "MT8163".equals(mEngine.getEngineName());
        } catch (Exception e) {
            return false;
        }
    }

    /** {@code stopForeground(false)}, except while MT8163 FM is on (see {@link #keepForegroundForMt8163Fm}). */
    private void leaveForegroundUnlessMt8163Fm() {
        if (keepForegroundForMt8163Fm()) {
            try {
                startForeground(NOTIFICATION_ID, buildNotification(getSafeTitle(), getSafeArtist(), getSafeLogo()));
            } catch (Exception ignored) {}
            return;
        }
        mMt8163InForeground = false;
        stopForeground(false);
    }

    private boolean isQs6EngineActive() {
        try {
            if (mEngine != null) {
                String n = mEngine.getEngineName();
                if (n != null && n.toUpperCase(Locale.US).contains("QS6")) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private boolean shouldApplyQs6KeyBridge() {
        try {
            if (mRadioServiceController != null && mRadioServiceController.isQs6Mode()) {
                return true;
            }
        } catch (Throwable ignored) {}
        return isQs6EngineActive();
    }

    private void ensureQs6NwdKeyBridgeRegistered() {
        if (mQs6NwdKeyReceiverRegistered) return;
        if (!shouldApplyQs6KeyBridge()) return;
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction("com.nwd.action.ACTION_KEY_VALUE");
            filter.addAction("com.nwd.action.ACTION_TEST_KEY");
            // Sent by the NWD system apps: must stay exported.
            ContextCompat.registerReceiver(this, mQs6NwdKeyReceiver, filter, ContextCompat.RECEIVER_EXPORTED);
            mQs6NwdKeyReceiverRegistered = true;
            Log.i(TAG, "QS6 NWD Key Bridge registrado en RadioMediaService");
        } catch (Exception e) {
            Log.w(TAG, "No se pudo registrar QS6 NWD Key Bridge", e);
        }
    }

    private void unregisterQs6NwdKeyBridgeIfNeeded() {
        if (!mQs6NwdKeyReceiverRegistered) return;
        try {
            unregisterReceiver(mQs6NwdKeyReceiver);
            Log.i(TAG, "QS6 NWD Key Bridge desregistrado");
        } catch (Exception e) {
            Log.w(TAG, "Error desregistrando QS6 NWD Key Bridge", e);
        } finally {
            mQs6NwdKeyReceiverRegistered = false;
        }
    }

    /** util_service: aceptar callbacks aunque el motor aún no esté cacheado en el servicio. */
    private boolean shouldApplyK706UtilServiceKeyBridge() {
        try {
            if (mRadioServiceController != null && mRadioServiceController.isK706Mode()) {
                return true;
            }
        } catch (Throwable ignored) {}
        return isK706EngineActive();
    }

    /**
     * K706/QF: registra listener en util_service para recibir KeyEvents OEM (volante/widget launcher)
     * sin depender de Accessibility ni de ACTION_MEDIA_BUTTON.
     *
     * Basado en el API OEM `android.qf.util.UtilEventManager.RPC_KeyEventChangedListener(UtilEventListener)`.
     */
    private void ensureK706UtilEventKeyBridgeRegistered() {
        if (mQfUtilKeyBridgeRegistered) return;
        if (!isK706EngineActive()) return;

        // 1) Comprobar existencia del binder (si no existe, no insistimos)
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            java.lang.reflect.Method getService = sm.getMethod("getService", String.class);
            Object b1 = getService.invoke(null, "util_service");
            Object b2 = getService.invoke(null, "UTIL_EVENT_SERVICE");
            if (b1 == null && b2 == null) {
                Log.w(TAG, "K706 util_service no disponible (ServiceManager.getService==null)");
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "No se pudo comprobar binder de util_service", t);
        }

        try {
            // 2) Obtener el manager del system service
            Object mgr = getSystemService("util_service");
            if (mgr == null) mgr = getSystemService("UTIL_EVENT_SERVICE");
            if (mgr == null) {
                Log.w(TAG, "getSystemService(util_service) devolvió null");
                return;
            }
            mQfUtilEventManager = mgr;

            // 3) Crear proxy de android.qf.util.UtilEventListener
            Class<?> listenerItf = Class.forName("android.qf.util.UtilEventListener");
            Class<?> qfKeyInfoCls = Class.forName("android.qf.util.QFKeyEventInfo");
            java.lang.reflect.Method getKeyEventInfo = qfKeyInfoCls.getMethod("getKeyEventInfo");

            mQfUtilEventListenerProxy = java.lang.reflect.Proxy.newProxyInstance(
                    listenerItf.getClassLoader(),
                    new Class<?>[]{listenerItf},
                    (proxy, method, args) -> {
                        if (method == null) return null;
                        final String m = method.getName();

                        // Necesario: UtilEventManager usa el listener como clave de HashMap.
                        // Si hashCode() devuelve null, crashea con NPE al hacer unbox.
                        if ("hashCode".equals(m) && (args == null || args.length == 0)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(m) && args != null && args.length == 1) {
                            return proxy == args[0];
                        }
                        if ("toString".equals(m) && (args == null || args.length == 0)) {
                            return "OpenRadioFM-UtilEventListenerProxy@" + Integer.toHexString(System.identityHashCode(proxy));
                        }

                        try {
                            if (!shouldApplyK706UtilServiceKeyBridge()) return null;

                            // ROM/OEM variance: stubs AIDL a veces usan OnKeyEvent (O mayúscula) — no filtrar por "on...".
                            // Extraemos KeyEvent de cualquier arg compatible, o (keyCode, action) como Integer.
                            if (args == null || args.length == 0) return null;

                            android.view.KeyEvent keyEvent = null;
                            for (Object a : args) {
                                if (a == null) continue;
                                if (a instanceof android.view.KeyEvent) {
                                    keyEvent = (android.view.KeyEvent) a;
                                    break;
                                }
                                try {
                                    java.lang.reflect.Method mGet = a.getClass().getMethod("getKeyEventInfo");
                                    Object ke = mGet.invoke(a);
                                    if (ke instanceof android.view.KeyEvent) {
                                        keyEvent = (android.view.KeyEvent) ke;
                                        break;
                                    }
                                } catch (Throwable ignored) {
                                    // fallback: probamos contra la clase esperada, por compatibilidad.
                                    try {
                                        if (qfKeyInfoCls.isInstance(a)) {
                                            Object ke = getKeyEventInfo.invoke(a);
                                            if (ke instanceof android.view.KeyEvent) {
                                                keyEvent = (android.view.KeyEvent) ke;
                                                break;
                                            }
                                        }
                                    } catch (Throwable ignored2) {}
                                }
                            }
                            if (keyEvent == null && args.length >= 2
                                    && args[0] instanceof Integer && args[1] instanceof Integer) {
                                int kc = (Integer) args[0];
                                int act = (Integer) args[1];
                                if (act == android.view.KeyEvent.ACTION_DOWN) {
                                    keyEvent = new android.view.KeyEvent(act, kc);
                                }
                            }
                            if (keyEvent == null) return null;
                            if (keyEvent.getAction() != android.view.KeyEvent.ACTION_DOWN) return null;

                            int keyCode = keyEvent.getKeyCode();
                            // Si el usuario pausó, solo aceptamos comandos que puedan "revivir" la sesión.
                            // De lo contrario, tras PAUSE parecería que los mandos "mueren" (porque bloqueamos todo).
                            if (mUserPaused) {
                                final boolean isResumeKey =
                                        keyCode == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                                        keyCode == android.view.KeyEvent.KEYCODE_MEDIA_PLAY ||
                                        keyCode == android.view.KeyEvent.KEYCODE_MEDIA_PAUSE;
                                if (!isResumeKey) return null;
                            }
                            // Anti-stress: no procesar ráfagas idénticas (p.ej. NEXT mantenido).
                            final long now = android.os.SystemClock.uptimeMillis();
                            final long minGapMs = 180L;
                            if (keyCode == mQfLastUtilKeyCode && (now - mQfLastUtilKeyUptimeMs) < minGapMs) {
                                return null;
                            }
                            mQfLastUtilKeyCode = keyCode;
                            mQfLastUtilKeyUptimeMs = now;
                            switch (keyCode) {
                                case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: // 85
                                case android.view.KeyEvent.KEYCODE_MEDIA_PLAY:       // 126
                                case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE:      // 127
                                    handlePlayPause();
                                    break;
                                case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:       // 87
                                    handleSteeringSkip(+1);
                                    break;
                                case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:   // 88
                                    handleSteeringSkip(-1);
                                    break;
                                // 89/90: algunas ROMs usan REWIND/FF como SEEK prev/next.
                                case android.view.KeyEvent.KEYCODE_MEDIA_REWIND:     // 89
                                    handleWidgetSeek(-1);
                                    break;
                                case android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: // 90
                                    handleWidgetSeek(+1);
                                    break;
                            }
                        } catch (Throwable t) {
                            Log.w(TAG, "util_service onReceived falló", t);
                        }
                        return null;
                    }
            );

            // 4) Invocar RPC_KeyEventChangedListener(listener)
            java.lang.reflect.Method rpc = mgr.getClass().getMethod("RPC_KeyEventChangedListener", listenerItf);
            rpc.invoke(mgr, mQfUtilEventListenerProxy);
            mQfUtilKeyBridgeRegistered = true;
            Log.i(TAG, "K706 util_service key bridge registrado (UtilEventManager)");
        } catch (Throwable t) {
            mQfUtilKeyBridgeRegistered = false;
            mQfUtilEventManager = null;
            mQfUtilEventListenerProxy = null;
            Log.w(TAG, "No se pudo registrar util_service key bridge", t);
        }
    }

    private void unregisterK706UtilEventKeyBridgeIfNeeded() {
        try {
            if (!mQfUtilKeyBridgeRegistered || mQfUtilEventManager == null || mQfUtilEventListenerProxy == null) return;
            Class<?> listenerItf = Class.forName("android.qf.util.UtilEventListener");
            java.lang.reflect.Method rpcRemove = mQfUtilEventManager.getClass().getMethod("RPC_RemoveListener", listenerItf);
            rpcRemove.invoke(mQfUtilEventManager, mQfUtilEventListenerProxy);
            Log.i(TAG, "K706 util_service key bridge desregistrado");
        } catch (Throwable t) {
            Log.w(TAG, "No se pudo desregistrar util_service key bridge", t);
        } finally {
            mQfUtilKeyBridgeRegistered = false;
            mQfUtilEventManager = null;
            mQfUtilEventListenerProxy = null;
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        com.example.openradiofm.ui.main.DeepForensics.life("RadioMediaService", "app swiped away from recents");
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onTrimMemory(int level) {
        com.example.openradiofm.ui.main.DeepForensics.trimMemory("RadioMediaService", level);
        super.onTrimMemory(level);
    }

    @Override
    public void onLowMemory() {
        com.example.openradiofm.ui.main.DeepForensics.life("RadioMediaService", "Android says memory is LOW | " + com.example.openradiofm.ui.main.DeepForensics.memory());
        super.onLowMemory();
    }

    @Override
    public void onDestroy() {
        com.example.openradiofm.ui.main.DeepForensics.life("RadioMediaService", "destroyed");
        if (sInstance == this) sInstance = null;
        mMainHandler.removeCallbacksAndMessages(null); // pick tick, song clear, posted handoffs, etc.
        // MT8163: the engine is MainActivity's (shared, one HCN bind). Releasing it here muted FM and
        // tore the binding down under the Activity; just unhook our callback and leave it running.
        final boolean sharedMt8163 = mEngine instanceof com.example.openradiofm.data.source.MT8163Engine
                && mEngine == RadioServiceController.getSharedMt8163EngineForService();
        unregisterK706UtilEventKeyBridgeIfNeeded();
        unregisterQs6NwdKeyBridgeIfNeeded();
        abandonK706OemSteeringAudioFocus();
        abandonQs6ServiceAudioFocus();
        try {
            stopForeground(true);
            mMt8163InForeground = false;
        } catch (Exception ignored) {}

        try {
            if (mRadioServiceController != null) {
                if (!sharedMt8163) mRadioServiceController.release();
                mRadioServiceController = null;
            }
        } catch (Exception ignored) {}

        try {
            if (mPlaybackManager != null) {
                // Liberar referencia (no mata hardware por sí mismo)
                mPlaybackManager = null;
            }
        } catch (Exception ignored) {}

        try {
            if (mEngine != null) {
                if (sharedMt8163) {
                    com.example.openradiofm.data.source.MT8163Engine e =
                            (com.example.openradiofm.data.source.MT8163Engine) mEngine;
                    e.setCallback(com.example.openradiofm.data.source.CompositeRadioEngineCallback
                            .remove(e.getCallback(), mEngineCallback));
                } else {
                    mEngine.release();
                }
                mEngine = null;
            }
        } catch (Exception ignored) {}

        try {
            unregisterReceiver(mOemFocusReceiver);
        } catch (Exception ignored) {}

        try {
            if (mMediaSession != null) {
                mMediaSession.setActive(false);
                mMediaSession.release();
                mMediaSession = null;
            }
        } catch (Exception ignored) {}
        super.onDestroy();
    }
}
