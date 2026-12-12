package com.example.openradiofm.data.source;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Lines from the stereo's rds_text_log, 97.3 B97.3, 2026-12-11 06:51-06:56. */
public class RtHoldTest {
    private static final String CHIP = "chip";

    @Test
    public void scrapsAndHolesAreNotPassedOnWhileTheyChange() {
        RtHold h = new RtHold();
        assertNull(h.offer(CHIP, "Mic", 0));
        assertNull(h.offer(CHIP, "Snow                 Mic", 1_000));
        assertNull(h.offer(CHIP, "Let Home         Holiday! Le", 6_000));
        assertEquals("", h.shown());
    }

    @Test
    public void aWholeTextIsPassedOnOnceItHoldsStill() {
        RtHold h = new RtHold();
        assertNull(h.offer(CHIP, "It's The Most Wonderful Time - Peabo Bryson", 0));
        assertEquals("It's The Most Wonderful Time - Peabo Bryson", h.due(RtHold.WHOLE_MS));
    }

    @Test
    public void aWipeBackToAScrapKeepsTheLastText() {
        RtHold h = new RtHold();
        h.offer(CHIP, "It's The Most Wonderful Time - Peabo Bryson", 0);
        h.due(RtHold.WHOLE_MS);
        assertNull(h.offer(CHIP, "Mos", 10_000));
        assertNull(h.offer(CHIP, "", 10_500));
        assertNull(h.offer(CHIP, "Inju            olet", 11_000));
        assertEquals("It's The Most Wonderful Time - Peabo Bryson", h.shown());
    }

    @Test
    public void aScrapThatSitsStillDoesNotReplaceTheSong() {
        RtHold h = new RtHold();
        h.offer(CHIP, "It's The Most Wonderful Time - Peabo Bryson", 0);
        h.due(RtHold.WHOLE_MS);
        h.offer(CHIP, "Mos", 10_000);
        assertNull(h.due(10_000 + 94_000)); // 06:54:09 -> 06:55:43 in the log
        assertEquals("Mos", h.due(10_000 + RtHold.SCRAP_MS));
    }

    @Test
    public void holesTheStereoNeverFillsAreLetThroughLater() {
        RtHold h = new RtHold();
        String holes = "B97.3 -      The                        The      - Peabo Bryson";
        assertNull(h.offer(CHIP, holes, 0));
        assertNull(h.due(RtHold.WHOLE_MS));
        assertEquals(holes, h.due(RtHold.HOLES_MS));
    }

    @Test
    public void twoSourcesDoNotKeepEachOtherMoving() {
        RtHold h = new RtHold();
        h.offer(CHIP, "Song One - Artist", 0);
        h.offer("app", "Song One - Artist (app)", 500);
        h.offer(CHIP, "Song One - Artist", 1_000);
        assertEquals("Song One - Artist (app)", h.due(RtHold.WHOLE_MS + 500));
    }

    /** Lines from radio_debug_log, 2026-12-11 07:22 and 07:34. */
    @Test
    public void aHalfSwappedTextWaitsLonger() {
        RtHold h = new RtHold();
        h.offer(CHIP, "Milwaukee's Home For The Holidays", 0);
        h.due(RtHold.WHOLE_MS);
        assertNull(h.offer(CHIP, "Milwaukee's y Ea For The Holidays", 10_000));
        assertNull(h.due(10_000 + 14_000));
        assertEquals("Milwaukee's y Ea For The Holidays", h.due(10_000 + RtHold.MIXED_MS));
    }

    @Test
    public void mixedFindsOldPiecesInTheirSlots() {
        assertEquals(true, RtHold.mixed("Milwaukee's - Li& 90s", "95.7 BIG FM - Listen To Your Heart - Roxette"));
        assertEquals(true, RtHold.mixed("Milw3 - Jimmy Eat Wo The- Laidayhris", "Milwaukee's y Ea For The Holidays"));
        assertEquals(false, RtHold.mixed("95.7 BIG FM - Listen To Your Heart - Roxette", "95.7 BIG FM - It's My Life - Bon Jovi"));
        assertEquals(false, RtHold.mixed("B97.3 - Jimmy Eat World - Last Christmas", "NicoletLaw.com  Injured? Get Nicolet! - B97.3"));
    }

    @Test
    public void resetForgetsTheStation() {
        RtHold h = new RtHold();
        h.offer(CHIP, "Song One - Artist", 0);
        h.due(RtHold.WHOLE_MS);
        h.reset();
        assertEquals("", h.shown());
    }

    @Test
    public void filledInTextIsPassedOnSoon() {
        // 102.9, 12-11 11:59: the whole text sat 13 s but its "HOG!" in the old text's place read as a mix.
        RtHold h = new RtHold();
        String gappy = "Still Of The Nig                        HOG!";
        h.offer(CHIP, gappy, 0);
        assertEquals(gappy.trim(), h.due(RtHold.HOLES_MS));
        String whole = "Still Of The Night by WHITESNAKE on The HOG!";
        assertNull(h.offer(CHIP, whole, 20_000));
        assertNull(h.due(20_000 + RtHold.FILL_MS));
        assertEquals(whole, h.due(20_000 + RtHold.WHOLE_MS));
    }

    @Test
    public void finishedTextReplacedQuicklyIsStillPassedOn() {
        // 102.9, 12-11 11:56: the whole text was replaced by an ad 1.6 s after it was finished.
        RtHold h = new RtHold();
        h.offer(CHIP, "Still Of The Night by WH", 0);
        h.due(RtHold.WHOLE_MS);
        long t = 20_000;
        assertNull(h.offer(CHIP, "Still Of The Night by WHITESNAKE on The HOG!", t));
        assertEquals("Still Of The Night by WHITESNAKE on The HOG!", h.offer(CHIP, "hat'", t + 1_600));
    }

    @Test
    public void fillsKeepsEveryLetterInPlace() {
        assertEquals(true, RtHold.fills("Still Of The Night by WHITESNAKE on The HOG!", "Still Of The Nig                        HOG!"));
        assertEquals(true, RtHold.fills("Still Of The Night by WHITESNAKE", "Still Of The Night by WH"));
        assertEquals(false, RtHold.fills("Milwaukee's y Ea For The Holidays", "Milwaukee's Home For The Holidays"));
        assertEquals(false, RtHold.fills("ht by WHITESNAKE on The HOG!", "Still Of The Night by WHITESNAKE on The HOG!"));
    }

    @Test
    public void twoSourcesWithDifferentTextsDoNotSwapEverySecond() {
        RtHold h = new RtHold();
        h.offer("radio chip", "Hark The Herald Angels Sing - Amy Grant", 0);
        h.offer("stereo radio app", "Hark The Herald      Sing - Amy Grant", 500);
        String first = h.due(RtHold.HOLES_MS + 1_000);
        assertEquals("Hark The Herald      Sing - Amy Grant".trim(), first);
        // The chip's text came first: older news, not passed on after the newer one.
        for (long t = RtHold.HOLES_MS + 2_000; t < RtHold.HOLES_MS + 10_000; t += 1_000) assertNull(h.due(t));
    }
}
