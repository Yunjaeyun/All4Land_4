# 저장 DB 구조

- 기준: 2026-12-07, 브랜치 `jaewon3640/geoagent-day1`
- DB: PostgreSQL + PostGIS 17 (운영은 VM의 `db` 컨테이너, 외부 비공개, `pgdata` 볼륨)
- 표를 만드는 방법은 두 가지다.
  - **JPA 엔티티**(8개 표): Hibernate `ddl-auto`가 만든다.
  - **SQL 스크립트**(3개 표): 앱이 시작될 때 실행하며 `IF NOT EXISTS`라 여러 번 돌려도 안전하다.
    - `src/main/resources/db/agent-conversations.sql` (`JdbcAgentConversationStore`)
    - `src/main/resources/db/lsoa-indicators.sql` (`LsoaIndicatorDataLoader`)

## 1. ERD

```mermaid
erDiagram
    users ||--o{ accommodation_favorites : "찜"
    users ||--o{ restaurants : "등록 (user_id NULL 허용)"
    users ||--o{ user_custom_layers : "만듦"
    users ||--o{ agent_conversations : "대화"
    safety_zones ||--o{ accommodations : "속한 LSOA"
    safety_zones ||--o{ restaurants : "속한 LSOA"
    safety_zones ||--|| lsoa_indicators : "lsoa_code 1:1 (FK 없음)"
    accommodations ||--o{ accommodation_favorites : "찜됨"
    user_custom_layers ||--o{ custom_markers : "마커"
    agent_conversations ||--o{ agent_messages : "메시지"

    users {
        bigint user_id PK
        varchar login_id UK
        varchar password
        varchar nickname
        varchar role
    }
    safety_zones {
        bigint safety_zone_id PK
        varchar lsoa_code UK
        varchar lsoa_name
        geometry geometry "MultiPolygon 4326"
        int population
        int crime_count
        numeric crime_rate
        int safety_level "1~5"
    }
    lsoa_indicators {
        varchar lsoa_code PK
        varchar borough
        numeric accommodation_median_price
        int accommodation_sample_count
        numeric population_density
        numeric greenspace_percent
    }
    accommodations {
        bigint accommodation_id PK
        bigint safety_zone_id FK
        varchar name
        varchar room_type
        numeric price_total
        numeric latitude
        numeric longitude
        int max_guests
        int bedrooms
        boolean is_superhost
    }
    accommodation_favorites {
        bigint accommodation_favorite_id PK
        bigint user_id FK
        bigint accommodation_id FK
    }
    restaurants {
        bigint restaurant_id PK
        bigint safety_zone_id FK
        bigint user_id FK
        varchar name
        numeric latitude
        numeric longitude
        varchar address
        varchar cuisine_type
        numeric rating
    }
    user_custom_layers {
        bigint custom_layer_id PK
        bigint user_id FK
        varchar layer_name
        boolean is_public
    }
    custom_markers {
        bigint marker_id PK
        bigint custom_layer_id FK
        numeric latitude
        numeric longitude
        varchar title
    }
    agent_conversations {
        bigint id PK
        bigint user_id FK
        varchar session_id UK
        varchar agent
        varchar title
        timestamptz deleted_at
    }
    agent_messages {
        bigint id PK
        bigint conversation_id FK
        varchar role "user | assistant"
        varchar status "ok | error"
        text content
        jsonb lsoa_codes
        jsonb boroughs
        jsonb tool_calls
        jsonb usage
    }
```

## 2. 텍스트 ERD

```text
                         users (user_id PK, login_id UK)
          ┌──────────────┬──────────┼───────────────┬────────────────────┐
          │1:N           │1:N       │1:N            │1:N                 │
 accommodation_     restaurants  user_custom_    agent_conversations
 favorites          (user_id      layers          (session_id UK, ON DELETE CASCADE)
 (user, acc UK)      NULL 허용)      │1:N             │1:N
          │N:1           │N:1     custom_markers   agent_messages
 accommodations ─────────┤                         (ON DELETE CASCADE)
          │N:1           │N:1
          └──── safety_zones (lsoa_code UK, MultiPolygon) ─ 1:1 ─ lsoa_indicators (lsoa_code PK)
                                                            (같은 코드로 연결, FK는 없음)
 green_spaces: 엔티티만 있고 적재 코드 없음 (다른 표와 관계 없음)
```

## 3. 표 설명

### 지도·데이터 (시작할 때 적재)

| 표 | 만드는 곳 | 행 수 | 설명 |
| --- | --- | --- | --- |
| `safety_zones` | JPA `SafetyZone` | LSOA 약 4,994 | LSOA 경계(PostGIS MultiPolygon, SRID 4326), 인구, 사건 수, 사건률, 치안 등급 1~5 |
| `lsoa_indicators` | SQL 스크립트 | LSOA 수만큼 | 자치구, 면적, 숙소 중위가격·표본 수·등급, 인구밀도·등급, 녹지 비율·등급. `london-lsoa-themes.json`에서 적재 |
| `accommodations` | JPA `Accommodation` | 9,993 | Airbnb 숙소. 좌표, 방 종류, 가격, 인원, 침실, 청결·만족 점수, 슈퍼호스트, 도심·지하철 거리 |
| `green_spaces` | JPA `GreenSpace` | 0 | Polygon 녹지. 엔티티만 있음 |

