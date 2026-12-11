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

    @Test
    public void resetForgetsTheStation() {
        RtHold h = new RtHold();
        h.offer(CHIP, "Song One - Artist", 0);
        h.due(RtHold.WHOLE_MS);
        h.reset();
        assertEquals("", h.shown());
    }
}
