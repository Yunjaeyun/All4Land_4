package com.example.AllForLand_SideProj.domain.agent.conversation;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Conversation;
import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Page;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.regex.Pattern;

/**
 * 내 GeoAgent 대화 기록 API (5일 차). 로그인 필수(SecurityConfig), DELETE는 CSRF 토큰 필요(기존 규칙).
 * 남의 대화·삭제한 대화·형식이 틀린 ID는 모두 같은 404로 답해 다른 사람의 대화 ID가 있는지조차 알 수 없게 한다.
 */
@RestController
@RequestMapping("/api/agent/conversations")
public class AgentConversationController {

    static final int MAX_PAGE_SIZE = 50;
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{1,100}$");
    private static final String NOT_FOUND = "대화를 찾을 수 없습니다.";

    private final AgentConversationStore store;
    private final Clock clock;

    @Autowired
    public AgentConversationController(AgentConversationStore store) {
        this(store, Clock.systemUTC());
    }

    AgentConversationController(AgentConversationStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** 대화 하나와 메시지 전체. */
    public record Detail(
            String id,
            String agent,
            String title,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            List<Message> messages) {
    }

    @GetMapping
    public Page list(@RequestParam(defaultValue = "0") int page,
                     @RequestParam(defaultValue = "20") int size,
                     Principal principal) {
        if (page < 0) {
            throw new IllegalArgumentException("page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size는 1~" + MAX_PAGE_SIZE + " 사이여야 합니다.");
        }
        return store.list(principal.getName(), page, size);
    }

    @GetMapping("/{id}")
    public Detail detail(@PathVariable String id, Principal principal) {
        String loginId = principal.getName();
        Conversation conversation = validId(id) ? store.find(loginId, id).orElse(null) : null;
        List<Message> messages = conversation == null ? null : store.messages(loginId, id).orElse(null);
        if (messages == null) {
            throw new NoSuchElementException(NOT_FOUND);
        }
        return new Detail(conversation.id(), conversation.agent(), conversation.title(),
                conversation.createdAt(), conversation.updatedAt(), messages);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id, Principal principal) {
        if (!validId(id) || !store.delete(principal.getName(), id, clock.instant())) {
            throw new NoSuchElementException(NOT_FOUND);
        }
        return ResponseEntity.noContent().build();
    }

    private static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }
}
