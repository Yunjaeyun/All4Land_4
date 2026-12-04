# GeoAgent 5일 차 작업 내역

- 날짜: 2026-12-04
- 위치: 브랜치 `jaewon3640/geoagent-day1`. Spring(`src/`)과 `ai-server/` 모두 변경
- 커밋: **하지 않음** (오너가 직접 커밋). push·PR 없음
- 테스트 (모두 오프라인):
  - Spring `./gradlew test`: **82개 실행, 0개 실패, 3개 건너뜀**(DB가 있을 때만 도는 테스트) — 4일 차 65개 + 새 17개
  - JS `node --test src/test/js/*.test.cjs`: **44개 모두 통과** — 4일 차 33개 + 새 11개 (4일 차에 있던 `custom-layer-ranking` 4개 실패는 `89f2731`에서 이미 고쳐져 지금은 통과)
  - ai-server `pytest`: **75개 모두 통과** — 3일 차 69개 + 새 6개 (4일 차에 막혔던 `uuid_utils` DLL 문제는 이번에는 생기지 않음)
- **실제 실행 확인은 PC 성능 때문에 하지 않음.** Docker·DB·Spring(`bootRun`)·uvicorn을 띄우지 않았고 실제 OpenAI도 부르지 않았다. 화면도 브라우저로 열어 보지 못했다

## 목표

4일 차까지는 대화가 화면(새로고침하면 사라짐)과 AI 서버 메모리(재시작하면 사라짐)에만 있었다. 5일 차에는

1. **대화 저장은 Spring이 맡는다.** Spring 중계는 이미 사용자를 알고 모든 SSE 이벤트가 지나가므로, 질문·답변을 그 자리에서 DB에 저장한다. AI 서버는 계속 DB에 붙지 않는다.
2. **소유 확인을 DB로**: HTTP 세션 속성 대신 `users.user_id ↔ agent_conversations` 관계.
3. **조회 API**: 내 대화 목록·메시지·삭제.
4. **AI 서버 재시작 대비**: 이어 묻는 질문에 저장된 최근 메시지를 `history`로 보내고, AI 서버는 그 thread가 비어 있을 때만 채운다.
5. **화면 복원**: 채팅 패널의 "내 대화" 목록, 고르면 메시지·지도 강조 복원, 새로고침하면 마지막 대화 자동 복원.
6. **호출 제한**: 로그인 세션 → 사용자 ID 기준, 하루 한도는 저장된 질문 수로 센다.

## 구조도 — 대화 저장·복원 흐름

```
[질문하기]
브라우저 chat.js ── POST /api/agent/chat/stream {message, session_id?} (CSRF, 세션 쿠키)
     ▼
Spring AgentChatController
  1. 로그인(401)·CSRF(403)·@Valid(400)                         ── 4일 차와 같음
  2. AgentChatRateLimiter.tryAcquire(로그인 ID)   분당 N회 (메모리)      → 429 + Retry-After
  3. AgentChatDailyLimit   store.countQuestionsSince(오늘 0시)  하루 M회 → 429 + Retry-After(자정까지)
  4. store.find(로그인 ID, session_id)
       있음 → 그 대화 이어 쓰기 + recentMessages → history(질문·정상 답 쌍, 최근 10건)
       없음/남의 것/지운 것 → 새 UUID, history 없음
  5. AgentChatClient ── POST /chat/stream {message, session_id, agent?, history?} ──▶ AI 서버
       연결 실패 502 / 200 아니면 상태·JSON 그대로 (아무것도 저장 안 함)
  6. 200: SSE 바이트를 읽을 때마다
       SseEventTap.feed(바이트) ──▶ AgentChatTurn.onEvent(event, data)
            첫 이벤트(session): 새 대화면 agent_conversations INSERT(title=첫 질문 요약)
                                + agent_messages INSERT(role=user)
            done : agent_messages INSERT(role=assistant, status=ok, answer, lsoa_codes, boroughs, tool_calls)
            error / done 없이 끝남 / 브라우저가 떠남 : INSERT(role=assistant, status=error, 실패 문구)
       → 같은 바이트를 그대로 브라우저에 write + flush   (저장이 먼저 끝나고 done이 화면에 닿는다)
     ▼
AI 서버 /chat/stream  (FastAPI + LangGraph, InMemorySaver)
  turn_input(): graph.aget_state(thread).messages가 비었을 때만 history를 질문 앞에 채움
                이미 기억이 있으면 history 무시

[복원하기]
화면 로드(로그인 상태)
  history.js listConversations()  ── GET /api/agent/conversations?size=10 → "내 대화" 목록
  sessionStorage geoagent.sessionId 있음
     └ getConversation(id) ── GET /api/agent/conversations/{id}
          200 → toTurns(messages)로 질문·답 다시 그림, lastHighlight()로 지도 강조(fitBounds 안 함)
          404 → sessionStorage에서 지우고 빈 새 대화
목록 항목 클릭 → 같은 복원(이번에는 fitBounds) / × → DELETE (CSRF) → 목록 새로고침
질문이 끝날 때마다 목록 새로고침 (방금 대화가 맨 위로)

[DB]  users(user_id) 1 ─── N agent_conversations(session_id UNIQUE, deleted_at) 1 ─── N agent_messages
```

