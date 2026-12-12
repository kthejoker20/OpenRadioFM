package com.example.openradiofm.ui.main;

import android.content.Context;

import androidx.annotation.NonNull;

import com.bumptech.glide.Glide;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.signature.ObjectKey;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Personal build: how Glide downloads pictures off the internet (song covers, artist photos, logos).
 *
 * Glide's own downloader gave up after 2.5 s and tried the phone's IPv6 route first, which to Deezer's
 * picture server just hung over the Bluetooth tether: 9 of 12 covers in a drive failed at least once.
 * This one tries IPv4 first (IPv6 still tried after), waits up to 6 s to connect and 20 s for the
 * picture, and keeps the connection to the server open, so the next cover skips the slow handshake.
 */
public final class CoverNet {
    private CoverNet() {}

    private static volatile boolean sInstalled;

    static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .dns(new Ipv4First())
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .connectionPool(new ConnectionPool(4, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .build();

    /** Hooks the downloader into Glide once; safe to call from the screen and from the service. */
    public static void install(Context ctx) {
        if (sInstalled) return;
        synchronized (CoverNet.class) {
            if (sInstalled) return;
            try {
                Glide.get(ctx.getApplicationContext()).getRegistry()
                        .replace(GlideUrl.class, InputStream.class, new Factory());
                sInstalled = true;
                Forensics.log("WEB", "pictures download IPv4 first, 6 s to connect, 20 s to arrive");
            } catch (Throwable t) {
                Forensics.log("WEB", "picture downloader not installed: " + Forensics.why(t));
            }
        }
    }

    /** IPv4 addresses first, then the rest. */
    static final class Ipv4First implements Dns {
        @NonNull
        @Override
        public List<InetAddress> lookup(@NonNull String host) throws UnknownHostException {
            return ipv4First(Dns.SYSTEM.lookup(host));
        }
    }

    static List<InetAddress> ipv4First(List<InetAddress> all) {
        List<InetAddress> v4 = new ArrayList<>();
        List<InetAddress> rest = new ArrayList<>();
        for (InetAddress a : all) (a instanceof Inet4Address ? v4 : rest).add(a);
        v4.addAll(rest);
        return v4;
    }

    static final class Factory implements ModelLoaderFactory<GlideUrl, InputStream> {
        @NonNull
        @Override
        public ModelLoader<GlideUrl, InputStream> build(@NonNull MultiModelLoaderFactory f) {
            return new Loader();
        }

        @Override
        public void teardown() {}
    }

    static final class Loader implements ModelLoader<GlideUrl, InputStream> {
        @Override
        public LoadData<InputStream> buildLoadData(@NonNull GlideUrl url, int w, int h, @NonNull Options o) {
            return new LoadData<>(new ObjectKey(url), new Fetcher(url));
        }

        @Override
        public boolean handles(@NonNull GlideUrl url) {
            return true;
        }
    }

    static final class Fetcher implements DataFetcher<InputStream> {
        private final GlideUrl mUrl;
        private volatile Call mCall;
        private ResponseBody mBody;

        Fetcher(GlideUrl url) {
            mUrl = url;
        }

        @Override
        public void loadData(@NonNull Priority p, @NonNull DataCallback<? super InputStream> cb) {
            Request.Builder rb = new Request.Builder().url(mUrl.toStringUrl());
            for (Map.Entry<String, String> h : mUrl.getHeaders().entrySet()) rb.addHeader(h.getKey(), h.getValue());
            long started = android.os.SystemClock.elapsedRealtime();
            try {
                Response r = (mCall = CLIENT.newCall(rb.build())).execute();
                mBody = r.body();
                if (!r.isSuccessful() || mBody == null) {
                    cb.onLoadFailed(new HttpException(r.message(), r.code()));
                    return;
                }
                Forensics.log("WEB", "picture HTTP " + r.code() + " headers in "
                        + (android.os.SystemClock.elapsedRealtime() - started) + " ms " + mUrl.toStringUrl());
                cb.onDataReady(mBody.byteStream());
            } catch (IOException e) {
                cb.onLoadFailed(e);
            }
        }

        @Override
        public void cleanup() {
            if (mBody != null) mBody.close();
        }

        @Override
        public void cancel() {
            Call c = mCall;
            if (c != null) c.cancel();
        }

        @NonNull
        @Override
        public Class<InputStream> getDataClass() {
            return InputStream.class;
        }

        @NonNull
        @Override
        public DataSource getDataSource() {
            return DataSource.REMOTE;
        }
    }
}
