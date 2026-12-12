package com.example.openradiofm.ui.main;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import com.example.openradiofm.R;
import com.example.openradiofm.service.RadioMediaService;
import com.example.openradiofm.util.AppIoExecutor;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.common.Metadata;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.extractor.metadata.icy.IcyInfo;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;

/**
 * V18.0: Gestor de Streaming Online migrado a ExoPlayer (Media3).
 * ExoPlayer maneja nativamente el AudioFocus de Android de forma mucho más robusta,
 * lo cual soluciona los conflictos de "robar" el audio en las radios chinas (MCU).
 */
public class OnlineStreamManager {
    private static final String TAG = "OnlineStreamManager";
    /**
     * Deja que {@link RadioMediaService} ejecute el handoff de MediaSession antes de
     * {@link ExoPlayer#release()} (sesión de audio 6xx del stream). Evita carrera con SourceService.
     */
    private static final int MT8163_EXO_RELEASE_AFTER_HANDOFF_MS = 120;

    private final Context mContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    /**
     * Bumped whenever a stream starts, stops or is torn down. Work that finishes later (a playlist
     * resolve on a background thread, the 2 s error retry) checks it and gives up if it is stale.
     */
    private final java.util.concurrent.atomic.AtomicInteger mStreamSeq = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Drops every pending timer of this manager (120 ms ExoPlayer release, 450 ms FM restore, 2 s
     * error retry, silence fallback, posted stops) and starts a new generation. The handler is ours
     * alone. Thread-safe. Returns the new generation.
     */
    private int cancelPendingAndBumpSeq() {
        mMainHandler.removeCallbacksAndMessages(null);
        mFallbackArmed = false;
        return mStreamSeq.incrementAndGet();
    }
    private final PlaybackManager mPlaybackManager;
    private ExoPlayer mExoPlayer;
    private String mCurrentStreamUrl;
    private boolean mIsLoading = false;
    private boolean mIsPlaying = false;
    private StreamListener mListener;

    public interface StreamListener {
        void onStreamStatusChanged(boolean isLoading, boolean isPlaying);
        void onStreamError(String message);

        /** Antes de iniciar un stream (p. ej. cancelar reconexión HCN diferida en MT8163). */
        default void onBeforeStreamStart() {}

        /** Tras parar streaming en MT8163: posponer bind a FMPlugService (evita force-stop OEM). */
        default void onStreamStoppedMt8163() {}

        /** Personal build: the song the stream says is playing ("Artist - Title"), from its metadata. */
        default void onStreamTitle(String title) {}

        /** Personal build: the stream went silent too long (no internet) and the radio went back to FM. */
        default void onStreamFellBack() {}

        /** Personal build: the stream address failed outright (gone / refused), so it can be looked up again. */
        default void onStreamUrlFailed(String url) {}
    }

    // ---------------------------------------------------------------- personal build: tethered internet
    /** Bluetooth tethering: hold up to 30 s of audio, start after 2.5 s, resume after 5 s refilled. */
    private static final int BUF_MIN_MS = 20_000, BUF_MAX_MS = 30_000, BUF_START_MS = 2_500, BUF_REBUFFER_MS = 5_000;
    /** Data saver: never pick a stream variant above 64 kbps when the station offers a leaner one. */
    private static final int MAX_AUDIO_BITRATE = 64_000;
    /** Back to FM after this long without sound once playing; the first start gets longer (tether wake-up). */
    private static final long SILENCE_FALLBACK_MS = 10_000L, FIRST_START_FALLBACK_MS = 20_000L;
    private final java.util.concurrent.atomic.AtomicLong mBytes = new java.util.concurrent.atomic.AtomicLong();
    private boolean mHadSound;
    private String mHintCodec = "";
    private int mHintKbps;
    private int mRetries;
    private boolean mFallbackArmed;
    private final Runnable mSilenceFallback = () -> {
        mFallbackArmed = false;
        if (!mIsLoading && mIsPlaying) return;
        if (mExoPlayer == null) return;
        Log.w(TAG, "No sound for too long (internet lost?): back to FM");
        stopStream();
        if (mListener != null) mListener.onStreamFellBack();
    };