## 새로 만든 / 바뀐 파일

| 구분 | 파일 | 내용 |
| --- | --- | --- |
| 새 파일 | `src/main/resources/db/agent-conversations.sql` | 표 2개 + 인덱스 (`CREATE TABLE IF NOT EXISTS`) |
| 새 파일 | `…/domain/agent/conversation/AgentConversationStore.java` | 저장소 인터페이스 + `Conversation`/`Message`/`Page` 레코드(응답 JSON 모양) |
| 새 파일 | `…/domain/agent/conversation/JdbcAgentConversationStore.java` | PostgreSQL 저장소 + 시작 시 스키마 실행 (`!map-only`) |
| 새 파일 | `…/domain/agent/conversation/MemoryAgentConversationStore.java` | `map-only`용 메모리 저장소 (같은 규칙) |
| 새 파일 | `…/domain/agent/conversation/AgentConversationController.java` | 목록·조회·삭제 API |
| 새 파일 | `…/domain/agent/chat/SseEventTap.java` | 중계 바이트를 옆에서 읽는 SSE 해석기 |
| 새 파일 | `…/domain/agent/chat/AgentChatTurn.java` | 질문 하나의 저장(이벤트 → 행), 제목 요약, history 만들기 |
| 새 파일 | `…/domain/agent/chat/AgentChatDailyLimit.java` | 하루 질문 한도 (저장된 질문 수) |
| 새 파일 | `static/js/agent-chat/history.js` | 대화 기록 API 호출 + `toTurns`/`lastHighlight`/`formatWhen` |
| 바뀜 | `…/domain/agent/chat/AgentChatController.java` | 사용자 기준 제한, DB 소유 확인, history, 저장 연결. HTTP 세션 속성(`ownedSessionId`) 삭제 |
| 바뀜 | `…/domain/agent/chat/AgentChatClient.java` | `openStream(…, history)` 오버로드, 비어 있으면 본문에 넣지 않음 |
| 바뀜 | `…/domain/agent/chat/AgentChatProperties.java` | `requests-per-day`, `daily-limit-zone`, `history-messages` |
| 바뀜 | `…/domain/agent/chat/AgentChatRateLimiter.java` | 주석만 (키가 로그인 ID로 바뀜) |
| 바뀜 | `global/config/SecurityConfig.java` | `GET /api/agent/conversations`, `GET·DELETE /api/agent/conversations/*` 로그인 필수 (denyAll보다 앞) |
| 바뀜 | `application.yml` | 위 설정 3개 |
| 바뀜 | `templates/agent-chat/panel.html`, `css/agent-chat/panel.css` | "내 대화" 접이식 목록 |
| 바뀜 | `static/js/agent-chat/chat.js` | 목록·복원·삭제·자동 복원 |
| 바뀜 | `templates/map.html` | `history.js` 불러오기 |
| 바뀜 | `ai-server/geoagent/schemas.py` | `HistoryMessage`, `ChatRequest.history` |
| 바뀜 | `ai-server/geoagent/graph.py` | `history_messages()`, `turn_input()` |
| 바뀜 | `ai-server/geoagent/streaming.py`, `api.py` | `/chat`·`/chat/stream`이 `turn_input()` 사용 |
| 새 파일 | `ai-server/tests/test_history.py` | history 시드 테스트 (6) |
| 새 파일 | `src/test/java/…/domain/agent/chat/SseEventTapTests.java`, `AgentChatTurnTests.java` | 단위 테스트 (3 + 5) |
| 새 파일 | `src/test/java/…/domain/agent/conversation/AgentConversationStoreContract.java` | 두 저장소 공통 규칙 검사 도우미 |
| 새 파일 | `src/test/java/…/domain/agent/conversation/MemoryAgentConversationStoreTests.java` | (3) |
| 새 파일 | `src/test/java/…/domain/agent/conversation/AgentConversationPostgresTests.java` | 실제 PostgreSQL (1, `AGENT_DB_TEST_URL` 있을 때만) |
| 새 파일 | `src/test/js/agent-chat-history.test.cjs`, `agent-chat-restore.test.cjs` | JS (7 + 4) |
| 바뀜 | `src/test/java/…/AgentChatRelayIntegrationTests.java` | 사용자 기준으로 바꾸고 저장·조회·삭제·history 테스트 추가 (7 → 11) |
| 바뀜 | `src/test/java/…/domain/agent/chat/AgentChatControllerTests.java` | 세션 속성 테스트 → 하루 한도·설정 검증 (2 → 3) |
| 바뀜 | `src/test/java/…/BrowserSession.java` | `sendWithoutCsrf()` |
| 바뀜 | `src/test/java/…/MapPageIntegrationTests.java` | 목록 영역·`history.js` 확인 |
| 바뀜 | `docs/geoagent/agent-stream-api.md` | `history` 필드(2장), Spring 표(429·소유·저장), 6장 대화 기록 API |

