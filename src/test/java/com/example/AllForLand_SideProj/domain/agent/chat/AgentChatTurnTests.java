package com.example.AllForLand_SideProj.domain.agent.chat;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore;
import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import com.example.AllForLand_SideProj.domain.agent.conversation.MemoryAgentConversationStore;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AgentChatTurnTests {

    private static final Instant NOW = Instant.parse("2026-12-04T03:00:00Z");
    private final MemoryAgentConversationStore store = new MemoryAgentConversationStore();

    private AgentChatTurn turn(String sessionId, boolean existing, String question) {
        return new AgentChatTurn(store, JsonMapper.builder().build(), Clock.fixed(NOW, ZoneOffset.UTC),
                "alice", sessionId, existing, question, null);
    }

    @Test
    void newConversationIsCreatedOnFirstEventAndAnswerSavedOnDone() {
        var turn = turn("s1", false, "안전한 동네");
        assertTrue(store.find("alice", "s1").isEmpty());
        turn.onEvent("session", "{\"session_id\": \"s1\", \"agent\": \"safety-agent\"}");
        assertEquals("safety-agent", store.find("alice", "s1").orElseThrow().agent(), "에이전트는 session 이벤트에서");
        turn.onEvent("token", "{\"text\": \"x\"}");
        turn.onEvent("done", "{\"answer\": \"A\", \"lsoa_codes\": [\"E1\"], \"boroughs\": [\"Camden\"], "
                + "\"tool_calls\": [{\"name\": \"search_lsoas\", \"args\": {}}]}");
        turn.onEvent("error", "{\"message\": \"끝난 뒤 이벤트는 무시\"}");
        turn.fail("무시");

        List<Message> messages = store.messages("alice", "s1").orElseThrow();
        assertEquals(2, messages.size());
        assertEquals(Message.question("안전한 동네", NOW), messages.get(0));
        Message answer = messages.get(1);
        assertTrue(answer.isAnswer());
        assertEquals("A", answer.content());
        assertEquals(List.of("E1"), answer.lsoaCodes());
        assertEquals(List.of("Camden"), answer.boroughs());
        assertEquals("search_lsoas", answer.toolCalls().get(0).path("name").asString());
    }

    @Test
    void doneUsageIsSavedWithTheAnswer() {
        var turn = turn("s-usage", false, "토큰");
        turn.onEvent("done", "{\"answer\": \"A\", \"usage\": {\"input_tokens\": 1200, \"output_tokens\": 80, \"llm_calls\": 2}}");
        Message answer = store.messages("alice", "s-usage").orElseThrow().get(1);
        assertEquals(1200, answer.usage().path("input_tokens").asLong());
        assertEquals(80, answer.usage().path("output_tokens").asLong());

        var old = turn("s-old", false, "옛 AI 서버");
        old.onEvent("done", "{\"answer\": \"B\", \"usage\": \"not-an-object\"}");
        assertNull(store.messages("alice", "s-old").orElseThrow().get(1).usage(), "객체가 아니면 저장하지 않는다");
    }

    @Test
    void errorEventAndBrokenStreamAreStoredAsFailures() {
        turn("s2", false, "q").onEvent("error", "{\"message\": \"OpenAI 장애\"}");
        var broken = turn("s3", false, "q");
        broken.onEvent("session", "{\"agent\": \"geo-agent\"}");
        broken.fail("끊김");

        Message failed = store.messages("alice", "s2").orElseThrow().get(1);
        assertEquals(AgentConversationStore.STATUS_ERROR, failed.status());
        assertEquals("OpenAI 장애", failed.content());
        assertEquals("geo-agent", store.find("alice", "s2").orElseThrow().agent(), "agent를 모르면 기본값");
        assertEquals("끊김", store.messages("alice", "s3").orElseThrow().get(1).content());
    }

    @Test
    void existingConversationOnlyGetsNewMessages() {
        store.create("alice", "s4", "geo-agent", "첫 제목", NOW.minusSeconds(60));
        turn("s4", true, "이어서").onEvent("done", "{\"answer\": \"B\"}");
        assertEquals("첫 제목", store.find("alice", "s4").orElseThrow().title());
        assertEquals(NOW, store.find("alice", "s4").orElseThrow().updatedAt());
        assertEquals(2, store.messages("alice", "s4").orElseThrow().size());
    }

    @Test
    void titleIsAShortFlatSummary() {
        assertEquals("공원 많은 동네", AgentChatTurn.title("  공원\n많은   동네 "));
        String title = AgentChatTurn.title("가".repeat(100));
        assertEquals(AgentChatTurn.TITLE_LENGTH, title.length());
        assertTrue(title.endsWith("…"));
    }

    @Test
    void historyKeepsOnlyAnsweredPairsAndTheMostRecentLimit() {
        List<Message> recent = new ArrayList<>();
        recent.add(answer("잘린 앞부분 답")); // 짝 없는 답 (최근 N건 경계에서 잘림)
        recent.add(Message.question("q1", NOW));
        recent.add(answer("a1"));
        recent.add(Message.question("q2 실패", NOW));
        recent.add(Message.failure("오류", NOW));
        recent.add(Message.question("q3 답 없음", NOW));
        recent.add(Message.question("q4", NOW));
        recent.add(answer("a4"));

        assertEquals(List.of(Map.of("role", "user", "content", "q1"), Map.of("role", "assistant", "content", "a1"),
                        Map.of("role", "user", "content", "q4"), Map.of("role", "assistant", "content", "a4")),
                AgentChatTurn.history(recent, 10, 100));
        assertEquals(List.of(Map.of("role", "user", "content", "q4"), Map.of("role", "assistant", "content", "a4")),
                AgentChatTurn.history(recent, 3, 100), "홀수 한도여도 질문부터 시작한다");
        assertEquals("q", AgentChatTurn.history(List.of(Message.question("q", NOW), answer("길다란 답")), 2, 2)
                .get(0).get("content"));
        assertEquals("길다", AgentChatTurn.history(List.of(Message.question("q", NOW), answer("길다란 답")), 2, 2)
                .get(1).get("content"), "긴 내용은 자른다");
    }

    private static Message answer(String content) {
        return new Message(AgentConversationStore.ROLE_ASSISTANT, AgentConversationStore.STATUS_OK, content,
                List.of(), List.of(), null, NOW);
    }
}