    /** Bytes downloaded by the current stream (audio plus playlists). */
    public long getBytesUsed() {
        return mBytes.get();
    }

    /** What the lookup said the stream is (shown until the player knows better). */
    public void setStreamHint(String codec, int kbps) {
        mHintCodec = codec == null ? "" : codec;
        mHintKbps = kbps;
    }

    /** "AAC 64k" from the playing stream, else from the lookup. */
    public String getFormatLabel() {
        String codec = mHintCodec;
        int kbps = mHintKbps;
        try {
            if (mExoPlayer != null && mExoPlayer.getAudioFormat() != null) {
                androidx.media3.common.Format f = mExoPlayer.getAudioFormat();
                String mime = f.sampleMimeType == null ? "" : f.sampleMimeType;
                if (mime.contains("mp4a") || mime.contains("aac")) codec = codec.startsWith("AAC") ? codec : "AAC";
                else if (mime.contains("mpeg")) codec = "MP3";
                int br = f.bitrate > 0 ? f.bitrate : (f.averageBitrate > 0 ? f.averageBitrate : f.peakBitrate);
                if (br > 0) kbps = br / 1000;
            }
        } catch (Exception ignored) {}
        if (kbps > 0) return codec.isEmpty() ? kbps + "k" : codec + " " + kbps + "k";
        return codec;
    }

    private final TransferListener mByteCounter = new TransferListener() {
        @Override public void onTransferInitializing(DataSource source, DataSpec dataSpec, boolean isNetwork) {}
        @Override public void onTransferStart(DataSource source, DataSpec dataSpec, boolean isNetwork) {}
        @Override public void onBytesTransferred(DataSource source, DataSpec dataSpec, boolean isNetwork, int bytes) {
            if (isNetwork) mBytes.addAndGet(bytes);
        }
        @Override public void onTransferEnd(DataSource source, DataSpec dataSpec, boolean isNetwork) {}
    };

    private void armSilenceFallback(long ms) {
        mMainHandler.removeCallbacks(mSilenceFallback);
        mMainHandler.postDelayed(mSilenceFallback, ms);
        mFallbackArmed = true;
    }

    private void disarmSilenceFallback() {
        mMainHandler.removeCallbacks(mSilenceFallback);
        mFallbackArmed = false;
    }

    /** "Artist - Title" from ICY (Icecast) or ID3 (HLS) metadata, or null. */
    private static String titleFrom(Metadata md) {
        String artist = null, title = null;
        for (int i = 0; i < md.length(); i++) {
            Metadata.Entry e = md.get(i);
            if (e instanceof IcyInfo) {
                String t = ((IcyInfo) e).title;
                if (t != null && !t.trim().isEmpty()) return t.trim();
            } else if (e instanceof TextInformationFrame) {
                TextInformationFrame f = (TextInformationFrame) e;
                String v = f.values.isEmpty() ? null : f.values.get(0);
                if (v == null) continue;
                if ("TIT2".equals(f.id)) title = v.trim();
                else if ("TPE1".equals(f.id)) artist = v.trim();
            }
        }
        if (title == null || title.isEmpty()) return null;
        return artist == null || artist.isEmpty() ? title : artist + " - " + title;
    }

    public OnlineStreamManager(Context context, PlaybackManager playbackManager) {
        // Application context: this manager outlives an Activity recreation; don't pin the Activity.
        this.mContext = context.getApplicationContext();
        this.mPlaybackManager = playbackManager;
    }

    public void setListener(StreamListener listener) {
        this.mListener = listener;
    }