## 코드 상세 설명

`…/`는 `src/main/java/com/example/AllForLand_SideProj/`, 화면 파일은 `src/main/resources/` 기준이다.

### 1. 스키마 — `db/agent-conversations.sql`

```sql
CREATE TABLE IF NOT EXISTS agent_conversations (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES users (user_id) ON DELETE CASCADE,
    session_id  VARCHAR(100) NOT NULL UNIQUE,      -- AI 서버 session_id = 화면·API의 대화 ID
    agent       VARCHAR(50)  NOT NULL,
    title       VARCHAR(100) NOT NULL,             -- 첫 질문 요약
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted_at  TIMESTAMPTZ                        -- 삭제(숨김)
);
CREATE INDEX IF NOT EXISTS ix_agent_conversations_user_updated ON agent_conversations (user_id, updated_at DESC);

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
```

**왜 SQL 파일 + `CREATE TABLE IF NOT EXISTS`인가** (1일 차 `lsoa_indicators`와 같은 방식):

- JPA 엔티티로 만들면 `layer-db`(`ddl-auto: validate`)에서는 표가 없을 때 앱이 뜨지 않고, 기본 프로필(`update`)에서는 Hibernate가 표를 마음대로 고친다. JPA 엔티티가 아닌 표는 두 설정 모두 **검사하지도 바꾸지도 않는다.**
- 여러 번 실행해도 안전하고, 수동 관리 DB에는 같은 파일을 그대로 적용하면 된다. Flyway 같은 새 의존성도 필요 없다.
- 실행 시점은 `ApplicationRunner`(`@Order(2)`, `lsoa_indicators`는 1) — 컨텍스트가 다 뜬 뒤라 기본 프로필에서도 Hibernate가 `users` 표를 먼저 만든다. FK가 `users(user_id)`를 가리키기 때문에 이 순서가 필요하다.
- 한계: 이후 컬럼을 바꾸려면 `ALTER TABLE … ADD COLUMN IF NOT EXISTS`를 같은 파일에 덧붙여야 한다 (지금은 처음 만드는 것이라 문제없음).

**설계 결정**:

- **대화의 공개 ID = AI 서버 `session_id`(UUID).** 화면은 이미 `session_id`를 들고 있으므로 따로 번호를 노출하지 않는다. 숫자 `id`는 내부 FK용이고 API에 나오지 않아 순서대로 찔러볼 수 없다.
- **삭제는 숨김(`deleted_at`)**: 하루 한도를 "저장된 질문 수"로 세므로, 실제로 지우면 대화를 지워 한도를 되살릴 수 있다. 숨긴 대화는 목록·조회·이어 쓰기 모두에서 "없는 것"과 같다. 대신 내용이 DB에 남으므로 **오래된 숨긴 대화를 실제로 지우는 정리 작업은 남은 일**이다. 사용자 자체를 지우면 `ON DELETE CASCADE`로 모두 지워진다.
- **실패 기록**: `error`로 끝나면 답변 대신 `status='error'` 행에 실패 문구를 남긴다. 화면이 "여기서 실패했다"를 복원할 수 있고, history에서는 이 쌍을 뺄 수 있다.
- 강조 목록·`tool_calls`는 JSONB: `done` 이벤트 값을 그대로 넣고 그대로 돌려준다.
- `ix_agent_messages_user_questions`: 하루 질문 수 세기(`role='user' AND created_at >= ?`)용 부분 인덱스.

