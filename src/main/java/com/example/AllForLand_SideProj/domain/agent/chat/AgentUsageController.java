package com.example.AllForLand_SideProj.domain.agent.chat;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore;
import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.TokenTotals;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.Instant;

/**
 * (10일 차) 내 사용량: 오늘 남은 질문(하루 한도), 지금 분당 한도, 오늘 쓴 토큰과 대략 비용, 하루 토큰 예산.
 * 채팅 패널이 열릴 때·답변이 끝날 때·429를 받았을 때 부른다. 아무것도 세지 않는다(GET).
 *
 * <pre>
 * GET /api/agent/usage →
 * { "questions": {"used": 3, "limit": 100, "remaining": 97, "resets_at": "...", "retry_after_seconds": 0},
 *   "per_minute": {"limit": 10, "remaining": 10, "retry_after_seconds": 0},
 *   "tokens_today": {"input_tokens": 9000, "cached_input_tokens": 0, "output_tokens": 1500, "total_tokens": 10500,
 *                    "answers": 3, "cost_usd": 0.00525},
 *   "daily_token_budget": 200000 | null,
 *   "pricing": {"model": "gpt-5-mini", "input_per_1m": 0.25, "cached_input_per_1m": 0.025, "output_per_1m": 2.00} }
 * </pre>
 * OpenAI 계정 잔액은 넣지 않는다: 프로젝트 API 키로는 결제·잔액 정보를 조회할 수 없다(day10-work-log.md).
 */
@RestController
@EnableConfigurationProperties(AgentUsageProperties.class)
public class AgentUsageController {

    private final AgentChatDailyLimit dailyLimit;
    private final AgentChatRateLimiter rateLimiter;
    private final AgentConversationStore store;
    private final AgentUsageProperties usage;

    public AgentUsageController(AgentChatDailyLimit dailyLimit, AgentChatRateLimiter rateLimiter,
                                AgentConversationStore store, AgentUsageProperties usage) {
        this.dailyLimit = dailyLimit;
        this.rateLimiter = rateLimiter;
        this.store = store;
        this.usage = usage;
    }

    public record Questions(long used, int limit, long remaining,
                            @JsonProperty("resets_at") Instant resetsAt,
                            @JsonProperty("retry_after_seconds") long retryAfterSeconds) {
    }

    public record PerMinute(int limit, int remaining, @JsonProperty("retry_after_seconds") long retryAfterSeconds) {
    }

    public record Tokens(@JsonProperty("input_tokens") long inputTokens,
                         @JsonProperty("cached_input_tokens") long cachedInputTokens,
                         @JsonProperty("output_tokens") long outputTokens,
                         @JsonProperty("total_tokens") long totalTokens,
                         long answers,
                         @JsonProperty("cost_usd") BigDecimal costUsd) {
    }

    public record Pricing(String model,
                          @JsonProperty("input_per_1m") BigDecimal inputPer1m,
                          @JsonProperty("cached_input_per_1m") BigDecimal cachedInputPer1m,
                          @JsonProperty("output_per_1m") BigDecimal outputPer1m) {
    }

    public record Usage(Questions questions,
                        @JsonProperty("per_minute") PerMinute perMinute,
                        @JsonProperty("tokens_today") Tokens tokensToday,
                        @JsonProperty("daily_token_budget") Long dailyTokenBudget,
                        Pricing pricing) {
    }

    @GetMapping("/api/agent/usage")
    public ResponseEntity<Usage> usage(Principal principal) {
        String loginId = principal.getName();
        AgentChatDailyLimit.Status day = dailyLimit.status(loginId);
        AgentChatRateLimiter.Status minute = rateLimiter.status(loginId);
        TokenTotals tokens = store.tokensSince(loginId, day.startOfDay());
        Usage body = new Usage(
                new Questions(day.used(), day.limit(), day.remaining(), day.resetsAt(), day.retryAfterSeconds()),
                new PerMinute(minute.limit(), minute.remaining(), minute.retryAfterSeconds()),
                new Tokens(tokens.inputTokens(), tokens.cachedInputTokens(), tokens.outputTokens(), tokens.totalTokens(),
                        tokens.answers(), usage.costUsd(tokens.inputTokens(), tokens.cachedInputTokens(), tokens.outputTokens())),
                usage.dailyTokenBudget() > 0 ? usage.dailyTokenBudget() : null,
                new Pricing(usage.model(), usage.inputPricePer1m(), usage.cachedInputPricePer1m(), usage.outputPricePer1m()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
