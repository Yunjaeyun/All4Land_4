package com.example.AllForLand_SideProj;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 브라우저 → Spring(/api/agent/chat/stream) → 가짜 AI 서버(/chat/stream) 중계를 실제 HTTP로 검증한다.
 * 가짜 AI 서버는 JDK HttpServer로 띄우고, 명세(docs/geoagent/agent-stream-api.md)와 같은 SSE를 보낸다.
 * DB가 필요 없도록 map-only 프로필(대화 기록은 MemoryAgentConversationStore) + 테스트 전용 로그인 사용자를 쓴다.
 * 호출 제한이 사용자 기준(5일 차)이라 테스트마다 다른 사용자로 로그인한다 (ChatTestUsers).
 * 7일 차: 가짜 AI 서버도 실제처럼 내부 토큰(X-Internal-Token)을 검사한다 — 모든 테스트가 Spring이 토큰을 보내는지 함께 확인한다.
 * 스트림 전체 제한 시간은 테스트용으로 2초.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AgentChatRelayIntegrationTests.ChatTestUsers.class)
@ActiveProfiles("map-only")
class AgentChatRelayIntegrationTests {

    private static final String PATH = "/api/agent/chat/stream";
    private static final String CONVERSATIONS = "/api/agent/conversations";
    private static final int LIMIT = 6;
    private static final Pattern SESSION_ID = Pattern.compile("\"session_id\"\\s*:\\s*\"([^\"]+)\"");
    private static final String TOKEN = "relay-test-token";
    private static final int STREAM_TIMEOUT_SECONDS = 2;

    private static final HttpServer AI = startFakeAiServer();
    private static final LinkedBlockingQueue<String> RECEIVED = new LinkedBlockingQueue<>();
    private static volatile CountDownLatch release = new CountDownLatch(0);
    private static volatile CountDownLatch stall = new CountDownLatch(0);

    @DynamicPropertySource
    static void aiServer(DynamicPropertyRegistry registry) {
        registry.add("geoagent.chat.ai-server-url", () -> "http://localhost:" + AI.getAddress().getPort() + "/");
        registry.add("geoagent.chat.requests-per-minute", () -> LIMIT);
        registry.add("geoagent.chat.internal-token", () -> TOKEN);
        registry.add("geoagent.chat.stream-timeout", () -> STREAM_TIMEOUT_SECONDS + "s");
    }

    @AfterAll
    static void stopAi() {
        AI.stop(0);
    }

    @Autowired
    private Environment environment;

    @BeforeEach
    void reset() {
        RECEIVED.clear();
        release = new CountDownLatch(0);
        stall = new CountDownLatch(0);
    }

    private BrowserSession anonymous() {
        return new BrowserSession(environment.getProperty("local.server.port", Integer.class));
    }

    /** 새 사용자로 로그인한다. 같은 사용자의 다른 로그인 세션이 필요하면 loggedInAs(같은 이름). */
    private BrowserSession loggedIn() throws Exception {
        return loggedInAs("chat-user-" + UUID.randomUUID());
    }

    private BrowserSession loggedInAs(String username) throws Exception {
        var session = anonymous();
        session.login(username, ChatTestUsers.PASSWORD);
        return session;
    }

    /** chat-user-로 시작하는 아무 이름이나 같은 비밀번호로 로그인되는 테스트 사용자. */
    @TestConfiguration
    static class ChatTestUsers {
        static final String PASSWORD = "chat-test-password";

        @Bean
        UserDetailsService chatTestUsers(PasswordEncoder passwordEncoder) {
            String encoded = passwordEncoder.encode(PASSWORD);
            return username -> {
                if (!username.startsWith("chat-user-")) {
                    throw new UsernameNotFoundException(username);
                }
                return User.withUsername(username).password(encoded).roles("USER").build();
            };
        }
    }

