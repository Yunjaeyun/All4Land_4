package com.example.AllForLand_SideProj.domain.agent.chat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.time.Duration;
import java.time.ZoneId;

/**
 * 채팅 중계 설정 (application.yml의 geoagent.chat.*).
 *
 * @param aiServerUrl       AI 서버(FastAPI) 주소. 여기에 /chat/stream을 붙여 부른다
 * @param connectTimeout    AI 서버 연결 제한 시간
 * @param responseTimeout   요청을 보낸 뒤 응답 헤더가 올 때까지 기다리는 시간 (스트림 본문 전체 시간이 아님)
 * @param requestsPerMinute 사용자(로그인 ID) 한 명이 1분 동안 보낼 수 있는 질문 수 (OpenAI 비용 보호)
 * @param requestsPerDay    사용자 한 명이 하루(dailyLimitZone 자정 기준) 보낼 수 있는 질문 수. 저장된 질문 수로 센다 (5일 차)
 * @param dailyLimitZone    하루 한도의 날짜 기준 시간대
 * @param historyMessages   이어 묻는 질문에 AI 서버로 함께 보낼 최근 메시지 수 (질문·답 합계, 0이면 보내지 않음, 최대 40)
 * @param streamTimeout     (7일 차) SSE 본문 전체 제한 시간. 스트림이 열린 뒤 이 시간이 지나도 done/error가 없으면
 *                          AI 서버 연결을 닫고 error 이벤트로 끝낸다. AI 서버의 LLM 제한(60초)·도구 한도보다 넉넉하게
 * @param internalToken     (7일 차) AI 서버로 보내는 내부 토큰(X-Internal-Token). AI 서버의 GEOAGENT_INTERNAL_TOKEN과 같은 값.
 *                          비어 있으면 보내지 않는다(로컬 개발). toString에 찍히지 않는다
 */
@ConfigurationProperties("geoagent.chat")
public record AgentChatProperties(
        @DefaultValue("http://localhost:8000") URI aiServerUrl,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("30s") Duration responseTimeout,
        @DefaultValue("10") int requestsPerMinute,
        @DefaultValue("100") int requestsPerDay,
        @DefaultValue("Asia/Seoul") ZoneId dailyLimitZone,
        @DefaultValue("10") int historyMessages,
        @DefaultValue("300s") Duration streamTimeout,
        @DefaultValue("") String internalToken) {

    /** AI 서버 ChatRequest.history 한도 (ai-server/geoagent/schemas.py와 맞춘다). */
    public static final int MAX_HISTORY_MESSAGES = 40;
    public static final int MAX_HISTORY_CONTENT = 8000;

    @ConstructorBinding
    public AgentChatProperties {
        if (requestsPerMinute < 1) {
            throw new IllegalArgumentException("geoagent.chat.requests-per-minute는 1 이상이어야 합니다.");
        }
        if (requestsPerDay < 1) {
            throw new IllegalArgumentException("geoagent.chat.requests-per-day는 1 이상이어야 합니다.");
        }
        if (historyMessages < 0 || historyMessages > MAX_HISTORY_MESSAGES) {
            throw new IllegalArgumentException("geoagent.chat.history-messages는 0~" + MAX_HISTORY_MESSAGES + " 사이여야 합니다.");
        }
        if (streamTimeout == null || streamTimeout.isNegative() || streamTimeout.isZero()) {
            throw new IllegalArgumentException("geoagent.chat.stream-timeout은 0보다 커야 합니다.");
        }
        internalToken = internalToken == null ? "" : internalToken.strip();
    }

    /** 테스트·기존 코드용: 5일 차 설정 + 7일 차 기본값(전체 시간 300초, 내부 토큰 없음). */
    public AgentChatProperties(URI aiServerUrl, Duration connectTimeout, Duration responseTimeout, int requestsPerMinute,
                               int requestsPerDay, ZoneId dailyLimitZone, int historyMessages) {
        this(aiServerUrl, connectTimeout, responseTimeout, requestsPerMinute, requestsPerDay, dailyLimitZone, historyMessages,
                Duration.ofSeconds(300), "");
    }

    /** 테스트·기존 코드용: 4일 차 설정 + 5일 차·7일 차 기본값. */
    public AgentChatProperties(URI aiServerUrl, Duration connectTimeout, Duration responseTimeout, int requestsPerMinute) {
        this(aiServerUrl, connectTimeout, responseTimeout, requestsPerMinute, 100, ZoneId.of("Asia/Seoul"), 10);
    }

    public boolean hasInternalToken() {
        return !internalToken.isEmpty();
    }

    /** 내부 토큰 값이 로그·오류 메시지에 찍히지 않게 가린다. */
    @Override
    public String toString() {
        return "AgentChatProperties[aiServerUrl=" + aiServerUrl + ", connectTimeout=" + connectTimeout
                + ", responseTimeout=" + responseTimeout + ", requestsPerMinute=" + requestsPerMinute
                + ", requestsPerDay=" + requestsPerDay + ", dailyLimitZone=" + dailyLimitZone
                + ", historyMessages=" + historyMessages + ", streamTimeout=" + streamTimeout
                + ", internalToken=" + (hasInternalToken() ? "****" : "(none)") + "]";
    }

    /** AI 서버의 SSE 엔드포인트 주소. 설정값 끝의 / 유무와 관계없이 같은 주소가 된다. */
    public URI streamUri() {
        String base = aiServerUrl.toString().replaceAll("/+$", "");
        return URI.create(base + "/chat/stream");
    }
}
