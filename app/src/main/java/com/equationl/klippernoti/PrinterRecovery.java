package com.equationl.klippernoti;

import android.content.Context;
import android.os.SystemClock;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import okhttp3.OkHttpClient;

final class PrinterRecovery {
    private static final String TAG = "PrinterRecovery";
    private static final long CHECK_INTERVAL_MS = 15_000;
    private static final long SCAN_INTERVAL_MS = 60_000;
    private static final OkHttpClient CHECKS = Network.LAN.newBuilder()
            .callTimeout(2500, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build();
    private static PrinterRecovery instance;

    private final Context context;
    private final Settings settings;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Settings.Printer lastChecked;
    private long nextCheckAt;
    private boolean checking;

    private PrinterRecovery(Context context) {
        this.context = context.getApplicationContext();
        settings = new Settings(this.context);
    }

    static synchronized PrinterRecovery get(Context context) {
        if (instance == null) instance = new PrinterRecovery(context);
        return instance;
    }

    void verifyDevice(Settings.Printer printer) throws IOException {
        Settings.PrinterConnection saved = settings.printerConnection();
        if (!saved.printer().equals(printer)) throw new IOException("打印机配置已更新");
        String observed = LanDiscovery.deviceIdentity(CHECKS, printer, saved.identity());
        if (observed.isEmpty() || observed.equals(saved.identity())) return;
        if (!saved.identity().isEmpty()) throw new IOException("此地址上的打印机与已保存设备不一致");
        settings.replacePrinter(saved, new Settings.PrinterConnection(printer, observed));
    }

    synchronized void retry(Settings.Printer printer, BooleanSupplier stillDisconnected) {
        long now = SystemClock.elapsedRealtime();
        if (checking || (printer.equals(lastChecked) && now < nextCheckAt)) return;
        lastChecked = printer;
        nextCheckAt = now + CHECK_INTERVAL_MS;
        checking = true;
        worker.execute(() -> {
            try {
                recover(printer, stillDisconnected);
            } catch (IOException e) {
                AppLog.w(TAG, "暂时无法扫描打印机所在的局域网", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                synchronized (this) {
                    checking = false;
                }
            }
        });
    }

    private void recover(Settings.Printer printer, BooleanSupplier stillDisconnected)
            throws IOException, InterruptedException {
        Settings.PrinterConnection saved = settings.printerConnection();
        if (!saved.printer().equals(printer) || !stillDisconnected.getAsBoolean()) return;
        if (!printer.apiKey().isEmpty() && saved.identity().isEmpty()) return;
        if (LanDiscovery.stillAtAddress(CHECKS, saved) || !stillDisconnected.getAsBoolean()) return;

        synchronized (this) {
            nextCheckAt = SystemClock.elapsedRealtime() + SCAN_INTERVAL_MS;
        }
        LanDiscovery.Candidate found = LanDiscovery.find(context, printer.url(), saved.identity(), stillDisconnected);
        if (found == null || found.url().equals(printer.url()) || !stillDisconnected.getAsBoolean()) return;
        // Verify both endpoints again on the application's normal route before saving.
        if (LanDiscovery.stillAtAddress(CHECKS, saved)) return;
        LanDiscovery.Candidate confirmed = LanDiscovery.probe(CHECKS, found.url(), found.identity(), true);
        if (confirmed != null && stillDisconnected.getAsBoolean()
                && settings.replacePrinter(saved, saved.at(confirmed.url(), confirmed.identity()))) {
            AppLog.i(TAG, "已自动更新打印机地址");
        }
    }
}
