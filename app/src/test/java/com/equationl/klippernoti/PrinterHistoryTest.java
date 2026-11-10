package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class PrinterHistoryTest {
    @Test public void usesAReadOnlyLookaheadAndDecodesHistoryFields() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            JSONArray rows = new JSONArray()
                    .put(job("6", "complete.gcode", "completed")
                            .put("end_time", 1794209144.5).put("filament_used", 52003.9))
                    .put(job("5", "failed.gcode", "error"))
                    .put(job("4", "canceled.gcode", "cancelled"))
                    .put(job("3", "interrupted.gcode", "klippy_disconnect"))
                    .put(job("2", "active.gcode", "in_progress"))
                    .put(job("1", "older.gcode", "completed"));
            server.enqueue(history(rows));
            server.enqueue(history(new JSONArray().put(rows.getJSONObject(5))));
            Settings.Printer printer = new Settings.Printer(server.url("/"), "fixture-key");
            PrinterHistory.Page first = PrinterHistory.read(printer, 1);
            assertTrue(first.hasMore());
            assertEquals(5, first.entries().size());
            assertEquals("打印完成", first.entries().get(0).status());
            assertEquals("52.00 米", first.entries().get(0).filamentLength());
            assertEquals("1 小时 2 分钟", first.entries().get(0).printTime());
            assertFalse(first.entries().get(0).startedAt().isEmpty());
            assertFalse(first.entries().get(0).endedAt().isEmpty());
            assertEquals("打印失败", first.entries().get(1).status());
            assertEquals("打印已取消", first.entries().get(2).status());
            assertEquals("打印意外中断", first.entries().get(3).status());
            assertEquals("进行中", first.entries().get(4).status());
            assertEquals("", first.entries().get(4).endedAt());

            PrinterHistory.Page second = PrinterHistory.read(printer, 2);
            assertEquals("older.gcode", second.entries().get(0).name(64));
            assertFalse(second.hasMore());
            RecordedRequest firstGet = server.takeRequest(2, TimeUnit.SECONDS);
            RecordedRequest secondGet = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("GET", firstGet.getMethod());
            assertEquals("fixture-key", firstGet.getHeader("X-Api-Key"));
            assertEquals("/server/history/list?limit=6&start=0&order=desc", firstGet.getPath());
            assertEquals("GET", secondGet.getMethod());
            assertEquals("/server/history/list?limit=6&start=5&order=desc", secondGet.getPath());
        }
    }

    @Test public void distinguishesEmptyHistoryFromMalformedResponseAndRejectsOverflow() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            Settings.Printer printer = new Settings.Printer(server.url("/"), "");
            assertThrows(IOException.class, () -> PrinterHistory.read(printer, 0));
            assertThrows(IOException.class, () -> PrinterHistory.read(printer, Integer.MAX_VALUE));
            assertEquals(0, server.getRequestCount());
            server.enqueue(history(new JSONArray()));
            assertEquals("暂无打印任务记录", PrinterHistory.read(printer, 1).emptyMessage());
            server.enqueue(new MockResponse().setBody("{\"result\":{\"count\":0}}"));
            IOException error = assertThrows(IOException.class, () -> PrinterHistory.read(printer, 1));
            assertTrue(error.getMessage().contains("未返回任务历史"));
        }
    }

    private static JSONObject job(String id, String name, String status) {
        return new PrintEvents.Job(id, 1794181808.4, name, status, 3725).json();
    }

    private static MockResponse history(JSONArray rows) {
        return new MockResponse().setBody(Network.json("result", Network.json("count", rows.length(),
                "jobs", rows)).toString());
    }
}
