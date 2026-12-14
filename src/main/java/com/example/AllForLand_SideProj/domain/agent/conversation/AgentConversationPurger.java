package com.example.AllForLand_SideProj.domain.agent.conversation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Instant;

/**
 * 숨긴 대화를 일정 기간 뒤 실제로 지우는 스케줄 작업 (7일 차).
 *
 * <p>5일 차에는 "삭제 = deleted_at만 채움"이었다. 하루 질문 한도가 저장된 질문 수로 세므로, 지운 즉시 행을 없애면
 * 대화를 지웠다 다시 물어 한도를 피할 수 있어서다. 하지만 개인정보 측면에서 영원히 남길 이유는 없으므로
 * 숨긴 지 {@code purge-after}(기본 30일)가 지난 대화와 메시지를 매일 한 번 지운다.
 *
 * <p>하루 한도가 깨지지 않는 이유: 한도는 "오늘 0시(Asia/Seoul) 이후" 질문만 센다. 숨긴 대화는 이어 쓸 수 없으므로
 * (find가 deleted_at을 거른다) 그 질문은 모두 숨긴 시각 즈음(진행 중이던 답변이 있어도 스트림 제한 시간 120초 안)까지의 것이다.
 * 30일 전에 숨긴 대화의 질문은 오늘 0시보다 훨씬 앞이므로 지워도 오늘 질문 수가 줄지 않는다.
 * 설정 실수로 이 보장이 깨지지 않게 purge-after는 최소 2일로 막는다 ({@link AgentConversationRetentionProperties}).
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(AgentConversationRetentionProperties.class)
@ConditionalOnProperty(name = "geoagent.conversations.purge-enabled", havingValue = "true", matchIfMissing = true)
public class AgentConversationPurger {

    private static final Logger log = LoggerFactory.getLogger(AgentConversationPurger.class);

    private final AgentConversationStore store;
    private final AgentConversationRetentionProperties properties;
    private final Clock clock;

    @Autowired
    public AgentConversationPurger(AgentConversationStore store, AgentConversationRetentionProperties properties) {
        this(store, properties, Clock.systemUTC());
    }

    AgentConversationPurger(AgentConversationStore store, AgentConversationRetentionProperties properties, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    /** 매일 정해진 시각에 한 번. 실패해도 다음 날 다시 돈다 (지울 대상은 그대로 남아 있다). */
    @Scheduled(cron = "${geoagent.conversations.purge-cron:0 30 4 * * *}", zone = "${geoagent.conversations.purge-zone:Asia/Seoul}")
    public void purgeScheduled() {
        try {
            purge();
        } catch (RuntimeException e) {
            log.warn("숨긴 대화 정리 실패: {}", e.toString());
        }
    }

    /** 숨긴 지 purge-after가 지난 대화를 지우고 지운 수를 돌려준다. */
    public int purge() {
        Instant cutoff = clock.instant().minus(properties.purgeAfter());
        int removed = store.purgeDeletedBefore(cutoff);
        if (removed > 0) {
            log.info("숨긴 지 {}일이 지난 대화 {}개를 지웠습니다 (기준 {}).", properties.purgeAfter().toDays(), removed, cutoff);
        }
        return removed;
    }
}
