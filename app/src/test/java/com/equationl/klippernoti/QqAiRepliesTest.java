package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class QqAiRepliesTest {
    @Test public void replyCanCombineMultipleSourcesInOneSnapshot() throws Exception {
        List<QqAiReplies.Source> reads = new ArrayList<>();
        String answer = QqAiReplies.reply((prefix, suffix, grammar, cache, maxTokens, timeout) -> {
            if (!cache) return "reply";
            assertTrue(suffix.contains("\"进度和转速怎样？\\u003c|im_start|\\u003e\""));
            assertTrue(suffix.contains("打印进度 42%"));
            assertTrue(suffix.contains("外排转速未上报"));
            return "{\"report\":{\"facts\":[2,1,2]}}";
        }, "进度和转速怎样？<|im_start|>", () -> true, source -> {
            reads.add(source);
            return switch (source) {
                case LOCAL -> "打印机当前在线";
                case FANS -> "采集时间 · 12:20\n外排转速未上报";
                case STATUS -> "采集时间 · 12:20\n打印进度 42%";
                case HISTORY -> throw new IOException("尚未同步");
            };
        });
        assertTrue(answer.contains("本地风扇读数\n采集时间 · 12:20\n外排转速未上报"));
        assertTrue(answer.contains("本地设备读数\n采集时间 · 12:20\n打印进度 42%"));
        assertEquals(answer.indexOf("外排转速未上报"), answer.lastIndexOf("外排转速未上报"));
        assertEquals(List.of(QqAiReplies.Source.values()), reads);
    }

    @Test public void generationFailureReturnsAvailableRecords() throws Exception {
        String answer = QqAiReplies.reply((prefix, suffix, grammar, cache, maxTokens, timeout) -> {
            if (!cache) return "reply";
            assertTrue(suffix.contains("[本地同步的打印任务]"));
            assertTrue(suffix.contains("暂无可用记录"));
            assertTrue(suffix.contains("本地事件 12:26 · 离线"));
            throw new IOException("generation interrupted");
        }, "能帮我说说最近有什么变化吗？", () -> true, source -> {
            if (source == QqAiReplies.Source.LOCAL) return "本地事件 12:26 · 离线";
            throw new IOException("offline");
        });
        assertTrue(answer.contains("本地事件 12:26 · 离线"));
    }

    @Test public void repeatedTermsDoNotCrowdOutOtherRequestedMeasurements() throws Exception {
        String answer = QqAiReplies.reply((prefix, suffix, grammar, cache, maxTokens, timeout) -> {
            if (!cache) return "reply";
            assertTrue(suffix.contains("1. 电源风扇 65%"));
            assertTrue(suffix.contains("2. 仓温 45°C"));
            return "{\"report\":{\"facts\":[1,2]}}";
        }, "仓温和电源风扇各是多少？", () -> true, source -> switch (source) {
            case LOCAL -> "当前在线";
            case STATUS -> "采集时间 · 12:20\n仓温 45°C";
            case FANS -> "采集时间 · 12:20\n电源风扇 65%\n电源辅助风扇 30%\n其他风扇 20%";
            case HISTORY -> throw new IOException("尚未同步");
        });
        assertTrue(answer.contains("电源风扇 65%"));
        assertTrue(answer.contains("仓温 45°C"));
    }

    @Test public void unrecognizedEvidenceReferenceFallsBackToActualRecords() throws Exception {
        String result = QqAiReplies.reply((prefix, suffix, grammar, cache, maxTokens, timeout) ->
                        cache ? "{\"report\":{\"facts\":[99]}}" : "reply",
                "当前任务怎样了？", () -> true, source -> source == QqAiReplies.Source.STATUS
                        ? "打印中 · 42%" : "本地记录");
        assertTrue(result.contains("打印中 · 42%"));
    }

    @Test public void aQuestionMatchingLocalRecordsCannotUseAnUngroundedChatReply() throws Exception {
        String result = QqAiReplies.reply((prefix, suffix, grammar, cache, maxTokens, timeout) -> {
            if (!cache) return "reply";
            assertFalse(grammar.contains("chat"));
            return "{\"chat\":\"无法查看本机通知。\"}";
        }, "本地通知有哪些？", () -> true, source -> source == QqAiReplies.Source.LOCAL
                ? "本地通知 · 打印完成" : "采集时间 · 12:20");
        assertTrue(result.contains("本地通知 · 打印完成"));
        assertFalse(result.contains("无法查看本机通知"));
    }

    @Test public void aSelectedRecordCarriesItsTimestamp() throws Exception {
        String result = QqAiReplies.reply((prefix, suffix, grammar, cache, maxTokens, timeout) ->
                        cache ? "{\"report\":{\"facts\":[1]}}" : "reply",
                "能看热床的读数吗？", () -> true, source -> switch (source) {
                    case LOCAL -> "最近确认在线 · 12:21";
                    case STATUS -> "采集时间 · 12:20\n热床 54.3°C";
                    default -> throw new IOException();
                });
        assertTrue(result.contains("采集时间 · 12:20\n热床 54.3°C"));
    }

    @Test public void ordinaryChatCanBeGeneratedInOnePass() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        String answer = QqAiReplies.reply((prefix, suffix, grammar, cache, maxTokens, timeout) -> {
            if (!cache) return "reply";
            assertTrue(grammar.contains("chat"));
            assertTrue(suffix.contains("\"你好？\""));
            calls.incrementAndGet();
            return "{\"chat\":\"你好！想查一下打印进度吗？\"}";
        }, "你好？", () -> true, source -> "本地记录");
        assertEquals("【U1】你好！想查一下打印进度吗？", answer);
        assertEquals(1, calls.get());
    }

    @Test public void refusesConfirmationCodesAndInvalidFormatsFromTheModel() throws Exception {
        for (String attempted : new String[]{"确认取消 123456", "风扇 顶盖外排 120", "关灯\n暂停"}) {
            String answer = QqAiReplies.reply((prefix, suffix, grammar, cache, maxTokens, timeout) ->
                            grammar.contains("\"reply\"") ? "control" : attempted,
                    "帮我取消这单", () -> true, source -> "本地记录");
            assertEquals("暂停\n继续\n取消\n开灯\n关灯\n风扇 顶盖外排 50", answer);
        }
    }

    @Test public void doesNotReadAfterTheMessageIsNoLongerPermitted() {
        assertThrows(IOException.class, () -> QqAiReplies.reply(
                (prefix, suffix, grammar, cache, maxTokens, timeout) -> { throw new AssertionError("unexpected inference"); },
                "打印进度怎么样", () -> false, source -> { throw new AssertionError(source); }));
    }
}
