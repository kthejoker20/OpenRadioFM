package com.example.openradiofm.ui.main;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

public class StationStreamsTest {
    private static StationStreams.Found f(String codec, int kbps) {
        return new StationStreams.Found("u" + codec + kbps, codec, kbps, "t", "WXXX");
    }

    @Test
    public void leanAacWinsToSaveData() {
        StationStreams.Found aac64 = f("AAC+", 64);
        assertEquals(aac64, StationStreams.best(Arrays.asList(f("MP3", 96), aac64, f("AAC", 128))));
        assertEquals("AAC 128 beats MP3", "AAC",
                StationStreams.best(Arrays.asList(f("MP3", 128), f("AAC", 128))).codec);
        assertEquals("48k AAC beats 64k AAC", 48,
                StationStreams.best(Arrays.asList(f("AAC", 64), f("AAC", 48))).kbps);
        assertEquals("too thin (24k) loses to 64k", 64,
                StationStreams.best(Arrays.asList(f("AAC", 24), f("AAC", 64))).kbps);
    }

    @Test
    public void frequencyAndCodecNames() {
        assertTrue(StationStreams.sameFreq("102.9", 102900));
        assertFalse(StationStreams.sameFreq("102.7", 102900));
        assertEquals("AAC+", StationStreams.codecName("AAC+"));
        assertEquals("MP3", StationStreams.codecName("MP3"));
        assertEquals("0.4 MB", StreamRow.megabytes(400_000));
        assertEquals("29 MB", StreamRow.megabytes(29_000_000));
    }

    @Test
    public void fccDistanceAndReach() {
        // Milwaukee to Chicago is about 130 km.
        double d = FccStations.km(43.04, -87.91, 41.88, -87.63);
        assertTrue(d > 120 && d < 140);
        assertTrue(FccStations.reachKm("C") > FccStations.reachKm("B"));
        assertTrue(FccStations.reachKm("B") > FccStations.reachKm("A"));
    }
}
