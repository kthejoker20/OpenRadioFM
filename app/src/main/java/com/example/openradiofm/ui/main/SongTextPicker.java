package com.example.openradiofm.ui.main;

/**
 * Personal build: which of a station's texts names the song, and when it is ready to look up. Fed the
 * station name (PS) and radio text (RT) as the screen shows them, every refresh tick. No Android here,
 * so the replay test runs the very same rules over every logged line ({@code RdsReplayTest}).
 */
final class SongTextPicker {
    /** How long a text must stay the same before it is looked up. */
    static final long STABLE_MS = 3_000;
    /** A text with holes the stereo never fills in is looked up with them closed after this long. */
    static final long GAP_MS = 6_000;

    private int mFreq;
    private String mSongText = "";
    private String mPending = "";
    private long mPendingSince;
    private String mPsLine = "";
    private long mPsLineAt;
    private long mRtAt;
    private final PsScroll mScroll = new PsScroll();

    /** The text last looked up (what the screen's song box is about). */
    String songText() { return mSongText; }

    /** The text waiting to settle. */
    String pending() { return mPending; }

    /** The station's own names seen in its PS (pieces it shows again and again). */
    String scrollNames() { return mScroll.names(); }

    /** A new station: everything about the last one goes. Returns true when [freq] is new. */
    boolean station(int freq) {
        if (freq == mFreq) return false;
        mFreq = freq;
        mSongText = "";
        mPending = "";
        mPsLine = "";
        mPsLineAt = 0;
        mRtAt = 0;
        mScroll.reset();
        return true;
    }

    /**
     * One tick: [ps] and [rt] as shown now, [names] the station's names. Returns the text to look up
     * now, or null.
     */
    String tick(String ps, String rt, String names, long now) {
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
            mPending = steady;
            mPendingSince = now;
        }
        // A text whose holes never fill in (The HOG leaves some) is looked up without the station's tag
        // after GAP_MS, when the song part is whole.
        String settled = !SongArt.incomplete(candidate) ? steady
                : now - mPendingSince >= GAP_MS ? SongArt.closeGaps(candidate) : "";
        if (!settled.isEmpty() && !settled.equals(mSongText) && now - mPendingSince >= STABLE_MS) {
            mSongText = settled;
            return settled;
        }
        return null;
    }

    /** With no song matched: the text shown as sent (a song-shaped line that is not an ad), or "". */
    static String unmatchedShown(String text, String names) {
        return SongArt.songShaped(text, names) && !SongArt.adLike(text) ? text : "";
    }
}
