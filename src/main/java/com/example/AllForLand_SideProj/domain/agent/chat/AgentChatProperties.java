package com.example.AllForLand_SideProj.domain.agent.chat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.time.Duration;

/**
 * 채팅 중계 설정 (application.yml의 geoagent.chat.*).
 *
 * @param aiServerUrl       AI 서버(FastAPI) 주소. 여기에 /chat/stream을 붙여 부른다
 * @param connectTimeout    AI 서버 연결 제한 시간
 * @param responseTimeout   요청을 보낸 뒤 응답 헤더가 올 때까지 기다리는 시간 (스트림 본문 전체 시간이 아님)
 * @param requestsPerMinute 로그인 세션 하나가 1분 동안 보낼 수 있는 질문 수 (OpenAI 비용 보호)
 */
@ConfigurationProperties("geoagent.chat")
public record AgentChatProperties(
        @DefaultValue("http://localhost:8000") URI aiServerUrl,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("30s") Duration responseTimeout,
        @DefaultValue("10") int requestsPerMinute) {

    public AgentChatProperties {
        if (requestsPerMinute < 1) {
            throw new IllegalArgumentException("geoagent.chat.requests-per-minute는 1 이상이어야 합니다.");
        }
    }

    /** AI 서버의 SSE 엔드포인트 주소. 설정값 끝의 / 유무와 관계없이 같은 주소가 된다. */
    public URI streamUri() {
        String base = aiServerUrl.toString().replaceAll("/+$", "");
        return URI.create(base + "/chat/stream");
    }
}
