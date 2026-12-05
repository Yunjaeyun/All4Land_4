package com.example.AllForLand_SideProj.domain.agent.conversation;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL 대화 저장소. JPA 엔티티 대신 JdbcTemplate + SQL 파일을 쓰는 이유는 lsoa_indicators(1일 차)와 같다:
 * 기본 프로필(ddl-auto: update)과 layer-db(validate) 어느 쪽에서도 스키마 검증·자동 변경에 걸리지 않는다.
 * 표는 앱 시작 때(ApplicationRunner, Hibernate가 users 표를 만든 뒤) CREATE TABLE IF NOT EXISTS로 만든다.
 */
@Repository
@Profile("!map-only")
@Order(2)
public class JdbcAgentConversationStore implements AgentConversationStore, ApplicationRunner {

    public static final String SCHEMA = "db/agent-conversations.sql";

    private static final String CONVERSATION_COLUMNS =
            "c.session_id, c.agent, c.title, c.created_at, c.updated_at";
    private static final String MESSAGE_COLUMNS =
            "m.role, m.status, m.content, m.lsoa_codes::text, m.boroughs::text, m.tool_calls::text, m.created_at, m.usage::text";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public JdbcAgentConversationStore(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        createSchema();
    }

    public void createSchema() throws IOException {
        try (InputStream in = new ClassPathResource(SCHEMA).getInputStream()) {
            jdbc.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Override
    public Optional<Conversation> find(String loginId, String id) {
        return jdbc.query("SELECT " + CONVERSATION_COLUMNS + """
                         FROM agent_conversations c JOIN users u ON u.user_id = c.user_id
                        WHERE u.login_id = ? AND c.session_id = ? AND c.deleted_at IS NULL
                        """, CONVERSATION, loginId, id).stream().findFirst();
    }

    @Override
    public void create(String loginId, String id, String agent, String title, Instant now) {
        int inserted = jdbc.update("""
                INSERT INTO agent_conversations (user_id, session_id, agent, title, created_at, updated_at)
                SELECT user_id, ?, ?, ?, ?, ? FROM users WHERE login_id = ?
                """, id, agent, title, timestamp(now), timestamp(now), loginId);
        if (inserted != 1) {
            throw new IllegalStateException("로그인 사용자 정보가 없습니다: " + loginId);
        }
    }

    @Override
    @Transactional
    public void addMessage(String id, Message message) {
        jdbc.update("""
                INSERT INTO agent_messages (conversation_id, role, status, content, lsoa_codes, boroughs, tool_calls, created_at, usage)
                SELECT id, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb), ?, CAST(? AS jsonb)
                  FROM agent_conversations WHERE session_id = ?
                """,
                message.role(), message.status(), message.content(),
                objectMapper.writeValueAsString(message.lsoaCodes()),
                objectMapper.writeValueAsString(message.boroughs()),
                message.toolCalls() == null ? null : objectMapper.writeValueAsString(message.toolCalls()),
                timestamp(message.createdAt()),
                message.usage() == null ? null : objectMapper.writeValueAsString(message.usage()), id);
        jdbc.update("UPDATE agent_conversations SET updated_at = ? WHERE session_id = ?", timestamp(message.createdAt()), id);
    }

    @Override
    public Optional<List<Message>> messages(String loginId, String id) {
        if (find(loginId, id).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(jdbc.query("SELECT " + MESSAGE_COLUMNS + """
                         FROM agent_messages m JOIN agent_conversations c ON c.id = m.conversation_id
                        WHERE c.session_id = ? ORDER BY m.id
                        """, this::message, id));
    }

    @Override
    public List<Message> recentMessages(String id, int limit) {
        List<Message> recent = new ArrayList<>(jdbc.query("SELECT " + MESSAGE_COLUMNS + """
                         FROM agent_messages m JOIN agent_conversations c ON c.id = m.conversation_id
                        WHERE c.session_id = ? ORDER BY m.id DESC LIMIT ?
                        """, this::message, id, limit));
        Collections.reverse(recent);
        return recent;
    }

    @Override
    public Page list(String loginId, int page, int size) {
        List<Conversation> rows = jdbc.query("SELECT " + CONVERSATION_COLUMNS + """
                         FROM agent_conversations c JOIN users u ON u.user_id = c.user_id
                        WHERE u.login_id = ? AND c.deleted_at IS NULL
                        ORDER BY c.updated_at DESC, c.id DESC
                        LIMIT ? OFFSET ?
                        """, CONVERSATION, loginId, size + 1, (long) page * size);
        boolean hasNext = rows.size() > size;
        return new Page(hasNext ? rows.subList(0, size) : rows, page, size, hasNext);
    }

    @Override
    public boolean delete(String loginId, String id, Instant now) {
        return jdbc.update("""
                UPDATE agent_conversations c SET deleted_at = ?
                  FROM users u
                 WHERE u.user_id = c.user_id AND u.login_id = ? AND c.session_id = ? AND c.deleted_at IS NULL
                """, timestamp(now), loginId, id) > 0;
    }

    @Override
    public long countQuestionsSince(String loginId, Instant since) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*)
                  FROM agent_messages m
                  JOIN agent_conversations c ON c.id = m.conversation_id
                  JOIN users u ON u.user_id = c.user_id
                 WHERE u.login_id = ? AND m.role = 'user' AND m.created_at >= ?
                """, Long.class, loginId, timestamp(since));
        return count == null ? 0 : count;
    }

    @Override
    public TokenTotals tokensSince(String loginId, Instant since) {
        // 숫자가 아닌 값이 섞여 있어도 쿼리가 깨지지 않게 jsonb_typeof로 숫자만 더한다
        List<TokenTotals> rows = jdbc.query("""
                SELECT COALESCE(SUM(CASE WHEN jsonb_typeof(m.usage->'input_tokens') = 'number'
                                         THEN (m.usage->>'input_tokens')::numeric END), 0)::bigint,
                       COALESCE(SUM(CASE WHEN jsonb_typeof(m.usage->'cached_input_tokens') = 'number'
                                         THEN (m.usage->>'cached_input_tokens')::numeric END), 0)::bigint,
                       COALESCE(SUM(CASE WHEN jsonb_typeof(m.usage->'output_tokens') = 'number'
                                         THEN (m.usage->>'output_tokens')::numeric END), 0)::bigint,
                       COUNT(*)
                  FROM agent_messages m
                  JOIN agent_conversations c ON c.id = m.conversation_id
                  JOIN users u ON u.user_id = c.user_id
                 WHERE u.login_id = ? AND m.role = 'assistant' AND m.usage IS NOT NULL AND m.created_at >= ?
                """, (rs, i) -> new TokenTotals(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)),
                loginId, timestamp(since));
        return rows.isEmpty() ? TokenTotals.ZERO : rows.getFirst();
    }

    @Override
    public int purgeDeletedBefore(Instant cutoff) {
        // agent_messages는 FK ON DELETE CASCADE로 함께 지워진다
        return jdbc.update("DELETE FROM agent_conversations WHERE deleted_at IS NOT NULL AND deleted_at < ?", timestamp(cutoff));
    }

    // ---- 행 변환 ----

    private static final RowMapper<Conversation> CONVERSATION = (rs, i) -> new Conversation(
            rs.getString(1), rs.getString(2), rs.getString(3), instant(rs, 4), instant(rs, 5));

    private Message message(ResultSet rs, int rowNum) throws SQLException {
        String toolCalls = rs.getString(6);
        String usage = rs.getString(8);
        return new Message(rs.getString(1), rs.getString(2), rs.getString(3),
                strings(rs.getString(4)), strings(rs.getString(5)),
                toolCalls == null ? null : objectMapper.readTree(toolCalls), instant(rs, 7),
                usage == null ? null : objectMapper.readTree(usage));
    }

    private List<String> strings(String json) {
        List<String> values = new ArrayList<>();
        if (json != null) {
            for (JsonNode node : objectMapper.readTree(json)) {
                values.add(node.asString());
            }
        }
        return values;
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
