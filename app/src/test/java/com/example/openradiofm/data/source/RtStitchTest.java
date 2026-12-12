package com.example.openradiofm.data.source;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Lines from radio_debug_log, 97.3 B97.3 and 102.9 The HOG, 2026-12-11. */
public class RtStitchTest {
    @Test
    public void holesAreFilledFromTheLastTimeRound() {
        RtStitch s = new RtStitch();
        s.feed("B97.3 - Step Into Christmas - Elton John", 0);
        s.feed("", 1_000); // the chip's wipe
        assertEquals("B97.3 - Step Into Christmas - Elton John", s.feed("B97.3 -      Int    ristmas - El    John", 60_000));
    }

    @Test
    public void theFrontTheChipDropsIsFoundByTheFit() {
        RtStitch s = new RtStitch();
        s.feed("I Am The Weapon by Three Days Grace on The HOG!", 0);
        assertEquals("I Am The Weapon by Three Days Grace on The HOG!", s.feed("I Am            by Three Days Grace on The HOG!", 5_000));
    }

    @Test
    public void aNewSongIsNotFilledWithTheLastOne() {
        RtStitch s = new RtStitch();
        s.feed("Hot For Teacher by Van Halen on The HOG!", 0);
        String next = "Panama by Van Halen on The HOG!";
        assertEquals(next, s.feed(next, 10_000));
        // Only holes inside a text are filled, never its ends.
        assertEquals("by Van Halen on The HOG!", s.feed("by Van Halen on The HOG!", 11_000));
    }

    @Test
    public void aDifferentMessageStartsItsOwnRow() {
        RtStitch s = new RtStitch();
        s.feed("Milwaukee's Home For The Holidays", 0);
        assertEquals("A Holly Jolly Christmas - Bu    ves", s.feed("A Holly Jolly Christmas - Bu    ves", 5_000));
    }

    @Test
    public void rowsGoAfterAWhile() {
        RtStitch s = new RtStitch();
        s.feed("B97.3 - Step Into Christmas - Elton John", 0);
        assertEquals("B97.3 -      Int    ristmas - El    John",
                s.feed("B97.3 -      Int    ristmas - El    John", RtStitch.ROW_MS + 1));
    }

    @Test
    public void theStationsOwnFrontDoesNotSpliceAnOldSongIn() {
        RtStitch s = new RtStitch();
        s.feed("B97.3 - Jump", 0);
        String next = "B97.3 -        Herald   - Amy Gr";
        assertEquals(next, s.feed(next, 5_000));
    }
}
