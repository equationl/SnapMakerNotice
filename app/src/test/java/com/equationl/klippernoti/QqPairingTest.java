package com.equationl.klippernoti;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.security.GeneralSecurityException;
import java.util.Base64;

import org.junit.Test;

public class QqPairingTest {
    // Independent AES-GCM fixture generated with Node's crypto module.
    private static final String PACKET =
            "QEFCQ0RFRkdISUpLhNDWV1NO4i6+oXRE/hA+svxLt/MO5niUnPD0B7qMd5vVWrtagA==";

    @Test public void decryptsTencentWireFormat() throws Exception {
        assertEquals("fixture-secret-配对", QqPairing.decrypt(PACKET, key()));
    }

    @Test public void rejectsTamperedPairingCredentials() {
        byte[] packet = Base64.getDecoder().decode(PACKET);
        packet[packet.length - 1] ^= 1;
        String tampered = Base64.getEncoder().encodeToString(packet);
        assertThrows(GeneralSecurityException.class, () -> QqPairing.decrypt(tampered, key()));
    }

    private static byte[] key() {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) key[i] = (byte) i;
        return key;
    }
}