    public void startStream(String url) {
        if (url == null || url.isEmpty()) {
            if (mListener != null) mListener.onStreamError("URL de streaming no disponible");
            return;
        }

        // V18.6.5: Si la URL es una playlist M3U/PLS, resolver en segundo plano
        // antes de iniciar ExoPlayer. Los ficheros .m3u son simples listas de texto
        // con la URL real del stream, que ExoPlayer no sabe interpretar directamente.
        final int seq = cancelPendingAndBumpSeq();
        String lowerUrl = url.toLowerCase();
        if (lowerUrl.endsWith(".m3u") || lowerUrl.endsWith(".pls")) {
            Log.d(TAG, "Detectada playlist (" + url + "), resolviendo URL real...");
            mIsLoading = true;
            updateUI();
            AppIoExecutor.execute(() -> {
                if (seq != mStreamSeq.get()) return; // stopped or replaced before we even started
                String resolved = resolvePlaylistUrl(url);
                // Main-looper handler that is not mMainHandler: a later cancel must not be what
                // decides; the generation check does (a stop/new stream in the meantime wins).
                if (resolved != null && !resolved.isEmpty()) {
                    Log.d(TAG, "Playlist resuelta: " + resolved);
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                        if (seq != mStreamSeq.get()) {
                            Log.d(TAG, "Playlist resuelta pero el stream ya se canceló: no se reproduce");
                            return;
                        }
                        startStreamDirect(resolved);
                    });
                } else {
                    Log.e(TAG, "No se pudo resolver la playlist: " + url);
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                        if (seq != mStreamSeq.get()) return;
                        mIsLoading = false;
                        updateUI();
                        if (mListener != null) mListener.onStreamError("No se pudo leer la playlist M3U");
                    });
                }
            });
            return;
        }

        startStreamDirect(url);
    }

    /**
     * V18.6.5: Resuelve una playlist M3U/PLS descargando su contenido y extrayendo
     * la primera URL de stream válida. Debe llamarse desde un hilo de fondo.
     */
    private String resolvePlaylistUrl(String playlistUrl) {
        java.net.HttpURLConnection conn = null;
        try {
            java.net.URL u = new java.net.URL(playlistUrl);
            conn = (java.net.HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setInstanceFollowRedirects(true);
            // The reader is closed on every path (return, exception); the connection in finally.
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(conn.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    // M3U: líneas que empiezan por http son URLs de stream
                    if (line.startsWith("http://") || line.startsWith("https://")) {
                        return line;
                    }
                    // PLS: File1=http://...
                    if (line.startsWith("File") && line.contains("=")) {
                        String val = line.substring(line.indexOf("=") + 1).trim();
                        if (val.startsWith("http://") || val.startsWith("https://")) {
                            return val;
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error resolviendo playlist: " + playlistUrl, e);
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }
        return null;
    }

    /** Icecast's usual non-standard ports (8000-9999), read from the URL itself. */
    private static boolean isNonStandardIcecastPort(String url) {
        try {
            int port = new java.net.URL(url).getPort();
            return port >= 8000 && port < 10000;
        } catch (Exception e) {
            return false;
        }
    }

    private void startStreamDirect(String url) {
        // ExoPlayer debe crearse y usarse en el hilo principal; si no, Parcel/codec pueden fallar
        // ("Expecting binder but got null") en algunos firmwares.
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> startStreamDirect(url));
            return;
        }

        // V18.6.5: Normalización de URL para maximizar compatibilidad en radios chinas.
        // Muchos servidores Icecast en puertos no estándar (ej: 8222) tienen certificados SSL
        // que fallan en hardware antiguo o Android < 9. Forzamos HTTP si detectamos estos puertos.
        // A new stream supersedes everything pending from the last one (deferred release, FM restore,
        // retry, silence fallback). The old ExoPlayer is still released below by stopStreamInternal(false).
        cancelPendingAndBumpSeq();
        // The FM restore that would have cleared this was just cancelled; a new stream is no handoff.
        sMt8163FmHandoffInProgress = false;

        String normalizedUrl;
        if (url.startsWith("https://") && isNonStandardIcecastPort(url)) {
            Log.w(TAG, "Forzando HTTP para puerto Icecast no estándar: " + url);
            normalizedUrl = url.replace("https://", "http://");
        } else {
            normalizedUrl = url;
        }
        final String finalUrl = normalizedUrl;

        mCurrentStreamUrl = finalUrl;
        if (mListener != null) {
            mListener.onBeforeStreamStart();
        }
        // No notificar onStreamStoppedMt8163: es un reinicio de stream, no vuelta a FM.
        stopStreamInternal(false);

        mIsLoading = true;
        updateUI();

        // 1. Conmutar canal MCU a Android (El hardware de la radio debe saber que Android va a sonar)
        if (mPlaybackManager != null) {
            if (mPlaybackManager.getEngine() != null) {
                mPlaybackManager.getEngine().setOnlineStreamingActive(true); 
                mPlaybackManager.getEngine().switchToAndroidAudio(); // V18.6: K706 lo necesita para retornar el canal de audio
            }
        }

        // 2. Inicializar ExoPlayer (personal build: big buffer + quiet retries for Bluetooth tethering,
        // lean variants to save data, and a byte counter for the data line).
        mBytes.set(0);
        mHadSound = false;
        mRetries = 0;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent("OpenRadioFM")
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(15_000)
                .setTransferListener(mByteCounter);
        DefaultTrackSelector selector = new DefaultTrackSelector(mContext);
        selector.setParameters(selector.buildUponParameters().setMaxAudioBitrate(MAX_AUDIO_BITRATE));
        mExoPlayer = new ExoPlayer.Builder(mContext)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(http)
                        .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(30)))
                .setLoadControl(new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(BUF_MIN_MS, BUF_MAX_MS, BUF_START_MS, BUF_REBUFFER_MS)
                        .build())
                .setTrackSelector(selector)
                .build();
        armSilenceFallback(FIRST_START_FALLBACK_MS);
        
        // El parámetro 'false' indica que ExoPlayer NO manejará automáticamente el AudioFocus con el sistema.
        // Además, usamos atributos de "Navegación GPS" para engañar al coche. Si usamos USAGE_MEDIA,
        // el sistema MTK detecta que abrimos un hilo de audio musical y asesina el backend de la radio.
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
                .setUsage(C.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build();
        mExoPlayer.setAudioAttributes(audioAttributes, false);

        // Configurar Listener de eventos
        mExoPlayer.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                switch (playbackState) {
                    case Player.STATE_BUFFERING:
                        mIsLoading = true;
                        mIsPlaying = false;
                        // Ran out of audio mid-stream: give the internet a few seconds to come back.
                        // Armed once when the sound stops; quiet retries must not push it back.
                        if (mHadSound && !mFallbackArmed) {
                            Log.i(TAG, "Sound stopped (buffer empty): back to FM in " + SILENCE_FALLBACK_MS / 1000 + " s unless it recovers");
                            armSilenceFallback(SILENCE_FALLBACK_MS);
                        }
                        updateUI();
                        break;
                    case Player.STATE_READY:
                        disarmSilenceFallback();
                        mHadSound = true;
                        mRetries = 0;
                        mIsLoading = false;
                        if (mExoPlayer.getPlayWhenReady()) {
                            mIsPlaying = true;
                            Log.d(TAG, "ExoPlayer reproduciendo: " + finalUrl);
                        }
                        updateUI();
                        break;
                    case Player.STATE_ENDED:
                        stopStream();
                        break;
                    case Player.STATE_IDLE:
                        break;
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                String errorCodeName = error.getErrorCodeName();
                Log.e(TAG, "ExoPlayer Error (" + errorCodeName + "): " + error.getMessage(), error);
                
                // V18.6: Autorecuperación si la conexión a internet es lenta y nos caemos del "Live Window" HLS
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    Log.w(TAG, "BehindLiveWindowException - Intentando resincronizar streaming en vivo...");
                    if (mExoPlayer != null) {
                        mExoPlayer.seekToDefaultPosition();
                        mExoPlayer.prepare();
                    }
                    return;
                }

                // Personal build: a bad address (gone / refused / not audio) stops at once so it can be looked
                // up again; anything else (internet lost on the tether) is retried quietly while the silence
                // timer decides when to go back to FM.
                boolean badAddress = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                        || error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                        || error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                        || error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED;
                if (!badAddress && mExoPlayer != null && mRetries < 20) {
                    mRetries++;
                    mIsLoading = true;
                    mIsPlaying = false;
                    if (!mFallbackArmed) armSilenceFallback(SILENCE_FALLBACK_MS);
                    updateUI();
                    final int retrySeq = mStreamSeq.get();
                    mMainHandler.postDelayed(() -> {
                        if (mExoPlayer == null || retrySeq != mStreamSeq.get()) return;
                        try {
                            mExoPlayer.seekToDefaultPosition();
                            mExoPlayer.prepare();
                            mExoPlayer.play();
                        } catch (Exception ignored) {}
                    }, 2000L);
                    return;
                }
                if (badAddress && mListener != null) mListener.onStreamUrlFailed(finalUrl);
                if (mListener != null) {
                    mListener.onStreamError("Error (" + errorCodeName + "): " + error.getMessage());
                }
                stopStream();
            }

            @Override
            public void onMetadata(Metadata metadata) {
                String t = titleFrom(metadata);
                if (t != null) Log.i(TAG, "Stream title: " + t);
                if (t != null && mListener != null) mListener.onStreamTitle(t);
            }
        });

        try {
            MediaItem.Builder mediaItemBuilder = new MediaItem.Builder().setUri(finalUrl);
            
            // V18.4/V18.6.5: Forzar detección de tipo si la URL es ambigua
            String lowerUrl = finalUrl.toLowerCase();
            if (lowerUrl.contains("m3u8")) {
                mediaItemBuilder.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8);
            } else if (lowerUrl.contains(".aac") || lowerUrl.contains("type=aac")) {
                mediaItemBuilder.setMimeType(androidx.media3.common.MimeTypes.AUDIO_AAC);
            } else if (lowerUrl.endsWith("/stream") || lowerUrl.contains(".mp3") || lowerUrl.contains("icecast")) {
                // V18.6.5: Forzar MPEG para el caso específico del usuario (Elite Comunicación)
                mediaItemBuilder.setMimeType(androidx.media3.common.MimeTypes.AUDIO_MPEG);
            }
            
            mExoPlayer.setMediaItem(mediaItemBuilder.build());
            mExoPlayer.prepare();
            mExoPlayer.play(); // Arranca en cuanto esté listo
        } catch (Exception e) {
            mIsLoading = false;
            Log.e(TAG, "Error preparando ExoPlayer", e);
            if (mListener != null) mListener.onStreamError("Could not start the stream");
            stopStream();
        }
    }

    public void stopStream() {
        // A playlist still resolving must not start playing after this stop.
        mStreamSeq.incrementAndGet();
        // ExoPlayer debe crearse, pararse y liberarse en el mismo hilo (típicamente principal).
        // K706 (y otros): onFrequencyChanged llega desde el binder AIDL; stopStream() desde ahí
        // dejaba el player sin liberar bien y al abrir otro stream podían sonar dos a la vez.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mMainHandler.post(() -> stopStreamInternal(true));
            return;
        }
        stopStreamInternal(true);
    }

    /**
     * @param notifyMt8163DeferredHcn {@code false} cuando solo se limpia antes de un nuevo stream
     *                                (evita programar reconexión HCN + bind que rompe el arranque).
     */
    private void stopStreamInternal(boolean notifyMt8163DeferredHcn) {
        disarmSilenceFallback();
        mIsLoading = false;
        mIsPlaying = false;

        // V21.5 FIX: Bajar el flag streaming ANTES de cualquier otra operación.
        // Así, si PlaybackManager.setMute(false) llega a enforceAudioRecovery(),
        // ya verá streaming=false y podrá recuperar el canal FM correctamente.
        if (mPlaybackManager != null && mPlaybackManager.getEngine() != null) {
            mPlaybackManager.getEngine().setOnlineStreamingActive(false);
        }

        // MT8163: bajar la sesión de medios antes de reconectar HCN (reduce force-stop en SourceService).
        boolean mt8163 = mPlaybackManager != null && mPlaybackManager.getEngine() != null
                && "MT8163".equals(mPlaybackManager.getEngine().getEngineName());
        try {
            if (mt8163) {
                if (notifyMt8163DeferredHcn) sMt8163FmHandoffInProgress = true;
                // Running service: in-process (no FGS start while backgrounded behind CarLink).
                if (!RadioMediaService.deliverMt8163FmHandoff()) {
                    Intent handoff = new Intent(mContext, RadioMediaService.class);
                    handoff.setAction(RadioMediaService.ACTION_MT8163_FM_HANDOFF);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        mContext.startForegroundService(handoff);
                    } else {
                        mContext.startService(handoff);
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "MT8163 FM handoff (MediaSession)", e);
        }

        updateUI();

        // Solo aplazar release cuando volvemos a FM (notify=true). Si notify=false venimos de
        // startStreamDirect() al cambiar de URL: liberar ya; si no, el nuevo ExoPlayer coexiste
        // con el anterior y se mezclan dos streams.
        if (mt8163 && mExoPlayer != null && notifyMt8163DeferredHcn) {
            mMainHandler.postDelayed(
                    () -> finishStreamStopAfterExoRelease(notifyMt8163DeferredHcn),
                    MT8163_EXO_RELEASE_AFTER_HANDOFF_MS);
            Log.d(TAG, "MT8163: liberación ExoPlayer diferida " + MT8163_EXO_RELEASE_AFTER_HANDOFF_MS + "ms tras handoff");
            return;
        }

        finishStreamStopAfterExoRelease(notifyMt8163DeferredHcn);
    }

    private void finishStreamStopAfterExoRelease(boolean notifyMt8163DeferredHcn) {
        if (mExoPlayer != null) {
            try {
                mExoPlayer.stop();
                mExoPlayer.release(); // ExoPlayer libera automáticamente el AudioFocus al destruirse
            } catch (Exception e) {
                Log.e(TAG, "Error liberando ExoPlayer", e);
            }
            mExoPlayer = null;
        }

        // Recuperar FM solo cuando el usuario para el stream (notifyMt8163DeferredHcn == true).
        // Si es false, venimos de startStreamDirect(): limpiamos ExoPlayer y enseguida pedimos canal
        // Android + nuevo player; un postDelayed aquí ejecutaba switchToFmAudio() ~150ms después
        // y en K706 forzaba SetChannel(2) — síntoma: streaming "activo" pero audio sigue en FM.
        if (notifyMt8163DeferredHcn && mPlaybackManager != null) {
            long delayMs = 150L;
            try {
                if (mPlaybackManager.getEngine() != null
                        && "MT8163".equals(mPlaybackManager.getEngine().getEngineName())) {
                    delayMs = 450L;
                }
            } catch (Exception ignored) {}
            mMainHandler.postDelayed(() -> {
                if (mPlaybackManager != null) {
                    mPlaybackManager.setMute(false);
                    if (mPlaybackManager.getEngine() != null) {
                        mPlaybackManager.getEngine().switchToFmAudio();
                    }
                }
                try {
                    if (mPlaybackManager != null && mPlaybackManager.getEngine() != null
                            && "MT8163".equals(mPlaybackManager.getEngine().getEngineName())) {
                        if (!RadioMediaService.deliverMt8163FmHandoffComplete(false, false)) {
                            Intent done = new Intent(mContext, RadioMediaService.class);
                            done.setAction(RadioMediaService.ACTION_MT8163_FM_HANDOFF_COMPLETE);
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                mContext.startForegroundService(done);
                            } else {
                                mContext.startService(done);
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "MT8163 FM handoff complete (MediaSession)", e);
                }
                sMt8163FmHandoffInProgress = false;
            }, delayMs);
        }

        Log.d(TAG, "Streaming detenido por completo.");

        if (notifyMt8163DeferredHcn && mListener != null) {
            try {
                if (mPlaybackManager != null && mPlaybackManager.getEngine() != null
                        && "MT8163".equals(mPlaybackManager.getEngine().getEngineName())) {
                    mListener.onStreamStoppedMt8163();
                }
            } catch (Exception e) {
                Log.w(TAG, "onStreamStoppedMt8163", e);
            }
        }

        if (notifyMt8163DeferredHcn && mPlaybackManager != null && mPlaybackManager.getEngine() != null
                && "MT8163".equals(mPlaybackManager.getEngine().getEngineName())) {
            try {
                Toast.makeText(mContext.getApplicationContext(),
                        mContext.getString(R.string.mt8163_stream_stopped_restart_hint),
                        Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Log.w(TAG, "Toast MT8163 stream stopped", e);
            }
        }
    }

    private void updateUI() {
        if (mListener != null) {
            mListener.onStreamStatusChanged(mIsLoading, mIsPlaying);
        }
    }

    public boolean isPlaying() {
        return mIsPlaying;
    }

    /** True from the stream -> FM STOPPED handoff until HANDOFF_COMPLETE is sent (ExoPlayer release
     * and FM routing still pending). HCN reconnect paths must not restore the session meanwhile. */
    private static volatile boolean sMt8163FmHandoffInProgress = false;

    public static boolean isMt8163FmHandoffInProgress() {
        return sMt8163FmHandoffInProgress;
    }

    public boolean isLoading() {
        return mIsLoading;
    }

    /**
     * PowerOff (modo B / minimizar): cortar el stream online sin recuperar FM.
     * A diferencia de {@link #stopStream()}, no hace switchToFmAudio()/setMute(false) ni handoff
     * MT8163: el motor ya va a soltar el canal. Reporte Luis (K706): al pulsar PowerOff con
     * streaming activo la app se ocultaba pero ExoPlayer seguía sonando.
     */
    public void stopForPowerOff() {
        // No FM restore / retry / fallback from the stream we're cutting may fire afterwards.
        cancelPendingAndBumpSeq();
        sMt8163FmHandoffInProgress = false;
        Runnable r = () -> {
            boolean wasActive = mIsPlaying || mIsLoading || mExoPlayer != null;
            mIsLoading = false;
            mIsPlaying = false;
            try {
                if (mPlaybackManager != null && mPlaybackManager.getEngine() != null) {
                    mPlaybackManager.getEngine().setOnlineStreamingActive(false);
                }
            } catch (Exception ignored) {}
            if (mExoPlayer != null) {
                try {
                    mExoPlayer.stop();
                    mExoPlayer.release();
                } catch (Exception e) {
                    Log.w(TAG, "stopForPowerOff: error liberando ExoPlayer", e);
                }
                mExoPlayer = null;
            }
            if (wasActive) {
                Log.i(TAG, "stopForPowerOff: streaming detenido (PowerOff)");
                updateUI();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mMainHandler.post(r);
        }
    }

    public void release() {
        cancelPendingAndBumpSeq();
        sMt8163FmHandoffInProgress = false;
        Runnable r = () -> {
            mIsLoading = false;
            mIsPlaying = false;
            if (mExoPlayer != null) {
                try {
                    mExoPlayer.stop();
                    mExoPlayer.release();
                } catch (Exception e) {}
                mExoPlayer = null;
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mMainHandler.post(r);
        }
        // No llamamos a stopStream() completo para evitar reconectar el mixer de hardware FM
        // si la aplicación se está cerrando o apagando (onDestroy).
    }
}
