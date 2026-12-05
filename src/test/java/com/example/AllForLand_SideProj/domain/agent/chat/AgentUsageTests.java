package com.example.AllForLand_SideProj.domain.agent.chat;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore;
import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import com.example.AllForLand_SideProj.domain.agent.conversation.MemoryAgentConversationStore;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 10일 차: 남은 질문 수(하루·분당)를 세지 않고 보기, 오늘 토큰 합계·대략 비용, GET /api/agent/usage 응답. */
class AgentUsageTests {

    private static final Principal ALICE = () -> "alice";

    private static AgentChatProperties properties(int perMinute, int perDay) {
        return new AgentChatProperties(URI.create("http://localhost:8000"), Duration.ofSeconds(5), Duration.ofSeconds(30),
                perMinute, perDay, ZoneId.of("Asia/Seoul"), 10);
    }

    @Test
    void rateLimiterStatusDoesNotConsumeAndReportsWhenItFreesUp() {
        var clock = new AgentChatRateLimiterTests.MovableClock();
        var limiter = new AgentChatRateLimiter(2, clock);
        assertEquals(new AgentChatRateLimiter.Status(2, 2, 0), limiter.status("alice"));
        assertEquals(new AgentChatRateLimiter.Status(2, 2, 0), limiter.status("alice"), "보기만 해서는 줄지 않는다");
        limiter.tryAcquire("alice");
        clock.advance(Duration.ofSeconds(20));
        limiter.tryAcquire("alice");
        assertEquals(new AgentChatRateLimiter.Status(2, 0, 40), limiter.status("alice"), "첫 요청이 1분 창을 벗어나는 40초 뒤");
        clock.advance(Duration.ofSeconds(40));
        assertEquals(1, limiter.status("alice").remaining());
        assertEquals(2, limiter.status("bob").remaining(), "사용자마다 따로");
    }

    @Test
    void dailyStatusCountsTodaysQuestionsAndResetsAtLocalMidnight() {
        var clock = new AgentChatRateLimiterTests.MovableClock(); // 2026-12-03T12:00Z = 서울 21:00
        var store = new MemoryAgentConversationStore();
        var limit = new AgentChatDailyLimit(store, properties(10, 2), clock);
        store.create("alice", "c1", "orchestrator", "t", clock.instant());
        store.addMessage("c1", Message.question("어제", Instant.parse("2026-12-02T14:00:00Z"))); // 서울 12-02 23:00
        store.addMessage("c1", Message.question("오늘", clock.instant()));

        var status = limit.status("alice");
        assertEquals(1, status.used());
        assertEquals(1, status.remaining());
        assertEquals(Instant.parse("2026-12-02T15:00:00Z"), status.startOfDay(), "서울 자정");
        assertEquals(Instant.parse("2026-12-03T15:00:00Z"), status.resetsAt());
        assertEquals(0, status.retryAfterSeconds());

        store.addMessage("c1", Message.question("또", clock.instant()));
        status = limit.status("alice");
        assertEquals(0, status.remaining());
        assertEquals(3 * 3600, status.retryAfterSeconds(), "서울 자정까지 3시간");
        assertEquals(limit.retryAfterSeconds("alice"), status.retryAfterSeconds(), "질문을 막는 계산과 같다");
    }

    @Test
    void costUsesConfiguredPricesAndCachedInputRate() {
        var usage = AgentUsageProperties.defaults();
        // 입력 1M(그중 캐시 0) = $0.25, 출력 1M = $2.00
        assertEquals(new BigDecimal("2.250000"), usage.costUsd(1_000_000, 0, 1_000_000));
        // 입력 1M 중 40만이 캐시: 60만*0.25 + 40만*0.025 = 0.15 + 0.01
        assertEquals(new BigDecimal("0.160000"), usage.costUsd(1_000_000, 400_000, 0));
        assertEquals(new BigDecimal("0.000000"), usage.costUsd(0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new AgentUsageProperties("m", new BigDecimal("-1"), BigDecimal.ZERO, BigDecimal.ZERO, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new AgentUsageProperties("m", BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, -5));
    }

    @Test
    void usageEndpointCombinesLimitsTokensBudgetAndPricing() {
        var clock = new AgentChatRateLimiterTests.MovableClock();
        var store = new MemoryAgentConversationStore();
        var props = properties(3, 5);
        var limiter = new AgentChatRateLimiter(props.requestsPerMinute(), clock);
        var budget = new AgentUsageProperties("gpt-5-mini", new BigDecimal("0.25"), new BigDecimal("0.025"), new BigDecimal("2.00"), 20_000);
        var controller = new AgentUsageController(new AgentChatDailyLimit(store, props, clock), limiter, store, budget);

        store.create("alice", "c1", "orchestrator", "t", clock.instant());
        store.addMessage("c1", Message.question("q", clock.instant()));
        var usage = JsonMapper.builder().build().readTree("{\"input_tokens\": 8000, \"output_tokens\": 1000}");
        store.addMessage("c1", new Message(AgentConversationStore.ROLE_ASSISTANT, AgentConversationStore.STATUS_OK, "a",
                List.of(), List.of(), null, clock.instant(), usage));
        limiter.tryAcquire("alice");

        var response = controller.usage(ALICE);
        assertEquals("no-store", response.getHeaders().getCacheControl());
        var body = response.getBody();
        assertNotNull(body);
        assertEquals(new AgentUsageController.Questions(1, 5, 4, Instant.parse("2026-12-03T15:00:00Z"), 0), body.questions());
        assertEquals(new AgentUsageController.PerMinute(3, 2, 0), body.perMinute());
        assertEquals(9000, body.tokensToday().totalTokens());
        assertEquals(1, body.tokensToday().answers());
        assertEquals(new BigDecimal("0.004000"), body.tokensToday().costUsd(), "8000*0.25/1M + 1000*2/1M");
        assertEquals(20_000L, body.dailyTokenBudget());
        assertEquals("gpt-5-mini", body.pricing().model());

        var noBudget = new AgentUsageController(new AgentChatDailyLimit(store, props, clock), limiter, store, AgentUsageProperties.defaults());
        assertNull(noBudget.usage(ALICE).getBody().dailyTokenBudget(), "예산을 정하지 않으면 null(막대 숨김)");
    }

    @Test
    void usageJsonUsesSnakeCaseFields() throws Exception {
        var body = new AgentUsageController.Usage(
                new AgentUsageController.Questions(1, 100, 99, Instant.parse("2026-12-03T15:00:00Z"), 0),
                new AgentUsageController.PerMinute(10, 9, 0),
                new AgentUsageController.Tokens(10, 0, 5, 15, 1, new BigDecimal("0.000013")),
                null,
                new AgentUsageController.Pricing("gpt-5-mini", new BigDecimal("0.25"), new BigDecimal("0.025"), new BigDecimal("2.00")));
        var json = JsonMapper.builder().build().readTree(JsonMapper.builder().build().writeValueAsString(body));
        assertEquals(99, json.path("questions").path("remaining").asInt());
        assertTrue(json.path("questions").has("resets_at"));
        assertTrue(json.path("questions").has("retry_after_seconds"));
        assertEquals(9, json.path("per_minute").path("remaining").asInt());
        assertEquals(15, json.path("tokens_today").path("total_tokens").asInt());
        assertTrue(json.path("tokens_today").has("cost_usd"));
        assertTrue(json.has("daily_token_budget"));
        assertEquals(0.25, json.path("pricing").path("input_per_1m").asDouble());
    }
}
