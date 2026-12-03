package com.example.AllForLand_SideProj.domain.agent.chat;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 브라우저 → Spring → AI 서버 채팅 중계 (명세: docs/geoagent/agent-stream-api.md).
 *
 * <ul>
 *   <li>로그인 사용자만 (SecurityConfig), 쓰기 요청이므로 CSRF 토큰 필요 (csrf.js)</li>
 *   <li>로그인 세션당 분당 N회 (geoagent.chat.requests-per-minute), 넘으면 429 + Retry-After</li>
 *   <li>AI 서버의 SSE 본문을 바꾸지 않고 받는 대로 흘려보낸다. 스트림 시작 전 오류(404/422/503)는 상태·본문 그대로 전달</li>
 *   <li>AI 대화 ID(session_id)는 이 HTTP 세션이 시작한 것만 이어 쓸 수 있다. 다른 사람의 대화를 읽지 못하게 하기 위해서다</li>
 * </ul>
 *
 * 스트림은 요청 스레드에서 동기로 복사한다. 비동기(StreamingResponseBody)로 하면 서블릿 비동기 제한 시간(기본 30초)에
 * 도구를 여러 번 부르는 긴 답변이 끊길 수 있어서다. 대신 질문 하나가 끝날 때까지 요청 스레드 하나를 쓴다.
 */
@RestController
@RequestMapping("/api/agent/chat")
public class AgentChatController {

    static final String SESSIONS_ATTRIBUTE = AgentChatController.class.getName() + ".sessions";
    static final int MAX_SESSIONS_PER_LOGIN = 50;
    private static final int MAX_ERROR_BODY_BYTES = 64 * 1024;
    private static final Logger log = LoggerFactory.getLogger(AgentChatController.class);

    private final AgentChatClient client;
    private final AgentChatRateLimiter rateLimiter;
    private final ObjectMapper objectMapper;

    public AgentChatController(AgentChatClient client, AgentChatRateLimiter rateLimiter, ObjectMapper objectMapper) {
        this.client = client;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
    }

    @PostMapping(path = "/stream", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void stream(@Valid @RequestBody AgentChatRequest request,
                       HttpServletRequest servletRequest,
                       HttpServletResponse response) throws IOException {
        HttpSession session = servletRequest.getSession();
        long retryAfter = rateLimiter.tryAcquire(session.getId());
        if (retryAfter > 0) {
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            writeJson(response, 429, "질문이 너무 많아요. " + retryAfter + "초 뒤에 다시 시도해 주세요.");
            return;
        }

        String sessionId = ownedSessionId(session, request.sessionId());
        HttpResponse<InputStream> upstream;
        try {
            upstream = client.openStream(request.message().strip(), sessionId, request.agent());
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
            relayStream(response, body);
        }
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

    /** SSE 본문을 받는 대로 쓰고 바로 flush한다. 버퍼에 모아 두면 화면에 단계·토큰이 한꺼번에 나타난다. */
    private void relayStream(HttpServletResponse response, InputStream body) {
        response.setStatus(200);
        response.setContentType("text/event-stream");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        OutputStream out = null;
        try {
            out = response.getOutputStream();
            response.flushBuffer();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = body.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                out.flush();
            }
        } catch (IOException e) {
            // AI 서버가 도중에 끊겼거나 브라우저가 창을 닫았다. 브라우저가 아직 있으면 error 이벤트로 끝을 알린다.
            log.info("채팅 스트림 중단: {}", e.toString());
            writeStreamError(out);
        }
    }

    private void writeStreamError(OutputStream out) {
        if (out == null) {
            return;
        }
        try {
            String frame = "\n\nevent: error\ndata: "
                    + objectMapper.writeValueAsString(Map.of("message", "AI 분석 서버와의 연결이 끊겼습니다. 다시 시도해 주세요."))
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

    /**
     * 이 HTTP 세션이 시작한 AI 대화 ID면 그대로 쓰고, 없거나 모르는 ID면 새로 만든다.
     * 모르는 ID를 오류로 막지 않고 새 대화로 시작하는 이유: AI 서버만 다시 켜진 경우처럼 화면이 옛 ID를 들고 있어도
     * 사용자는 그냥 새 대화로 이어 쓸 수 있어야 해서다. 새 ID는 SSE session 이벤트로 화면에 전달된다.
     */
    static String ownedSessionId(HttpSession session, String requested) {
        synchronized (WebUtils.getSessionMutex(session)) {
            @SuppressWarnings("unchecked")
            Set<String> owned = (Set<String>) session.getAttribute(SESSIONS_ATTRIBUTE);
            if (owned == null) {
                owned = new LinkedHashSet<>();
            }
            if (requested != null && owned.contains(requested)) {
                return requested;
            }
            String created = UUID.randomUUID().toString();
            owned.add(created);
            if (owned.size() > MAX_SESSIONS_PER_LOGIN) {
                Iterator<String> oldest = owned.iterator();
                oldest.next();
                oldest.remove();
            }
            // 다시 넣어야 세션 저장소(예: Spring Session)가 바뀐 값을 저장한다
            session.setAttribute(SESSIONS_ATTRIBUTE, owned);
            return created;
        }
    }
}
