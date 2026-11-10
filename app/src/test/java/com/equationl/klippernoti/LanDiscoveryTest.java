package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.net.InetAddress;
import java.util.List;

import okhttp3.HttpUrl;
import org.junit.Test;

public class LanDiscoveryTest {
    @Test public void scansOnLinkAddressesAndBoundsBroaderNetworks() throws Exception {
        byte[] address = InetAddress.getByName("192.168.10.194").getAddress();
        assertEquals(List.of("192.168.10.193"), LanDiscovery.hosts(address, 30));
        List<String> large = LanDiscovery.hosts(address, 16);
        assertEquals(253, large.size());
        assertEquals("192.168.10.1", large.get(0));
        assertEquals("192.168.10.254", large.get(large.size() - 1));
        assertTrue(large.contains("192.168.10.176"));
        assertFalse(large.contains("192.168.10.194"));
    }

    @Test public void onlyRecognizesMoonrakerSignature() {
        HttpUrl url = HttpUrl.get("http://192.168.10.176");
        assertNull(LanDiscovery.identify(url, Network.json("result", Network.json("version", "2.1"))));
        assertNull(LanDiscovery.identify(url, Network.json("result", Network.json(
                "moonraker_version", "2.1.0", "api_version_string", "1.4.0", "klippy_connected", "true"))));
        LanDiscovery.Candidate printer = LanDiscovery.identify(url, Network.json("result", Network.json(
                "moonraker_version", "2.1.0", "api_version_string", "1.4.0", "klippy_connected", false)));
        assertNotNull(printer);
        assertEquals(url, printer.url());
        assertFalse(printer.ready());
    }
}
