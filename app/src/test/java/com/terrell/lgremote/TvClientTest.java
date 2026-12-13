package com.terrell.lgremote;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;

public class TvClientTest {
    @Test public void magicPacketIsSixFfThenMacSixteenTimes() {
        byte[] p = TvClient.magicPacket("a8:23:fe:01:02:0B");
        assertEquals(102, p.length);
        for (int i = 0; i < 6; i++) assertEquals((byte) 0xFF, p[i]);
        assertEquals((byte) 0xA8, p[6]);
        assertEquals((byte) 0x0B, p[101]);
    }

    @Test public void unsignedManifestMergesPermissions() throws Exception {
        JSONObject signed = TvClient.registrationPayload(true).getJSONObject("manifest");
        assertTrue(signed.has("signatures"));
        JSONObject m = TvClient.registrationPayload(false).getJSONObject("manifest");
        assertFalse(m.has("signatures"));
        assertFalse(m.has("signed"));
        String perms = m.getJSONArray("permissions").toString();
        assertTrue(perms.contains("LAUNCH") && perms.contains("READ_LGE_SDX"));
    }

    @Test public void macValidation() {
        assertTrue(TvClient.isMac("a8:23:FE:01:02:0b"));
        assertTrue(TvClient.isMac("A8-23-FE-01-02-0B"));
        assertFalse(TvClient.isMac("A8:23:FE:01:02"));
    }
}
