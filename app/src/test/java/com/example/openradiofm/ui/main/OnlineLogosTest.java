package com.example.openradiofm.ui.main;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class OnlineLogosTest {
    private static OnlineLogos.Candidate c(String call, String brand, int km) {
        return new OnlineLogos.Candidate(94300, call, call, brand, km);
    }

    @Test
    public void theStationsOwnNameWinsOverDistance() {
        List<OnlineLogos.Candidate> l = Arrays.asList(c("WNEAR", "94.3 The Lake", 30), c("WYDR", "94.3 Jack FM", 110));
        assertEquals("WYDR", OnlineLogos.pick(l, "JACK FM", "").call);
    }

    @Test
    public void otherwiseTheNearestFullPowerStation() {
        List<OnlineLogos.Candidate> l = Arrays.asList(c("WLOW-LP", "Community", 10), c("WFAR", "Hits", 60), c("WFARTHER", "Rock", 90));
        assertEquals("WFAR", OnlineLogos.pick(l, "", "").call);
    }

    @Test
    public void noCandidatesNoStation() {
        assertNull(OnlineLogos.pick(new ArrayList<>(), "X", "Y"));
    }

    @Test
    public void carLinkNameDropsTheFrequency() {
        assertEquals("Jack FM", OnlineLogos.cleanBrand("94.3 Jack FM", "WYDR", 94300));
        assertEquals("Jammin'", OnlineLogos.cleanBrand("Jammin' 98.3", "WJMR-FM", 98300));
        assertEquals("Kiss-FM", OnlineLogos.cleanBrand("103.7 Kiss-FM", "WXSS", 103700));
        assertEquals("WLUM", OnlineLogos.cleanBrand("", "WLUM-FM", 102100));
    }

    @Test
    public void onlyAHeardMatchConfirmsABrand() {
        List<OnlineLogos.Candidate> l = Arrays.asList(c("WNEAR", "94.3 The Lake", 30), c("WYDR", "94.3 Jack FM", 110));
        assertEquals("WYDR", OnlineLogos.matched(l, "ROSES", "94.3 JACK FM - Playing what we want").call);
        // A song word in the name matches no station: nothing is confirmed (no nearest fallback).
        assertNull(OnlineLogos.matched(l, "ROSES", ""));
    }
}