### 2. 저장소 — `AgentConversationStore` / `JdbcAgentConversationStore` / `MemoryAgentConversationStore`

인터페이스의 모든 조회는 **로그인 ID를 함께 받아 저장소 안에서 소유를 확인**한다. 그래서 컨트롤러가 확인을 빼먹을 틈이 없다.

| 메서드 | JDBC SQL 요지 |
| --- | --- |
| `find(loginId, id)` | `… FROM agent_conversations c JOIN users u ON u.user_id = c.user_id WHERE u.login_id = ? AND c.session_id = ? AND c.deleted_at IS NULL` |
| `create(loginId, id, agent, title, now)` | `INSERT INTO agent_conversations (…) SELECT user_id, ?, ?, ?, ?, ? FROM users WHERE login_id = ?` — 사용자 행이 없으면 `IllegalStateException` |
| `addMessage(id, message)` | `INSERT INTO agent_messages (…, lsoa_codes, …) SELECT id, …, CAST(? AS jsonb), … FROM agent_conversations WHERE session_id = ?` + `UPDATE … SET updated_at = ?` (한 트랜잭션) |
| `messages(loginId, id)` | `find`로 소유 확인 후 `ORDER BY m.id` |
| `recentMessages(id, n)` | `ORDER BY m.id DESC LIMIT ?` 후 뒤집기 |
| `list(loginId, page, size)` | `WHERE u.login_id = ? AND c.deleted_at IS NULL ORDER BY c.updated_at DESC, c.id DESC LIMIT size+1 OFFSET page*size` — 한 건 더 읽어 `has_next` |
| `delete(loginId, id, now)` | `UPDATE agent_conversations c SET deleted_at = ? FROM users u WHERE u.user_id = c.user_id AND u.login_id = ? AND c.session_id = ? AND c.deleted_at IS NULL` → 바뀐 행 수 > 0 |
| `countQuestionsSince(loginId, since)` | `COUNT(*) … JOIN agent_conversations JOIN users WHERE u.login_id = ? AND m.role = 'user' AND m.created_at >= ?` (숨긴 대화 포함) |

- `users.login_id → user_id`는 매번 JOIN으로 푼다. 1일 차 `DatabaseLayerWorkspaceResolver`와 같은 방식이고, 로그인 정보(`Principal.getName()`)만으로 충분하다.
- 시각은 Java `Clock`에서 정한 `Instant`를 `OffsetDateTime(UTC)`로 넣는다 (테스트에서 시각을 고정할 수 있고, 메모리 저장소와 결과가 같다).
- **프로필**: `JdbcAgentConversationStore`는 `@Profile("!map-only")`. `map-only`에서는 DB 저장과 스키마 실행이 **꺼지고**, 대신 `MemoryAgentConversationStore`(`@Profile("map-only")`)가 같은 규칙을 메모리로 흉내 낸다 (사용자당 대화 50개, 대화당 메시지 200건, 서버를 다시 켜면 사라짐). 커스텀 레이어의 `MemoryLayerRepository`와 같은 역할이다. 이렇게 한 이유: 4일 차부터 채팅 중계는 `map-only`에서도 켜져 있고(테스트도 `map-only`), 저장소가 없으면 중계·목록 API를 따로 끄는 분기가 생긴다. 메모리 대체 덕분에 **DB 없이도 저장·소유 확인·조회·삭제·history를 실제 HTTP로 테스트**할 수 있었다.

### 3. 조회 API — `AgentConversationController`

| 요청 | 응답 |
| --- | --- |
| `GET /api/agent/conversations?page=0&size=20` | `{conversations: [{id, agent, title, created_at, updated_at}], page, size, has_next}`. `page<0`, `size`가 1~50 밖이면 400 |
| `GET /api/agent/conversations/{id}` | `{id, agent, title, created_at, updated_at, messages: [{role, status, content, lsoa_codes, boroughs, tool_calls, created_at}]}` |
| `DELETE /api/agent/conversations/{id}` | 204 |

