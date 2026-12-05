package com.example.AllForLand_SideProj.domain.agent.chat;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SseEventTapTests {

    private static List<String> parse(String stream, int chunk) {
        List<String> events = new ArrayList<>();
        var tap = new SseEventTap((event, data) -> events.add(event + "|" + data));
        byte[] bytes = stream.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < bytes.length; i += chunk) {
            tap.feed(bytes, i, Math.min(chunk, bytes.length - i));
        }
        return events;
    }

    @Test
    void parsesEventsEvenWhenBytesAreSplitInsideKoreanCharacters() {
        String stream = "event: session\ndata: {\"session_id\": \"s\"}\n\n"
                + "event: token\ndata: {\"text\": \"한글 답변\"}\n\n"
                + "event: done\ndata: {\"answer\": \"한글 답변\"}\n\n";
        List<String> expected = List.of("session|{\"session_id\": \"s\"}", "token|{\"text\": \"한글 답변\"}",
                "done|{\"answer\": \"한글 답변\"}");
        for (int chunk = 1; chunk <= 7; chunk++) {
            assertEquals(expected, parse(stream, chunk), "chunk=" + chunk);
        }
    }

    @Test
    void handlesCrlfMultiLineDataCommentsDefaultNameAndUnfinishedEvents() {
        String stream = ": keep-alive\r\nevent: error\r\ndata: a\r\ndata: b\r\n\r\ndata:x\n\nevent: done\ndata: {}";
        assertEquals(List.of("error|a\nb", "message|x"), parse(stream, 3), "끝나지 않은 마지막 이벤트는 버린다");
    }

    @Test
    void dropsOnlyTheEventWithAnOversizedLine() {
        String huge = "x".repeat(SseEventTap.MAX_LINE_BYTES + 10);
        String stream = "event: token\ndata: " + huge + "\n\nevent: done\ndata: {}\n\n";
        assertEquals(List.of("done|{}"), parse(stream, 8192));
    }
}
