package com.example.AllForLand_SideProj.domain.agent.chat;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [테스트 보고서] 봇(GeoAgent) Spring 쪽 — 빠진 단위 테스트와 보안(호출 제한 우회) 테스트.
 * docs/testing/test-report.md
 */
class AgentChatReportTests {

    /** 보안: 같은 사용자가 동시에 많이 보내도(창 여러 개·스크립트) 분당 한도를 넘지 못한다 — synchronized 확인. */
    @Test
    void concurrentRequestsFromOneUserCannotExceedThePerMinuteLimit() throws Exception {
        var limiter = new AgentChatRateLimiter(10, new AgentChatRateLimiterTests.MovableClock());
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Long>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 200; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return limiter.tryAcquire("same-user");
                }));
            }
            start.countDown();
            long allowed = 0;
            for (Future<Long> f : results) {
                if (f.get(10, TimeUnit.SECONDS) == 0) allowed++;
            }
            assertEquals(10, allowed, "200개 동시 요청 중 정확히 한도(10)만 통과");
            assertEquals(0, limiter.tryAcquire("another-user"), "다른 사용자는 영향 없음");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void keysAreExactLoginIdsSoCaseOrSpacesMakeDifferentKeys() {
        // 키는 Principal 이름(로그인 ID) 그대로다. 로그인 ID를 사용자가 바꿀 수 없으므로 우회 수단이 아니다(기록용).
        var limiter = new AgentChatRateLimiter(1, new AgentChatRateLimiterTests.MovableClock());
        assertEquals(0, limiter.tryAcquire("user"));
        assertTrue(limiter.tryAcquire("user") > 0);
        assertEquals(0, limiter.tryAcquire("USER"));
    }

    @Test
    void titleBoundaryAtExactlyFortyCharacters() {
        assertEquals("가".repeat(40), AgentChatTurn.title("가".repeat(40)));
        assertEquals("가".repeat(39) + "…", AgentChatTurn.title("가".repeat(41)));
        assertEquals("a b c", AgentChatTurn.title("  a \n\t b   c  "));
    }

    /**
     * 결함 B-4 회귀(수정됨): 제목·history 내용은 코드 포인트 기준으로 자른다. 39번째 자리에 이모지(서로게이트 쌍)가 걸려도
     * 짝 잃은 서로게이트가 남지 않는다. history 내용 자르기(8000자)도 같은 함수를 쓴다.
     */
    @Test
    void b4_titleAndHistoryAreCutByCodePointsNotHalfCharacters() {
        String title = AgentChatTurn.title("a".repeat(38) + "😀😀😀");
        assertEquals("a".repeat(38) + "😀" + "…", title, "이모지는 한 글자로 센다: a×38 + 😀 = 39글자 + …");
        assertEquals(40, title.codePointCount(0, title.length()));

        var history = AgentChatTurn.history(List.of(Message.question("q", Instant.EPOCH),
                new Message("assistant", "ok", "a".repeat(9) + "😀😀", List.of(), List.of(), null, Instant.EPOCH)), 10, 10);
        assertEquals("a".repeat(9) + "😀", history.get(1).get("content"));
    }

    @Test
    void expected_titleNeverEndsWithAHalfCharacter() {
        String title = AgentChatTurn.title("a".repeat(38) + "😀😀😀");
        assertFalse(Character.isHighSurrogate(title.charAt(title.length() - 2)));
    }

    /** 경계: 이모지만 40개면 그대로, 41개면 39개 + …. 한글·이모지가 섞여도 제목은 항상 40글자 이하. */
    @Test
    void emojiTitleBoundaryAtFortyCodePoints() {
        assertEquals("😀".repeat(40), AgentChatTurn.title("😀".repeat(40)));
        assertEquals("😀".repeat(39) + "…", AgentChatTurn.title("😀".repeat(41)));
        String mixed = AgentChatTurn.title("가😀".repeat(30));
        assertEquals(40, mixed.codePointCount(0, mixed.length()));
        assertEquals("abc", AgentChatTurn.cut("abc", 10));
        assertEquals("", AgentChatTurn.cut("😀", 0));
    }
}
