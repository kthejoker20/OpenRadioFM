package com.example.openradiofm.ui.main;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SongArtTest {
    private static void song(String rt, String first, String second) {
        assertArrayEquals(rt, new String[]{first, second}, SongArt.split(rt, "BIG FM"));
    }

    @Test
    public void songsInTheUsualFormats() {
        song("Duran Duran - Hungry Like the Wolf", "Duran Duran", "Hungry Like the Wolf");
        song("NOW PLAYING: Duran Duran - Hungry Like the Wolf", "Duran Duran", "Hungry Like the Wolf");
        song("Hungry Like the Wolf by Duran Duran", "Duran Duran", "Hungry Like the Wolf");
        song("Hungry Like the Wolf by Duran Duran on 95.7 BIG FM", "Duran Duran", "Hungry Like the Wolf");
        song("Duran Duran - Hungry Like the Wolf - 95.7 BIG FM", "Duran Duran", "Hungry Like the Wolf");
        song("Stand by Me by Ben E. King", "Ben E. King", "Stand by Me");
        song("Ben E. King - Stand by Me", "Ben E. King", "Stand by Me");
        // Seen on a station: title and artist with a gap and no separator.
        song("Downtown   Lady A", "Downtown", "Lady A");
        song("Downtown  ady A", "Downtown", "ady A");
        song("Downtown\r\u0000Lady A", "Downtown", "Lady A");
    }

    @Test
    public void slogansAreNotSongs() {
        assertNull(SongArt.split("Milwaukee's 80s & 90s", "BIG FM"));
        assertNull(SongArt.split("Everything That Rocks!", "THE HOG"));
        assertNull(SongArt.split("", null));
    }

    @Test
    public void namesMatchLoosely() {
        assertTrue(SongArt.same("Hall & Oates", "HALL AND OATES"));
        assertTrue(SongArt.same("Beyoncé", "BEYONCE"));
        assertFalse(SongArt.same("Queen", "Madonna"));
    }
}
