package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.net.InetAddress;
import java.util.List;

import okhttp3.HttpUrl;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class LanDiscoveryTest {
    private static final String PRINTER_ID = "serial:U1-TEST-A";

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

    @Test public void recognizesTheSavedPrinterBySerialOrNetworkInterface() {
        JSONObject system = Network.json("product_info", Network.json("serial_number", " u1-test-a "),
                "network", Network.json("wlan0", Network.json("mac_address", "18:31:BF:00:23:45",
                        "ip_addresses", new JSONArray().put(Network.json("address", "192.168.10.103")))));
        assertEquals(PRINTER_ID, LanDiscovery.deviceIdentity(system, "192.168.10.103", ""));
        system.remove("product_info");
        assertEquals("mac:18:31:bf:00:23:45", LanDiscovery.deviceIdentity(system, "192.168.10.103", ""));
        assertEquals("", LanDiscovery.deviceIdentity(system, "192.168.10.103", PRINTER_ID));
    }

    @Test public void reachableMoonrakerWithKlipperStoppedKeepsTheSavedAddress() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            Settings.Printer printer = new Settings.Printer(server.url("/"), "test-key");
            Settings.PrinterConnection connection = new Settings.PrinterConnection(printer, PRINTER_ID);
            server.enqueue(serverInfo(false));
            server.enqueue(systemInfo("U1-TEST-A"));
            assertTrue(LanDiscovery.stillAtAddress(Network.LAN, connection));
            assertEquals("test-key", server.takeRequest().getHeader("X-Api-Key"));
            assertEquals("/machine/system_info", server.takeRequest().getPath());

            server.enqueue(serverInfo(true));
            server.enqueue(systemInfo("U1-TEST-B"));
            assertFalse(LanDiscovery.stillAtAddress(Network.LAN, connection));
            server.enqueue(new MockResponse().setResponseCode(401));
            assertTrue(LanDiscovery.stillAtAddress(Network.LAN, connection));
        }
    }

    @Test public void automaticProbeRejectsAnotherPrinterAndAcceptsAnUnidentifiedFallback() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(serverInfo(true));
            server.enqueue(systemInfo("U1-TEST-B"));
            assertNull(LanDiscovery.probe(Network.LAN, server.url("/"), PRINTER_ID, true));
            assertNull(server.takeRequest().getHeader("X-Api-Key"));
            assertNull(server.takeRequest().getHeader("X-Api-Key"));

            server.enqueue(serverInfo(true));
            server.enqueue(new MockResponse().setResponseCode(404));
            assertEquals(server.url("/"), LanDiscovery.probe(Network.LAN, server.url("/"), "", true).url());
        }
    }

    @Test public void aMatchedAddressChangeKeepsTheOriginalScopeAndCredentials() {
        Settings.Printer old = new Settings.Printer(HttpUrl.get("http://192.168.10.101"), "test-key");
        HttpUrl other = HttpUrl.get("http://192.168.10.103");
        Settings.PrinterConnection saved = new Settings.PrinterConnection(old, PRINTER_ID);
        Settings.PrinterConnection moved = saved.at(other, PRINTER_ID);
        assertEquals(other, moved.printer().url());
        assertEquals(old.scope(), moved.printer().scope());
        assertEquals(old.apiKey(), moved.printer().apiKey());

        Settings.PrinterConnection unidentified = new Settings.PrinterConnection(old, "");
        assertEquals(new Settings.Printer(other, ""), unidentified.at(other, PRINTER_ID).printer());
        Settings.PrinterConnection manual = moved.manualSelection(new Settings.Printer(other, "new-key"));
        assertEquals(PRINTER_ID, manual.identity());
        assertEquals(old.scope(), manual.printer().scope());
    }

    private static MockResponse serverInfo(boolean connected) {
        return new MockResponse().setBody(Network.json("result", Network.json(
                "moonraker_version", "2.1.0", "api_version_string", "1.4.0", "klippy_connected", connected)).toString());
    }

    private static MockResponse systemInfo(String serial) {
        return new MockResponse().setBody(Network.json("result", Network.json("system_info",
                Network.json("product_info", Network.json("serial_number", serial)))).toString());
    }
}
