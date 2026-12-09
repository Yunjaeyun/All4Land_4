package com.example.AllForLand_SideProj;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [QA 1차 수정] 결함 L-2 — 실제 HTTP 경로(map-only 프로필, 임시 포트)에서 순위 요청 상한이 400으로 답하는지 본다.
 * 비로그인 + CSRF 토큰(화면과 같은 방식)으로 보낸다. docs/testing/defect-fix-log.md
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestLoginUser.class)
@ActiveProfiles("map-only")
class LayerRankingRequestLimitIntegrationTests {
    @Autowired private Environment environment;
    @Autowired private ObjectMapper mapper;

    private static String feature(long id, String shape) {
        return "{\"id\":%d,\"name\":\"Item\",\"month\":9,\"time\":\"18:00\",\"visible\":true,\"shape\":%s}".formatted(id, shape);
    }

    /** 꼭짓점 n개짜리 선: 런던을 감싸는 고리(어느 구역과도 안 겹침). */
    private static String loopLine(int vertices) {
        var path = new StringBuilder();
        for (int i = 0; i < vertices; i++) {
            double angle = 2 * Math.PI * i / (vertices - 1);
            if (i > 0) path.append(',');
            path.append("{\"lat\":").append(51.49 + 0.45 * Math.sin(angle)).append(",\"lng\":").append(-0.09 + 0.9 * Math.cos(angle)).append('}');
        }
        return "{\"type\":\"polyline\",\"color\":\"#247b65\",\"path\":[" + path + "]}";
    }

    private static String document(int count, String shape) {
        var features = new StringBuilder();
        for (int id = 1; id <= count; id++) {
            if (id > 1) features.append(',');
            features.append(feature(id, shape));
        }
        return "{\"features\":[" + features + "]}";
    }

    @Test
    void tooManyVerticesIs400WithKoreanMessage() throws Exception {
        // 꼭짓점 10,000개 × 6 = 60,000개 > 50,000. 본문은 약 3MB로 본문 상한(4MB) 안이다
        String body = document(6, loopLine(10_000));
        assertTrue(body.length() < 4 * 1024 * 1024, "본문 " + body.length());
        try (var client = new BrowserSession(port())) {
            var response = client.sendJson("POST", "/api/custom-layers/ranking", body);
            assertEquals(400, response.statusCode());
            assertEquals("도형이 너무 많거나 복잡해서 순위를 계산할 수 없습니다. 도형 수나 꼭짓점 수를 줄여 주세요.",
                    mapper.readTree(response.body()).path("message").asString());
        }
    }

    @Test
    void tooManyComparisonsIs400() throws Exception {
        // 꼭짓점 5개짜리 고리 선 × 1,000개 = 꼭짓점 5,000개(상한 안)지만 비교 횟수(약 500만 회)가 상한 600,000을 넘는다
        try (var client = new BrowserSession(port())) {
            long start = System.nanoTime();
            var response = client.sendJson("POST", "/api/custom-layers/ranking", document(1000, loopLine(5)));
            long ms = (System.nanoTime() - start) / 1_000_000;
            System.out.printf("QA-TIMING rankingRejectedByComparisonLimit ms=%d%n", ms);
            assertEquals(400, response.statusCode());
            assertTrue(ms < 15_000, "거절까지 " + ms + "ms");
        }
    }

    @Test
    void bodyOverFourMegabytesIs400BeforeParsing() throws Exception {
        // 꼭짓점 10,000개 × 10 ≈ 5MB. 본문 상한에서 먼저 걸린다(JSON으로 바꾸지 않음)
        String body = document(10, loopLine(10_000));
        assertTrue(body.length() > 4 * 1024 * 1024, "본문 " + body.length());
        try (var client = new BrowserSession(port())) {
            var response = client.sendJson("POST", "/api/custom-layers/ranking", body);
            assertEquals(400, response.statusCode());
            assertEquals("순위 요청이 너무 큽니다. 도형 수나 꼭짓점 수를 줄여 주세요.",
                    mapper.readTree(response.body()).path("message").asString());
            // CSRF 토큰이 없으면 본문 상한 검사보다 403이 먼저다(보안 필터가 앞에 있어 본문을 읽지 않는다)
            assertEquals(403, client.postJsonWithoutCsrf("/api/custom-layers/ranking", document(1, loopLine(5))).statusCode());
        }
    }

    @Test
    void requestWithinTheLimitsStillWorks() throws Exception {
        // 꼭짓점 10,000개 × 5 = 50,000개(상한) · 본문 약 2.6MB · 비교 약 25,000회
        try (var client = new BrowserSession(port())) {
            var response = client.sendJson("POST", "/api/custom-layers/ranking", document(5, loopLine(10_000)));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(5, mapper.readTree(response.body()).path("outsideCount").asInt());
        }
    }

    private int port() {
        return environment.getProperty("local.server.port", Integer.class);
    }
}
