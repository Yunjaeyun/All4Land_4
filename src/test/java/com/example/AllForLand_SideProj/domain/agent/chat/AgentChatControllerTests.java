package com.example.AllForLand_SideProj.domain.agent.chat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.json.JsonMapper;

import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 컨트롤러 단위 테스트 (스프링 컨텍스트 없이). 실제 HTTP 중계는 AgentChatRelayIntegrationTests. */
class AgentChatControllerTests {

    private static int unusedPort() throws Exception {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    @Test
    void unreachableAiServerBecomes502() throws Exception {
        var properties = new AgentChatProperties(URI.create("http://localhost:" + unusedPort()),
                Duration.ofSeconds(2), Duration.ofSeconds(2), 10);
        var mapper = JsonMapper.builder().build();
        var controller = new AgentChatController(new AgentChatClient(properties, mapper), new AgentChatRateLimiter(properties), mapper);
        var request = new MockHttpServletRequest("POST", "/api/agent/chat/stream");
        var response = new MockHttpServletResponse();

        controller.stream(new AgentChatRequest("안녕", null, null), request, response);

        assertEquals(502, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/json"));
        assertTrue(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8).contains("AI 분석 서버에 연결하지 못했습니다"));
    }

    @Test
    void ownedSessionIdsAreReusedAndBoundedPerLoginSession() {
        var session = new MockHttpSession();
        String first = AgentChatController.ownedSessionId(session, null);
        assertEquals(first, AgentChatController.ownedSessionId(session, first));
        assertNotEquals("forged", AgentChatController.ownedSessionId(session, "forged"));

        for (int i = 0; i < AgentChatController.MAX_SESSIONS_PER_LOGIN + 5; i++) {
            AgentChatController.ownedSessionId(session, null);
        }
        @SuppressWarnings("unchecked")
        Set<String> owned = (Set<String>) session.getAttribute(AgentChatController.SESSIONS_ATTRIBUTE);
        assertEquals(AgentChatController.MAX_SESSIONS_PER_LOGIN, owned.size(), "오래된 대화 ID부터 잊는다");
        assertNotEquals(first, AgentChatController.ownedSessionId(session, first), "가장 오래된 ID는 더 이상 이어 쓸 수 없다");
    }
}
