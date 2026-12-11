package com.example.openradiofm.ui.main;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.example.openradiofm.data.source.RtHold;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Personal build: every station line the stereo has logged (test resources rds_logs/), replayed through
 * the app's own rules: the radio text held steady ({@link RtHold}), when a text is ready to look up
 * ({@link SongTextPicker}), and what the lookup makes of it ({@link SongArt#kind}). No network: the
 * report says what would be searched, not what Deezer answers.
 *
 * The report (build/reports/rds_replay.txt) is compared with rds_replay_expected.txt, so a change to any
 * rule shows its effect on every station at once. When a change is meant, accept the new report with
 * RDS_UPDATE=1 ./gradlew testDebugUnitTest --tests '*RdsReplayTest*'
 * New logs: drop the stereo's log file into rds_logs/ (old rds_text_log.txt lines or the new
 * radio_debug_log.txt [RDS] lines both read).
 */
public class RdsReplayTest {
    private static final long TICK_MS = 500;
    /** A longer silence in a log is a new drive: the station starts over. */
    private static final long NEW_SESSION_MS = 10 * 60_000L;
    private static final Pattern LINE = Pattern.compile(
            "^(\\d\\d)-(\\d\\d) (\\d\\d):(\\d\\d):(\\d\\d)(?:\\.\\d+)?\\s+(?:\\[RDS\\]\\s+)?(\\d{2,4}\\.\\d)\\s+PS\\[(.*?)\\]\\s+RT\\[(.*)\\](?:\\s+\\(tuned\\))?\\s*$");

    private static final class Ev {
        final long t;
        final int khz;
        final String ps, rt;
        final boolean alreadyHeld;

        Ev(long t, int khz, String ps, String rt, boolean held) {
            this.t = t;
            this.khz = khz;
            this.ps = ps;
            this.rt = rt;
            this.alreadyHeld = held;
        }
    }

    /** Per station: what happened in one replay. */
    private static final class Tally {
        int lookups, songs, whole, ads, notSong, skipped, textChanges, blanked;
        final List<String> lines = new ArrayList<>();
    }

    @Test
    public void replayEveryLoggedLine() throws Exception {
        List<Ev> events = readLogs();
        assertTrue("no logged lines found in rds_logs/", events.size() > 100);

        Map<String, Tally> held = replay(events, true);
        Map<String, Tally> raw = replay(events, false);

        StringBuilder r = new StringBuilder();
        r.append("RDS replay: ").append(events.size()).append(" logged lines\n\n");
        r.append(String.format(Locale.US, "%-6s %8s %6s %6s %5s %8s %8s %13s %9s%n",
                "freq", "lookups", "songs", "whole", "ads", "notsong", "skipped", "text changes", "blanked"));
        Tally all = new Tally();
        for (Map.Entry<String, Tally> e : held.entrySet()) {
            Tally t = e.getValue();
            Tally w = raw.get(e.getKey());
            r.append(String.format(Locale.US, "%-6s %8d %6d %6d %5d %8d %8d %6d (%4d) %4d (%3d)%n", e.getKey(),
                    t.lookups, t.songs, t.whole, t.ads, t.notSong, t.skipped, t.textChanges, w.textChanges, t.blanked, w.blanked));
            all.lookups += t.lookups;
            all.songs += t.songs;
            all.whole += t.whole;
            all.ads += t.ads;
            all.notSong += t.notSong;
            all.skipped += t.skipped;
            all.textChanges += t.textChanges;
            all.blanked += t.blanked;
        }
        r.append(String.format(Locale.US, "%-6s %8d %6d %6d %5d %8d %8d %6d        %4d%n", "all",
                all.lookups, all.songs, all.whole, all.ads, all.notSong, all.skipped, all.textChanges, all.blanked));
        r.append("(in brackets: the same lines without the radio text held steady)\n");
        r.append("songs = read as two parts; whole = searched as one line; text changes = times the screen's\n");
        r.append("radio text changed; skipped = settled texts not looked up (part of one already looked up, or a\n");
        r.append("station slogan); blanked = times it went blank on the same station\n");

        for (Map.Entry<String, Tally> e : held.entrySet()) {
            r.append("\n== ").append(e.getKey()).append(" ==\n");
            for (String l : e.getValue().lines) r.append(l).append('\n');
        }
        String report = r.toString();

        File out = new File("build/reports/rds_replay.txt");
        out.getParentFile().mkdirs();
        Files.write(out.toPath(), report.getBytes(StandardCharsets.UTF_8));

        File expected = new File("src/test/resources/rds_replay_expected.txt");
        if (System.getenv("RDS_UPDATE") != null || !expected.exists()) {
            Files.write(expected.toPath(), report.getBytes(StandardCharsets.UTF_8));
            return;
        }
        String want = new String(Files.readAllBytes(expected.toPath()), StandardCharsets.UTF_8);
        assertEquals("The replay changed: compare build/reports/rds_replay.txt with "
                + "src/test/resources/rds_replay_expected.txt; if the change is meant, accept it with RDS_UPDATE=1", want, report);
    }

    private static Map<String, Tally> replay(List<Ev> events, boolean hold) {
        Map<String, Tally> byFreq = new TreeMap<>();
        SongTextPicker.forgetLearned();
        RtHold rtHold = new RtHold();
        SongTextPicker picker = new SongTextPicker();
        int freq = 0;
        String ps = "", rawRt = "", shownRt = "";
        boolean fileHeld = false;
        long now = 0;
        for (int i = 0; i < events.size(); i++) {
            Ev ev = events.get(i);
            if (ev.t - now > NEW_SESSION_MS || ev.khz != freq) {
                // A new station (or a new drive): as on a tune.
                freq = ev.khz;
                rtHold.reset();
                picker.station(-1);
                picker.station(freq);
                ps = "";
                rawRt = "";
                shownRt = "";
            }
            now = ev.t;
            fileHeld = ev.alreadyHeld;
            ps = ev.ps;
            rawRt = ev.rt;
            Tally tally = byFreq.computeIfAbsent(String.format(Locale.US, "%.1f", freq / 1000.0), k -> new Tally());
            String nextRt = rawRt;
            if (hold && !fileHeld) {
                rtHold.offer("log", rawRt, now);
                nextRt = rtHold.shown();
            }
            shownRt = show(tally, shownRt, nextRt, now);
            // Ticks until the next line (the screen refreshes every TICK_MS; the log only notes changes).
            long until = i + 1 < events.size() && events.get(i + 1).t - now <= NEW_SESSION_MS
                    ? events.get(i + 1).t : now + 20_000;
            for (long t = now; t < until; t += TICK_MS) {
                if (hold && !fileHeld) {
                    rtHold.due(t);
                    shownRt = show(tally, shownRt, rtHold.shown(), t);
                }
                String names = ps + " " + picker.scrollNames();
                int before = picker.readyCount();
                String text = picker.tick(ps, shownRt, names, t);
                if (text == null && picker.readyCount() != before) {
                    tally.skipped++;
                    tally.lines.add(clock(t) + "  (not looked up: " + picker.skipped() + ")  " + picker.songText());
                }
                if (text != null) {
                    String kind = SongArt.kind(text, names);
                    tally.lookups++;
                    if (kind.startsWith("song")) tally.songs++;
                    else if (kind.startsWith("whole")) tally.whole++;
                    else if (kind.equals("ad")) tally.ads++;
                    else tally.notSong++;
                    tally.lines.add(clock(t) + "  [" + text + "]  -> " + kind);
                }
            }
        }
        return byFreq;
    }

    /** The screen's radio text moving from [before] to [after]: counted. */
    private static String show(Tally tally, String before, String after, long t) {
        if (after.equals(before)) return before;
        tally.textChanges++;
        if (after.isEmpty()) tally.blanked++;
        return after;
    }

    private static String clock(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%02d-%02d %02d:%02d:%02d", (s / 86400) / 31 + 1, (s / 86400) % 31 + 1,
                (s / 3600) % 24, (s / 60) % 60, s % 60);
    }

    private static List<Ev> readLogs() throws Exception {
        URL dir = RdsReplayTest.class.getClassLoader().getResource("rds_logs");
        assertTrue("rds_logs/ missing from test resources", dir != null);
        File[] files = new File(dir.toURI()).listFiles();
        assertTrue(files != null);
        Arrays.sort(files);
        Map<String, Ev> seen = new LinkedHashMap<>();
        List<Ev> out = new ArrayList<>();
        for (File f : files) {
            // A log from a build that already holds the radio text steady says so ("RT passed on").
            boolean held = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).contains("RT passed on");
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    Matcher m = LINE.matcher(line);
                    if (!m.matches()) continue;
                    long t = ((((Integer.parseInt(m.group(1)) - 1) * 31L + Integer.parseInt(m.group(2)) - 1) * 24
                            + Integer.parseInt(m.group(3))) * 60 + Integer.parseInt(m.group(4))) * 60_000L
                            + Integer.parseInt(m.group(5)) * 1000L;
                    int khz = Math.round(Float.parseFloat(m.group(6)) * 1000);
                    Ev ev = new Ev(t, khz, m.group(7), m.group(8), held);
                    // The same line in two log files (a log and its .old part overlap): once.
                    if (seen.put(line.replaceAll("\\s+", " "), ev) == null) out.add(ev);
                }
            }
        }
        out.sort((a, b) -> Long.compare(a.t, b.t));
        return out;
    }
}