- 로그인 필수(`SecurityConfig`, 비로그인 401). `DELETE`는 기본 CSRF 규칙 그대로(없으면 403).
- **남의 대화·지운 대화·형식이 틀린 ID(`[A-Za-z0-9_-]{1,100}` 밖)는 모두 같은 404** (`NoSuchElementException` → 기존 `GlobalExceptionHandler`). 403으로 나누면 "그 ID의 대화가 누군가에게 있다"는 사실이 드러난다. 4일 차의 "남의 ID는 새 대화로 바꾼다" 규칙과도 맞다 (어느 쪽이든 남의 대화는 보이지 않는다).
- JSON 필드 이름은 스트리밍 명세와 같은 snake_case(`@JsonProperty`). 시각은 ISO-8601 문자열(Jackson 3 기본값, 테스트로 확인).

### 4. 중계 중 저장 — `SseEventTap` + `AgentChatTurn`

`AgentChatController.relayStream()`은 AI 서버에서 읽은 바이트를 **먼저 `SseEventTap.feed()`에 넣고, 그다음 그대로 브라우저에 쓴다.** 바이트는 바꾸지 않는다(4일 차 "한 글자도 바꾸지 않는다" 테스트 그대로 통과).

`SseEventTap` (Java판 SSE 해석기):

- 바이트에서 `\n`으로 줄을 자른다. UTF-8에서 0x0A는 다른 글자의 일부가 될 수 없으므로 한글이 바이트 중간에서 잘려 와도 안전하다(1~7바이트 단위 테스트).
- 줄 끝 `\r` 제거(CRLF 허용), `data:` 여러 줄 잇기, `:` 주석 무시, 이벤트 이름 기본값 `message` — `stream.js`와 같은 규칙. `\r`만 쓰는 줄바꿈은 AI 서버가 쓰지 않아 지원하지 않는다.
- 한 줄이 1MB를 넘으면 그 이벤트만 버린다(메모리 보호). 중계에는 영향 없음.

`AgentChatTurn` (질문 하나의 기록):

| 받은 것 | 저장 |
| --- | --- |
| 첫 이벤트 (보통 `session`) | 새 대화면 `create`(agent = `session.agent`, 없으면 요청값, 없으면 `geo-agent` / title = 첫 질문 요약) + 질문 행 |
| `done` | 답변 행 (`answer`, `lsoa_codes`, `boroughs`, `tool_calls`) |
| `error` | 실패 행 (`error.message`) |
| `done`/`error` 없이 끝남 | 실패 행 "AI 분석 서버와의 연결이 끊겼습니다…" |
| 브라우저가 먼저 떠남(쓰기 실패) | 실패 행 "답변을 받는 도중 화면 연결이 끊겨 답변이 저장되지 않았습니다." |

- **질문을 "스트림이 열렸을 때" 저장하는 이유**: AI 서버가 스트림 전에 거절한 요청(404 없는 에이전트·503 키 없음·502 연결 실패)은 OpenAI를 부르지 않았으므로 기록도, 하루 한도 소모도 없게 했다. 빈 대화가 목록에 쌓이지도 않는다.
- 저장이 `done`을 브라우저에 쓰기 **전에** 끝나므로, 화면이 `done`을 받자마자 목록을 새로고침해도 방금 대화가 보인다.
- 종료 이벤트 뒤의 이벤트·`fail()`은 무시한다(한 질문에 답 행은 하나).
- **DB 저장 실패는 로그만 남기고 중계를 계속한다.** 답을 받는 것이 기록보다 중요하다고 봤다.
- 브라우저가 떠나면 4일 차처럼 AI 서버 스트림도 닫는다. "멈추기"를 눌렀을 때 뒤에서 계속 답을 받아 저장하는 것보다 사용자의 의도에 맞다고 봤다 (대신 그 답은 저장되지 않는다).
- `title(question)`: 공백을 하나로 줄이고 40자까지, 넘으면 39자 + `…`.

### 5. 소유 확인 — DB 기준으로 변경 (`AgentChatController.ownedConversation`)

- 4일 차: HTTP 세션 속성에 "이 로그인 세션이 시작한 대화 ID" 목록(최대 50) → **삭제**.
- 5일 차: `store.find(로그인 ID, session_id)`. 있으면 이어 쓰고, 없거나 남의 것·지운 것이면 **새 UUID로 새 대화**(4일 차와 같은 동작, 새 ID는 `session` 이벤트로 화면에 감). 남의 대화일 때는 history도 만들지 않으므로 남의 내용이 새지 않는다(테스트로 확인).
- 결과적으로 **같은 사용자는 다시 로그인하거나 다른 창·기기에서도 자기 대화를 이어 쓴다.**
- 요청에 다른 `agent`를 적으면 새 대화로 나눈다(AI 서버도 에이전트별로 기억한다). `agent`를 생략하고 이어 물으면 저장된 에이전트를 AI 서버에 명시해서 보낸다 — AI 서버의 기본 에이전트 설정이 바뀌어도 같은 thread로 간다.

