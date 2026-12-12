package com.example.openradiofm.ui.main;

/**
 * Personal build: which of a station's texts names the song, and when it is ready to look up. Fed the
 * station name (PS) and radio text (RT) as the screen shows them, every refresh tick. No Android here,
 * so the replay test runs the very same rules over every logged line ({@code RdsReplayTest}).
 */
public final class SongTextPicker {
    /**
     * How long a text must stay the same before it is looked up. Short: the radio text has already
     * stayed put 3 s before the stereo code passes it on (RtHold); waiting 3 s more here doubled it.
     */
    static final long STABLE_MS = 1_000;
    /** The same for a text still growing (102.9 adds a piece every 4-5 s): wait out the next piece. */
    static final long GROWING_MS = 6_000;
    /** A text whose front is cut mid-word waits this long for the rest. */
    static final long CUT_FRONT_MS = 12_000;
    /** How long texts are remembered for "a piece of a text already seen". */
    static final long SEEN_MS = 10 * 60_000L;
    /** A piece shorter than this (letters and digits) is not matched to anything. */
    static final int MIN_PIECE = 6;
    /** A text a station repeats this many times ... */
    static final int SLOGAN_TIMES = 3;
    /** ... spread over at least this long, within SLOGAN_WINDOW_MS, is its slogan, not a song. */
    static final long SLOGAN_SPREAD_MS = 20 * 60_000L;
    static final long SLOGAN_WINDOW_MS = 3 * 60 * 60_000L;
    /** A text with holes the stereo never fills in is looked up with them closed after this long. */
    static final long GAP_MS = 3_000;

    private int mFreq;
    private String mSongText = "";
    private String mPending = "";
    private long mPendingSince;
    private String mPsLine = "";
    private long mPsLineAt;
    private long mRtAt;
    private final PsScroll mScroll = new PsScroll();
    private boolean mGrowing;
    /** The last settled text decided on (looked up or skipped), so it is decided once. */
    private String mDecided = "";
    /** This station's whole texts lately: normalized -> [text, last seen]. */
    private final java.util.LinkedHashMap<String, Object[]> mSeen = new java.util.LinkedHashMap<>();
    /** Why the last text was not looked up (for the debug log), or "". */
    private String mSkipped = "";

