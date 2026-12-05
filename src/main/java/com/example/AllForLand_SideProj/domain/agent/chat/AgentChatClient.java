package com.example.AllForLand_SideProj.domain.agent.chat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 서버 POST /chat/stream 호출기. 응답 본문을 InputStream으로 돌려주어 컨트롤러가 받는 대로 브라우저에 흘려보낸다.
 * JDK HttpClient를 쓰는 이유: 응답 헤더(상태 코드)를 먼저 받고 본문은 나중에 조금씩 읽을 수 있어서
 * "스트림 시작 전 오류(422/404/503)"와 "SSE 본문"을 구분해 중계하기 쉽다.
 */
@Configuration
@EnableConfigurationProperties(AgentChatProperties.class)
public class AgentChatClient {

    /** 7일 차: Spring → AI 서버 내부 토큰 헤더. ai-server/geoagent/api.py의 INTERNAL_TOKEN_HEADER와 같다. */
    public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    private static final Logger log = LoggerFactory.getLogger(AgentChatClient.class);

    private final AgentChatProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public AgentChatClient(AgentChatProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        if (!properties.hasInternalToken()) {
            log.warn("GEOAGENT_INTERNAL_TOKEN이 비어 있어 AI 서버에 내부 토큰을 보내지 않습니다. 로컬 개발용 설정입니다. "
                    + "운영에서는 AI 서버와 같은 값을 넣으세요.");
        }
    }

    /**
     * 요청을 보내고 응답 헤더까지 기다린다. 연결 실패·헤더 시간 초과는 IOException으로 던진다.
     * 돌려받은 응답의 본문(InputStream)은 호출한 쪽이 반드시 닫아야 한다.
     */
    public HttpResponse<InputStream> openStream(String message, String sessionId, String agent)
            throws IOException, InterruptedException {
        return openStream(message, sessionId, agent, List.of());
    }

    /**
     * history: 저장된 이전 대화({role, content}, 오래된 것부터). 비어 있으면 본문에 넣지 않는다.
     * AI 서버는 그 세션의 메모리가 비어 있을 때만 history를 쓰고, 이미 있으면 무시한다 (서버 재시작 대비, 5일 차).
     */
    public HttpResponse<InputStream> openStream(String message, String sessionId, String agent,
                                                List<Map<String, String>> history)
            throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("session_id", sessionId);
        if (agent != null && !agent.isBlank()) {
            body.put("agent", agent);
        }
        if (history != null && !history.isEmpty()) {
            body.put("history", history);
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(properties.streamUri())
                .timeout(properties.responseTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        if (properties.hasInternalToken()) {
            request.header(INTERNAL_TOKEN_HEADER, properties.internalToken());
        }
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    }
}
