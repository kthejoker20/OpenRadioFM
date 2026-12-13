package com.example.openradiofm.ui.main;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Base64OutputStream;

import com.example.openradiofm.BuildConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;

/**
 * Personal build: sends the debug log (the older half first, then the current file) as one gzip file
 * to a private GitHub repository, so it need not be carried over on a USB stick. The repository and
 * its write-only token come from logupload.properties at build time (never in git); a build without
 * them says so instead of sending.
 */
final class LogUpload {
    private LogUpload() {}

    interface Done {
        /** On the main thread, once: sent or not, and a line for the driver. */
        void result(boolean ok, String message);
    }

    private static volatile boolean sBusy;

    static boolean ready() {
        return !BuildConfig.LOG_UPLOAD_TOKEN.isEmpty() && !BuildConfig.LOG_UPLOAD_REPO.isEmpty();
    }

    /** The name the log gets in the repository: when it was sent and the build it came from. */
    static String fileName(Date when, String commit) {
        String c = commit == null ? "" : commit.replaceAll("[^A-Za-z0-9._-]", "");
        return new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(when)
                + (c.isEmpty() ? "" : "_" + c) + ".txt.gz";
    }

    /** Length of [bytes] bytes written as base64 without line breaks. */
    static long base64Length(long bytes) {
        return 4 * ((bytes + 2) / 3);
    }

    /** What GitHub's answer means, in the driver's words. */
    static String refusal(int code) {
        switch (code) {
            case 401: return "GitHub refused the token (expired or wrong)";
            case 403: return "GitHub refused: the token may not write to the log repository";
            case 404: return "GitHub cannot find the log repository with this token";
            case 413:
            case 422: return "GitHub refused the file (code " + code + ")";
            default: return "GitHub answered with code " + code;
        }
    }

    static String size(long bytes) {
        return bytes >= 1_000_000 ? String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
                : Math.max(1, bytes / 1000) + " KB";
    }

    static void send(final File cacheDir, final Done done) {
        final Handler main = new Handler(Looper.getMainLooper());
        if (!ready()) {
            main.post(() -> done.result(false, "This build has no upload token"));
            return;
        }
        if (sBusy) {
            main.post(() -> done.result(false, "A log is already being sent"));
            return;
        }
        sBusy = true;
        Thread t = new Thread(() -> {
            boolean ok = false;
            String message;
            File gz = new File(cacheDir, "log_upload.gz");
            try {
                String name = fileName(new Date(), BuildConfig.GIT_COMMIT);
                Forensics.log("APP", "sending the log as " + name + " | net " + Forensics.net());
                Forensics.flushNow();
                File dir = Forensics.dir();
                long raw = dir == null ? 0 : pack(gz, new File(dir, Forensics.OLD_FILE), new File(dir, Forensics.FILE));
                if (raw == 0) {
                    message = "There is no log to send yet";
                } else {
                    int code = put(name, gz);
                    ok = code == 201 || code == 200;
                    message = ok ? size(gz.length()) + " on GitHub as\n" + name : refusal(code);
                }
            } catch (IOException e) {
                // The driver gets the plain reason; the log keeps the exact one.
                Forensics.log("APP", "log upload failed: " + Forensics.why(e));
                message = e instanceof java.net.UnknownHostException
                        ? "No internet: the stereo could not find GitHub"
                        : "The connection to GitHub failed or was too slow. Try again.";
            } catch (Exception e) {
                message = "Sending failed: " + Forensics.why(e);
            } finally {
                gz.delete();
                sBusy = false;
            }
            Forensics.log("APP", "log upload: " + message.replace('\n', ' '));
            final boolean fOk = ok;
            final String fMessage = message;
            main.post(() -> done.result(fOk, fMessage));
        }, "log-upload");
        t.setDaemon(true);
        t.start();
    }

    /** Writes the files that exist into one gzip file; returns how many log bytes went in. */
    static long pack(File out, File... parts) throws IOException {
        long total = 0;
        byte[] buf = new byte[64 * 1024];
        try (OutputStream o = new GZIPOutputStream(new FileOutputStream(out))) {
            for (File f : parts) {
                if (f == null || !f.isFile()) continue;
                // Only what is in the file now: lines keep arriving while it is read.
                long left = f.length();
                try (InputStream in = new FileInputStream(f)) {
                    int n;
                    while (left > 0 && (n = in.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                        o.write(buf, 0, n);
                        left -= n;
                        total += n;
                    }
                }
            }
        }
        return total;
    }

    /** GitHub "create a file": the gzip goes out as base64 inside a small JSON body, never held in memory. */
    private static int put(String name, final File gz) throws IOException {
        final byte[] head = ("{\"message\":\"Log " + name + "\",\"content\":\"")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final byte[] tail = "\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final long gzLength = gz.length();
        RequestBody body = new RequestBody() {
            @Override public MediaType contentType() { return MediaType.parse("application/json"); }
            @Override public long contentLength() { return head.length + base64Length(gzLength) + tail.length; }
            @Override public void writeTo(BufferedSink sink) throws IOException {
                sink.write(head);
                OutputStream b64 = new Base64OutputStream(sink.outputStream(), Base64.NO_WRAP | Base64.NO_CLOSE);
                byte[] buf = new byte[48 * 1024];
                try (InputStream in = new FileInputStream(gz)) {
                    int n;
                    while ((n = in.read(buf)) > 0) b64.write(buf, 0, n);
                }
                b64.close(); // writes the padding; NO_CLOSE leaves the request open
                sink.write(tail);
            }
        };
        // A few megabytes over a phone's hotspot take longer than a cover download is allowed.
        OkHttpClient client = CoverNet.CLIENT.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.MINUTES)
                .build();
        Request request = new Request.Builder()
                .url("https://api.github.com/repos/" + BuildConfig.LOG_UPLOAD_REPO + "/contents/logs/" + name)
                .header("Authorization", "Bearer " + BuildConfig.LOG_UPLOAD_TOKEN)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "OpenRadioFM-log-upload")
                .put(body)
                .build();
        try (Response r = client.newCall(request).execute()) {
            return r.code();
        }
    }
}
