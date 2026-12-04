package com.example.AllForLand_SideProj.domain.agent.chat;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore;
import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Conversation;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 브라우저 → Spring → AI 서버 채팅 중계 (명세: docs/geoagent/agent-stream-api.md).
 *
 * <ul>
 *   <li>로그인 사용자만 (SecurityConfig), 쓰기 요청이므로 CSRF 토큰 필요 (csrf.js)</li>
 *   <li>사용자(로그인 ID)당 분당 N회(메모리) + 하루 M회(저장된 질문 수), 넘으면 429 + Retry-After</li>
 *   <li>AI 서버의 SSE 본문을 바꾸지 않고 받는 대로 흘려보낸다. 스트림 시작 전 오류(404/422/503)는 상태·본문 그대로 전달</li>
 *   <li>대화 ID(session_id)는 **그 사용자의 저장된 대화**만 이어 쓸 수 있다(5일 차, DB). 남의 ID·모르는 ID는 새 대화로 바꾼다</li>
 *   <li>이어 묻는 질문에는 저장된 최근 메시지를 history로 함께 보낸다. AI 서버가 재시작돼 기억을 잃었을 때 맥락을 되살린다</li>
 *   <li>중계하는 이벤트를 옆에서 읽어 질문·답변을 대화 기록에 저장한다 ({@link AgentChatTurn})</li>
 * </ul>
 *
 * 스트림은 요청 스레드에서 동기로 복사한다. 비동기(StreamingResponseBody)로 하면 서블릿 비동기 제한 시간(기본 30초)에
 * 도구를 여러 번 부르는 긴 답변이 끊길 수 있어서다. 대신 질문 하나가 끝날 때까지 요청 스레드 하나를 쓴다.
 */
@RestController
@RequestMapping("/api/agent/chat")
public class AgentChatController {

    static final String UPSTREAM_BROKEN = "AI 분석 서버와의 연결이 끊겼습니다. 다시 시도해 주세요.";
    static final String CLIENT_GONE = "답변을 받는 도중 화면 연결이 끊겨 답변이 저장되지 않았습니다.";
    private static final int MAX_ERROR_BODY_BYTES = 64 * 1024;
    private static final Logger log = LoggerFactory.getLogger(AgentChatController.class);

    private final AgentChatClient client;
    private final AgentChatRateLimiter rateLimiter;
    private final AgentChatDailyLimit dailyLimit;
    private final AgentConversationStore store;
    private final AgentChatProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public AgentChatController(AgentChatClient client, AgentChatRateLimiter rateLimiter, AgentChatDailyLimit dailyLimit,
                               AgentConversationStore store, AgentChatProperties properties, ObjectMapper objectMapper) {
        this(client, rateLimiter, dailyLimit, store, properties, objectMapper, Clock.systemUTC());
    }

