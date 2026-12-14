package com.example.AllForLand_SideProj.domain.agent.chat;

import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore;
import com.example.AllForLand_SideProj.domain.agent.conversation.AgentConversationStore.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 질문 하나(한 번의 중계)를 대화 기록에 남긴다 (5일 차). {@link SseEventTap}이 알려주는 이벤트를 보고 저장한다.
 *
 * <ul>
 *   <li>첫 이벤트(보통 session)를 받으면: 새 대화면 대화를 만들고(제목 = 첫 질문 요약), 사용자 질문을 저장한다.
 *       AI 서버가 스트림을 열기 전에 실패한 요청(404/503/연결 실패)은 아무것도 남기지 않는다 — OpenAI를 부르지 않았으니 하루 한도에도 세지 않는다</li>
 *   <li>done: 답변(answer)·강조 목록·tool_calls를 저장한다</li>
 *   <li>error, 또는 done/error 없이 끝남(AI 서버 끊김·화면이 먼저 떠남): status=error 답변 행에 실패 문구를 남긴다.
 *       화면은 이 행을 "답변 실패"로 보여주고, 다음 질문의 history에서는 이 질문·실패 쌍을 뺀다</li>
 * </ul>
 *
 * 저장 실패(DB 오류)는 로그만 남기고 중계를 끊지 않는다. 사용자는 답을 받는 것이 기록보다 중요하다.
 */
final class AgentChatTurn implements SseEventTap.Listener {

    static final int TITLE_LENGTH = 40;
    static final String DEFAULT_AGENT = "geo-agent";
    private static final Logger log = LoggerFactory.getLogger(AgentChatTurn.class);

    private final AgentConversationStore store;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String loginId;
    private final String sessionId;
    private final boolean existing;
    private final String question;
    private final String requestedAgent;
    private boolean started;
    private boolean finished;

    AgentChatTurn(AgentConversationStore store, ObjectMapper objectMapper, Clock clock, String loginId,
                  String sessionId, boolean existing, String question, String requestedAgent) {
        this.store = store;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.loginId = loginId;
        this.sessionId = sessionId;
        this.existing = existing;
        this.question = question;
        this.requestedAgent = requestedAgent;
    }

    boolean finished() {
        return finished;
    }

    @Override
    public void onEvent(String event, String data) {
        if (finished) {
            return;
        }
        switch (event) {
            case "session" -> start(json(data).path("agent").asString(""));
            case "done" -> {
                JsonNode done = json(data);
                start(done.path("agent").asString(""));
                save(new Message(AgentConversationStore.ROLE_ASSISTANT, AgentConversationStore.STATUS_OK,
                        done.path("answer").asString(""), strings(done.path("lsoa_codes")), strings(done.path("boroughs")),
                        done.path("tool_calls").isArray() ? done.path("tool_calls") : null, clock.instant(),
                        done.path("usage").isObject() ? done.path("usage") : null)); // 10일 차: 토큰 합계
                finished = true;
            }
            case "error" -> fail(json(data).path("message").asString("답변을 만들지 못했습니다."));
            default -> start("");
        }
    }

    /** done/error 없이 스트림이 끝났을 때. 이미 끝났으면 아무것도 하지 않는다. */
    void fail(String reason) {
        if (finished) {
            return;
        }
        start("");
        save(Message.failure(reason, clock.instant()));
        finished = true;
    }

    private void start(String agentFromEvent) {
        if (started) {
            return;
        }
        started = true;
        try {
            if (!existing) {
                String agent = !agentFromEvent.isBlank() ? agentFromEvent
                        : requestedAgent != null ? requestedAgent : DEFAULT_AGENT;
                store.create(loginId, sessionId, agent, title(question), clock.instant());
            }
            store.addMessage(sessionId, Message.question(question, clock.instant()));
        } catch (RuntimeException e) {
            log.warn("대화 기록 저장 실패 (session={}): {}", sessionId, e.toString());
        }
    }

    private void save(Message message) {
        try {
            store.addMessage(sessionId, message);
        } catch (RuntimeException e) {
            log.warn("답변 기록 저장 실패 (session={}): {}", sessionId, e.toString());
        }
    }

    private JsonNode json(String data) {
        try {
            return objectMapper.readTree(data);
        } catch (RuntimeException e) {
            return objectMapper.createObjectNode();
        }
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : array) {
            if (node.isString()) {
                values.add(node.asString());
            }
        }
        return values;
    }

    /** 대화 제목: 첫 질문의 공백을 하나로 줄이고 40자까지 (넘으면 …). 글자 수는 코드 포인트 기준(이모지가 반쪽으로 잘리지 않게). */
    static String title(String question) {
        String flat = question.strip().replaceAll("\\s+", " ");
        return flat.codePointCount(0, flat.length()) <= TITLE_LENGTH ? flat : cut(flat, TITLE_LENGTH - 1) + "…";
    }

    /** 앞에서 maxCodePoints 글자(코드 포인트)까지. 서로게이트 쌍 가운데에서 자르지 않는다. */
    static String cut(String text, int maxCodePoints) {
        if (text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
    }

    /**
     * AI 서버에 보낼 history: 저장된 최근 메시지에서 "질문 → 정상 답변" 쌍만 골라 마지막 limit건.
     * 실패한 답과 그 질문, 답이 없는 질문은 뺀다 (모델이 같은 질문을 두 번 받은 것처럼 보이지 않게).
     * 내용이 maxChars보다 길면 자른다 (AI 서버 검증 한도).
     */
    static List<Map<String, String>> history(List<Message> recent, int limit, int maxChars) {
        List<Map<String, String>> pairs = new ArrayList<>();
        for (int i = 0; i + 1 < recent.size(); i++) {
            Message q = recent.get(i);
            Message a = recent.get(i + 1);
            if (AgentConversationStore.ROLE_USER.equals(q.role()) && a.isAnswer() && !a.content().isBlank()
                    && !q.content().isBlank()) {
                pairs.add(entry("user", q.content(), maxChars));
                pairs.add(entry("assistant", a.content(), maxChars));
                i++;
            }
        }
        int from = Math.max(0, pairs.size() - limit);
        if (from % 2 == 1) {
            from++; // 질문부터 시작하게
        }
        return pairs.subList(from, pairs.size());
    }

    private static Map<String, String> entry(String role, String content, int maxChars) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("role", role);
        map.put("content", cut(content, maxChars));
        return map;
    }
}
