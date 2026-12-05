package com.example.AllForLand_SideProj.domain.agent.conversation;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

/** 7일 차: 숨긴 대화 정리 작업. 하루 질문 한도가 깨지지 않는지 함께 확인한다. */
class AgentConversationPurgerTests {

    // 서울 2026-12-04 10:00 (= UTC 01:00). 오늘 0시(서울) = UTC 2026-12-03T15:00
    private static final Instant NOW = Instant.parse("2026-12-04T01:00:00Z");
    private static final Instant START_OF_TODAY = Instant.parse("2026-12-03T15:00:00Z");

    private static AgentConversationPurger purger(AgentConversationStore store, Duration after) {
        return new AgentConversationPurger(store, new AgentConversationRetentionProperties(true, after), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void removesOnlyConversationsHiddenLongerThanTheRetentionAndKeepsTodaysQuestionCount() {
        var store = new MemoryAgentConversationStore();
        // 31일 전에 묻고 숨긴 대화 → 지운다
        Instant old = NOW.minus(Duration.ofDays(31));
        store.create("alice", "old", "geo-agent", "t", old);
        store.addMessage("old", Message.question("오래된 질문", old));
        store.delete("alice", "old", old.plusSeconds(60));
        // 오늘 묻고 바로 숨긴 대화 → 남긴다 (30일 안)
        store.create("alice", "today-hidden", "geo-agent", "t", NOW.minusSeconds(600));
        store.addMessage("today-hidden", Message.question("오늘 질문 1", NOW.minusSeconds(600)));
        store.delete("alice", "today-hidden", NOW.minusSeconds(300));
        // 31일 전에 시작했지만 숨기지 않은 대화 → 남긴다
        store.create("alice", "kept", "geo-agent", "t", old);
        store.addMessage("kept", Message.question("오늘 질문 2", NOW.minusSeconds(100)));
        long todayBefore = store.countQuestionsSince("alice", START_OF_TODAY);
        assertEquals(2, todayBefore);

        assertEquals(1, purger(store, Duration.ofDays(30)).purge());

        assertTrue(store.recentMessages("old", 10).isEmpty(), "31일 전에 숨긴 대화는 지워진다");
        assertEquals(1, store.recentMessages("today-hidden", 10).size(), "오늘 숨긴 대화는 남는다");
        assertTrue(store.find("alice", "kept").isPresent());
        assertEquals(todayBefore, store.countQuestionsSince("alice", START_OF_TODAY), "오늘 질문 수(하루 한도)는 그대로");
        assertEquals(0, purger(store, Duration.ofDays(30)).purge(), "다시 돌려도 지울 것이 없다");
    }

    @Test
    void retentionShorterThanTwoDaysIsRejectedToProtectTheDailyLimit() {
        assertThrows(IllegalArgumentException.class, () -> new AgentConversationRetentionProperties(true, Duration.ofDays(1)));
        assertThrows(IllegalArgumentException.class, () -> new AgentConversationRetentionProperties(true, null));
        assertEquals(Duration.ofDays(2), new AgentConversationRetentionProperties(true, Duration.ofDays(2)).purgeAfter());
    }

    @Test
    void scheduledRunSwallowsStoreFailures() {
        var failing = new MemoryAgentConversationStore() {
            @Override
            public synchronized int purgeDeletedBefore(Instant cutoff) {
                throw new IllegalStateException("DB down");
            }
        };
        assertDoesNotThrow(() -> purger(failing, Duration.ofDays(30)).purgeScheduled(), "실패해도 스케줄 스레드를 죽이지 않는다");
    }
}
