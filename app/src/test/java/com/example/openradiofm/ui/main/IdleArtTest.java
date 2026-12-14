package com.example.openradiofm.ui.main;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class IdleArtTest {
    @Test public void theCornerBrightnessIsWhiteAtThatPercent() {
        assertEquals(0xFFFFFFFF, IdleArt.cornerColor(100));
        assertEquals(0xB3FFFFFF, IdleArt.cornerColor(70));
        assertEquals(0x1AFFFFFF, IdleArt.cornerColor(10));
    }

    @Test public void theCornerBrightnessStaysInsideTenToAHundred() {
        assertEquals(IdleArt.cornerColor(10), IdleArt.cornerColor(0));
        assertEquals(IdleArt.cornerColor(100), IdleArt.cornerColor(250));
    }

    @Test public void theSliderCoversTenToAHundredInStepsOfFive() {
        assertEquals(18, (IdleArt.MAX_CORNER_PCT - IdleArt.MIN_CORNER_PCT) / IdleArt.STEP_CORNER_PCT);
        assertEquals(70, IdleArt.DEFAULT_CORNER_PCT);
    }

    @Test public void morningIsAmAndFromNoonItIsPm() {
        assertEquals("AM", IdleArt.amPm(0));
        assertEquals("AM", IdleArt.amPm(11));
        assertEquals("PM", IdleArt.amPm(12));
        assertEquals("PM", IdleArt.amPm(23));
    }
}