### 사용자 데이터

| 표 | 만드는 곳 | 설명 |
| --- | --- | --- |
| `users` | JPA `User` | 로그인 ID(고유), 비밀번호(해시), 닉네임, 권한 |
| `accommodation_favorites` | JPA | 숙소 찜. `(user_id, accommodation_id)` 고유 |
| `restaurants` | JPA `Restaurant` | 맛집. 좌표로 속한 `safety_zone`을 찾아 저장(런던 밖이면 거부). 이름 150자, 주소 255자, 위도·경도 소수 8자리, 평점 0~5 소수 2자리 |
| `user_custom_layers` / `custom_markers` | JPA | 나만의 장소 레이어와 마커. `layer-db` 프로필에서만 DB, 기본은 세션 메모리 |

JPA 표는 모두 `BaseEntity`의 `created_at`, `updated_at`을 가진다.

### AI 대화 (GeoAgent 5·7·10일 차)

**`agent_conversations`**: 대화 하나에 한 행.

| 열 | 타입 | 설명 |
| --- | --- | --- |
| `id` | BIGSERIAL PK | |
| `user_id` | BIGINT FK → users, ON DELETE CASCADE | 대화 주인. 남의 대화는 조회·이어 쓰기 불가 |
| `session_id` | VARCHAR(100) UNIQUE | AI 서버의 대화 ID (= LangGraph `thread_id`) |
| `agent` | VARCHAR(50) | 이 대화를 맡은 에이전트 (`orchestrator`, `geo-agent` 등). 이어 물을 때 그대로 보냄 |
| `title` | VARCHAR(100) | 첫 질문을 40자(코드 포인트 기준)로 자른 제목 |
| `created_at`, `updated_at` | TIMESTAMPTZ | 목록은 `updated_at` 최신순 |
| `deleted_at` | TIMESTAMPTZ | 삭제하면 숨김만. 하루 질문 수가 줄지 않게 행을 남기고 30일 뒤 실제 삭제 |

**`agent_messages`**: 질문과 답변 한 건에 한 행.

| 열 | 타입 | 설명 |
| --- | --- | --- |
| `conversation_id` | BIGINT FK → agent_conversations, ON DELETE CASCADE | |
| `role` | `user` \| `assistant` | |
| `status` | `ok` \| `error` | 오류·멈춤·시간 초과로 끝난 답은 `error` |
| `content` | TEXT | 질문 또는 답변 본문(마크다운) |
| `lsoa_codes`, `boroughs` | JSONB, 기본 `[]` | 지도 강조 대상. 대화를 다시 열 때 강조 복원 |
| `tool_calls` | JSONB | 근거: 도구 이름, 인자, 요약, 맡은 에이전트 |
| `usage` | JSONB, NULL 허용 (10일 차) | `{"model","input_tokens","output_tokens","reasoning_tokens","cached_input_tokens","total_tokens","llm_calls"}` |

인덱스

| 인덱스 | 쓰는 곳 |
| --- | --- |
| `ix_agent_conversations_user_updated (user_id, updated_at DESC)` | 내 대화 목록 |
| `ix_agent_messages_conversation (conversation_id, id)` | 대화 열기, history 10개 |
| `ix_agent_messages_user_questions (created_at) WHERE role='user'` | 하루 100회 한도 계산 |
| `ix_agent_conversations_deleted (deleted_at) WHERE deleted_at IS NOT NULL` | 매일 04:30(Asia/Seoul) 정리 작업 `AgentConversationPurger` |

## 4. 저장 위치 정리

```text
            ┌──────────────── PostGIS (영구) ────────────────┐
            │ 회원·찜·맛집·레이어(layer-db)·대화·메시지·usage   │
            │ 치안구역·LSOA 지표·숙소 (시작할 때 적재)          │
            └───────────────────────────────────────────────┘
  Spring 메모리 (재시작하면 사라짐)      AI 서버 메모리 (재시작하면 사라짐)
  - 분당 호출 제한 카운터               - LangGraph 체크포인터 (thread = session_id)
  - 로그인 세션, 기본 프로필의 레이어      → 비면 Spring이 history 10개로 다시 채움
  - map-only 프로필의 대화 (Memory…Store)
  브라우저 sessionStorage: 지금 보는 대화 ID (geoagent.sessionId)
```

- AI 서버는 DB 계정을 갖지 않는다. 대화 저장은 SSE를 중계하는 Spring이 맡는다.
- ERD Cloud에 `agent_messages.usage` 열이 아직 반영되지 않았다 (`docs/remaining-work.md`).
