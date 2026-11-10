package com.equationl.klippernoti;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.NetworkCapabilities;

import java.io.IOException;
import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

final class LanDiscovery {
    private static final int CONCURRENCY = 20;

    static void scan(Context context, HttpUrl preferred, Progress progress) throws IOException, InterruptedException {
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
            for (String host : hosts) results.submit(() -> probeHost(client, host, preferred));
            for (int completed = 1; completed <= hosts.size(); completed++) {
                Candidate candidate = results.take().get();
                if (candidate != null || completed % 8 == 0 || completed == hosts.size()) {
                    progress.report(completed, hosts.size(), candidate);
                }
            }
        } catch (ExecutionException e) {
            throw new IOException("局域网扫描中断", e.getCause());
        } finally {
            client.dispatcher().cancelAll();
            workers.shutdownNow();
            client.connectionPool().evictAll();
        }
    }

    private static Candidate probeHost(OkHttpClient client, String host, HttpUrl preferred) {
        if (preferred != null && (preferred.port() != 80 || !preferred.scheme().equals("http"))) {
            Candidate candidate = probe(client, host, preferred.scheme(), preferred.port());
            if (candidate != null) return candidate;
        }
        Candidate fluidd = probe(client, host, "http", 80);
        if (fluidd != null || (preferred != null && preferred.port() == 7125
                && preferred.scheme().equals("http"))) return fluidd;
        return probe(client, host, "http", 7125);
    }

    private static Candidate probe(OkHttpClient client, String host, String scheme, int port) {
        if (Thread.currentThread().isInterrupted()) return null;
        HttpUrl base = new HttpUrl.Builder().scheme(scheme).host(host).port(port).build();
        Request request = new Request.Builder().url(base.resolve("server/info"))
                .header("Accept", "application/json").build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) return null;
            return identify(base, new JSONObject(response.peekBody(16_384).string()));
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    static Candidate identify(HttpUrl base, JSONObject response) {
        JSONObject result = response.optJSONObject("result");
        if (result == null || result.optString("moonraker_version").isEmpty()
                || result.optString("api_version_string").isEmpty()
                || !(result.opt("klippy_connected") instanceof Boolean)) return null;
        return new Candidate(base, result.optString("moonraker_version"),
                result.optBoolean("klippy_connected"));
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

    record Candidate(HttpUrl url, String version, boolean ready) {}
    private record Subnet(android.net.Network network, Inet4Address address, int prefix) {}

    private LanDiscovery() {}
}
