package com.example.openradiofm.ui.main;

import static org.junit.Assert.*;

import org.junit.Test;

/** Personal build: band billings, version tags and cut-off fragments in the song match. */
public class SongArtBillingTest {
    @Test
    public void bandBillingAndVersionTagMatch() {
        assertNotNull(SongArt.wholeMatch("Stevie Ray Vaughan The Sky Is Crying",
                "Stevie Ray Vaughan & Double Trouble", "The Sky Is Crying (1985 Version)"));
        assertNotNull(SongArt.wholeMatch("Tom Petty Free Fallin'", "Tom Petty and the Heartbreakers", "Free Fallin'"));
        assertNotNull(SongArt.wholeMatch("Queen Bohemian Rhapsody", "Queen", "Bohemian Rhapsody - Remastered 2011"));
    }

    @Test
    public void stillRejectsOtherSongs() {
        assertNull(SongArt.wholeMatch("Stevie Ray Vaughan The Sky Is Crying",
                "Stevie Ray Vaughan & Double Trouble", "Pride and Joy"));
        assertNull(SongArt.wholeMatch("Milwaukee's Home For The Holidays", "Bing Crosby", "Home For The Holidays"));
    }

    @Test
    public void helpers() {
        assertEquals("Stevie Ray Vaughan", SongArt.leadArtist("Stevie Ray Vaughan & Double Trouble"));
        assertEquals("Sly & the Family Stone", SongArt.leadArtist("Sly & the Family Stone")); // "Sly" too short to stand alone
        assertEquals("The Sky Is Crying", SongArt.plainTitle("The Sky Is Crying (1985 Version)"));
        assertEquals("Sweet Child O' Mine", SongArt.plainTitle("Sweet Child O' Mine"));
        assertFalse(SongArt.startsLikeName("ls"));
        assertTrue(SongArt.startsLikeName("Nat King Cole"));
    }
}
