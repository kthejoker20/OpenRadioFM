package com.example.openradiofm.ui.main;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The three online "now playing" answers, as the sources really sent them (2026-12-12). */
public class OnlineNowPlayingTest {

    private static final String TRITON = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><nowplaying-info-list>"
            + "<nowplaying-info mountName=\"WJJOFM\" timestamp=\"1797110711\" type=\"track\">"
            + "<property name=\"cue_time_duration\"><![CDATA[275000]]></property>"
            + "<property name=\"cue_time_start\"><![CDATA[1797110711239]]></property>"
            + "<property name=\"cue_title\"><![CDATA[Prison Sex]]></property>"
            + "<property name=\"program_id\"><![CDATA[0660]]></property>"
            + "<property name=\"track_artist_name\"><![CDATA[Tool]]></property>"
            + "</nowplaying-info></nowplaying-info-list>";

    @Test
    public void tritonTrack() {
        OnlineNowPlaying.Track t = OnlineNowPlaying.parseTriton(TRITON);
        assertNotNull(t);
        assertEquals("Tool", t.artist);
        assertEquals("Prison Sex", t.title);
        assertEquals(1797110711239L, t.startsAtMs);
        assertEquals(1797110711239L + 275000L, t.endsAtMs);
    }

    @Test
    public void tritonEmptyListIsNoSong() {
        assertNull(OnlineNowPlaying.parseTriton(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><nowplaying-info-list></nowplaying-info-list>"));
        assertNull(OnlineNowPlaying.parseTriton(null));
    }

    @Test
    public void icyTitle() {
        OnlineNowPlaying.Track t = OnlineNowPlaying.parseIcy("StreamTitle='Broken Social Scene - The Call';StreamUrl='picture=';");
        assertNotNull(t);
        assertEquals("Broken Social Scene", t.artist);
        assertEquals("The Call", t.title);
        assertEquals(0L, t.endsAtMs);
    }

    @Test
    public void icyWithoutASongIsNoSong() {
        assertNull(OnlineNowPlaying.parseIcy("StreamTitle='';"));
        assertNull(OnlineNowPlaying.parseIcy("StreamTitle='88Nine Radio Milwaukee';"));
        assertNull(OnlineNowPlaying.parseIcy("StreamUrl='x';"));
        assertNull(OnlineNowPlaying.parseIcy(" - ';"));
    }

    @Test
    public void endedSongIsNotCurrent() {
        OnlineNowPlaying.Track t = OnlineNowPlaying.parseTriton(TRITON);
        long start = t.startsAtMs;
        assertTrue(OnlineNowPlaying.current(t, start + 60_000L));
        assertTrue(OnlineNowPlaying.current(t, t.endsAtMs + 3_000L));    // inside the margin
        assertFalse(OnlineNowPlaying.current(t, t.endsAtMs + 10 * 60_000L));
        // A stereo clock a day off the source's is not trusted to judge.
        assertTrue(OnlineNowPlaying.current(t, start + 26L * 3600 * 1000));
    }

    @Test
    public void nextPollFollowsTheSongsEnd() {
        OnlineNowPlaying.Track t = OnlineNowPlaying.parseTriton(TRITON);
        assertEquals(175_000L + 8_000L, OnlineNowPlaying.nextPollMs(t, t.startsAtMs + 100_000L));
        assertEquals(15_000L, OnlineNowPlaying.nextPollMs(t, t.endsAtMs));          // not hammered at the end
        assertEquals(240_000L, OnlineNowPlaying.nextPollMs(t, t.startsAtMs - 3600_000L)); // capped
        assertEquals(60_000L, OnlineNowPlaying.nextPollMs(
                OnlineNowPlaying.parseIcy("StreamTitle='A - B';"), 5L));
    }

    @Test
    public void sameSongIgnoresCaseAndApostrophes() {
        OnlineNowPlaying.Track t = OnlineNowPlaying.parseIcy("StreamTitle='Bon Jovi - It's My Life';");
        assertNotNull(t);
        assertTrue(t.same("BON JOVI", "Its My Life"));
        assertFalse(t.same("Bon Jovi", "Livin' on a Prayer"));
        assertFalse(t.same(null, null));
    }
}
