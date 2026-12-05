package com.example.AllForLand_SideProj.domain.agent.conversation;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * GeoAgent 대화 기록 저장소 (5일 차). 대화의 공개 ID는 AI 서버의 session_id(UUID)와 같다.
 *
 * <ul>
 *   <li>기본 프로필: {@link JdbcAgentConversationStore} — agent_conversations / agent_messages 표 (db/agent-conversations.sql)</li>
 *   <li>map-only 프로필: DB가 없으므로 {@link MemoryAgentConversationStore} — 같은 규칙, 서버를 다시 켜면 사라짐</li>
 * </ul>
 *
 * 소유 확인은 모든 조회에 로그인 ID를 함께 넘겨 저장소 안에서 한다. 남의 대화·삭제한 대화는 "없는 것"과 똑같이 보인다.
 * 삭제는 숨김(deleted_at)이라 하루 질문 수({@link #countQuestionsSince})는 삭제해도 줄지 않는다.
 */
public interface AgentConversationStore {

    String ROLE_USER = "user";
    String ROLE_ASSISTANT = "assistant";
    String STATUS_OK = "ok";
    String STATUS_ERROR = "error";

    /** 대화 하나의 요약 (목록·상세 공통). */
    record Conversation(
            String id,
            String agent,
            String title,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt) {
    }

    /**
     * 메시지 한 건. 사용자 질문은 role=user, 답변은 role=assistant.
     * 답변이 실패(error 이벤트·연결 끊김)로 끝나면 status=error, content에 실패 문구를 남긴다.
     * usage(10일 차): 그 답변에 쓴 OpenAI 토큰 합계(AI 서버 done.usage 그대로: input_tokens, output_tokens,
     * reasoning_tokens, cached_input_tokens, total_tokens, llm_calls, model). 질문·실패·9일 차 이전 답변은 null.
     */
    record Message(
            String role,
            String status,
            String content,
            @JsonProperty("lsoa_codes") List<String> lsoaCodes,
            List<String> boroughs,
            @JsonProperty("tool_calls") JsonNode toolCalls,
            @JsonProperty("created_at") Instant createdAt,
            JsonNode usage) {

        /** usage 없는 메시지 (9일 차까지의 모양). */
        public Message(String role, String status, String content, List<String> lsoaCodes, List<String> boroughs,
                       JsonNode toolCalls, Instant createdAt) {
            this(role, status, content, lsoaCodes, boroughs, toolCalls, createdAt, null);
        }

        public static Message question(String content, Instant at) {
            return new Message(ROLE_USER, STATUS_OK, content, List.of(), List.of(), null, at);
        }

        public static Message failure(String content, Instant at) {
            return new Message(ROLE_ASSISTANT, STATUS_ERROR, content, List.of(), List.of(), null, at);
        }

        public boolean isAnswer() {
            return ROLE_ASSISTANT.equals(role) && STATUS_OK.equals(status);
        }
    }

    /** (10일 차) 어느 시각 이후 한 사용자가 쓴 토큰 합계. answers: usage가 기록된 답변 수. */
    record TokenTotals(long inputTokens, long cachedInputTokens, long outputTokens, long answers) {

        public static final TokenTotals ZERO = new TokenTotals(0, 0, 0, 0);

        public long totalTokens() {
            return inputTokens + outputTokens;
        }
    }

    record Page(List<Conversation> conversations, int page, int size, @JsonProperty("has_next") boolean hasNext) {
    }

    /** 이 사용자의 (삭제하지 않은) 대화. 남의 대화면 비어 있다. */
    Optional<Conversation> find(String loginId, String id);

    /** 새 대화를 만든다. id는 호출하는 쪽이 만든 UUID. */
    void create(String loginId, String id, String agent, String title, Instant now);

    /** 메시지를 붙이고 대화의 updated_at을 메시지 시각으로 바꾼다. 소유 확인은 호출 전에 끝나 있어야 한다. */
    void addMessage(String id, Message message);

    /** 대화의 모든 메시지 (오래된 것부터). 남의 대화·없는 대화면 비어 있다. */
    Optional<List<Message>> messages(String loginId, String id);

    /** 대화의 최근 메시지 최대 limit건 (오래된 것부터). AI 서버에 보낼 history용. */
    List<Message> recentMessages(String id, int limit);

    /** 내 대화 목록, 최근에 쓴 것(updated_at)부터. page는 0부터. */
    Page list(String loginId, int page, int size);

    /** 내 대화를 지운다(숨김). 없거나 남의 대화면 false. */
    boolean delete(String loginId, String id, Instant now);

    /** since 이후 이 사용자가 보낸 질문 수 (삭제한 대화 포함). 하루 호출 한도에 쓴다. */
    long countQuestionsSince(String loginId, Instant since);

    /** (10일 차) since 이후 이 사용자의 답변에 기록된 토큰 합계 (삭제한 대화 포함). 오늘 사용량·예산 막대에 쓴다. */
    TokenTotals tokensSince(String loginId, Instant since);

    /**
     * (7일 차) cutoff보다 먼저 지운(숨긴) 대화와 그 메시지를 실제로 지운다. 지운 대화 수를 돌려준다.
     * 숨긴 대화는 이어 쓸 수 없으므로 그 메시지는 모두 숨긴 시각 즈음까지의 것이다. cutoff가 하루 넘게 지난 시각이면
     * 오늘 질문 수({@link #countQuestionsSince})에 들어가는 행은 지워지지 않는다 ({@link AgentConversationPurger}).
     */
    int purgeDeletedBefore(Instant cutoff);
}
