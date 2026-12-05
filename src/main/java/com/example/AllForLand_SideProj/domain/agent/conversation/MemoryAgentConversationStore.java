package com.example.AllForLand_SideProj.domain.agent.conversation;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * map-only 프로필(DB 없음)용 대화 저장소. DB 저장은 꺼져 있고, 같은 규칙(소유 확인·숨김 삭제·질문 수)을 메모리로 흉내 낸다.
 * 서버를 다시 켜면 사라진다. 커스텀 레이어의 MemoryLayerRepository와 같은 역할이다.
 * 메모리가 끝없이 늘지 않게 사용자당 대화 50개(가장 오래 안 쓴 것부터 버림), 대화당 메시지 200건까지만 둔다.
 */
@Repository
@Profile("map-only")
public class MemoryAgentConversationStore implements AgentConversationStore {

    static final int MAX_CONVERSATIONS_PER_USER = 50;
    static final int MAX_MESSAGES_PER_CONVERSATION = 200;
    private static final Duration QUESTION_RETENTION = Duration.ofDays(2);

    private static final class Entry {
        final String owner;
        final String agent;
        final String title;
        final Instant createdAt;
        Instant updatedAt;
        Instant deletedAt;
        final List<Message> messages = new ArrayList<>();

        Entry(String owner, String agent, String title, Instant createdAt) {
            this.owner = owner;
            this.agent = agent;
            this.title = title;
            this.createdAt = createdAt;
            this.updatedAt = createdAt;
        }
    }

    private final Map<String, Entry> conversations = new LinkedHashMap<>();
    private final Map<String, Deque<Instant>> questions = new HashMap<>();

    @Override
    public synchronized Optional<Conversation> find(String loginId, String id) {
        return owned(loginId, id).map(e -> summary(id, e));
    }

    @Override
    public synchronized void create(String loginId, String id, String agent, String title, Instant now) {
        conversations.put(id, new Entry(loginId, agent, title, now));
        List<String> mine = conversations.entrySet().stream()
                .filter(e -> e.getValue().owner.equals(loginId))
                .sorted(Comparator.comparing(e -> e.getValue().updatedAt))
                .map(Map.Entry::getKey)
                .toList();
        for (int i = 0; i < mine.size() - MAX_CONVERSATIONS_PER_USER; i++) {
            conversations.remove(mine.get(i));
        }
    }

    @Override
    public synchronized void addMessage(String id, Message message) {
        Entry entry = conversations.get(id);
        if (entry == null) {
            return;
        }
        entry.messages.add(message);
        if (entry.messages.size() > MAX_MESSAGES_PER_CONVERSATION) {
            entry.messages.removeFirst();
        }
        entry.updatedAt = message.createdAt();
        if (ROLE_USER.equals(message.role())) {
            Deque<Instant> times = questions.computeIfAbsent(entry.owner, ignored -> new ArrayDeque<>());
            times.addLast(message.createdAt());
            Instant cutoff = message.createdAt().minus(QUESTION_RETENTION);
            while (!times.isEmpty() && times.peekFirst().isBefore(cutoff)) {
                times.removeFirst();
            }
        }
    }

    @Override
    public synchronized Optional<List<Message>> messages(String loginId, String id) {
        return owned(loginId, id).map(e -> List.copyOf(e.messages));
    }

    @Override
    public synchronized List<Message> recentMessages(String id, int limit) {
        Entry entry = conversations.get(id);
        if (entry == null) {
            return List.of();
        }
        List<Message> all = entry.messages;
        return List.copyOf(all.subList(Math.max(0, all.size() - limit), all.size()));
    }

    @Override
    public synchronized Page list(String loginId, int page, int size) {
        List<Conversation> mine = conversations.entrySet().stream()
                .filter(e -> e.getValue().owner.equals(loginId) && e.getValue().deletedAt == null)
                .map(e -> summary(e.getKey(), e.getValue()))
                .sorted(Comparator.comparing(Conversation::updatedAt).reversed())
                .toList();
        int from = (int) Math.min((long) page * size, mine.size());
        int to = Math.min(from + size, mine.size());
        return new Page(mine.subList(from, to), page, size, to < mine.size());
    }

    @Override
    public synchronized boolean delete(String loginId, String id, Instant now) {
        Optional<Entry> entry = owned(loginId, id);
        entry.ifPresent(e -> e.deletedAt = now);
        return entry.isPresent();
    }

    @Override
    public synchronized long countQuestionsSince(String loginId, Instant since) {
        Deque<Instant> times = questions.get(loginId);
        return times == null ? 0 : times.stream().filter(t -> !t.isBefore(since)).count();
    }

    /** 메모리 저장소는 남아 있는 대화(숨긴 것 포함)의 답변만 센다. 오래돼 버려진 대화의 토큰은 빠진다. */
    @Override
    public synchronized TokenTotals tokensSince(String loginId, Instant since) {
        long input = 0, cached = 0, output = 0, answers = 0;
        for (Entry entry : conversations.values()) {
            if (!entry.owner.equals(loginId)) {
                continue;
            }
            for (Message message : entry.messages) {
                if (message.usage() == null || !ROLE_ASSISTANT.equals(message.role()) || message.createdAt().isBefore(since)) {
                    continue;
                }
                input += message.usage().path("input_tokens").asLong(0);
                cached += message.usage().path("cached_input_tokens").asLong(0);
                output += message.usage().path("output_tokens").asLong(0);
                answers++;
            }
        }
        return new TokenTotals(input, cached, output, answers);
    }

    @Override
    public synchronized int purgeDeletedBefore(Instant cutoff) {
        int before = conversations.size();
        conversations.values().removeIf(e -> e.deletedAt != null && e.deletedAt.isBefore(cutoff));
        return before - conversations.size();
    }

    private Optional<Entry> owned(String loginId, String id) {
        Entry entry = id == null ? null : conversations.get(id);
        return entry != null && entry.deletedAt == null && entry.owner.equals(loginId) ? Optional.of(entry) : Optional.empty();
    }

    private static Conversation summary(String id, Entry e) {
        return new Conversation(id, e.agent, e.title, e.createdAt, e.updatedAt);
    }
}
