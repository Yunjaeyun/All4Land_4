package com.example.AllForLand_SideProj.domain.agent.conversation;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/** map-only 저장소. 같은 규칙을 JDBC 저장소는 AgentConversationPostgresTests(DB 있을 때만)에서 확인한다. */
class MemoryAgentConversationStoreTests {

    private static final Instant T0 = Instant.parse("2026-12-04T00:00:00Z");

    @Test
    void ownershipListingPagingAndSoftDelete() {
        AgentConversationStoreContract.verify(new MemoryAgentConversationStore(), T0);
    }

    @Test
    void keepsAtMostFiftyConversationsPerUserDroppingTheLeastRecentlyUsed() {
        var store = new MemoryAgentConversationStore();
        for (int i = 0; i < MemoryAgentConversationStore.MAX_CONVERSATIONS_PER_USER + 3; i++) {
            store.create("alice", "c" + i, "geo-agent", "t", T0.plusSeconds(i));
        }
        store.create("bob", "b", "geo-agent", "t", T0);
        var page = store.list("alice", 0, 50);
        assertEquals(MemoryAgentConversationStore.MAX_CONVERSATIONS_PER_USER, page.conversations().size());
        assertFalse(page.hasNext());
        assertTrue(store.find("alice", "c0").isEmpty());
        assertTrue(store.find("alice", "c52").isPresent());
        assertTrue(store.find("bob", "b").isPresent(), "다른 사용자의 대화는 영향 없음");
    }

    @Test
    void keepsAtMostTwoHundredMessagesPerConversation() {
        var store = new MemoryAgentConversationStore();
        store.create("alice", "c", "geo-agent", "t", T0);
        for (int i = 0; i < MemoryAgentConversationStore.MAX_MESSAGES_PER_CONVERSATION + 5; i++) {
            store.addMessage("c", Message.question("q" + i, T0.plusSeconds(i)));
        }
        var messages = store.messages("alice", "c").orElseThrow();
        assertEquals(MemoryAgentConversationStore.MAX_MESSAGES_PER_CONVERSATION, messages.size());
        assertEquals("q5", messages.getFirst().content());
    }
}
