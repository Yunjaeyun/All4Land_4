package com.example.AllForLand_SideProj;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("map-only")
class MapPageIntegrationTests {
    @Autowired
    private Environment environment;

    private HttpResponse<String> get(String path) throws Exception {
        var uri = URI.create("http://localhost:" + environment.getProperty("local.server.port") + path);
        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(uri).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void entryPageIsServedAtRoot() throws Exception {
        var response = get("/");
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("href=\"/map\""), "entry page links to the map");
    }

    @Test
    void mapRendersThemesAndCustomLayerComponentsTogether() throws Exception {
        // 로그인 기능 추가(a1d40cb) 이후 지도는 / 가 아닌 /map 에 있다
        var response = get("/map");
        assertEquals(200, response.statusCode());
        var html = response.body();
        for (var expected : new String[] { "data-menu=\"custom-layer\"", "id=\"map-panel\"",
                "id=\"custom-layer-panel\"", "data-theme=\"greenspace\"", "data-theme=\"population\"",
                "id=\"layer-register\"", "id=\"layer-query-form\"", "new window.CustomLayerDraw(map)",
                "data-menu=\"restaurant\"", "id=\"restaurant-panel\"", "id=\"restaurant-form\"", "id=\"restaurant-list\"", "initRestaurants(map)",
                "data-menu=\"accommodation\"", "id=\"accommodation-panel\"", "id=\"accommodation-form\"", "id=\"accommodation-list\"", "initAccommodations(map)",
                "data-menu=\"agent-chat\"", "id=\"agent-chat-panel\"", "id=\"agent-chat-form\"", "id=\"agent-chat-history\"", "id=\"agent-chat-usage\"", "/js/agent-chat/history.js", "AgentChatHighlight.attach(map, geojson)" }) {
            assertTrue(html.contains(expected), expected);
        }
        for (var resource : new String[] { "/js/custom-layer/panel.js", "/js/custom-layer/draw.js",
                "/js/custom-layer/storage.js", "/js/custom-layer/ranking.js",
                "/css/navigation.css", "/css/custom-layer/panel.css",
                "/js/restaurant/restaurant.js", "/css/restaurant/panel.css",
                "/js/accommodation/accommodation.js", "/css/accommodation/panel.css",
                "/js/agent-chat/stream.js", "/js/agent-chat/highlight.js", "/js/agent-chat/chat.js", "/js/agent-chat/history.js", "/js/agent-chat/markdown.js", "/js/agent-chat/progress.js", "/css/agent-chat/panel.css",
                "/js/agent-chat/usage.js", "/js/agent-chat/report.js",
                "/images/agent-chat/mascot.svg",
                "/js/mobile.js", "/css/mobile.css" }) {
            assertTrue(html.contains(resource));
            assertEquals(200, get(resource).statusCode(), resource);
        }
        // 9일 차: 오류 표정은 CSS(panel.css)에서만 부른다. 로그인 없이도 받을 수 있어야 한다(/images/** 공개)
        assertEquals(200, get("/images/agent-chat/mascot-error.svg").statusCode());
    }

    @Test
    void reportPageNeedsLoginAndItsResourcesArePublic() throws Exception {
        // 10일 차: 인쇄용 보고서 페이지는 로그인 사용자의 저장된 대화로 채운다. 로그인 안 했으면 로그인 화면으로
        var page = get("/agent-chat/report?id=x&turn=0");
        assertEquals(302, page.statusCode());
        assertTrue(page.headers().firstValue("location").orElseThrow().endsWith("/login"));
        assertEquals(200, get("/css/agent-chat/report.css").statusCode());
        assertEquals(200, get("/js/agent-chat/report.js").statusCode());
        assertEquals(401, get("/api/agent/usage").statusCode(), "사용량 API는 로그인 필수");
    }

    @Test
    void customLayerEntryRedirectsToSharedMap() throws Exception {
        var response = get("/custom-layers");
        assertEquals(302, response.statusCode());
        assertTrue(response.headers().firstValue("location").orElseThrow().endsWith("/map?menu=custom-layer"));
    }
}
