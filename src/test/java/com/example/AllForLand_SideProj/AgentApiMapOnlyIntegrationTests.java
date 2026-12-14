package com.example.AllForLand_SideProj;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** map-only(DB 없음)에서도 앱이 뜨고, 에이전트 API는 500이 아닌 404로 비활성임을 알린다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("map-only")
class AgentApiMapOnlyIntegrationTests {

    @Autowired
    private Environment environment;

    private HttpResponse<String> send(String method, String path) throws Exception {
        var uri = URI.create("http://localhost:" + environment.getProperty("local.server.port") + path);
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(uri).method(method, HttpRequest.BodyPublishers.noBody()).build();
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void agentEndpointsAreAbsentButNotBrokenWithoutDatabase() throws Exception {
        for (String path : new String[]{"/api/agent/lsoas", "/api/agent/lsoas/E01000001", "/api/agent/boroughs", "/api/agent/indicators"}) {
            assertEquals(404, send("GET", path).statusCode(), path);
        }
    }

    @Test
    void agentApiRejectsWritesBeforeReachingAnyHandler() throws Exception {
        for (String method : new String[]{"POST", "PUT", "DELETE"}) {
            int status = send(method, "/api/agent/lsoas").statusCode();
            assertTrue(status == 401 || status == 403, method + " -> " + status);
        }
    }
}