    /** Ads heard on any station (they run everywhere): normalized -> text. A piece of one is an ad too. */
    private static final java.util.LinkedHashMap<String, String> ADS = new java.util.LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, String> e) { return size() > 200; }
    };
    /** Per station: normalized text -> times it came up (ms), for slogans. */
    private static final java.util.Map<Integer, java.util.Map<String, java.util.List<Long>>> REPEATS = new java.util.HashMap<>();

    /** Tests: forget the ads and slogans learned (they are kept for the whole app otherwise). */
    static void forgetLearned() {
        synchronized (ADS) { ADS.clear(); }
        synchronized (REPEATS) { REPEATS.clear(); }
    }

    private int mReadyCount;

    /** Why the last ready text was not looked up ("" when it was). */
    public String skipped() { return mSkipped; }

    /** How many texts have settled so far (looked up or skipped): a change means a new decision. */
    public int readyCount() { return mReadyCount; }

    /** The text last looked up (what the screen's song box is about). */
    public String songText() { return mSongText; }

    /** The text waiting to settle. */
    public String pending() { return mPending; }

    /** The station's own names seen in its PS (pieces it shows again and again). */
    public String scrollNames() { return mScroll.names(); }

    /**
     * Forget the text picked so far, as if the station were new (the screen reopened: what it settled on
     * before it was left may be long over, an ad or the song before last).
     */
    public void forget() {
        mFreq = Integer.MIN_VALUE;
    }

    /** A new station: everything about the last one goes. Returns true when [freq] is new. */
    public boolean station(int freq) {
        if (freq == mFreq) return false;
        mFreq = freq;
        mSongText = "";
        mPending = "";
        mPsLine = "";
        mPsLineAt = 0;
        mRtAt = 0;
        mGrowing = false;
        mDecided = "";
        mSeen.clear();
        mScroll.reset();
        return true;
    }

    /**
     * One tick: [ps] and [rt] as shown now, [names] the station's names. Returns the text to look up
     * now, or null.
     */
    public String tick(String ps, String rt, String names, long now) {
        String psNow = ps == null ? "" : ps;
        String rtNow = rt == null ? "" : rt.trim();
        // Stations that scroll the song through the station name: put it back together.
        String line = mScroll.feed(psNow, now);
        if (line != null) {
            mPsLine = line;
            mPsLineAt = now;
        }
        // The radio text when the station sends one, else the reassembled station name. A station that
        // scrolls the song through its name while its radio text only repeats a slogan (94.1 WJJO):
        // the scrolled song wins while it is recent.
        String candidate;
        boolean psSong = !mPsLine.isEmpty() && now - mPsLineAt < 6 * 60_000L && SongArt.songShaped(mPsLine, names);
        if (!rtNow.isEmpty() && psSong && !SongArt.songShaped(rtNow, names)) {
            mRtAt = now;
            candidate = mPsLine;
        } else if (!rtNow.isEmpty()) {
            mRtAt = now;
            candidate = rtNow;
        } else {
            candidate = (mRtAt == 0 || now - mRtAt > 15_000) ? mPsLine : mSongText;
        }
        // The stereo fills the text in pieces over a few seconds: look it up only once it has stayed
        // the same for a while and has no holes left.
        // Only the song part counts ("BIG FM - Open Arms - Journey" whose front changes every second).
        String steady = SongArt.incomplete(candidate) ? candidate : SongArt.songCore(candidate);
        if (!steady.equals(mPending)) {
            // Still growing: the last text is the start (or a part) of this one.
            String was = SongArt.norm(mPending), is = SongArt.norm(steady);
            mGrowing = !was.isEmpty() && is.length() > was.length() && is.contains(was);
            mPending = steady;
            mPendingSince = now;
        }
        // A text whose holes never fill in (The HOG leaves some) is looked up without the station's tag
        // after GAP_MS, when the song part is whole.
        String settled = !SongArt.incomplete(candidate) ? steady
                : now - mPendingSince >= GAP_MS ? SongArt.closeGaps(candidate) : "";
        // A front cut mid-word ("o New All I Want…", "es Like These") is still filling in.
        boolean cutFront = settled.matches("^[a-z]\\S*\\s+[A-Z0-9].*");
        if (settled.isEmpty() || settled.equals(mSongText) || settled.equals(mDecided)
                || now - mPendingSince < (cutFront ? CUT_FRONT_MS : mGrowing ? GROWING_MS : STABLE_MS)) {
            return null;
        }
        mDecided = settled;
        return ready(settled, names, now);
    }

    /** A text that has settled: the whole message it belongs to, if it is a new one to look up; else null. */
    private String ready(String settled, String names, long now) {
        String n = SongArt.norm(settled);
        mSkipped = "";
        mReadyCount++;
        // A piece of an ad heard lately (on any station) is that ad: "red? Gruber Law - One Call..".
        if (SongArt.adLike(settled)) {
            synchronized (ADS) { ADS.put(n, settled); }
        } else if (n.length() >= MIN_PIECE) {
            synchronized (ADS) {
                for (java.util.Map.Entry<String, String> e : ADS.entrySet()) {
                    if (e.getKey().contains(n)) {
                        settled = e.getValue();
                        n = e.getKey();
                        break;
                    }
                }
            }
        }
        // A piece of a text this station sent lately (cut short, or still filling in) is that text.
        for (java.util.Iterator<Object[]> it = mSeen.values().iterator(); it.hasNext(); ) {
            if (now - (Long) it.next()[1] > SEEN_MS) it.remove();
        }
        String longest = null;
        if (n.length() >= MIN_PIECE) {
            for (java.util.Map.Entry<String, Object[]> e : mSeen.entrySet()) {
                if (e.getKey().length() > n.length() && e.getKey().contains(n)
                        && (longest == null || e.getKey().length() > SongArt.norm(longest).length())) {
                    longest = (String) e.getValue()[0];
                }
            }
        }
        if (!SongArt.incomplete(settled)) mSeen.put(n, new Object[]{settled, now});
        if (longest != null) {
            settled = longest;
            n = SongArt.norm(longest);
        }
        String current = SongArt.norm(mSongText);
        // (The same words with the parts marked, "BILLY IDOL - Rebel Yell" after "Billy Idol Rebel Yell",
        // are looked up again: read as artist and title they match better.)
        boolean better = current.equals(n) && SongArt.kind(settled, names).startsWith("song")
                && !SongArt.kind(mSongText, names).startsWith("song");
        if (!current.isEmpty() && current.contains(n) && !better) {
            mSkipped = "part of [" + mSongText + "]";
            return null;
        }
        // A text the station keeps coming back to over a long while is its slogan (an ad stays an ad).
        if (!SongArt.adLike(settled) && slogan(n, settled, names, now)) {
            mSkipped = "slogan (repeated)";
            mSongText = settled;
            return null;
        }
        mSongText = settled;
        return settled;
    }

    /** Counts this coming-up of [n]; true once it is the station's slogan (never a "Song - Artist" line). */
    private boolean slogan(String n, String text, String names, long now) {
        if (SongArt.kind(text, names).startsWith("song")) return false;
        synchronized (REPEATS) {
            java.util.List<Long> times = REPEATS.computeIfAbsent(mFreq, k -> new java.util.HashMap<>())
                    .computeIfAbsent(n, k -> new java.util.ArrayList<>());
            // The screen and the service each pick: the same coming-up seen twice within a minute counts once.
            if (times.isEmpty() || now - times.get(times.size() - 1) > 60_000L) times.add(now);
            while (!times.isEmpty() && now - times.get(0) > SLOGAN_WINDOW_MS) times.remove(0);
            return times.size() >= SLOGAN_TIMES && now - times.get(0) >= SLOGAN_SPREAD_MS;
        }
    }

    /**
     * Personal build: the station's words caught so far, for showing dimmed while nothing has settled:
     * holes shown as "…", "" for an ad or under 3 letters.
     */
    public static String soFar(String text) {
        if (text == null) return "";
        String t = text.replaceAll("[\\p{Cntrl}\\uFFFD]+", "   ").replaceAll(" {3,}", " \u2026 ").replaceAll("\\s+", " ").trim();
        if (t.replaceAll("[^\\p{L}\\p{N}]", "").length() < 3 || SongArt.adLike(t)) return "";
        return t;
    }

    /** With no song matched: the text shown as sent (a song-shaped line that is not an ad), or "". */
    static String unmatchedShown(String text, String names) {
        // A patchy one (searched before a whole copy came) is not shown with its holes.
        return SongArt.songShaped(text, names) && !SongArt.adLike(text) && !SongArt.incomplete(text) ? text : "";
    }
}
