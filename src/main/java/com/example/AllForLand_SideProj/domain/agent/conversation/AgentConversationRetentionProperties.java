package com.example.AllForLand_SideProj.domain.agent.conversation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * 숨긴 대화 정리 설정 (application.yml의 geoagent.conversations.*, 7일 차).
 *
 * @param purgeEnabled 정리 작업을 켤지. 끄면 숨긴 대화가 계속 남는다(5일 차 동작)
 * @param purgeAfter   숨긴 뒤 이만큼 지나면 실제로 지운다. 하루 질문 한도가 오늘 질문만 세므로 최소 2일로 제한한다
 *
 * 정리 시각은 geoagent.conversations.purge-cron(기본 "0 30 4 * * *" = 매일 04:30)과 purge-zone(기본 Asia/Seoul)으로 바꾼다.
 * 이 둘은 {@link AgentConversationPurger}의 @Scheduled가 직접 읽는다.
 */
@ConfigurationProperties("geoagent.conversations")
public record AgentConversationRetentionProperties(
        @DefaultValue("true") boolean purgeEnabled,
        @DefaultValue("30d") Duration purgeAfter) {

    /** 하루 한도(오늘 0시 이후 질문 수)를 지키는 최소 보관 기간. 시간대 차이·진행 중이던 답변을 넉넉히 덮는다. */
    public static final Duration MIN_PURGE_AFTER = Duration.ofDays(2);

    public AgentConversationRetentionProperties {
        if (purgeAfter == null || purgeAfter.compareTo(MIN_PURGE_AFTER) < 0) {
            throw new IllegalArgumentException("geoagent.conversations.purge-after는 2일(2d) 이상이어야 합니다.");
        }
    }
}