### 6. 호출 제한 — 사용자 기준 + 하루 한도

| 제한 | 키 | 저장 위치 | 기본값 | 초과 시 |
| --- | --- | --- | --- | --- |
| 분당 (`AgentChatRateLimiter`, 4일 차 코드 그대로) | 로그인 세션 ID → **로그인 ID** | 메모리 | `requests-per-minute: 10` | 429 + `Retry-After`(초) |
| 하루 (`AgentChatDailyLimit`, 새) | 로그인 ID | **저장된 질문 수** (`countQuestionsSince(오늘 0시)`) | `requests-per-day: 100`, `daily-limit-zone: Asia/Seoul` | 429 + `Retry-After`(다음 자정까지 초) + "오늘 질문 한도(N회)를 다 썼어요…" |

- 하루 한도를 따로 세지 않고 저장된 질문 수로 세므로 **서버 재시작·서버 여러 대·재로그인에도 같은 값**이다. 대화를 지워도 줄지 않는다(숨김 삭제).
- 순서: 분당 → 하루 → 소유 확인. 분당 제한은 4일 차와 같이 한도를 넘은 요청은 세지 않는다.
- 한계: 하루 한도 확인과 질문 저장 사이에 동시 요청이 몰리면 몇 건 넘을 수 있다(분당 제한이 함께 막는다). 분당 제한은 여전히 메모리라 서버 여러 대면 따로 센다.

### 7. AI 서버 `history` — `schemas.py`, `graph.py`, `streaming.py`, `api.py`

```python
class HistoryMessage(BaseModel):
    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=8000)

class ChatRequest(BaseModel):
    ...
    history: list[HistoryMessage] = Field(default_factory=list, max_length=40)

async def turn_input(graph, config, message, history=()) -> AgentState:
    turn = new_turn_input(message)
    if history:
        snapshot = await graph.aget_state(config)          # 체크포인터 없으면 ValueError → 빈 것으로 봄
        if not (snapshot.values or {}).get("messages"):
            turn["messages"] = [*history_messages(history), *turn["messages"]]
    return turn
```

- **thread가 비어 있을 때만** history(HumanMessage/AIMessage)를 질문 앞에 넣는다. 그래프 입력에 넣으므로 `add_messages`로 thread 기억에 함께 저장되고, 다음 질문부터는 서버 기억이 있으니 history를 무시한다. 이미 기억이 있으면 무시해서 같은 대화가 두 번 들어가지 않는다.
- `/chat`과 `/chat/stream` 모두 `turn_input`을 쓴다. 스트림에서는 `try` 안에서 불러, 상태 조회가 실패해도 `error` 이벤트로 끝난다(스트림은 항상 `done`/`error`로 끝난다는 약속 유지).
- **Spring 쪽 history 만들기** (`AgentChatTurn.history`): 최근 `history-messages*2+4`건을 읽어 "질문 → 정상 답" 쌍만 고르고 마지막 `history-messages`(기본 10)건. 실패한 답과 그 질문, 답 없는 질문은 뺀다(모델이 같은 질문을 두 번 받은 것처럼 보이지 않게). 한도가 홀수면 질문부터 시작하게 한 건 더 줄인다. 내용은 8000자에서 자른다(AI 서버 검증 한도). 새 대화에는 보내지 않고, 비어 있으면 본문에 `history` 키 자체를 넣지 않는다.
- 도구 결과(ToolMessage)는 history에 없다. 그래서 재시작 뒤에는 "앞에서 찾은 동네의 숙소"처럼 이전 답의 **문장**에 나온 정보만 이어진다. 필요하면 도구를 다시 부른다.

### 8. 화면 — `history.js` + `chat.js` + `panel.html`

- `history.js` (`window.AgentChatHistory`, Node에서는 `module.exports`):
  - `listConversations({page, size})`, `getConversation(id)`(404면 `null`), `deleteConversation(id, {headers})`(204·404면 `true`). 모두 `credentials: same-origin`, ID는 `encodeURIComponent`.
  - `toTurns(messages)`: 질문과 다음 답을 묶는다. 답 없는 질문은 `answer: null`.
  - `lastHighlight(turns)`: 강조가 있었던 마지막 정상 답의 `lsoa_codes`·`boroughs`.
  - `formatWhen(iso)`: 오늘이면 `14:05`, 올해면 `12월 3일`, 아니면 `2025. 12. 3.`.
