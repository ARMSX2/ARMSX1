package com.armsx2.achievements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class RaHostOverrideTest {
    private static final String RA_URL = "https://retroachievements.org/dorequest.php?r=patch&g=11240";

    @Test
    public void keepsRaAddressWithoutOverride() throws Exception {
        assertEquals(RA_URL, RaHostOverride.target(RA_URL, null));
    }

    @Test
    public void movesPathAndQueryToLoopbackHost() throws Exception {
        assertEquals("http://127.0.0.1:8080/dorequest.php?r=patch&g=11240", RaHostOverride.target(RA_URL, "127.0.0.1:8080"));
        assertEquals("http://localhost:9000/dorequest.php?r=patch&g=11240", RaHostOverride.target(RA_URL, "http://LOCALHOST:9000/"));
    }

    @Test
    public void ignoresNonLoopbackOverride() throws Exception {
        assertEquals(RA_URL, RaHostOverride.target(RA_URL, "http://example.com:8080"));
        assertEquals(RA_URL, RaHostOverride.target(RA_URL, "https://127.0.0.1:8080"));
        assertEquals(RA_URL, RaHostOverride.target(RA_URL, "http://127.0.0.1"));
        assertEquals(RA_URL, RaHostOverride.target(RA_URL, "http://user@127.0.0.1:8080"));
        assertEquals(RA_URL, RaHostOverride.target(RA_URL, "http://127.0.0.1:8080/api"));
    }

    @Test
    public void signInPopUpNamesAProxy() {
        int login = com.armsx2.ui.RaToasts.KIND_LOGIN, game = com.armsx2.ui.RaToasts.KIND_GAME;
        assertEquals("5 points", RaHostOverride.noticeDetail(login, "5 points", null));
        assertEquals("Using a proxy app on this device  \u00B7  5 points", RaHostOverride.noticeDetail(login, "5 points", "http://127.0.0.1:8080"));
        assertEquals("5 points", RaHostOverride.noticeDetail(game, "5 points", "http://127.0.0.1:8080"));
    }

    @Test
    public void rejectsAddressesOtherThanRa() throws Exception {
        assertNull(RaHostOverride.target("http://retroachievements.org/dorequest.php", "127.0.0.1:8080"));
        assertNull(RaHostOverride.target("https://evil.example/dorequest.php", "127.0.0.1:8080"));
        assertNull(RaHostOverride.target("https://retroachievements.org:444/dorequest.php", null));
    }
}
