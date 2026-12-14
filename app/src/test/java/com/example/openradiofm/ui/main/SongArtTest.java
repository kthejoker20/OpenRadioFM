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
        song("Dancing In The Street by Van Halen on MKE's Classic Rock", "Classic Rock 96-5 WKLH", "Van Halen", "Dancing In The Street");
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

    /** Lines from rds_text_log 2026-12-08. */
    @Test
    public void stationTagsComeOffAnySong() {
        // 96.1: a frequency tag after every song, whatever the station's table name is.
        song("POISON - EVERY ROSE HAS ITS THORN 95 & 96-1 The Rock", "Lake 96.1 WLKG 96.1 96-1", "POISON", "EVERY ROSE HAS ITS THORN");
        song("AUTUMN KINGS - GONE, GONE, GONE 95 & 96-1 The Rock", "", "AUTUMN KINGS", "GONE, GONE, GONE");
        song("Godsmack - Awake 96-1 The Rock", "", "Godsmack", "Awake");
        // 102.9: "Song by Artist on <station>", any station name.
        song("Rock Of Ages by Def Leppard on The HOG!", "", "Def Leppard", "Rock Of Ages");
        song("Little Things by Bush on The Pig", "", "Bush", "Little Things");
        // 95.7: the station first.
        song("95.7 BIG FM - Welcome To The Jungle - Guns N' Roses", "", "Welcome To The Jungle", "Guns N' Roses");
        song("JACK FM - She Drives Me Crazy - FINE YOUNG CANNIBALS", "94.3 Jack FM WYDR", "She Drives Me Crazy", "FINE YOUNG CANNIBALS");
        // A real title with a number stays whole.
        song("Bryan Adams - Summer Of 69", "", "Bryan Adams", "Summer Of 69");
    }

    @Test
    public void textsRunTogetherAreNotSongs() {
        assertTrue(SongArt.garbled(SongArt.clean("94.3 Jackes You Happ WhaSHERYL CROW", "")));
        assertTrue(SongArt.garbled(SongArt.clean("Do Y FM s Over - SUG We RCHE - X", "")));
        assertFalse(SongArt.garbled(SongArt.clean("She Drives Me Crazy - FINE YOUNG CANNIBALS", "")));
    }

    @Test
    public void adsAreRecognized() {
        assertTrue(SongArt.adLike("One Call...That's All! by Injured? Gruber Law on The HOG!"));
        assertTrue(SongArt.adLike("NicoletLaw.com  Injured? Get Nicolet! - 95.7 BIG FM"));
        assertTrue(SongArt.adLike("Visit 961therock"));
        assertTrue(SongArt.adLike("Call 920-555-1234"));
        assertFalse(SongArt.adLike("Rock Of Ages by Def Leppard on The HOG!"));
        assertFalse(SongArt.adLike("POISON - EVERY ROSE HAS ITS THORN 95 & 96-1 The Rock"));
    }

    @Test
    public void cutOffLinesStillNameTheSong() {
        String nin = "Nine Inch Nails", song = "As Alive As You Need Me To Be";
        // 102.9, 2026-12-09: the line was never sent whole.
        assertEquals("cut-off line", SongArt.wholeMatch("Nine Inch Nails As Alive", nin, song));
        assertEquals("cut-off line", SongArt.wholeMatch("Nine Inch Nails As Alive As You Need Me", nin, song));
        assertEquals("cut-off line", SongArt.wholeMatch("ils As Alive As You Need Me To Be", nin, song));
        // Title first, artist cut short.
        assertEquals("cut-off line", SongArt.wholeMatch("Home Sweet Home Motley Cr", "Mötley Crüe", "Home Sweet Home"));
        assertEquals("whole line", SongArt.wholeMatch("Motley Crue Home Sweet Home", "Mötley Crüe", "Home Sweet Home"));
        // Too little of the other part, or words that belong to neither.
        assertNull(SongArt.wholeMatch("Nine Inch Nails As", nin, song));
        assertNull(SongArt.wholeMatch("Nine Inch Nails Live Tonight", nin, song));
        assertNull(SongArt.wholeMatch("ils As Alive As You Need", nin, song));
        assertNull(SongArt.wholeMatch("Nine Inch Nails", nin, song));
    }

    @Test
    public void recentListUsesTheSmallCover() {
        assertEquals("https://cdn-images.dzcdn.net/images/cover/abc/120x120-000000-80-0-0.jpg",
                SongHistory.thumb("https://cdn-images.dzcdn.net/images/cover/abc/500x500-000000-80-0-0.jpg"));
        assertEquals("https://cdn-images.dzcdn.net/images/artist/def/120x120-000000-80-0-0.jpg",
                SongHistory.thumb("https://cdn-images.dzcdn.net/images/artist/def/500x500-000000-80-0-0.jpg"));
        assertEquals("/sdcard/logo.png", SongHistory.thumb("/sdcard/logo.png"));
    }

    @Test public void adsFromTheRdsLog() {
        for (String ad : new String[]{"JAMMIN MERCH IS LIVE! SHOP NOW! jammin98", "Horner Plumbing Visit HornerPlum",
                "Bob & Brian Mornings Weekdays 5am-10", "One Call...That's All! by Injured? Gruber Law on The HOG!",
                "Donate today to Stokes Coats!", "VIP Tix for The Gathering On Sale"}) {
            assertTrue(ad, SongArt.adLike(ad));
        }
        assertFalse(SongArt.adLike("Dancing In The Street by Van Halen on MKE's Classic Rock"));
        assertFalse(SongArt.adLike("Tonight - Cole Swindell"));
        assertTrue(SongArt.songShaped("Tonight - Cole Swindell", ""));
        assertFalse(SongArt.songShaped("Madison's Solid Rock 94.1 JJO", "Solid Rock JJO"));
    }

    @Test public void gapsAreClosed() {
        String rt = "My Own Worst Enemy by LIT on      HOG";
        assertTrue(SongArt.incomplete(rt));
        assertEquals("My Own Worst Enemy by LIT", SongArt.closeGaps(rt));
        // The title is whole and says enough: looked up, the artist checked against its pieces.
        assertEquals("Through Glass by Sto   our", SongArt.closeGaps("Through Glass by Sto      our on The HOG!"));
        // 97.3, 2026-12-12 08:14: Burl Ives cut to "Bu … ves".
        assertEquals("A Holly Jolly Christmas - Bu   ves", SongArt.closeGaps("A Holly Jolly Christmas - Bu    ves"));
        assertTrue(SongArt.holeFits("Burl Ives", SongArt.markHoles("Bu    ves").trim()));
        assertTrue(SongArt.holeFits("Stone Sour", SongArt.markHoles("Sto   our").trim()));
        assertTrue(SongArt.holeFits("Dancing in the Street", SongArt.markHoles("Danc   he Street").trim()));
        assertFalse(SongArt.holeFits("Bing Crosby", SongArt.markHoles("Bu    ves").trim()));
        assertFalse(SongArt.holeFits("Burl Ives", SongArt.markHoles("ves    Bu").trim()));
        assertTrue(SongArt.artistFits("Burl Ives", SongArt.markHoles("Bu    ves").trim()));
        assertTrue(SongArt.titleFits("A Holly Jolly Christmas (Single Version)", "A Holly Jolly Christmas"));
        assertEquals("", SongArt.closeGaps("istm        is Presl"));
        // The artist part whole: searched now, the holes kept so no artist photo is taken for it.
        assertEquals("Danc   he Street by Van Halen", SongArt.closeGaps("Danc        he Street by Van Halen on MKE's Classic Rock"));
        assertEquals("It's Beginning To Look A Lot Like Christ   - Michael Buble",
                SongArt.closeGaps("It's Beginning To Look A Lot Like Christ    - Michael Buble"));
        assertEquals("", SongArt.closeGaps("B97.3 -      The                        The      - Peabo Bryson"));
        assertTrue(SongArt.fits("Amy Grant", "Hark! The Herald Angels Sing", "B97.3 - Hark     Herald     ls S    - Amy Gr"));
        assertTrue(SongArt.fits("Bon Jovi", "Livin' On A Prayer", "Livin' On A Prayer by Bon Jovi on MKE's Classic Rock"));
        assertFalse(SongArt.fits("Amy Grant", "Hark! The Herald Angels Sing", "It's Beginning To Look A Lot Like Christ    - Michael Buble"));
        assertFalse(SongArt.fits("Elton John", "Step Into Christmas", "Milwaukee's Home For The Holidays"));
        assertFalse(SongArt.fits("Bon Jovi", "Livin' On A Prayer", "One Call...That's All! by Injured? Gruber Law on MKE's Classic R"));
        assertEquals("Far Behind by CANDLEBOX", SongArt.closeGaps("Far Behind by CANDLEBOX"));
    }

    @Test public void rotatingFrontKeepsTheSong() {
        assertEquals("Open Arms - Journey", SongArt.songCore("BIG FM - Open Arms - Journey"));
        assertEquals("Open Arms - Journey", SongArt.songCore("95.7 BIG FM - Open Arms - Journey"));
        assertEquals("Open Arms - Journey", SongArt.songCore("Milwaukee's - Open Arms - Journey"));
        assertEquals("Red Red Wine - Ub40", SongArt.songCore("Red Red Wine - Ub40"));
        assertTrue(SongArt.adLike("One Call...That's All! by Injured? Gruber Law"));
        assertFalse(SongArt.adLike("I Fought The Law by The Clash"));
    }

    @Test
    public void aLineThatNamesTheSongFoundLastNeedsNoEarlySearch() {
        SongArt.Song found = new SongArt.Song("Van Halen", "Hot for Teacher", null);
        // The same song again: cut at the front, with the station's "on", whole.
        assertTrue(SongArt.namesAgain(found, "Teacher by Van Halen"));
        assertTrue(SongArt.namesAgain(found, "Hot For Teacher by Van Halen on"));
        assertTrue(SongArt.namesAgain(found, "Hot For Teacher by Van Halen on The HOG!"));
        // Another song, another artist, or nothing found yet: searched as before.
        assertFalse(SongArt.namesAgain(found, "Panama by Van Halen on The HOG!"));
        assertFalse(SongArt.namesAgain(found, "Monkey Wrench by Foo Fighters on The HOG!"));
        assertFalse(SongArt.namesAgain(null, "Hot For Teacher by Van Halen"));
        assertFalse(SongArt.namesAgain(new SongArt.Song("Stone Sour", "Through Glass", null), "Madison'Glass By Stone Sour"));
    }

    @Test
    public void aSongSearchAsksForFiveResults() {
        assertEquals(5, SongArt.SEARCH_LIMIT);
    }

    @Test
    public void aTitleWithAFewWrongLettersIsNearlyTheTitle() {
        // From the stereo's log: the chip left letters of the slogan in the title.
        assertTrue(SongArt.titleNearly("Merry Christmas, Happy Holidays", "Merry Ch Formas, Happy Holidays"));
        assertTrue(SongArt.titleNearly("Santa Claus Is Coming To Town", "Santa Claus Is Comin' To Town"));
        assertTrue(SongArt.titleNearly("What Christmas Means To Me (Remastered Version)", "What Christmis Means To Me"));
    }

    @Test
    public void anotherSongOfTheArtistIsNotNearlyTheTitle() {
        assertFalse(SongArt.titleNearly("Sweet Child O' Mine", "Welcome To The Jungle"));
        assertFalse(SongArt.titleNearly("White Christmas", "The Christmas Song"));
        assertFalse(SongArt.titleNearly("Happy Holiday / The Holiday Season", "Happy Holidays"));
        // Short titles are never guessed at.
        assertFalse(SongArt.titleNearly("Paranoia", "Paranoid"));
        assertFalse(SongArt.titleNearly("The Middle", "The Riddle"));
        assertFalse(SongArt.titleNearly("White Christmas", "Blue Christmas"));
        assertFalse(SongArt.titleNearly("Last Christmas", "This Christmas"));
    }
}
