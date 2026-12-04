package com.example.AllForLand_SideProj.domain.agent.chat;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import com.example.AllForLand_SideProj.domain.agent.conversation.MemoryAgentConversationStore;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

/** 컨트롤러 단위 테스트 (스프링 컨텍스트 없이). 실제 HTTP 중계·저장은 AgentChatRelayIntegrationTests. */
class AgentChatControllerTests {

    private static final Principal USER = () -> "alice";

    private static int unusedPort() throws Exception {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static AgentChatController controller(AgentChatProperties properties, MemoryAgentConversationStore store, Clock clock) {
        var mapper = JsonMapper.builder().build();
        return new AgentChatController(new AgentChatClient(properties, mapper), new AgentChatRateLimiter(properties),
                new AgentChatDailyLimit(store, properties, clock), store, properties, mapper, clock);
    }

    @Test
    void unreachableAiServerBecomes502AndNothingIsStored() throws Exception {
        var properties = new AgentChatProperties(URI.create("http://localhost:" + unusedPort()),
                Duration.ofSeconds(2), Duration.ofSeconds(2), 10);
        var store = new MemoryAgentConversationStore();
        var response = new MockHttpServletResponse();

        controller(properties, store, Clock.systemUTC()).stream(new AgentChatRequest("안녕", null, null), USER, response);

        assertEquals(502, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/json"));
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("AI 분석 서버에 연결하지 못했습니다"));
        assertTrue(store.list("alice", 0, 10).conversations().isEmpty(), "스트림을 열지 못한 요청은 기록하지 않는다");
        assertEquals(0, store.countQuestionsSince("alice", Instant.EPOCH), "하루 한도에도 세지 않는다");
    }

    @Test
    void dailyLimitCountsStoredQuestionsAndResetsAtMidnightInTheConfiguredZone() throws Exception {
        var properties = new AgentChatProperties(URI.create("http://localhost:" + unusedPort()),
                Duration.ofSeconds(1), Duration.ofSeconds(1), 100, 2, ZoneId.of("Asia/Seoul"), 10);
        // 서울 2026-12-04 23:00 = UTC 14:00
        Instant now = Instant.parse("2026-12-04T14:00:00Z");
        var clock = Clock.fixed(now, ZoneOffset.UTC);
        var store = new MemoryAgentConversationStore();
        store.create("alice", "c1", "geo-agent", "t", now);
        store.addMessage("c1", Message.question("어제 질문", Instant.parse("2026-12-03T14:59:59Z"))); // 서울 12-03 23:59
        store.addMessage("c1", Message.question("오늘 1", Instant.parse("2026-12-03T15:00:00Z")));   // 서울 12-04 00:00
        var limit = new AgentChatDailyLimit(store, properties, clock);
        assertEquals(0, limit.retryAfterSeconds("alice"), "어제 질문은 세지 않는다");

        store.addMessage("c1", Message.question("오늘 2", now));
        assertEquals(3600, limit.retryAfterSeconds("alice"), "서울 자정까지 1시간");
        assertTrue(store.delete("alice", "c1", now));
        assertEquals(3600, limit.retryAfterSeconds("alice"), "대화를 지워도 질문 수는 줄지 않는다");
        assertEquals(0, limit.retryAfterSeconds("bob"), "사용자마다 따로 센다");

        var response = new MockHttpServletResponse();
        controller(properties, store, clock).stream(new AgentChatRequest("또 질문", null, null), USER, response);
        assertEquals(429, response.getStatus());
        assertEquals("3600", response.getHeader("Retry-After"));
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("오늘 질문 한도(2회)"));
    }

    @Test
    void propertiesValidateDailyLimitAndHistorySize() {
        URI uri = URI.create("http://ai:8000");
        Duration s = Duration.ofSeconds(1);
        ZoneId zone = ZoneId.of("Asia/Seoul");
        assertThrows(IllegalArgumentException.class, () -> new AgentChatProperties(uri, s, s, 1, 0, zone, 10));
        assertThrows(IllegalArgumentException.class, () -> new AgentChatProperties(uri, s, s, 1, 1, zone, -1));
        assertThrows(IllegalArgumentException.class, () -> new AgentChatProperties(uri, s, s, 1, 1, zone, 41));
        assertEquals(100, new AgentChatProperties(uri, s, s, 1).requestsPerDay());
    }

    @Test
    void propertiesValidateStreamTimeoutAndHideTheInternalToken() {
        URI uri = URI.create("http://ai:8000");
        Duration s = Duration.ofSeconds(1);
        ZoneId zone = ZoneId.of("Asia/Seoul");
        assertThrows(IllegalArgumentException.class, () -> new AgentChatProperties(uri, s, s, 1, 1, zone, 10, Duration.ZERO, ""));
        assertThrows(IllegalArgumentException.class, () -> new AgentChatProperties(uri, s, s, 1, 1, zone, 10, Duration.ofSeconds(-1), ""));
        var defaults = new AgentChatProperties(uri, s, s, 1);
        assertEquals(Duration.ofSeconds(300), defaults.streamTimeout());
        assertFalse(defaults.hasInternalToken());

        var withToken = new AgentChatProperties(uri, s, s, 1, 1, zone, 10, Duration.ofSeconds(60), "  secret-value  ");
        assertEquals("secret-value", withToken.internalToken(), "앞뒤 공백은 지운다");
        assertTrue(withToken.hasInternalToken());
        assertFalse(withToken.toString().contains("secret-value"), "toString(로그)에 토큰이 찍히지 않는다: " + withToken);
        assertFalse(new AgentChatProperties(uri, s, s, 1, 1, zone, 10, Duration.ofSeconds(60), "   ").hasInternalToken(),
                "공백만 있으면 토큰 없음");
    }
}
