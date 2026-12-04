package com.example.AllForLand_SideProj.domain.agent.conversation;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Conversation;
import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 두 저장소(메모리·JDBC)가 지켜야 하는 같은 규칙. 사용자 alice, bob이 있어야 한다. */
final class AgentConversationStoreContract {

    private AgentConversationStoreContract() {
    }

    static void verify(AgentConversationStore store, Instant t0) {
        store.create("alice", "a1", "geo-agent", "첫 대화", t0);
        store.create("alice", "a2", "geo-agent", "둘째 대화", t0.plusSeconds(10));
        store.create("bob", "b1", "geo-agent", "밥의 대화", t0.plusSeconds(20));

        var toolCalls = JsonMapper.builder().build().readTree("[{\"name\":\"search_lsoas\",\"args\":{\"limit\":2}}]");
        store.addMessage("a1", Message.question("공원 많은 동네", t0.plusSeconds(30)));
        store.addMessage("a1", new Message(AgentConversationStore.ROLE_ASSISTANT, AgentConversationStore.STATUS_OK, "답",
                List.of("E01004016"), List.of("Southwark"), toolCalls, t0.plusSeconds(31)));
        store.addMessage("a1", Message.question("실패할 질문", t0.plusSeconds(40)));
        store.addMessage("a1", Message.failure("오류", t0.plusSeconds(41)));

        // 소유 확인
        assertTrue(store.find("alice", "a1").isPresent());
        assertTrue(store.find("bob", "a1").isEmpty(), "남의 대화는 없는 것과 같다");
        assertTrue(store.messages("bob", "a1").isEmpty());
        assertTrue(store.find("alice", "nope").isEmpty());

        // 메시지: 순서·필드 왕복
        List<Message> messages = store.messages("alice", "a1").orElseThrow();
        assertEquals(4, messages.size());
        assertEquals("공원 많은 동네", messages.get(0).content());
        Message answer = messages.get(1);
        assertTrue(answer.isAnswer());
        assertEquals(List.of("E01004016"), answer.lsoaCodes());
        assertEquals(List.of("Southwark"), answer.boroughs());
        assertEquals(toolCalls, answer.toolCalls());
        assertEquals(t0.plusSeconds(31), answer.createdAt());
        assertEquals(AgentConversationStore.STATUS_ERROR, messages.get(3).status());
        assertNull(messages.get(0).toolCalls());
        assertEquals(List.of(), messages.get(0).lsoaCodes());
        assertEquals(List.of("실패할 질문", "오류"), store.recentMessages("a1", 2).stream().map(Message::content).toList());

        // 목록: 최근에 쓴 것부터, 페이지
        Conversation first = store.list("alice", 0, 1).conversations().getFirst();
        assertEquals("a1", first.id(), "메시지를 붙이면 updated_at이 바뀌어 맨 위로");
        assertEquals("첫 대화", first.title());
        assertEquals(t0, first.createdAt());
        assertEquals(t0.plusSeconds(41), first.updatedAt());
        assertTrue(store.list("alice", 0, 1).hasNext());
        assertEquals(List.of("a2"), store.list("alice", 1, 1).conversations().stream().map(Conversation::id).toList());
        assertFalse(store.list("alice", 1, 1).hasNext());
        assertEquals(List.of("b1"), store.list("bob", 0, 10).conversations().stream().map(Conversation::id).toList());

        // 질문 수 (하루 한도)
        assertEquals(2, store.countQuestionsSince("alice", t0));
        assertEquals(1, store.countQuestionsSince("alice", t0.plusSeconds(35)));
        assertEquals(0, store.countQuestionsSince("bob", t0));

        // 삭제: 주인만, 숨김, 질문 수는 그대로
        assertFalse(store.delete("bob", "a1", t0.plusSeconds(50)));
        assertTrue(store.delete("alice", "a1", t0.plusSeconds(50)));
        assertFalse(store.delete("alice", "a1", t0.plusSeconds(51)), "이미 지운 대화");
        assertTrue(store.find("alice", "a1").isEmpty());
        assertTrue(store.messages("alice", "a1").isEmpty());
        assertEquals(List.of("a2"), store.list("alice", 0, 10).conversations().stream().map(Conversation::id).toList());
        assertEquals(2, store.countQuestionsSince("alice", t0), "지워도 하루 질문 수는 줄지 않는다");

        // 7일 차: 숨긴 지 오래된 대화만 실제로 지운다 (a1은 t0+50에 숨김)
        assertEquals(0, store.purgeDeletedBefore(t0.plusSeconds(50)), "기준 시각과 같으면 아직 지우지 않는다");
        assertEquals(1, store.purgeDeletedBefore(t0.plusSeconds(51)));
        assertEquals(0, store.purgeDeletedBefore(t0.plusSeconds(51)), "이미 지웠다");
        assertTrue(store.recentMessages("a1", 10).isEmpty(), "메시지도 함께 지워진다");
        assertTrue(store.find("alice", "a2").isPresent(), "숨기지 않은 대화는 그대로");
        assertTrue(store.find("bob", "b1").isPresent(), "다른 사용자의 대화는 그대로");
        assertEquals(0, store.purgeDeletedBefore(t0.plusSeconds(100_000)), "숨기지 않은 대화는 오래돼도 지우지 않는다");
    }
}
