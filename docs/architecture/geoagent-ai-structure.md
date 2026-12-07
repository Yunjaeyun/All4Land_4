# GeoAgent AI 봇 구조

- 기준: 2026-12-07, 브랜치 `jaewon3640/geoagent-day1` (팀 main에 PR #19로 합쳐짐)
- 대상: `ai-server/` (Python 3.14 · FastAPI · LangGraph · OpenAI `gpt-5-mini`)와 Spring 중계 `domain/agent/**`
- 자세한 변경 이력: `docs/geoagent/day1~day10-work-log.md`

## 1. 한눈에 보기

```mermaid
flowchart TB
    Q["사용자 질문"] --> FP{"빠른 경로<br/>fast_routes 키워드"}
    FP -->|"한 분야만 해당"| S1
    FP -->|"두 분야 또는 판단 불가"| O["orchestrator<br/>delegate_task만 가짐"]
    O -->|"delegate_task × N (동시)"| S1["safety-agent<br/>치안"]
    O -->|"delegate_task × N (동시)"| S2["accommodation-agent<br/>숙소"]
    S1 --> T["tools.py → spatial_client.py<br/>Spring 공간 API"]
    S2 --> T
    S1 --> M["merge"]
    S2 --> M
    M --> O2["orchestrator가 결과를 합쳐 최종 답"]
    O2 --> A["SSE: token … done"]
    S1 -.->|"빠른 경로면 전문 에이전트 답이 곧 최종 답"| A
```

```text
질문 ─▶ [빠른 경로 검사] ─ 한 분야 ─▶ 전문 에이전트 하나 ─────────────────────┐
              │                                                           │
              └ 두 분야 ─▶ orchestrator ─ delegate_task × N ─▶ dispatch     │
                               ▲                                  │ Send (동시)
                               │                     ┌────────────┴────────────┐
                               │               safety-agent           accommodation-agent
                               │               agent ⇄ tools          agent ⇄ tools
                               │                     └────────────┬────────────┘
                               └──────────── merge ◀──────────────┘
                                              │
                                   orchestrator 최종 답 ───────────────────────┴─▶ SSE token / done
```

## 2. 에이전트 정의 — 폴더 하나 = 에이전트 하나

```text
ai-server/agents/
├─ orchestrator/          기본 에이전트 (DEFAULT_AGENT)
│   ├─ agent.yaml         delegates, 한도, fast_routes, reasoning_effort
│   └─ SOUL.md            위임·통합 지침 (## How I work / ## Never)
├─ safety-agent/          치안 전문
├─ accommodation-agent/   숙소 전문
└─ geo-agent/             2~5일 차 단일 에이전트 (이전 대화 호환용으로 남김)
```

| 파일 | 읽는 쪽 | 내용 |
| --- | --- | --- |
| `agent.yaml` | 코드 (`agent_spec.py`) | 이름, 표시 이름, 역할, 쓸 도구와 진행 문구, 한도, 모델, 추론 강도 |
| `SOUL.md` | LLM (시스템 프롬프트) | 존재 이유, `## How I work`(답변 원칙·도구 사용법), `## Never`(금지) |

| 에이전트 | 도구 | 한도 | 추론 |
| --- | --- | --- | --- |
| `orchestrator` | `delegate_task` 하나 (Spring 도구 직접 사용 안 함) | 라운드 2, 위임 4번, 전문 에이전트 도구 합계 10 | low |
| `safety-agent` | `summarize_boroughs`, `search_lsoas`, `get_lsoa_detail`, `get_indicator_definitions` | 도구 5 | low |
| `accommodation-agent` | `search_accommodations`, `search_lsoas`, `get_lsoa_detail` | 도구 5 | low |
| `geo-agent` | 위 5개 모두 | 도구 8 | 기본 |

서버가 시작될 때 지키는 규칙 (`agent_spec.py`, `registry.py`). 하나라도 어기면 서버가 시작되지 않는다.
- `SOUL.md`에 `## How I work`와 `## Never`가 모두 있어야 한다.
- `tools`와 `delegates`는 둘 중 하나만 둔다 (오케스트레이터는 위임만 한다).
- 코드에 없는 도구 이름, 없는 위임 대상, 자기 자신에게 위임하는 설정, 깊이 2 이상의 위임은 거부한다.
- 폴더 이름과 `name`이 같아야 한다.

## 3. 오케스트레이터 그래프 (`geoagent/orchestrator.py`)

```text
START
  │
start_turn ── 위임 관리 값 초기화, 빠른 경로 판단(pick_fast_agent)
  │
  ├─ 빠른 경로 ─▶ specialist(그 에이전트) ─▶ END  (전문 에이전트 답 = 최종 답)
  │
orchestrator (LLM) ── delegate_task 호출 없음 ─▶ END
  │ delegate_task(agent, task) × N
dispatch ── 검사: 모르는 에이전트 / 빈 작업 / task 1000자 초과 / 위임·라운드·도구 한도
  │         도구 예산을 위임마다 나눠 줌, agent_start × N
  │ Send("specialist", job) × N   ← 같은 단계에서 동시 실행
specialist ── 전문 에이전트 그래프(graph.py: agent ⇄ tools), 대화 기억 없음
  │           tool_start / tool_end에 agent 이름을 붙여 중계, 끝나면 agent_end
merge ── 위임 순서대로 tool_calls · lsoa_codes · boroughs 합침, 위임마다 ToolMessage(JSON)
  │
  └─▶ orchestrator (다음 라운드 또는 최종 답)
```

- 대화 기억: 오케스트레이터 그래프만 LangGraph 체크포인터를 가진다(`thread_id = session_id`, AI 서버 메모리). 전문 에이전트는 이전 대화를 모르므로 오케스트레이터가 `task`에 맥락을 모두 담는다.
- AI 서버를 다시 켜서 기억이 비면, Spring이 DB에 저장된 최근 메시지 10개를 `history`로 보내 채운다.
- 빠른 경로 키워드 (`agents/orchestrator/agent.yaml`의 `fast_routes`)
  - 치안: 치안, 안전, 범죄, 사건, 위험, 녹지, 공원, 인구, 밀도, 조용
  - 숙소: 숙소, 숙박, 에어비앤비, airbnb, 호텔, 가격, 저렴, 싼 곳, 비싼, 1박, 침실, 슈퍼호스트
  - 두 분야 키워드가 모두 있거나 둘 다 없으면 오케스트레이터로 간다. `GEOAGENT_FAST_PATH=false`면 끈다.

## 4. 도구 (`geoagent/tools.py` → `spatial_client.py`)

AI 서버는 DB에 직접 붙지 않는다. 데이터는 모두 Spring API로 가져온다.

| 도구 | 부르는 Spring API | 하는 일 |
| --- | --- | --- |
| `get_indicator_definitions` | `GET /api/agent/indicators` | 지표 뜻과 5단계 등급 기준 |
| `search_lsoas` | `GET /api/agent/lsoas` | 조건(치안 등급, 가격, 녹지, 인구밀도, 자치구)과 정렬로 동네 찾기 |
| `get_lsoa_detail` | `GET /api/agent/lsoas/{lsoaCode}` | 동네 하나의 상세 지표 (코드 형식 `^E0[0-9]{7}$` 검사, 경로는 `quote`로 처리) |
| `summarize_boroughs` | `GET /api/agent/boroughs` | 자치구별 사건률·녹지 등 비교 |
| `search_accommodations` | `GET /api/accommodations/search` | 가격·방·인원·슈퍼호스트·거리 조건 숙소 검색 |

- 정렬 열은 Spring의 `AgentLsoaSort` enum으로 고정해 SQL 인젝션을 막는다.
- 도구 결과는 `tool_results.py`가 화면용 요약 문구와 지도 강조 목록(`lsoa_codes`, `boroughs`)으로 바꾼다. 강조는 자치구 비교일 때 `limit` 기본 3, 최대 5다.

## 5. 한 번의 질문이 지나가는 길

```mermaid
sequenceDiagram
    participant B as 브라우저 chat.js
    participant S as Spring AgentChatController
    participant DB as PostGIS
    participant A as AI 서버 /chat/stream
    participant L as OpenAI
    B->>S: POST /api/agent/chat/stream (세션 쿠키, X-CSRF-TOKEN)
    S->>S: 입력 검증 → 분당 10회·하루 100회 제한 → 대화 소유 확인
    S->>DB: 질문 저장 (agent_messages role=user)
    S->>A: POST /chat/stream + X-Internal-Token (+ history)
    A->>L: 위임 결정·도구 선택·답 작성
    A->>S: GET /api/agent/** (도구 호출)
    A-->>S: SSE session, agent_start, tool_start/end, token…, done(usage)
    S-->>B: SSE 바이트를 바꾸지 않고 바로 중계
    S->>DB: done을 보고 답변 저장 (lsoa_codes, boroughs, tool_calls, usage)
    B->>B: 진행 단계 표시 → 답 렌더(markdown.js) → 지도 강조
```

SSE 이벤트 순서: `session` → `agent_start` × k → `tool_start`/`tool_end`(agent) … → `agent_end` × k → (다음 라운드) → `token` … → `done` 또는 `error`. 명세는 `docs/geoagent/agent-stream-api.md`에 있다.

## 6. 안전장치

| 위치 | 장치 |
| --- | --- |
| Spring | 로그인 필수, CSRF, 질문 1~2000자, 분당 10회·하루 100회, 남의 `session_id`는 새 대화로 바꿈, 스트림 제한 300초 |
| Spring ↔ AI 서버 | `X-Internal-Token` 검사 (`/health`만 제외), AI 서버 8000 포트는 외부에 열지 않음 |
| AI 서버 | 에이전트별 도구 화이트리스트, 도구 인자 스키마 검사, 위임 깊이 1·라운드·횟수·도구 합계 한도, task 1000자 |
| 프롬프트 (SOUL `## Never`) | 추측한 수치 금지, 안전 보장 금지, 결과에 없는 코드·숙소 만들기 금지, 범위 밖 판단 금지 |
| 화면 | `markdown.js`는 `innerHTML`을 쓰지 않고 DOM 노드로 그림 (XSS 방지) |

## 7. 사용량 (10일 차)

- AI 서버 `usage.py`가 LLM 호출마다 토큰을 더해 `done.usage`에 싣는다: `model`, `input_tokens`, `output_tokens`, `reasoning_tokens`, `cached_input_tokens`, `total_tokens`, `llm_calls`.
- Spring은 이 값을 `agent_messages.usage`(JSONB)에 저장한다. `GET /api/agent/usage`가 오늘과 이번 달 합계와 대략 비용을 계산한다. 단가는 `application.yml`의 `geoagent.usage.*`에 있다.

## 8. Orca 봇 구조와의 관계

코드를 가져온 것이 아니라 설계 개념을 참고해 LangGraph로 직접 구현했다.

| Orca 봇 | GeoAgent |
| --- | --- |
| `SOUL.md` (How I work / Never) | `agents/<이름>/SOUL.md`, 두 섹션 강제 |
| 봇 설정 파일 | `agent.yaml` |
| 봇은 코드 작업을 워커에게 맡김 | 오케스트레이터는 `delegate_task`만 가짐 |
| 워커 spec에 맥락을 모두 담음 | 전문 에이전트는 기억이 없어 `task`에 맥락을 담음 |
| 워커는 다시 위임하지 않음, 고치기 시도 한도 | 위임 깊이 1, 라운드 2, 위임 4번 |
| 진행 상황 표시 | SSE `agent_start`/`tool_start` ("치안 에이전트: 자치구 비교 중") |
| 채팅 기록 | Spring이 DB에 대화 저장, 제목이 붙은 목록 |
