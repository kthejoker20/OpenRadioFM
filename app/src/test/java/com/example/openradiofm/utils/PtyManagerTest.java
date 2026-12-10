package com.example.openradiofm.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PtyManagerTest {
    @Test
    public void usStationsReadAsRbds() {
        assertEquals(32, PtyManager.RBDS_NAMES.length);
        assertEquals("Rock", PtyManager.RBDS_NAMES[5]);
        assertEquals("Adult Hits", PtyManager.RBDS_NAMES[7]);
        assertEquals("Top 40", PtyManager.RBDS_NAMES[9]);
        assertEquals("Oldies", PtyManager.RBDS_NAMES[11]);
        assertEquals("Weather", PtyManager.RBDS_NAMES[29]);
        assertNull(PtyManager.RBDS_NAMES[27]);
    }
}
