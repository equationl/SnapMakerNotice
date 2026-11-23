package com.equationl.klippernoti;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.NetworkCapabilities;

import java.io.IOException;
import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class LanDiscovery {
    private static final int CONCURRENCY = 20;

    static void scan(Context context, HttpUrl preferred, Progress progress) throws IOException, InterruptedException {
        scan(context, preferred, "", progress, () -> true);
    }

    static Candidate find(Context context, HttpUrl preferred, String identity, BooleanSupplier stillDisconnected)
            throws IOException, InterruptedException {
        return scan(context, preferred, identity, null, stillDisconnected);
    }

    private static Candidate scan(Context context, HttpUrl preferred, String identity, Progress progress,
                                  BooleanSupplier keepScanning) throws IOException, InterruptedException {
        Subnet subnet = subnet(context.getSystemService(ConnectivityManager.class));
        List<String> hosts = hosts(subnet.address.getAddress(), subnet.prefix);
        if (hosts.isEmpty()) throw new IOException("当前局域网没有可扫描的 IPv4 地址");
        OkHttpClient client = Network.LAN.newBuilder()
                .dispatcher(new Dispatcher()).connectionPool(new ConnectionPool())
                .socketFactory(subnet.network.getSocketFactory())
                .connectTimeout(650, TimeUnit.MILLISECONDS).readTimeout(750, TimeUnit.MILLISECONDS)
                .callTimeout(1100, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build();
        ExecutorService workers = Executors.newFixedThreadPool(Math.min(CONCURRENCY, hosts.size()));
        CompletionService<Candidate> results = new ExecutorCompletionService<>(workers);
        try {
            for (String host : hosts) results.submit(() -> probeHost(client, host, preferred, identity, progress == null));
            for (int completed = 1; completed <= hosts.size() && keepScanning.getAsBoolean(); completed++) {
                Candidate candidate = results.take().get();
                if (progress == null) {
                    if (candidate != null) return candidate;
                } else if (candidate != null || completed % 8 == 0 || completed == hosts.size()) {
                    progress.report(completed, hosts.size(), candidate);
                }
            }
            return null;
        } catch (ExecutionException e) {
            throw new IOException("局域网扫描中断", e.getCause());
        } finally {
            workers.shutdownNow();
            client.dispatcher().cancelAll();
            client.connectionPool().evictAll();
        }
    }

    private static Candidate probeHost(OkHttpClient client, String host, HttpUrl preferred, String identity,
                                       boolean automatic) {
        if (preferred != null && (preferred.port() != 80 || !preferred.scheme().equals("http"))) {
            Candidate candidate = probe(client, host, preferred.scheme(), preferred.port(), identity, automatic);
            if (candidate != null || (automatic && preferred.isHttps())) return candidate;
        }
        Candidate fluidd = probe(client, host, "http", 80, identity, automatic);
        if (fluidd != null || (preferred != null && preferred.port() == 7125
                && preferred.scheme().equals("http"))) return fluidd;
        return probe(client, host, "http", 7125, identity, automatic);
    }

    private static Candidate probe(OkHttpClient client, String host, String scheme, int port, String identity,
                                   boolean automatic) {
        HttpUrl base = new HttpUrl.Builder().scheme(scheme).host(host).port(port).build();
        return probe(client, base, identity, automatic);
    }

    static Candidate probe(OkHttpClient client, HttpUrl base, String identity, boolean automatic) {
        if (Thread.currentThread().isInterrupted()) return null;
        Settings.Printer endpoint = new Settings.Printer(base, "");
        Candidate candidate;
        try (Response response = serverInfo(client, endpoint)) {
            candidate = identify(base, response);
        } catch (IOException | JSONException e) {
            return null;
        }
        if (candidate == null || !automatic) return candidate;
        String observed = deviceIdentity(client, endpoint, identity);
        if (!identity.isEmpty() && !identity.equals(observed)) return null;
        return new Candidate(base, candidate.version(), candidate.ready(), observed);
    }

    static boolean stillAtAddress(OkHttpClient client, Settings.PrinterConnection connection) {
        Settings.Printer printer = connection.printer();
        try (Response response = serverInfo(client, printer)) {
            if (response.code() == 401 || response.code() == 403) return true;
            if (identify(printer.url(), response) == null) return false;
        } catch (IOException | JSONException e) {
            return false;
        }
        if (connection.identity().isEmpty()) return true;
        String observed = deviceIdentity(client, printer, connection.identity());
        return observed.isEmpty() || connection.identity().equals(observed);
    }

    private static Response serverInfo(OkHttpClient client, Settings.Printer printer) throws IOException {
        Request request = PrinterApi.request(printer, printer.url().resolve("server/info"))
                .header("Accept", "application/json").build();
        return client.newCall(request).execute();
    }

    private static Candidate identify(HttpUrl base, Response response) throws IOException, JSONException {
        return response.isSuccessful() ? identify(base, new JSONObject(response.peekBody(16_384).string())) : null;
    }

    static String deviceIdentity(OkHttpClient client, Settings.Printer printer, String expected) {
        if (Thread.currentThread().isInterrupted()) return "";
        Request request = PrinterApi.request(printer, printer.url().resolve("machine/system_info")).build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) return "";
            JSONObject result = new JSONObject(response.peekBody(131_072).string()).optJSONObject("result");
            JSONObject system = result == null ? null : result.optJSONObject("system_info");
            return system == null ? "" : deviceIdentity(system, printer.url().host(), expected);
        } catch (IOException | JSONException e) {
            return "";
        }
    }

    static String deviceIdentity(JSONObject system, String host, String expected) {
        if (!expected.startsWith("mac:")) {
            JSONObject product = system.optJSONObject("product_info");
            String serial = product != null && product.opt("serial_number") instanceof String value
                    ? value.trim().toUpperCase(Locale.ROOT) : "";
            if (serial.matches("[A-Z0-9][A-Z0-9_-]{3,63}") && !serial.matches("0+")
                    && !serial.equals("UNKNOWN") && !serial.equals("NONE")) return "serial:" + serial;
            if (!expected.isEmpty()) return "";
        }
        JSONObject network = system.optJSONObject("network");
        if (network == null) return "";
        String onlyMac = "";
        boolean multipleMacs = false;
        Iterator<String> names = network.keys();
        while (names.hasNext()) {
            JSONObject iface = network.optJSONObject(names.next());
            if (iface == null) continue;
            String mac = iface.optString("mac_address").toLowerCase(Locale.ROOT);
            if (!mac.matches("(?:[0-9a-f]{2}:){5}[0-9a-f]{2}") || mac.equals("00:00:00:00:00:00")) continue;
            JSONArray addresses = iface.optJSONArray("ip_addresses");
            for (int index = 0; addresses != null && index < addresses.length(); index++) {
                JSONObject address = addresses.optJSONObject(index);
                if (address != null && host.equals(address.optString("address"))) return "mac:" + mac;
            }
            if (!onlyMac.isEmpty() && !onlyMac.equals(mac)) multipleMacs = true;
            onlyMac = mac;
        }
        return multipleMacs || onlyMac.isEmpty() ? "" : "mac:" + onlyMac;
    }

    static Candidate identify(HttpUrl base, JSONObject response) {
        JSONObject result = response.optJSONObject("result");
        if (result == null || result.optString("moonraker_version").isEmpty()
                || result.optString("api_version_string").isEmpty()
                || !(result.opt("klippy_connected") instanceof Boolean)) return null;
        return new Candidate(base, result.optString("moonraker_version"),
                result.optBoolean("klippy_connected"), "");
    }

    private static Subnet subnet(ConnectivityManager manager) throws IOException {
        if (manager != null) {
            Subnet active = subnet(manager, manager.getActiveNetwork());
            if (active != null) return active;
            for (android.net.Network network : manager.getAllNetworks()) {
                Subnet candidate = subnet(manager, network);
                if (candidate != null) return candidate;
            }
        }
        throw new IOException("请先连接打印机所在的 Wi-Fi 或有线局域网");
    }

    private static Subnet subnet(ConnectivityManager manager, android.net.Network network) {
        if (network == null) return null;
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
        if (capabilities == null || (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return null;
        LinkProperties properties = manager.getLinkProperties(network);
        if (properties == null) return null;
        for (LinkAddress address : properties.getLinkAddresses()) {
            if (address.getAddress() instanceof Inet4Address ipv4 && !ipv4.isLoopbackAddress()
                    && !ipv4.isLinkLocalAddress()) {
                return new Subnet(network, ipv4, address.getPrefixLength());
            }
        }
        return null;
    }

    static List<String> hosts(byte[] ipv4, int prefix) {
        long own = 0;
        for (byte octet : ipv4) own = (own << 8) | (octet & 255);
        int scanPrefix = Math.max(24, prefix);
        long size = 1L << (32 - scanPrefix);
        long network = own & ~(size - 1);
        long first = scanPrefix < 31 ? network + 1 : network;
        long end = scanPrefix < 31 ? network + size - 1 : network + size;
        List<String> addresses = new ArrayList<>();
        for (long host = first; host < end; host++) {
            if (host != own) addresses.add((host >> 24 & 255) + "." + (host >> 16 & 255)
                    + "." + (host >> 8 & 255) + "." + (host & 255));
        }
        return addresses;
    }

    interface Progress {
        void report(int completed, int total, Candidate candidate);
    }

    record Candidate(HttpUrl url, String version, boolean ready, String identity) {}
    private record Subnet(android.net.Network network, Inet4Address address, int prefix) {}

    private LanDiscovery() {}
}
