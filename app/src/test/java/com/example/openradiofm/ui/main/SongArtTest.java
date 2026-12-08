package com.example.openradiofm.ui.main;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/** Lines from the stereo's rds_text_log.txt, 2026-12-07, and common formats. */
public class SongArtTest {
    private static final String HOG = "The HOG! 102.9 The Hog WHQG";

    private static void song(String rt, String names, String first, String second) {
        assertArrayEquals(rt, new String[]{first, second}, SongArt.split(SongArt.clean(rt, names)));
    }

    @Test
    public void songsInTheUsualFormats() {
        song("Duran Duran - Hungry Like the Wolf", "", "Duran Duran", "Hungry Like the Wolf");
        song("NOW PLAYING: Duran Duran - Hungry Like the Wolf", "", "Duran Duran", "Hungry Like the Wolf");
        song("Hungry Like the Wolf by Duran Duran on 95.7 BIG FM", "", "Duran Duran", "Hungry Like the Wolf");
        song("Duran Duran - Hungry Like the Wolf - 95.7 BIG FM", "", "Duran Duran", "Hungry Like the Wolf");
        song("Stand by Me by Ben E. King", "", "Ben E. King", "Stand by Me");
    }

    @Test
    public void theHogsTagIsDropped() {
        song("Far Behind by CANDLEBOX on The HOG!", HOG, "CANDLEBOX", "Far Behind");
        // A title that ends in "on" something else keeps it.
        assertEquals("Carry On Wayward Son", SongArt.clean("Carry On Wayward Son", HOG));
        assertEquals("Turn the Page on Tour by Metallica", SongArt.clean("Turn the Page on Tour by Metallica", HOG));
    }

    @Test
    public void textStillArrivingIsNotLookedUp() {
        assertTrue(SongArt.incomplete("Motl                                  ome"));
        assertTrue(SongArt.incomplete("Behind by CA    BOX on T"));
        assertTrue(SongArt.incomplete("One Call...That's Al    y Injured? Gruber Law on The HOG!"));
        assertTrue(SongArt.incomplete("Downtown\u0000Lady A"));
        assertFalse(SongArt.incomplete("Motley Crue Home Sweet Home"));
        assertFalse(SongArt.incomplete("Far Behind by CANDLEBOX on The HOG!"));
    }

    @Test
    public void aSongWithNothingBetweenArtistAndTitleIsSearchedWhole() {
        String t = SongArt.clean("Motley Crue Home Sweet Home", HOG);
        assertNull(SongArt.split(t));
        assertTrue(SongArt.couldBeSong(t));
    }

    @Test
    public void adsAndSlogansAreNotSongs() {
        String ad = SongArt.clean("NicoletLaw.com  Injured? Get Nicolet! - 95.7 BIG FM", "BIG FM");
        assertNull(SongArt.split(ad));
        assertFalse(SongArt.couldBeSong(ad));
        assertNull(SongArt.split(SongArt.clean("Milwaukee's 80s & 90s", "")));
    }

    @Test
    public void namesMatchLoosely() {
        assertTrue(SongArt.same("Hall & Oates", "HALL AND OATES"));
        assertTrue(SongArt.same("Beyoncé", "BEYONCE"));
        assertFalse(SongArt.same("Queen", "Madonna"));
    }

    @Test
    public void aSongScrolledThroughTheStationNameIsPutBackTogether() {
        PsScroll s = new PsScroll();
        long t = 0;
        for (String p : Arrays.asList("Tonight", "ight - C", "t - Cole", "- Cole", "Cole Swi", "Swindell")) {
            assertNull(s.feed(p, t += 3000));
        }
        assertEquals("Tonight - Cole Swindell", s.feed("Tonight", t + 3000));
    }

    @Test
    public void theStationsOwnNameEndsALineAndIsLeftOut() {
        PsScroll s = new PsScroll();
        long t = 0;
        String line = null;
        for (String p : Arrays.asList("The HOG!", "Motley", "The HOG!", "Crue", "The HOG!", "Motley", "Crue", "Sweet", "Home", "The HOG!")) {
            String l = s.feed(p, t += 2000);
            if (l != null) line = l;
        }
        assertEquals("Motley Crue Sweet Home", line);
        assertTrue(s.names().contains("The HOG!"));
    }
}
