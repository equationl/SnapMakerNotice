package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class PrintEventsTest {
    @Test public void firstSnapshotRecordsActiveJobWithoutReplayingOldHistory() throws Exception {
        PrintEvents.Job current = job("000006", 20, "in_progress");
        PrintEvents.Job previous = job("000005", 10, "completed");
        PrintEvents.CatchUp result = PrintEvents.catchUp(new PrintEvents.Tracking(null, null), 2,
                offset -> new JSONArray().put(current.json()).put(previous.json()), this::terminal);
        assertTrue(result.notices().isEmpty());
        assertEquals(previous.key(), result.tracking().anchor().key());
        assertEquals(current, result.tracking().active().job());
    }

    @Test public void reconnectReadsAllNewPagesAndRestoresEventsInChronologicalOrder() throws Exception {
        PrintEvents.Job checkpoint = job("000004", 4, "completed");
        PrintEvents.Job canceled = job("000005", 5, "cancelled");
        PrintEvents.Job failed = job("000006", 6, "interrupted");
        PrintEvents.Job active = job("000007", 7, "in_progress");
        List<Integer> offsets = new ArrayList<>();
        PrintEvents.CatchUp result = PrintEvents.catchUp(
                new PrintEvents.Tracking(PrintEvents.Anchor.forJob(checkpoint), null), 2, offset -> {
                    offsets.add(offset);
                    return offset == 0 ? new JSONArray().put(active.json()).put(failed.json())
                            : new JSONArray().put(canceled.json()).put(checkpoint.json());
                }, this::terminal);
        assertEquals(List.of(0, 2), offsets);
        assertEquals(List.of(terminal(canceled), terminal(failed)), result.notices());
        assertEquals(failed.key(), result.tracking().anchor().key());
        assertEquals(active, result.tracking().active().job());
    }

    @Test public void emptyFirstHistoryStillAllowsTheFirstNewTerminalEvent() throws Exception {
        PrintEvents.CatchUp first = PrintEvents.catchUp(new PrintEvents.Tracking(null, null),
                2, ignored -> new JSONArray(), this::terminal);
        PrintEvents.Job complete = job("000001", 5, "completed");
        PrintEvents.CatchUp second = PrintEvents.catchUp(first.tracking(), 2,
                ignored -> new JSONArray().put(complete.json()), this::terminal);
        assertEquals(List.of(terminal(complete)), second.notices());
    }

    @Test public void repeatedPauseAfterRestartDoesNotNotifyUntilARealResumeAndPause() {
        PrintEvents.Job job = job("000001", 1, "in_progress");
        PrintEvents.Tracking tracking = new PrintEvents.Tracking(null, null).withActive(job);
        JSONObject paused = Network.json("state", "paused", "filename", job.filename(),
                "exception", Network.json("level", 2, "id", 525, "index", 3, "code", 32, "message", "缺料"));
        PrintEvents.Change first = PrintEvents.phase(tracking, paused, null);
        assertEquals(PrintEvents.Kind.PAUSED, first.notice().kind());
        assertTrue(first.notice().body().contains("0002-0525-0003-0032"));
        PrintEvents.Tracking restored = PrintEvents.Tracking.from(first.tracking().json());
        assertNull(PrintEvents.phase(restored, paused, null).notice());
        PrintEvents.Change resumed = PrintEvents.phase(restored,
                Network.json("state", "printing", "filename", job.filename()), null);
        assertEquals("打印已恢复", resumed.notice().title());
        assertEquals(PrintEvents.Kind.RESUMED, resumed.notice().kind());
        PrintEvents.Change again = PrintEvents.phase(resumed.tracking(), paused, null);
        assertNotEquals(first.notice().key(), again.notice().key());
        assertEquals(2, again.tracking().active().pauses());
    }

    @Test public void repeatedFilenameStillUsesANewJobIdentity() {
        PrintEvents.Job first = job("000001", 1, "completed");
        PrintEvents.Job second = job("000002", 2, "completed");
        assertEquals(first.filename(), second.filename());
        assertNotEquals(terminal(first).key(), terminal(second).key());
    }

    @Test public void completionCancellationFailureAndLostConnectionSelectDistinctSounds() {
        assertEquals(PrintEvents.Kind.COMPLETED, terminal(job("1", 1, "completed")).kind());
        assertEquals(PrintEvents.Kind.CANCELLED, terminal(job("1", 1, "cancelled")).kind());
        for (String status : List.of("error", "klippy_shutdown", "klippy_disconnect", "interrupted", "server_exit")) {
            assertEquals(PrintEvents.Kind.ERROR, terminal(job("1", 1, status)).kind());
        }
        assertEquals(PrintEvents.Kind.OFFLINE,
                PrintEvents.connectionLost(new PrintEvents.Tracking(null, null)
                        .withActive(job("1", 1, "in_progress"))).notice().kind());
    }

    @Test public void anIdleOutageSurvivesRestartAndProducesOneRecovery() throws Exception {
        PrintEvents.Tracking initial = PrintEvents.Tracking.from(Network.json("anchor", Network.json("key", "")));
        assertEquals(0, initial.lastOnlineAt());
        initial = initial.withLastOnlineAt(1_795_133_000_000L);
        assertNull(PrintEvents.connectionRestored(initial).notice());
        PrintEvents.Change lost = PrintEvents.connectionLost(initial);
        assertEquals(PrintEvents.Kind.PRINTER_OFFLINE, lost.notice().kind());
        assertTrue(lost.notice().filename().isEmpty());
        PrintEvents.Tracking restored = PrintEvents.Tracking.from(new JSONObject(lost.tracking().json().toString()));
        assertEquals(lost.tracking(), restored);
        assertEquals(initial.lastOnlineAt(), restored.lastOnlineAt());
        assertNull(PrintEvents.connectionLost(restored).notice());

        PrintEvents.Change online = PrintEvents.connectionRestored(restored);
        assertEquals(PrintEvents.Kind.PRINTER_ONLINE, online.notice().kind());
        assertNotEquals(lost.notice().key(), online.notice().key());
        assertEquals(initial, online.tracking());
        assertNull(PrintEvents.connectionRestored(online.tracking()).notice());
    }

    @Test public void eachOutageDuringTheSamePrintCanNotifyOnceEvenWhenTheJobChangesOffline() throws Exception {
        PrintEvents.Job active = job("1", 1, "in_progress");
        PrintEvents.Tracking printing = new PrintEvents.Tracking(null, null).withActive(active);
        PrintEvents.Change lost = PrintEvents.connectionLost(printing);
        assertEquals(PrintEvents.Kind.OFFLINE, lost.notice().kind());
        assertEquals(active.filename(), lost.notice().filename());
        assertNull(PrintEvents.connectionLost(lost.tracking()).notice());

        PrintEvents.Change online = PrintEvents.connectionRestored(lost.tracking());
        PrintEvents.Change lostAgain = PrintEvents.connectionLost(online.tracking());
        assertNotEquals(lost.notice().key(), lostAgain.notice().key());
        assertNotEquals(online.notice().key(), PrintEvents.connectionRestored(lostAgain.tracking()).notice().key());

        PrintEvents.CatchUp afterFinish = PrintEvents.catchUp(lostAgain.tracking(), 2,
                offset -> new JSONArray().put(job("1", 1, "completed").json()), this::terminal);
        assertNull(afterFinish.tracking().active());
        assertNull(PrintEvents.connectionLost(afterFinish.tracking()).notice());
        assertEquals(PrintEvents.Kind.PRINTER_ONLINE, PrintEvents.connectionRestored(afterFinish.tracking()).notice().kind());
    }

    private PrintEvents.Notice terminal(PrintEvents.Job job) {
        return PrintEvents.terminal(job, "");
    }

    private static PrintEvents.Job job(String id, double start, String state) {
        return new PrintEvents.Job(id, start, "test.gcode", state, 300);
    }
}
