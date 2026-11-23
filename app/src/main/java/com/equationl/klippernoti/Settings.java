package com.equationl.klippernoti;

import android.content.Context;
import android.content.SharedPreferences;

import okhttp3.HttpUrl;

final class Settings {
    static final String PRINTER_ADDRESS = "printer";
    private static final String DEFAULT_PRINTER = "http://192.168.10.176";
    private final SharedPreferences prefs;

    Settings(Context context) {
        prefs = context.getSharedPreferences("relay", Context.MODE_PRIVATE);
    }

    Printer printer() {
        return printerConnection().printer();
    }

    PrinterConnection printerConnection() {
        synchronized (prefs) {
            HttpUrl url = HttpUrl.get(prefs.getString(PRINTER_ADDRESS, DEFAULT_PRINTER));
            Printer printer = new Printer(url, prefs.getString("printer_key", ""),
                    prefs.getString("printer_scope", url.toString()));
            return new PrinterConnection(printer, prefs.getString("printer_identity", ""));
        }
    }

    boolean replacePrinter(PrinterConnection expected, PrinterConnection replacement) {
        synchronized (prefs) {
            if (!printerConnection().equals(expected)) return false;
            Printer updated = replacement.printer();
            prefs.edit().putString(PRINTER_ADDRESS, updated.url().toString())
                    .putString("printer_key", updated.apiKey()).putString("printer_scope", updated.scope())
                    .putString("printer_identity", replacement.identity()).apply();
            return true;
        }
    }

    void registerListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs.registerOnSharedPreferenceChangeListener(listener);
    }

    void unregisterListener(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener);
    }

    static HttpUrl printerUrl(String address) {
        String input = address.trim();
        HttpUrl url = HttpUrl.parse(input.contains("://") ? input : "http://" + input);
        if (url == null || !url.username().isEmpty() || !url.password().isEmpty()
                || !url.encodedPath().equals("/") || url.query() != null || url.fragment() != null) {
            throw new IllegalArgumentException("请填写 Fluidd 的地址，例如 " + DEFAULT_PRINTER);
        }
        return url;
    }

    Qq qq() {
        return new Qq(prefs.getString("qq_id", ""), prefs.getString("qq_secret", ""),
                prefs.getString("qq_openid", ""));
    }

    void saveQq(Qq qq) {
        if (!qq.configured()) throw new IllegalArgumentException("请填齐 AppID、AppSecret 和 OpenID");
        synchronized (prefs) {
            prefs.edit().putString("qq_id", qq.appId()).putString("qq_secret", qq.secret())
                    .putString("qq_openid", qq.openId()).putBoolean("qq_verified", false).apply();
        }
    }

    boolean qqVerified() {
        return prefs.getBoolean("qq_verified", false);
    }

    Qq verifiedQq() {
        synchronized (prefs) {
            return qqVerified() ? qq() : null;
        }
    }

    void setQqVerified(Qq expected, boolean verified) {
        synchronized (prefs) {
            if (qq().equals(expected)) prefs.edit().putBoolean("qq_verified", verified).apply();
        }
    }

    boolean enabled() {
        return prefs.getBoolean("enabled", false);
    }

    void setEnabled(boolean enabled) {
        prefs.edit().putBoolean("enabled", enabled).commit();
    }

    boolean soundEnabled() {
        return prefs.getBoolean("sound_enabled", true);
    }

    void setSoundEnabled(boolean enabled) {
        prefs.edit().putBoolean("sound_enabled", enabled).apply();
    }

    boolean qqCommandsEnabled() {
        return prefs.getBoolean("qq_commands", true);
    }

    void setQqCommandsEnabled(boolean enabled) {
        prefs.edit().putBoolean("qq_commands", enabled).apply();
    }

    boolean qqAiEnabled() {
        return prefs.getBoolean("qq_ai", false);
    }

    void setQqAiEnabled(boolean enabled) {
        prefs.edit().putBoolean("qq_ai", enabled).apply();
    }

    record Printer(HttpUrl url, String apiKey, String scope) {
        Printer(HttpUrl url, String apiKey) {
            this(url, apiKey, url.toString());
        }
    }

    record PrinterConnection(Printer printer, String identity) {
        PrinterConnection manualSelection(Printer requested) {
            if (!printer.url().equals(requested.url())) return new PrinterConnection(requested, "");
            return new PrinterConnection(new Printer(requested.url(), requested.apiKey(), printer.scope()), identity);
        }

        PrinterConnection at(HttpUrl url, String observedIdentity) {
            boolean sameDevice = !identity.isEmpty() && identity.equals(observedIdentity);
            Printer moved = sameDevice ? new Printer(url, printer.apiKey(), printer.scope()) : new Printer(url, "");
            return new PrinterConnection(moved, observedIdentity);
        }
    }

    record Qq(String appId, String secret, String openId) {
        boolean configured() {
            return !appId.isEmpty() && !secret.isEmpty() && !openId.isEmpty();
        }

        @Override public String toString() {
            return "QQ 配置";
        }
    }
}