- `panel.html`: 설명 아래 접이식 `<details id="agent-chat-history">` "내 대화 n" — 최근 10개, 항목마다 제목·시각 버튼과 `×`(삭제). 지금 보는 대화는 보라색 배경.
- `chat.js`:
  - 로그인 상태로 열리면 목록을 불러오고, `sessionStorage`에 대화 ID가 있으면 **자동 복원**(지도는 움직이지 않고 강조만). 404면 ID를 조용히 지운다.
  - 항목 클릭 → 복원(`fitBounds` 함). 질문 중·복원 중에는 목록 버튼을 막는다.
  - 복원한 답은 `renderAnswer`(굵게만), "지도에 n곳 강조 [지도에서 보기]", 근거 목록(`tool_calls`로 — 저장된 기록에는 단계별 `summary`가 없어 도구 이름·인자·출처만)을 4일 차와 같은 모양으로 그린다. 실패한 답은 오류 말풍선.
  - `×` → `confirm` → `DELETE`(CSRF 헤더) → 보던 대화면 새 대화로 비우고 목록 새로고침. 403이면 "새로고침해 주세요".
  - 질문이 끝날 때마다(`done`/`error` 모두) 목록 새로고침.
  - "새 대화"는 4일 차와 같다(ID·기록·강조 비움).

## 테스트

### Spring (`./gradlew test`: 82개, 실패 0, 건너뜀 3)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `AgentChatRelayIntegrationTests` (바뀜) | 11 | `map-only` + 실제 포트 + 가짜 AI 서버. 테스트마다 다른 사용자(`chat-user-*`)로 로그인. 기존 7개(401·403·SSE 무변경·버퍼링 없음·오류 전달·400) 유지 + **소유**: 같은 사용자는 다른 로그인 세션에서도 이어 쓰고, 다른 사용자는 새 ID·history 없음·조회 404·삭제 404 / **저장·조회·삭제**: 목록(제목 요약·agent·has_next), 메시지(질문→답, 강조·tool_calls·status, ISO 시각), CSRF 없는 DELETE 403, 204 후 404·목록에서 빠짐, 지운 대화는 새 대화로 / **로그인·파라미터**: 비로그인 401, size 0·51·page -1은 400, 없는 ID 404 / **목록 순서·페이지**: 이어 물은 대화가 맨 위, `size=2` 두 쪽 / **history·실패 기록**: 새 대화엔 history 없음, 이어 물을 때 정확한 history JSON, error 이벤트는 실패 행이고 다음 history에서 빠짐, 저장된 agent를 보냄, 503(스트림 전 실패)은 기록 안 함, done 없이 끊긴 스트림은 실패 행 / **분당 한도**: 같은 사용자의 다른 로그인 세션도 429 |
| `AgentChatControllerTests` (바뀜) | 3 | AI 서버가 꺼져 있으면 502이고 기록·질문 수 0 / 하루 한도: 서울 자정 기준(어제 23:59 질문은 안 셈), 한도 도달 시 3600초, 지워도 그대로, 사용자별, 컨트롤러 429·`Retry-After` / 설정 검증 |
| `AgentChatTurnTests` (새) | 5 | 첫 이벤트에 대화·질문 저장(agent는 session 이벤트에서), done 저장·종료 뒤 무시 / error·끊김 실패 행, agent 기본값 / 기존 대화는 메시지만·updated_at 갱신 / 제목 요약 / history 쌍 고르기·홀수 한도·자르기 |
| `SseEventTapTests` (새) | 3 | 1~7바이트로 쪼갠 한글 스트림, CRLF·여러 줄 data·주석·기본 이름·끝나지 않은 이벤트 버림, 1MB 넘는 줄의 이벤트만 버림 |
| `MemoryAgentConversationStoreTests` (새) | 3 | 공통 규칙(`AgentConversationStoreContract`: 소유·메시지 왕복·목록 순서·페이지·질문 수·숨김 삭제) / 사용자당 50개 / 대화당 200건 |
| `AgentConversationPostgresTests` (새) | 1 (건너뜀) | `AGENT_DB_TEST_URL`이 있을 때만. 임시 스키마에 `users`를 만들고 실제 SQL 파일 두 번 실행 + 같은 공통 규칙 + 없는 사용자 거부 + 사용자 삭제 시 CASCADE |
| `MapPageIntegrationTests` (바뀜) | 3 | "내 대화" 영역과 `history.js`가 지도 페이지에 있고 200 |

