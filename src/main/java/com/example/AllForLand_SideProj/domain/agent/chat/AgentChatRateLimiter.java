package com.example.AllForLand_SideProj.domain.agent.chat;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * 키(로그인 ID, 5일 차부터. 4일 차에는 로그인 세션 ID)별로 최근 1분 동안의 요청 시각을 기억하는 슬라이딩 윈도 호출 제한.
 * 사용자 기준이라 다시 로그인하거나 창을 여러 개 열어도 같이 센다.
 * 서버 메모리에만 있으므로 서버를 다시 켜면 초기화되고, 서버를 여러 대 띄우면 서버마다 따로 센다.
 * 하루 한도는 DB에 저장된 질문 수로 따로 센다 ({@link AgentChatDailyLimit}).
 */
@Component
public class AgentChatRateLimiter {

    static final Duration WINDOW = Duration.ofMinutes(1);
    private static final int PURGE_THRESHOLD = 10_000;

    private final int limit;
    private final Clock clock;
    private final Map<String, Deque<Instant>> requests = new HashMap<>();

    @Autowired
    public AgentChatRateLimiter(AgentChatProperties properties) {
        this(properties.requestsPerMinute(), Clock.systemUTC());
    }

    AgentChatRateLimiter(int limit, Clock clock) {
        this.limit = limit;
        this.clock = clock;
    }

    /**
     * 요청 하나를 셀 수 있으면 세고 0을 돌려준다. 한도를 넘었으면 세지 않고, 다시 시도할 수 있을 때까지 남은 초(1 이상)를 돌려준다.
     */
    public synchronized long tryAcquire(String key) {
        Instant now = clock.instant();
        if (requests.size() > PURGE_THRESHOLD) {
            requests.values().forEach(times -> prune(times, now));
            requests.values().removeIf(Deque::isEmpty);
        }
        Deque<Instant> times = requests.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        prune(times, now);
        if (times.size() >= limit) {
            Duration wait = Duration.between(now, times.peekFirst().plus(WINDOW));
            return Math.max(1, (wait.toMillis() + 999) / 1000);
        }
        times.addLast(now);
        return 0;
    }

    /** (10일 차) 지금 남은 횟수와, 다 썼으면 다시 되는 데까지 남은 초. 요청을 세지 않는다(사용량 표시용). */
    public record Status(int limit, int remaining, long retryAfterSeconds) {
    }

    public synchronized Status status(String key) {
        Instant now = clock.instant();
        Deque<Instant> times = requests.get(key);
        if (times == null) {
            return new Status(limit, limit, 0);
        }
        prune(times, now);
        int remaining = Math.max(0, limit - times.size());
        long retry = 0;
        if (remaining == 0) {
            Duration wait = Duration.between(now, times.peekFirst().plus(WINDOW));
            retry = Math.max(1, (wait.toMillis() + 999) / 1000);
        }
        return new Status(limit, remaining, retry);
    }

    private static void prune(Deque<Instant> times, Instant now) {
        Instant cutoff = now.minus(WINDOW);
        while (!times.isEmpty() && !times.peekFirst().isAfter(cutoff)) {
            times.removeFirst();
        }
    }
}
