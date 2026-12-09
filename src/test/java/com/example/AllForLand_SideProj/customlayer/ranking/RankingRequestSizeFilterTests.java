package com.example.AllForLand_SideProj.customlayer.ranking;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [QA 1차 수정] 결함 L-2 — 순위 요청 본문 크기 상한(4MB). 필터만 따로 돌린다(서버 없음).
 * 실제 서버 경로에 필터가 걸려 있는지는 LayerRankingRequestLimitIntegrationTests에서 본다. docs/testing/defect-fix-log.md
 */
class RankingRequestSizeFilterTests {

    private static final int LIMIT = RankingRequestSizeFilter.MAX_BODY_BYTES;
    private final RankingRequestSizeFilter filter = new RankingRequestSizeFilter();

    private static MockHttpServletRequest request(String method, String uri, byte[] body) {
        var request = new MockHttpServletRequest(method, uri);
        request.setContentType("application/json");
        request.setContent(body);
        return request;
    }

    private static byte[] bytes(int length) {
        byte[] body = new byte[length];
        java.util.Arrays.fill(body, (byte) ' ');
        return body;
    }

    @Test
    void limitIsFourMegabytes() {
        assertEquals(4 * 1024 * 1024, LIMIT);
    }

    @Test
    void bodyAtTheLimitReachesTheControllerUnchanged() throws Exception {
        byte[] body = bytes(LIMIT);
        body[0] = '{';
        body[LIMIT - 1] = '}';
        var chain = new MockFilterChain();
        var response = new MockHttpServletResponse();

        filter.doFilter(request("POST", "/api/custom-layers/ranking", body), response, chain);

        assertEquals(200, response.getStatus());
        var passed = (HttpServletRequest) chain.getRequest();
        assertNotNull(passed, "상한 이하는 다음 단계로 넘긴다");
        assertEquals(LIMIT, passed.getContentLength());
        assertArrayEquals(body, passed.getInputStream().readAllBytes(), "컨트롤러가 본문을 처음부터 다시 읽을 수 있다");
    }

    @Test
    void smallJsonBodyIsReadableThroughStreamAndReader() throws Exception {
        byte[] body = "{\"features\":[],\"note\":\"한글\"}".getBytes(StandardCharsets.UTF_8);
        var chain = new MockFilterChain();
        filter.doFilter(request("POST", "/api/custom-layers/ranking", body), new MockHttpServletResponse(), chain);
        var passed = (HttpServletRequest) chain.getRequest();
        assertEquals("{\"features\":[],\"note\":\"한글\"}", new String(passed.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        assertEquals("{\"features\":[],\"note\":\"한글\"}", passed.getReader().readLine());
    }

    @Test
    void bodyOneByteOverTheLimitIs400WithoutReachingTheController() throws Exception {
        var chain = new MockFilterChain();
        var response = new MockHttpServletResponse();

        filter.doFilter(request("POST", "/api/custom-layers/ranking", bytes(LIMIT + 1)), response, chain);

        assertEquals(400, response.getStatus());
        assertNull(chain.getRequest(), "컨트롤러(JSON 변환)까지 가지 않는다");
        assertTrue(response.getContentType().startsWith("application/json"));
        assertEquals("{\"message\":\"순위 요청이 너무 큽니다. 도형 수나 꼭짓점 수를 줄여 주세요.\"}",
                response.getContentAsString(StandardCharsets.UTF_8));
    }

    /** Content-Length를 속이거나(작게) 안 보내도(chunked) 실제로 읽은 크기로 막는다. */
    @Test
    void oversizedBodyWithMissingOrWrongContentLengthIsStill400() throws Exception {
        for (int declared : new int[]{-1, 10}) {
            byte[] body = bytes(LIMIT + 1);
            var request = new MockHttpServletRequest("POST", "/api/custom-layers/ranking") {
                @Override public int getContentLength() { return declared; }
                @Override public long getContentLengthLong() { return declared; }
            };
            request.setContent(body);
            var chain = new MockFilterChain();
            var response = new MockHttpServletResponse();

            filter.doFilter(request, response, chain);

            assertEquals(400, response.getStatus(), "Content-Length " + declared);
            assertNull(chain.getRequest());
        }
    }

    /** 순위 POST가 아닌 요청은 건드리지 않는다: 사진이 든 저장 요청(PUT /api/custom-layers, 최대 약 20MB)은 그대로 통과. */
    @Test
    void otherRequestsAreNotLimited() throws Exception {
        byte[] big = bytes(LIMIT + 1);
        for (var request : new MockHttpServletRequest[]{
                request("PUT", "/api/custom-layers", big),
                request("POST", "/api/custom-layers", big),
                request("GET", "/api/custom-layers/ranking", big),
                request("POST", "/api/custom-layers/ranking/extra", big)}) {
            var chain = new MockFilterChain();
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, chain);
            assertEquals(200, response.getStatus(), request.getMethod() + " " + request.getRequestURI());
            assertSame(request, chain.getRequest(), "본문을 미리 읽지 않고 그대로 넘긴다");
        }
    }
}
