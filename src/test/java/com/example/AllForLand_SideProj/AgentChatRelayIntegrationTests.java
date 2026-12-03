package com.example.AllForLand_SideProj;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
 * DB가 필요 없도록 map-only 프로필 + 테스트 전용 로그인 사용자(TestLoginUser)를 쓴다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestLoginUser.class)
@ActiveProfiles("map-only")
class AgentChatRelayIntegrationTests {

    private static final String PATH = "/api/agent/chat/stream";
    private static final int LIMIT = 4;
    private static final Pattern SESSION_ID = Pattern.compile("\"session_id\"\\s*:\\s*\"([^\"]+)\"");

    private static final HttpServer AI = startFakeAiServer();
    private static final LinkedBlockingQueue<String> RECEIVED = new LinkedBlockingQueue<>();
    private static volatile CountDownLatch release = new CountDownLatch(0);

    @DynamicPropertySource
    static void aiServer(DynamicPropertyRegistry registry) {
        registry.add("geoagent.chat.ai-server-url", () -> "http://localhost:" + AI.getAddress().getPort() + "/");
        registry.add("geoagent.chat.requests-per-minute", () -> LIMIT);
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
    }

    private BrowserSession anonymous() {
        return new BrowserSession(environment.getProperty("local.server.port", Integer.class));
    }

    private BrowserSession loggedIn() throws Exception {
        var session = anonymous();
        session.login(TestLoginUser.USERNAME, TestLoginUser.PASSWORD);
        return session;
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
    void conversationIdsCanOnlyBeReusedByTheLoginSessionThatStartedThem() throws Exception {
        try (var owner = loggedIn(); var other = loggedIn()) {
            owner.sendJson("POST", PATH, "{\"message\":\"첫 질문\"}");
            String started = sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS));

            owner.sendJson("POST", PATH, "{\"message\":\"이어서\",\"session_id\":\"" + started + "\"}");
            assertEquals(started, sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS)), "자기 대화는 이어진다");

            var hijack = other.sendJson("POST", PATH, "{\"message\":\"남의 대화\",\"session_id\":\"" + started + "\"}");
            String replaced = sessionIdOf(RECEIVED.poll(5, TimeUnit.SECONDS));
            assertNotEquals(started, replaced, "다른 로그인 세션은 남의 대화 ID를 쓸 수 없다");
            assertTrue(hijack.body().contains(replaced), "새 ID는 session 이벤트로 화면에 전달된다");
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
    void eachLoginSessionHasItsOwnPerMinuteLimit() throws Exception {
        try (var busy = loggedIn(); var other = loggedIn()) {
            for (int i = 0; i < LIMIT; i++) {
                assertEquals(200, busy.sendJson("POST", PATH, "{\"message\":\"질문 " + i + "\"}").statusCode());
            }
            var limited = busy.sendJson("POST", PATH, "{\"message\":\"한 번 더\"}");
            assertEquals(429, limited.statusCode());
            long retryAfter = Long.parseLong(limited.headers().firstValue("retry-after").orElseThrow());
            assertTrue(retryAfter >= 1 && retryAfter <= 60, String.valueOf(retryAfter));
            assertTrue(limited.body().contains("질문이 너무 많아요"), limited.body());
            assertEquals(LIMIT, RECEIVED.size(), "한도를 넘은 요청은 AI 서버로 가지 않는다");

            assertEquals(200, other.sendJson("POST", PATH, "{\"message\":\"다른 사용자\"}").statusCode());
        }
    }

    // ---- 가짜 AI 서버 ----

    static String sampleStream(String sessionId) {
        return "event: session\ndata: {\"session_id\": \"" + sessionId + "\", \"agent\": \"geo-agent\"}\n\n"
                + "event: tool_start\ndata: {\"id\": \"call_1\", \"name\": \"search_lsoas\", \"args\": {\"limit\": 2}, \"label\": \"동네 조건 비교 중\"}\n\n"
                + "event: tool_end\ndata: {\"id\": \"call_1\", \"name\": \"search_lsoas\", \"ok\": true, \"summary\": \"LSOA 2곳 찾음\"}\n\n"
                + "event: token\ndata: {\"text\": \"Richmond\"}\n\n"
                + "event: done\ndata: {\"session_id\": \"" + sessionId + "\", \"agent\": \"geo-agent\", \"answer\": \"Richmond\", "
                + "\"lsoa_codes\": [\"E01003800\"], \"boroughs\": [], \"tool_calls\": []}\n\n";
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
            RECEIVED.add(body);
            String sessionId = sessionIdOf(body);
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
            if (body.contains("\"slow\"")) {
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