    private static String sessionIdOf(String json) {
        Matcher matcher = SESSION_ID.matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    @Test
    void onlyLoggedInUsersWithCsrfTokenReachTheAiServer() throws Exception {
        try (var anonymous = anonymous(); var user = loggedIn()) {
            assertEquals(401, anonymous.sendJson("POST", PATH, "{\"message\":\"안녕\"}").statusCode());
            assertEquals(403, user.postJsonWithoutCsrf(PATH, "{\"message\":\"안녕\"}").statusCode());
            // 같은 경로라도 GET 등 다른 메서드는 여전히 막힌다 (/api/agent/** denyAll)
            assertNotEquals(200, user.get(PATH).statusCode());
        }
        assertTrue(RECEIVED.isEmpty(), "거부된 요청은 AI 서버로 가지 않는다");
    }

    @Test
    void relaysTheSseStreamUnchangedAndForwardsTheRequest() throws Exception {
        try (var user = loggedIn()) {
            var response = user.sendJson("POST", PATH, "{\"message\":\"  안전한 동네 알려줘  \",\"agent\":\"geo-agent\"}");
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream"));
            assertEquals("no-cache", response.headers().firstValue("cache-control").orElse(""));

            String forwarded = RECEIVED.poll(5, TimeUnit.SECONDS);
            assertNotNull(forwarded);
            assertTrue(forwarded.contains("\"message\":\"안전한 동네 알려줘\""), forwarded);
            assertTrue(forwarded.contains("\"agent\":\"geo-agent\""), forwarded);
            String sessionId = sessionIdOf(forwarded);
            assertDoesNotThrow(() -> UUID.fromString(sessionId), "Spring이 새 대화 ID를 만든다");
            assertEquals(sampleStream(sessionId), response.body(), "SSE 본문을 한 글자도 바꾸지 않는다");
        }
    }

    @Test
    void conversationIdsCanOnlyBeReusedByTheUserWhoStartedThem() throws Exception {
        String ownerName = "chat-user-" + UUID.randomUUID();
        try (var owner = loggedInAs(ownerName); var sameUserElsewhere = loggedInAs(ownerName); var other = loggedIn()) {
            owner.sendJson("POST", PATH, "{\"message\":\"첫 질문\"}");
            String started = sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS));

            owner.sendJson("POST", PATH, "{\"message\":\"이어서\",\"session_id\":\"" + started + "\"}");
            assertEquals(started, sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS)), "자기 대화는 이어진다");

            // 5일 차: 소유는 로그인 세션이 아니라 사용자 기준이다 (다시 로그인하거나 다른 창에서도 이어 쓴다)
            sameUserElsewhere.sendJson("POST", PATH, "{\"message\":\"다른 창에서\",\"session_id\":\"" + started + "\"}");
            assertEquals(started, sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS)), "같은 사용자는 다른 로그인 세션에서도 이어 쓴다");

            var hijack = other.sendJson("POST", PATH, "{\"message\":\"남의 대화\",\"session_id\":\"" + started + "\"}");
            String forwarded = RECEIVED.poll(5, TimeUnit.SECONDS);
            String replaced = sessionIdOf(forwarded);
            assertNotEquals(started, replaced, "다른 사용자는 남의 대화 ID를 쓸 수 없다");
            assertFalse(forwarded.contains("\"history\""), "남의 대화 내용이 history로 새지 않는다");
            assertTrue(hijack.body().contains(replaced), "새 ID는 session 이벤트로 화면에 전달된다");

            assertEquals(404, other.get(CONVERSATIONS + "/" + started).statusCode(), "남의 대화는 조회할 수 없다");
            assertEquals(404, other.sendJson("DELETE", CONVERSATIONS + "/" + started, "").statusCode(), "남의 대화는 지울 수 없다");
            assertEquals(200, owner.get(CONVERSATIONS + "/" + started).statusCode(), "지우려던 시도 뒤에도 주인의 대화는 그대로");
        }
    }

    @Test
    void questionsAndAnswersAreStoredAndCanBeListedReadAndDeleted() throws Exception {
        try (var user = loggedIn()) {
            assertTrue(user.get(CONVERSATIONS).body().contains("\"conversations\":[]"), "처음에는 대화가 없다");

            user.sendJson("POST", PATH, "{\"message\":\"  안전하고   공원 많은 동네 알려줘  \"}");
            String id = sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS));

            var list = user.get(CONVERSATIONS);
            assertEquals(200, list.statusCode());
            assertTrue(list.body().contains("\"id\":\"" + id + "\""), list.body());
            assertTrue(list.body().contains("\"title\":\"안전하고 공원 많은 동네 알려줘\""), "제목은 첫 질문 요약: " + list.body());
            assertTrue(list.body().contains("\"agent\":\"geo-agent\""), list.body());
            assertTrue(list.body().contains("\"has_next\":false"), list.body());

            var detail = user.get(CONVERSATIONS + "/" + id);
            assertEquals(200, detail.statusCode());
            String body = detail.body();
            int question = body.indexOf("\"role\":\"user\"");
            int answer = body.indexOf("\"role\":\"assistant\"");
            assertTrue(question >= 0 && answer > question, "질문 다음에 답변: " + body);
            assertTrue(body.contains("\"content\":\"안전하고   공원 많은 동네 알려줘\""), "질문은 앞뒤 공백만 정리해 저장: " + body);
            assertTrue(body.contains("\"content\":\"Richmond\""), body);
            assertTrue(body.contains("\"lsoa_codes\":[\"E01003800\"]"), body);
            assertTrue(body.contains("\"tool_calls\":[{\"name\":\"search_lsoas\""), body);
            assertTrue(body.contains("\"status\":\"ok\""), body);
            assertTrue(body.matches("(?s).*\"created_at\":\"\\d{4}-\\d{2}-\\d{2}T.*"), "시각은 ISO-8601 문자열: " + body);

            assertEquals(403, user.sendWithoutCsrf("DELETE", CONVERSATIONS + "/" + id).statusCode(), "삭제는 CSRF 토큰 필요");
            assertEquals(204, user.sendJson("DELETE", CONVERSATIONS + "/" + id, "").statusCode());
            assertEquals(404, user.get(CONVERSATIONS + "/" + id).statusCode());
            assertFalse(user.get(CONVERSATIONS).body().contains(id), "지운 대화는 목록에서 빠진다");
            assertEquals(404, user.sendJson("DELETE", CONVERSATIONS + "/" + id, "").statusCode());

            user.sendJson("POST", PATH, "{\"message\":\"지운 대화에 이어서\",\"session_id\":\"" + id + "\"}");
            assertNotEquals(id, sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS)), "지운 대화는 이어 쓸 수 없고 새 대화가 된다");
        }
    }

    @Test
    void conversationApisRequireLoginAndValidParameters() throws Exception {
        try (var anonymous = anonymous(); var user = loggedIn()) {
            assertEquals(401, anonymous.get(CONVERSATIONS).statusCode());
            assertEquals(401, anonymous.get(CONVERSATIONS + "/abc").statusCode());
            assertEquals(400, user.get(CONVERSATIONS + "?size=0").statusCode());
            assertEquals(400, user.get(CONVERSATIONS + "?size=51").statusCode());
            assertEquals(400, user.get(CONVERSATIONS + "?page=-1").statusCode());
            assertEquals(404, user.get(CONVERSATIONS + "/no-such-conversation").statusCode());
            assertTrue(user.get(CONVERSATIONS + "/no-such-conversation").body().contains("대화를 찾을 수 없습니다."));
        }
    }

    @Test
    void listIsMostRecentFirstAndPaged() throws Exception {
        try (var user = loggedIn()) {
            String[] ids = new String[3];
            for (int i = 0; i < 3; i++) {
                user.sendJson("POST", PATH, "{\"message\":\"질문 " + i + "\"}");
                ids[i] = sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS));
                Thread.sleep(5);
            }
            // 가장 오래된 대화에 이어 물으면 맨 위로 올라온다
            user.sendJson("POST", PATH, "{\"message\":\"이어서\",\"session_id\":\"" + ids[0] + "\"}");
            RECEIVED.poll(5, TimeUnit.SECONDS);

            String first = user.get(CONVERSATIONS + "?size=2").body();
            assertTrue(first.indexOf(ids[0]) >= 0 && first.indexOf(ids[0]) < first.indexOf(ids[2]), first);
            assertFalse(first.contains(ids[1]), first);
            assertTrue(first.contains("\"has_next\":true"), first);
            String second = user.get(CONVERSATIONS + "?size=2&page=1").body();
            assertTrue(second.contains(ids[1]) && second.contains("\"has_next\":false"), second);
        }
    }

    @Test
    void followUpQuestionsSendStoredHistoryAndFailuresAreRecorded() throws Exception {
        try (var user = loggedIn()) {
            user.sendJson("POST", PATH, "{\"message\":\"첫 질문\"}");
            String first = RECEIVED.poll(5, TimeUnit.SECONDS);
            assertFalse(first.contains("\"history\""), "새 대화에는 history를 보내지 않는다");
            String id = sessionIdOf(first);

            var failed = user.sendJson("POST", PATH, "{\"message\":\"stream-error\",\"session_id\":\"" + id + "\"}");
            assertTrue(failed.body().contains("event: error"), failed.body());
            String second = RECEIVED.poll(5, TimeUnit.SECONDS);
            assertTrue(second.contains("\"history\":[{\"role\":\"user\",\"content\":\"첫 질문\"},{\"role\":\"assistant\",\"content\":\"Richmond\"}]"), second);

            user.sendJson("POST", PATH, "{\"message\":\"세 번째\",\"session_id\":\"" + id + "\"}");
            String third = RECEIVED.poll(5, TimeUnit.SECONDS);
            assertTrue(third.contains("\"history\":[{\"role\":\"user\",\"content\":\"첫 질문\"},{\"role\":\"assistant\",\"content\":\"Richmond\"}]"),
                    "실패한 질문·답은 history에서 빠진다: " + third);
            assertTrue(third.contains("\"agent\":\"geo-agent\""), "이어 물을 때는 저장된 에이전트를 보낸다: " + third);

            String detail = user.get(CONVERSATIONS + "/" + id).body();
            assertTrue(detail.contains("\"status\":\"error\""), detail);
            assertTrue(detail.contains("\"content\":\"OpenAI 장애\""), "error 이벤트의 문구를 실패 답변으로 남긴다: " + detail);

            // 스트림을 열기 전에 실패한 요청(503)은 기록하지 않는다
            user.sendJson("POST", PATH, "{\"message\":\"no-key\",\"session_id\":\"" + id + "\"}");
            RECEIVED.poll(5, TimeUnit.SECONDS);
            assertFalse(user.get(CONVERSATIONS + "/" + id).body().contains("no-key"));

            // done/error 없이 끊긴 스트림도 실패로 남긴다
            var cut = user.sendJson("POST", PATH, "{\"message\":\"cut-off\",\"session_id\":\"" + id + "\"}");
            assertFalse(cut.body().contains("event: done"), cut.body());
            RECEIVED.poll(5, TimeUnit.SECONDS);
            String afterCut = user.get(CONVERSATIONS + "/" + id).body();
            assertTrue(afterCut.contains("\"content\":\"cut-off\"") && afterCut.contains("AI 분석 서버와의 연결이 끊겼습니다"), afterCut);
        }
    }
    @Test
    void eventsAreFlushedAsSoonAsTheAiServerSendsThem() throws Exception {
        release = new CountDownLatch(1);
        try (var user = loggedIn()) {
            var response = user.streamJson(PATH, "{\"message\":\"slow\"}");
            assertEquals(200, response.statusCode());
            try (InputStream body = response.body()) {
                // AI 서버가 다음 이벤트를 멈춰 둔 동안에도 첫 이벤트가 브라우저에 도착해야 한다 (버퍼링하지 않음)
                String first = CompletableFuture.supplyAsync(() -> readFrame(body)).get(5, TimeUnit.SECONDS);
                assertTrue(first.startsWith("event: session\n"), first);
                release.countDown();
                String rest = new String(body.readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(rest.contains("event: done\n"), rest);
            }
        } finally {
            release.countDown();
        }
    }

    @Test
    void errorsBeforeTheStreamKeepTheAiServerStatusAndDetail() throws Exception {
        try (var user = loggedIn()) {
            var missing = user.sendJson("POST", PATH, "{\"message\":\"missing-agent\",\"agent\":\"nobody\"}");
            assertEquals(404, missing.statusCode());
            assertTrue(missing.body().contains("알 수 없는 에이전트"), missing.body());

            var noKey = user.sendJson("POST", PATH, "{\"message\":\"no-key\"}");
            assertEquals(503, noKey.statusCode());
            assertTrue(noKey.body().contains("OPENAI_API_KEY"), noKey.body());

            var html = user.sendJson("POST", PATH, "{\"message\":\"html-error\"}");
            assertEquals(502, html.statusCode(), "JSON이 아닌 AI 서버 오류는 Spring 문구로 바꾼다");
            assertTrue(html.body().contains("\"message\""), html.body());
            assertFalse(html.body().contains("<html>"), html.body());
        }
    }

    @Test
    void invalidRequestsAreRejectedBeforeCallingTheAiServer() throws Exception {
        try (var user = loggedIn()) {
            var blank = user.sendJson("POST", PATH, "{\"message\":\"   \"}");
            assertEquals(400, blank.statusCode());
            assertTrue(blank.body().contains("질문을 입력해 주세요."), blank.body());
            assertEquals(400, user.sendJson("POST", PATH, "{\"message\":\"" + "가".repeat(2001) + "\"}").statusCode());
            assertEquals(400, user.sendJson("POST", PATH, "{\"message\":\"q\",\"session_id\":\"../x\"}").statusCode());
            assertEquals(400, user.sendJson("POST", PATH, "{\"message\":\"q\",\"agent\":\"Geo Agent\"}").statusCode());
        }
        assertTrue(RECEIVED.isEmpty());
    }

    @Test
    void eachUserHasItsOwnPerMinuteLimitAcrossLoginSessions() throws Exception {
        String busyName = "chat-user-" + UUID.randomUUID();
        try (var busy = loggedInAs(busyName); var busyElsewhere = loggedInAs(busyName); var other = loggedIn()) {
            for (int i = 0; i < LIMIT; i++) {
                assertEquals(200, busy.sendJson("POST", PATH, "{\"message\":\"질문 " + i + "\"}").statusCode());
            }
            var limited = busy.sendJson("POST", PATH, "{\"message\":\"한 번 더\"}");
            assertEquals(429, limited.statusCode());
            long retryAfter = Long.parseLong(limited.headers().firstValue("retry-after").orElseThrow());
            assertTrue(retryAfter >= 1 && retryAfter <= 60, String.valueOf(retryAfter));
            assertTrue(limited.body().contains("질문이 너무 많아요"), limited.body());
            assertEquals(LIMIT, RECEIVED.size(), "한도를 넘은 요청은 AI 서버로 가지 않는다");
            assertEquals(429, busyElsewhere.sendJson("POST", PATH, "{\"message\":\"다시 로그인해도\"}").statusCode(),
                    "5일 차: 한도는 로그인 세션이 아니라 사용자 기준");

            assertEquals(200, other.sendJson("POST", PATH, "{\"message\":\"다른 사용자\"}").statusCode());
        }
    }

    // ---- 7일 차 ----

    @Test
    void multiAgentEventsAreRelayedUnchangedAndToolCallAgentsAreStored() throws Exception {
        try (var user = loggedIn()) {
            var response = user.sendJson("POST", PATH, "{\"message\":\"multi-agent\"}");
            assertEquals(200, response.statusCode());
            String sessionId = sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS));
            assertEquals(multiAgentStream(sessionId), response.body(), "agent_start/agent_end·agent 필드도 한 글자도 바꾸지 않는다");

            String list = user.get(CONVERSATIONS).body();
            assertTrue(list.contains("\"agent\":\"orchestrator\""), "대화의 에이전트는 session 이벤트의 값: " + list);

            String detail = user.get(CONVERSATIONS + "/" + sessionId).body();
            assertTrue(detail.contains("\"tool_calls\":[{\"name\":\"summarize_boroughs\",\"args\":{\"borough\":\"Camden\"},\"agent\":\"safety-agent\"},"
                    + "{\"name\":\"search_accommodations\",\"args\":{\"limit\":3},\"agent\":\"accommodation-agent\"}]"),
                    "tool_calls의 agent까지 호출 순서대로 저장: " + detail);
            assertTrue(detail.contains("\"content\":\"Camden 숙소 3곳\""), detail);
            assertTrue(detail.contains("\"boroughs\":[\"Camden\"]"), detail);
        }
    }

    @Test
    void aiServerTokenRejectionIsNotShownAsALoginError() throws Exception {
        try (var user = loggedIn()) {
            var response = user.sendJson("POST", PATH, "{\"message\":\"auth-reject\"}");
            assertEquals(502, response.statusCode(), "AI 서버의 401을 브라우저 401(로그인 필요)로 넘기지 않는다");
            assertTrue(response.body().contains("AI 분석 서버 설정 오류"), response.body());
            assertFalse(response.body().contains(TOKEN), response.body());
            assertTrue(RECEIVED.poll(5, TimeUnit.SECONDS).contains("auth-reject"));
            assertTrue(user.get(CONVERSATIONS).body().contains("\"conversations\":[]"), "스트림 전 실패는 기록하지 않는다");
        }
    }

    @Test
    void streamsThatNeverFinishAreCutAtTheTotalTimeoutAndStoredAsFailures() throws Exception {
        stall = new CountDownLatch(1);
        try (var user = loggedIn()) {
            long started = System.nanoTime();
            var response = user.sendJson("POST", PATH, "{\"message\":\"stall\"}");
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
            assertEquals(200, response.statusCode());
            assertTrue(elapsedMillis >= STREAM_TIMEOUT_SECONDS * 1000L - 200 && elapsedMillis < 8000,
                    "AI 서버가 멈춰도 제한 시간(2초) 뒤에 끝난다: " + elapsedMillis + "ms");
            String body = response.body();
            assertTrue(body.startsWith("event: session\n"), body);
            assertTrue(body.contains("event: error\ndata: {\"message\":\"답변이 너무 오래 걸려"), body);
            assertFalse(body.contains("event: done"), body);

            String id = sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS));
            String detail = user.get(CONVERSATIONS + "/" + id).body();
            assertTrue(detail.contains("\"content\":\"stall\""), "질문은 저장: " + detail);
            assertTrue(detail.contains("\"status\":\"error\"") && detail.contains("답변이 너무 오래 걸려"), "시간 초과는 실패 답변으로 저장: " + detail);
        } finally {
            stall.countDown();
        }
    }

    static String multiAgentStream(String sessionId) {
        return "event: session\ndata: {\"session_id\": \"" + sessionId + "\", \"agent\": \"orchestrator\"}\n\n"
                + "event: agent_start\ndata: {\"id\": \"d1\", \"agent\": \"safety-agent\", \"display_name\": \"치안 에이전트\", \"task\": \"Camden 치안\"}\n\n"
                + "event: agent_start\ndata: {\"id\": \"d2\", \"agent\": \"accommodation-agent\", \"display_name\": \"숙소 에이전트\", \"task\": \"Camden 숙소\"}\n\n"
                + "event: tool_start\ndata: {\"id\": \"c1\", \"name\": \"summarize_boroughs\", \"args\": {\"borough\": \"Camden\"}, \"label\": \"자치구 비교 중\", \"agent\": \"safety-agent\"}\n\n"
                + "event: tool_start\ndata: {\"id\": \"c1\", \"name\": \"search_accommodations\", \"args\": {\"limit\": 3}, \"label\": \"숙소 찾는 중\", \"agent\": \"accommodation-agent\"}\n\n"
                + "event: tool_end\ndata: {\"id\": \"c1\", \"name\": \"summarize_boroughs\", \"ok\": true, \"summary\": \"자치구 1곳 비교\", \"agent\": \"safety-agent\"}\n\n"
                + "event: agent_end\ndata: {\"id\": \"d1\", \"agent\": \"safety-agent\", \"display_name\": \"치안 에이전트\", \"ok\": true, \"summary\": \"도구 1번 사용\"}\n\n"
                + "event: tool_end\ndata: {\"id\": \"c1\", \"name\": \"search_accommodations\", \"ok\": true, \"summary\": \"숙소 3곳\", \"agent\": \"accommodation-agent\"}\n\n"
                + "event: agent_end\ndata: {\"id\": \"d2\", \"agent\": \"accommodation-agent\", \"display_name\": \"숙소 에이전트\", \"ok\": true, \"summary\": \"도구 1번 사용\"}\n\n"
                + "event: token\ndata: {\"text\": \"Camden 숙소 3곳\"}\n\n"
                + "event: done\ndata: {\"session_id\": \"" + sessionId + "\", \"agent\": \"orchestrator\", \"answer\": \"Camden 숙소 3곳\", "
                + "\"lsoa_codes\": [], \"boroughs\": [\"Camden\"], \"tool_calls\": [{\"name\": \"summarize_boroughs\", \"args\": {\"borough\": \"Camden\"}, \"agent\": \"safety-agent\"}, "
                + "{\"name\": \"search_accommodations\", \"args\": {\"limit\": 3}, \"agent\": \"accommodation-agent\"}]}\n\n";
    }

    // ---- 가짜 AI 서버 ----

    static String sampleStream(String sessionId) {
        return "event: session\ndata: {\"session_id\": \"" + sessionId + "\", \"agent\": \"geo-agent\"}\n\n"
                + "event: tool_start\ndata: {\"id\": \"call_1\", \"name\": \"search_lsoas\", \"args\": {\"limit\": 2}, \"label\": \"동네 조건 비교 중\"}\n\n"
                + "event: tool_end\ndata: {\"id\": \"call_1\", \"name\": \"search_lsoas\", \"ok\": true, \"summary\": \"LSOA 2곳 찾음\"}\n\n"
                + "event: token\ndata: {\"text\": \"Richmond\"}\n\n"
                + "event: done\ndata: {\"session_id\": \"" + sessionId + "\", \"agent\": \"geo-agent\", \"answer\": \"Richmond\", "
                + "\"lsoa_codes\": [\"E01003800\"], \"boroughs\": [], \"tool_calls\": [{\"name\": \"search_lsoas\", \"args\": {\"limit\": 2}}]}\n\n";
    }

    private static HttpServer startFakeAiServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/chat/stream", AgentChatRelayIntegrationTests::handle);
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            // 실제 AI 서버(ai-server/geoagent/api.py)처럼 내부 토큰부터 검사한다. 틀리면 RECEIVED에 넣지 않는다
            if (!TOKEN.equals(exchange.getRequestHeaders().getFirst("X-Internal-Token"))) {
                json(exchange, 401, "{\"detail\": \"내부 토큰이 없거나 올바르지 않습니다.\"}");
                return;
            }
            RECEIVED.add(body);
            String sessionId = sessionIdOf(body);
            if (body.contains("auth-reject")) {
                json(exchange, 401, "{\"detail\": \"내부 토큰이 없거나 올바르지 않습니다.\"}");
                return;
            }
            if (body.contains("missing-agent")) {
                json(exchange, 404, "{\"detail\": \"알 수 없는 에이전트: 'nobody'. 가능한 값: ['geo-agent']\"}");
                return;
            }
            if (body.contains("no-key")) {
                json(exchange, 503, "{\"detail\": \"OPENAI_API_KEY가 설정되지 않았습니다.\"}");
                return;
            }
            if (body.contains("html-error")) {
                byte[] html = "<html>Internal Server Error</html>".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html");
                exchange.sendResponseHeaders(500, html.length);
                exchange.getResponseBody().write(html);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            String stream = sampleStream(sessionId);
            if (body.contains("stream-error")) {
                out.write(("event: session\ndata: {\"session_id\": \"" + sessionId + "\", \"agent\": \"geo-agent\"}\n\n"
                        + "event: error\ndata: {\"message\": \"OpenAI 장애\"}\n\n").getBytes(StandardCharsets.UTF_8));
            } else if (body.contains("multi-agent")) {
                out.write(multiAgentStream(sessionId).getBytes(StandardCharsets.UTF_8));
            } else if (body.contains("\"stall\"")) {
                // session만 보내고 멈춘다 (헤더는 이미 보냄 → response-timeout으로는 못 끊는다)
                out.write(stream.substring(0, stream.indexOf("\n\n") + 2).getBytes(StandardCharsets.UTF_8));
                out.flush();
                try {
                    stall.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return;
            } else if (body.contains("cut-off")) {
                out.write(stream.substring(0, stream.indexOf("event: done")).getBytes(StandardCharsets.UTF_8));
            } else if (body.contains("\"slow\"")) {
                int firstEnd = stream.indexOf("\n\n") + 2;
                out.write(stream.substring(0, firstEnd).getBytes(StandardCharsets.UTF_8));
                out.flush();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                out.write(stream.substring(firstEnd).getBytes(StandardCharsets.UTF_8));
            } else {
                out.write(stream.getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private static void json(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /** 빈 줄(\n\n)까지 한 이벤트를 읽는다. */
    private static String readFrame(InputStream in) {
        try {
            var buffer = new ByteArrayOutputStream();
            int previous = -1;
            int current;
            while ((current = in.read()) != -1) {
                buffer.write(current);
                if (previous == '\n' && current == '\n') break;
                previous = current;
            }
            return buffer.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
