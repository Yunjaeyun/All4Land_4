package com.example.AllForLand_SideProj.domain.agent.chat;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

class AgentChatRateLimiterTests {

    /** 테스트에서 시간을 직접 움직이는 시계. */
    static final class MovableClock extends Clock {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    void allowsLimitRequestsPerMinuteAndTellsHowLongToWait() {
        var clock = new MovableClock();
        var limiter = new AgentChatRateLimiter(3, clock);
        assertEquals(0, limiter.tryAcquire("a"));
        clock.advance(Duration.ofSeconds(10));
        assertEquals(0, limiter.tryAcquire("a"));
        assertEquals(0, limiter.tryAcquire("a"));
        assertEquals(50, limiter.tryAcquire("a"), "첫 요청이 1분 창을 벗어날 때까지 50초");
        assertEquals(0, limiter.tryAcquire("b"), "키(세션)마다 따로 센다");
    }

    @Test
    void rejectedRequestsDoNotExtendTheWindow() {
        var clock = new MovableClock();
        var limiter = new AgentChatRateLimiter(1, clock);
        assertEquals(0, limiter.tryAcquire("a"));
        clock.advance(Duration.ofSeconds(30));
        assertEquals(30, limiter.tryAcquire("a"));
        clock.advance(Duration.ofMillis(29_500));
        assertEquals(1, limiter.tryAcquire("a"), "남은 시간은 올림해서 최소 1초");
        clock.advance(Duration.ofMillis(500));
        assertEquals(0, limiter.tryAcquire("a"), "정확히 1분이 지나면 다시 허용");
    }

    @Test
    void propertiesValidateLimitAndBuildStreamUri() {
        var properties = new AgentChatProperties(URI.create("http://ai:8000//"), Duration.ofSeconds(1), Duration.ofSeconds(1), 5);
        assertEquals(URI.create("http://ai:8000/chat/stream"), properties.streamUri());
        assertThrows(IllegalArgumentException.class,
                () -> new AgentChatProperties(URI.create("http://ai:8000"), Duration.ofSeconds(1), Duration.ofSeconds(1), 0));
    }
}