- 건너뜀 3개: 기존 2개 + `AgentConversationPostgresTests`. **이 PC에서는 DB를 띄우지 않아 JDBC 저장소의 SQL은 실제 PostgreSQL로 돌려 보지 못했다.** 같은 규칙을 메모리 저장소로는 확인했다.

### JS (`node --test src/test/js/*.test.cjs`: 44개 모두 통과)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `agent-chat-history.test.cjs` (새) | 7 | 목록 URL·쿠키, HTTP 오류 문구, 404 → `null`·ID 인코딩, DELETE + CSRF·404도 성공, `toTurns`(실패·답 없는 질문), `lastHighlight`, `formatWhen` |
| `agent-chat-restore.test.cjs` (새) | 4 | `vm` 가짜 DOM으로 `chat.js` 실행(기존 custom-layer 테스트 방식): 로드 시 목록 + 마지막 대화 자동 복원·활성 표시·실패 답 표시·강조(`fit: false`) / 항목 클릭 복원(`fit: true`), 없는 대화는 안내 / 저장된 ID가 없어졌으면 조용히 지움 / 보던 대화 삭제 → DELETE+CSRF, 화면 비움, 목록 새로고침 |
| 기존 | 33 | 변경 없음, 모두 통과 |

### ai-server (`pytest`: 75개 모두 통과)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `tests/test_history.py` (새) | 6 | 빈 thread는 history → 질문 순서로 LLM에 들어감 / 이미 기억이 있으면 history 무시 / 스트림에서 한 번 채우면 다음 질문엔 서버 기억 사용(중복 없음) / 다른 session은 따로 / role·빈 내용·41건은 422이고 LLM 안 부름 / 빈 history는 이전과 같음 |
| 기존 | 69 | 변경 없음, 모두 통과 |

## 남은 점 / 6일 차에 알아야 할 것

- **실제 실행 확인은 PC 성능 때문에 하지 않음.** DB(Docker) → Spring → uvicorn을 띄우고 확인할 것: 시작 시 `agent_conversations`/`agent_messages`가 만들어지는지(기본·`layer-db` 둘 다), 질문 뒤 목록에 바로 나타나는지, 새로고침 복원, AI 서버만 재시작한 뒤 "그 동네 숙소는?"처럼 이어 물었을 때 맥락이 이어지는지, 모바일 시트에서 목록이 너무 길지 않은지.
- **JDBC SQL은 실제 PostgreSQL에서 돌려 보지 않았다.** `AGENT_DB_TEST_URL=… ./gradlew test --tests "*AgentConversationPostgresTests"`로 먼저 확인 권장.
- **숨긴 대화 정리**: 삭제는 `deleted_at`만 채운다(하루 한도 보호). 개인정보 측면에서 일정 기간(예: 30일) 뒤 실제로 지우는 작업, 또는 하루 사용량 표를 따로 두고 실제 삭제로 바꾸는 것을 검토.
- **6일 차 에이전트 추가**: 대화는 에이전트 하나에 묶인다. 화면에서 에이전트를 고르게 되면 `agent`를 보내야 하고, 다른 에이전트를 고르면 새 대화가 된다(Spring 규칙). 목록 응답에 `agent`가 있으니 표시 이름(`GET /agents`)으로 보여 주면 된다.
- **history 한계**: 도구 결과는 저장하지 않으므로 재시작 뒤에는 이전 답 문장에 있던 정보만 이어진다. 최근 10건(설정 `history-messages`)만 보내므로 아주 긴 대화의 앞부분은 재시작 뒤 잊는다.
- **분당 제한은 여전히 메모리**(서버 여러 대면 따로). 하루 한도는 DB라 문제없음. 동시 요청 시 하루 한도를 몇 건 넘을 수 있음.
- **스트림 전체 시간 제한 없음, AI 서버 8000 포트 인증 없음, 답변 마크다운은 굵게만**: 4일 차와 같다.
- **브라우저가 떠난 질문의 답은 저장되지 않는다**(AI 서버 스트림도 닫음). 이 경우 AI 서버 기억과 DB가 어긋날 수 있다(AI 서버는 답의 일부를 기억할 수도 있음). 사용자 영향은 작다고 봤다.
- **OpenAI 키**: 채팅에 노출된 키는 교체 권장 (2일 차 기록 참고).
