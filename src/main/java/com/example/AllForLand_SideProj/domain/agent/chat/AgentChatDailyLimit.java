package com.example.AllForLand_SideProj.domain.agent.chat;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 사용자별 하루 질문 한도 (5일 차). 따로 세지 않고 **저장된 질문(role=user) 수**를 센다.
 * DB에 있으므로 서버를 다시 켜도, 서버가 여러 대여도, 다시 로그인해도 같은 값이다. 대화를 지워도 줄지 않는다(숨김 삭제).
 * 스트림을 열기 전에 실패한 요청은 질문이 저장되지 않으므로 세지 않는다.
 * 한계: 확인과 저장 사이에 동시 요청이 들어오면 한도를 몇 건 넘을 수 있다 (분당 제한이 함께 막는다).
 */
@Component
public class AgentChatDailyLimit {

    private final AgentConversationStore store;
    private final AgentChatProperties properties;
    private final Clock clock;

    @Autowired
    public AgentChatDailyLimit(AgentConversationStore store, AgentChatProperties properties) {
        this(store, properties, Clock.systemUTC());
    }

    AgentChatDailyLimit(AgentConversationStore store, AgentChatProperties properties, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * (10일 차) 오늘 쓴 질문 수·남은 수와 다음 자정(초기화 시각). 세지 않고 보기만 한다.
     * retryAfterSeconds: 다 썼으면 초기화까지 남은 초, 아니면 0.
     */
    public record Status(long used, int limit, long remaining, Instant startOfDay, Instant resetsAt, long retryAfterSeconds) {
    }

    public Status status(String loginId) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, properties.dailyLimitZone());
        Instant startOfDay = today.atStartOfDay(properties.dailyLimitZone()).toInstant();
        Instant tomorrow = today.plusDays(1).atStartOfDay(properties.dailyLimitZone()).toInstant();
        long used = store.countQuestionsSince(loginId, startOfDay);
        long remaining = Math.max(0, properties.requestsPerDay() - used);
        long retry = remaining > 0 ? 0 : Math.max(1, (Duration.between(now, tomorrow).toMillis() + 999) / 1000);
        return new Status(used, properties.requestsPerDay(), remaining, startOfDay, tomorrow, retry);
    }

    int limit() {
        return properties.requestsPerDay();
    }

    /** 오늘 더 물을 수 있으면 0, 한도를 다 썼으면 다음 자정까지 남은 초(1 이상). */
    long retryAfterSeconds(String loginId) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, properties.dailyLimitZone());
        Instant startOfDay = today.atStartOfDay(properties.dailyLimitZone()).toInstant();
        if (store.countQuestionsSince(loginId, startOfDay) < properties.requestsPerDay()) {
            return 0;
        }
        Instant tomorrow = today.plusDays(1).atStartOfDay(properties.dailyLimitZone()).toInstant();
        return Math.max(1, (Duration.between(now, tomorrow).toMillis() + 999) / 1000);
    }
}