    AgentChatController(AgentChatClient client, AgentChatRateLimiter rateLimiter, AgentChatDailyLimit dailyLimit,
                        AgentConversationStore store, AgentChatProperties properties, ObjectMapper objectMapper, Clock clock) {
        this.client = client;
        this.rateLimiter = rateLimiter;
        this.dailyLimit = dailyLimit;
        this.store = store;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @PostMapping(path = "/stream", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void stream(@Valid @RequestBody AgentChatRequest request,
                       Principal principal,
                       HttpServletResponse response) throws IOException {
        String loginId = principal.getName();
        long retryAfter = rateLimiter.tryAcquire(loginId);
        if (retryAfter > 0) {
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            writeJson(response, 429, "질문이 너무 많아요. " + retryAfter + "초 뒤에 다시 시도해 주세요.");
            return;
        }
        long untilTomorrow = dailyLimit.retryAfterSeconds(loginId);
        if (untilTomorrow > 0) {
            response.setHeader("Retry-After", String.valueOf(untilTomorrow));
            writeJson(response, 429, "오늘 질문 한도(" + dailyLimit.limit() + "회)를 다 썼어요. 내일 다시 이용해 주세요.");
            return;
        }

        String message = request.message().strip();
        Optional<Conversation> owned = ownedConversation(loginId, request);
        String sessionId = owned.map(Conversation::id).orElseGet(() -> UUID.randomUUID().toString());
        String agent = owned.map(Conversation::agent).orElse(request.agent());
        List<Map<String, String>> history = owned.isPresent() && properties.historyMessages() > 0
                ? AgentChatTurn.history(store.recentMessages(sessionId, properties.historyMessages() * 2 + 4),
                        properties.historyMessages(), AgentChatProperties.MAX_HISTORY_CONTENT)
                : List.of();

        HttpResponse<InputStream> upstream;
        try {
            upstream = client.openStream(message, sessionId, agent, history);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            writeJson(response, 503, "AI 서버 요청이 중단되었습니다. 다시 시도해 주세요.");
            return;
        } catch (IOException e) {
            log.warn("AI 서버 연결 실패: {}", e.toString());
            writeJson(response, 502, "AI 분석 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.");
            return;
        }

        try (InputStream body = upstream.body()) {
            if (upstream.statusCode() != 200) {
                relayError(response, upstream, body);
                return;
            }
            var turn = new AgentChatTurn(store, objectMapper, clock, loginId, sessionId, owned.isPresent(), message, agent);
            relayStream(response, body, turn);
        }
    }

    /**
     * 이 사용자의 저장된 대화면 이어 쓰고, 없거나 남의 ID·지운 대화면 새 대화로 시작한다 (빈 Optional).
     * 모르는 ID를 오류로 막지 않는 이유: 화면이 지운 대화 ID를 들고 있어도 사용자는 그냥 새 대화로 이어 쓸 수 있어야 해서다.
     * 새 ID는 SSE session 이벤트로 화면에 전달된다. 다른 에이전트를 고르면 대화를 나눈다 (AI 서버도 에이전트별로 기억한다).
     */
    private Optional<Conversation> ownedConversation(String loginId, AgentChatRequest request) {
        if (request.sessionId() == null || request.sessionId().isBlank()) {
            return Optional.empty();
        }
        return store.find(loginId, request.sessionId())
                .filter(c -> request.agent() == null || request.agent().equals(c.agent()));
    }

    /** 스트림 시작 전 오류: 상태 코드와 JSON 본문({"detail": …})을 그대로 돌려준다. */
    private void relayError(HttpServletResponse response, HttpResponse<InputStream> upstream, InputStream body) throws IOException {
        int status = upstream.statusCode();
        byte[] bytes = body.readNBytes(MAX_ERROR_BODY_BYTES);
        String contentType = upstream.headers().firstValue("content-type").orElse("");
        if (bytes.length == 0 || !contentType.startsWith(MediaType.APPLICATION_JSON_VALUE)) {
            writeJson(response, status >= 500 ? 502 : status, "AI 분석 서버 오류입니다 (HTTP " + status + ").");
            return;
        }
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getOutputStream().write(bytes);
    }

    /**
     * SSE 본문을 받는 대로 쓰고 바로 flush한다. 버퍼에 모아 두면 화면에 단계·토큰이 한꺼번에 나타난다.
     * 같은 바이트를 {@link SseEventTap}에 먼저 넣어 질문·답변을 저장한다 (done이 화면에 닿기 전에 저장이 끝난다).
     */
    private void relayStream(HttpServletResponse response, InputStream body, AgentChatTurn turn) {
        response.setStatus(200);
        response.setContentType("text/event-stream");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        var tap = new SseEventTap(turn);
        OutputStream out;
        try {
            out = response.getOutputStream();
            response.flushBuffer();
        } catch (IOException e) {
            turn.fail(CLIENT_GONE);
            return;
        }
        byte[] buffer = new byte[8192];
        while (true) {
            int read;
            try {
                read = body.read(buffer);
            } catch (IOException e) {
                // AI 서버가 도중에 끊겼다. 브라우저가 아직 있으면 error 이벤트로 끝을 알린다.
                log.info("채팅 스트림 중단 (AI 서버): {}", e.toString());
                if (!turn.finished()) {
                    turn.fail(UPSTREAM_BROKEN);
                    writeStreamError(out);
                }
                return;
            }
            if (read == -1) {
                break;
            }
            tap.feed(buffer, 0, read);
            try {
                out.write(buffer, 0, read);
                out.flush();
            } catch (IOException e) {
                // 브라우저가 먼저 떠났다(창 닫기·멈추기). AI 서버 스트림은 try-with-resources로 닫힌다.
                log.info("채팅 스트림 중단 (브라우저): {}", e.toString());
                turn.fail(CLIENT_GONE);
                return;
            }
        }
        if (!turn.finished()) {
            // done/error 없이 끝났다: 화면(stream.js)은 "연결이 끊겼어요"를 띄운다. 기록에도 실패로 남긴다.
            turn.fail(UPSTREAM_BROKEN);
        }
    }

    private void writeStreamError(OutputStream out) {
        if (out == null) {
            return;
        }
        try {
            String frame = "\n\nevent: error\ndata: "
                    + objectMapper.writeValueAsString(Map.of("message", UPSTREAM_BROKEN))
                    + "\n\n";
            out.write(frame.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException | RuntimeException ignored) {
            // 브라우저도 이미 떠났다
        }
    }

    private void writeJson(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getOutputStream().write(objectMapper.writeValueAsBytes(Map.of("message", message)));
    }
}
