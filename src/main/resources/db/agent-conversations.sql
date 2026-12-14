-- GeoAgent 대화 기록 (5일 차). Spring 채팅 중계(AgentChatController)가 질문·답변을 저장한다.
-- JPA 엔티티가 아니므로 ddl-auto(update/validate)와 무관하며, JdbcAgentConversationStore가 시작 시 실행한다.
-- 여러 번 실행해도 안전하다(IF NOT EXISTS). layer-db 등 수동 관리 DB에도 그대로 적용할 수 있다.
-- users 표(JPA User 엔티티)가 먼저 있어야 한다: 기본 프로필은 Hibernate가 시작 때 만들고, 이 스크립트는 그 뒤(ApplicationRunner)에 돈다.
CREATE TABLE IF NOT EXISTS agent_conversations (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES users (user_id) ON DELETE CASCADE,
    session_id  VARCHAR(100) NOT NULL UNIQUE,          -- AI 서버 session_id = 화면·API의 대화 ID
    agent       VARCHAR(50)  NOT NULL,
    title       VARCHAR(100) NOT NULL,                 -- 첫 질문 요약
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted_at  TIMESTAMPTZ                            -- 삭제(숨김). 하루 질문 수는 삭제해도 줄지 않게 행을 남긴다
);
CREATE INDEX IF NOT EXISTS ix_agent_conversations_user_updated
    ON agent_conversations (user_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS agent_messages (
    id              BIGSERIAL   PRIMARY KEY,
    conversation_id BIGINT      NOT NULL REFERENCES agent_conversations (id) ON DELETE CASCADE,
    role            VARCHAR(10) NOT NULL CHECK (role IN ('user', 'assistant')),
    status          VARCHAR(10) NOT NULL DEFAULT 'ok' CHECK (status IN ('ok', 'error')),
    content         TEXT        NOT NULL,
    lsoa_codes      JSONB       NOT NULL DEFAULT '[]'::jsonb,
    boroughs        JSONB       NOT NULL DEFAULT '[]'::jsonb,
    tool_calls      JSONB,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS ix_agent_messages_conversation ON agent_messages (conversation_id, id);
CREATE INDEX IF NOT EXISTS ix_agent_messages_user_questions ON agent_messages (created_at) WHERE role = 'user';
-- 7일 차: 숨긴 지 오래된 대화를 지우는 작업(AgentConversationPurger)이 deleted_at으로 찾는다
CREATE INDEX IF NOT EXISTS ix_agent_conversations_deleted
    ON agent_conversations (deleted_at) WHERE deleted_at IS NOT NULL;
-- 10일 차: 답변마다 쓴 OpenAI 토큰 합계(AI 서버 done.usage). 새 열이라 기존 행·기존 코드에 영향이 없다(NULL 허용)
ALTER TABLE agent_messages ADD COLUMN IF NOT EXISTS usage JSONB;
