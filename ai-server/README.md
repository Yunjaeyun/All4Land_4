# GeoAgent AI 서버 (3일 차)

SafeStay London의 자연어 공간분석 에이전트. **Python + FastAPI + LangGraph**, LLM은 **OpenAI API**.
에이전트의 도구는 DB에 직접 붙지 않고 Spring의 읽기 전용 공간 API(`docs/geoagent/agent-api.md`)를 **HTTP로** 호출한다.
에이전트는 Orca 봇처럼 **폴더 하나(`agents/<name>/agent.yaml` + `SOUL.md`)로 정의**하고, 서버는 `agents/` 아래 정의를 모두 읽어 이름으로 부른다.
6일 차부터 기본 에이전트는 **오케스트레이터**다. 질문을 보고 **치안 에이전트·숙소 에이전트**에게 일을 나눠 맡기고(둘이면 동시에), 결과를 합쳐 답한다.
단일 에이전트 `geo-agent`도 그대로 남아 있어 `agent: "geo-agent"`(또는 `DEFAULT_AGENT=geo-agent`)로 쓸 수 있다. 자세한 설명: `docs/geoagent/day6-work-log.md`.
진행 상황과 답은 `POST /chat/stream`(SSE)으로 실시간으로 받을 수 있다. 화면용 명세: `docs/geoagent/agent-stream-api.md`.

```
브라우저(4일 차~) ──POST /chat/stream──▶ ai-server (FastAPI + LangGraph) ──HTTP GET──▶ Spring /api/agent/** ──▶ PostGIS
                                     │
                                     └──▶ OpenAI API (도구 고르기·답변 쓰기)
```

## 설치

Python 3.11 이상 (3.14.7에서 확인).

```bash
cd ai-server
python -m venv .venv
# Windows: .venv\Scripts\activate   /  macOS·Linux: source .venv/bin/activate
pip install -e ".[dev]"
```

의존성 버전은 `pyproject.toml`에 고정되어 있다. `.venv/`, `*.egg-info/`, `.pytest_cache/`는 저장소 `.gitignore`에 있다.

## 설정

저장소 **루트 `.env`**(또는 `ai-server/.env`, 환경변수)를 읽는다. 키 이름은 루트 `.env.example`에 있다.

| 변수 | 기본값 | 설명 |
|---|---|---|
| `OPENAI_API_KEY` | (없음) | 없으면 `/chat`이 503, `/health`는 동작 |
| `OPENAI_MODEL` | `gpt-5.4-mini` | 저렴한 범용 모델. 다른 모델로 바꾸려면 지정. 호출은 Responses API(`/v1/responses`) — 2026-12-14 `gpt-5-mini` 폐기로 변경 |
| `SPATIAL_API_BASE_URL` | `http://localhost:8080` | Spring 주소 |
| `SPATIAL_API_TIMEOUT_SECONDS` | `10` | Spring 호출 타임아웃(초) |
| `AGENTS_DIR` | `ai-server/agents` | 에이전트 정의 폴더들이 있는 곳 |
| `DEFAULT_AGENT` | `orchestrator` | `/chat`에서 `agent`를 생략했을 때 쓸 에이전트 (6일 차에 `geo-agent` → `orchestrator`) |
| `GEOAGENT_INTERNAL_TOKEN` | (없음) | (7일 차) 있으면 `/health` 밖의 모든 요청에 `X-Internal-Token` 헤더가 같은 값이어야 한다(아니면 401). 없으면 검사하지 않고 경고 로그. Spring도 같은 값을 읽어 헤더로 보낸다 |

빈 값(`OPENAI_MODEL=`)은 기본값으로 처리한다. 키는 `SecretStr`이라 로그·`/health`에 찍히지 않는다.

## 실행

```bash
# 1) Spring을 DB 연결된 기본 프로필로 띄운다 (저장소 루트)
./gradlew bootRun
# 2) AI 서버
cd ai-server
uvicorn geoagent.api:app --port 8000 --reload
```

```bash
curl http://localhost:8000/health
curl -X POST http://localhost:8000/chat -H "Content-Type: application/json" \
     -d '{"message": "안전하고 공원 많은 동네 3곳 추천해줘"}'
# 이어서 묻기: 응답의 session_id를 그대로 보낸다
curl -X POST http://localhost:8000/chat -H "Content-Type: application/json" \
     -d '{"message": "그중 첫 번째 동네 숙소 보여줘", "session_id": "<위 응답의 session_id>"}'
# 에이전트 목록 / 스트리밍 (-N: 버퍼링 없이 이벤트를 바로 출력)
curl http://localhost:8000/agents
curl -N -X POST http://localhost:8000/chat/stream -H "Content-Type: application/json" \
     -d '{"message": "안전한 자치구에서 공원 많은 동네 2곳"}'
```

### API

자세한 형식·예시 스트림·브라우저 코드는 **`docs/geoagent/agent-stream-api.md`**.

| 엔드포인트 | 설명 |
|---|---|
| `GET /health` | `status`, `model`, `openai_key_configured`(값은 노출 안 함), `spatial_api_base_url`, `agents` |
| `GET /agents` | `{default_agent, agents: [{name, display_name, role, tools, delegates}]}` — 키 없이도 동작 |
| `POST /chat` | `{message, session_id?, agent?}` → `{session_id, agent, answer, lsoa_codes, boroughs, tool_calls}` |
| `POST /chat/stream` | 요청은 `/chat`과 같음. SSE 이벤트 `session` → (`tool_start` → `tool_end`)* → `token`* → `done` 또는 `error` |

- `lsoa_codes`·`boroughs`: 이번 질문에서 성공한 도구 결과의 `lsoaCode`·`borough`를 순서대로 중복 없이 모은 값. 지도 강조용
  (`london-lsoa-themes.json`의 `properties.code` / `properties.borough`). 필터 없는 자치구 비교는 상위 3곳(`limit` 있으면 그 수, 최대 5)만.
- `session_id`가 없으면 새로 만든다. 같은 `session_id` + 같은 `agent`로 보내면 대화가 이어진다(메모리 체크포인터, **서버 재시작 시 사라짐**).
- 없는 `agent`는 404, 키가 없으면 `/chat`·`/chat/stream` 모두 503 (스트림을 열기 전에 HTTP 오류로 돌려준다).

### 실제 확인 스크립트 (선택)

```bash
python scripts/smoke_chat.py "캠든에서 조용한 동네 알려줘"
python scripts/smoke_chat.py --stream "캠든에서 조용한 동네 알려줘"   # SSE와 같은 이벤트를 출력
```

`OPENAI_API_KEY`가 없거나 Spring이 응답하지 않으면 호출하지 않고 `[skip]`을 출력한 뒤 끝난다.

### Docker (7일 차)

```bash
docker build -t geoagent-ai ai-server          # 저장소 루트에서. 컨텍스트 = ai-server/
docker run --rm -p 8000:8000 -e OPENAI_API_KEY=... -e SPATIAL_API_BASE_URL=http://host.docker.internal:8080 geoagent-ai
```

- `python:3.14-slim` 2단계 빌드: 의존성(`pyproject.toml`의 `dependencies`만, dev 제외)을 가상환경에 먼저 설치해 레이어를 캐시하고, 실행 이미지에는 가상환경 + `geoagent/` + `agents/`만 복사한다. 비루트 사용자 `app`.
- `uvicorn geoagent.api:app --workers 1`: 대화 기억이 프로세스 메모리(InMemorySaver)라 워커를 늘리면 대화가 워커마다 나뉜다.
- 운영에서는 `docker-compose.prod.yml`의 `ai-server` 서비스로 뜬다(외부 포트 없음, 메모리 256m, `/health` 헬스체크). 이미지는 GitHub Actions가 GHCR에 올린다. `docs/deploy.md`.
- 로컬 개발은 지금처럼 `uvicorn ... --reload`로 따로 띄우면 된다(이미지 불필요).

## 테스트

```bash
cd ai-server
pytest
```

네트워크·API 키 없이 돈다. Spring은 `respx`/`httpx.MockTransport`, LLM은 미리 정한 답을 돌려주는 가짜 모델(`tests/fakes.py`)로 대체한다.

| 파일 | 개수 | 내용 |
|---|---|---|
| `tests/test_tools.py` | 11 | 도구 5개 스키마, 정상·400·404(없는 LSOA / map-only)·연결 실패·타임아웃·500, 숙소 결과 필드 줄이기 (비동기 도구) |
| `tests/test_graph.py` | 7 | 도구 호출 → 결과 → 답변 한 바퀴, `lsoa_codes` 수집, 도구 오류·잘못된 인자·도구 예외·모르는 도구, 호출 한도, 세션 이어가기 |
| `tests/test_registry.py` | 28 | 실제 `geo-agent` 정의, 폴더 로더·자리표시자, 잘못된 정의 11가지, 폴더 이름 규칙, 레지스트리 검색·전체 실패, 런타임 기본 에이전트, (6일 차) 실제 에이전트 4개, 오케스트레이터 정의 규칙·잘못된 정의 6가지, 위임 대상 확인·위임 깊이 |
| `tests/test_api.py` | 10 | `/health`, `/agents`, `/chat` 응답·세션·`agent` 선택(두 번째 에이전트로 라우팅)·없는 에이전트 404, 키 없을 때 503, 잘못된 정의는 시작 때 실패 |
| `tests/test_stream.py` | 10 | SSE 이벤트 순서·내용, 토큰 조각, 도구 오류는 `tool_end(ok=false)`, LLM 예외는 `error`로 종료, HTTP 오류, `/chat`과 세션 공유, SSE 형식 |
| `tests/test_history.py` | 6 | (5일 차) 비어 있는 thread에만 history 채우기 |
| `tests/test_orchestrator.py` | 14 | (6일 차) 한 에이전트/두 에이전트 위임, 병렬 실행, 하위 에이전트 실패, 위임·도구 한도, 결과 합치기, SSE 순서, 질문마다 한도 초기화, 토큰은 최종 답만, geo-agent 그대로 |
| `tests/test_internal_token.py` | 5 | (7일 차) 내부 토큰: 없음·틀림 401(`/agents`·`/chat`·`/chat/stream`), 맞으면 통과·SSE 그대로, `/health`는 열림, 빈 값이면 검사 끔 + 경고, 환경변수·repr 숨김 |
| `tests/test_tool_results.py` | 12 | 지도 강조 규칙(상위 3·limit·최대 5·필터 시 전체), `tool_end` 요약 문구 |

## 구조

```
ai-server/
├── agents/
│   ├── geo-agent/           단일 에이전트 (2~5일 차)
│   │   ├── agent.yaml       이름·표시 이름·역할·도구(→ 진행 문구)·호출 한도·(선택) 모델
│   │   └── SOUL.md          시스템 프롬프트: 존재 이유 + ## How I work + ## Never
│   ├── orchestrator/        (6일 차) 기본 에이전트. tools 대신 delegates + 위임 한도
│   ├── safety-agent/        (6일 차) 치안 에이전트
│   └── accommodation-agent/ (6일 차) 숙소 에이전트
├── geoagent/
│   ├── config.py            환경변수(.env) 설정
│   ├── spatial_client.py    Spring 공간 API httpx.AsyncClient 클라이언트. HTTP 오류를 예외 대신 결과 dict로
│   ├── tools.py             LangChain 비동기 도구 5개 + LLM용 파라미터 스키마
│   ├── agent_spec.py        에이전트 정의 폴더 로더·검증
│   ├── registry.py          agents/ 아래 정의를 모두 읽어 이름으로 찾는 레지스트리
│   ├── runtime.py           레지스트리 + 에이전트별 그래프(지연 생성) + 공용 체크포인터
│   ├── graph.py             LangGraph StateGraph (agent ⇄ tools ReAct 루프, tool_start/tool_end 이벤트)
│   ├── orchestrator.py      (6일 차) 오케스트레이터 그래프: 위임(Send 병렬) → 결과 합치기, agent_start/agent_end 이벤트
│   ├── tool_results.py      도구 결과 해석: tool_end 요약 문구, 지도 강조 규칙
│   ├── streaming.py         graph.astream → SSE 이벤트
│   ├── schemas.py           요청·응답 모델
│   └── api.py               FastAPI (/health, /agents, /chat, /chat/stream) + (7일 차) 내부 토큰 미들웨어
├── Dockerfile               (7일 차) 운영 이미지 (python:3.14-slim, 비루트, uvicorn 워커 1)
├── .dockerignore
├── scripts/smoke_chat.py    실제 OpenAI + Spring 확인용 (--stream 지원)
└── tests/
```

### 그래프 흐름

```
            ┌──────────────────────────────────────────┐
            ▼                                          │
START ──▶ [agent] ──tool_calls 있음──▶ [tools] ────────┘
            │                            · 도구 실행 (Spring HTTP)
            │                            · 결과 → ToolMessage
            │                            · lsoaCode / borough 수집 (자치구 비교는 상위 N개)
            │                            · tool_start / tool_end 이벤트 (스트리밍일 때)
            │                            · tool_call_count += 1
            └──tool_calls 없음──▶ END (answer)

[agent]: SystemMessage(SOUL.md) + 대화 기록 → LLM(bind_tools)
         tool_call_count ≥ max_tool_calls 이면 도구 없이 호출 + "지금까지 결과로 답하라" 지시
```

상태(`AgentState`):

| 필드 | 범위 | 설명 |
|---|---|---|
| `messages` | 세션 누적 (`add_messages`) | Human / AI / Tool 메시지. 시스템 프롬프트는 저장하지 않고 매번 앞에 붙인다 |
| `tool_call_count` | 질문마다 0으로 초기화 | 도구 호출 한도 확인용 |
| `tool_calls`, `lsoa_codes`, `boroughs` | 질문마다 초기화 | `/chat` 응답에 그대로 나간다 |

`langgraph.prebuilt`의 `create_react_agent`/`ToolNode`를 쓰지 않고 `StateGraph`로 직접 짰다. 노드·분기·상태가 코드에 그대로 보이고,
도구 호출 한도, 지도 강조 수집, SSE 진행 이벤트를 tools 노드 안에서 처리하기 위해서다.
노드는 모두 `async`라 그래프는 `ainvoke`/`astream`으로만 실행한다.

### 오케스트레이터 흐름 (6일 차)

```
START ─▶ [start_turn] ─▶ [orchestrator] ──delegate_task 없음──▶ END (최종 답 = 통합)
                            ▲     │ delegate_task(agent, task) × N
                            │     ▼
                            │  [dispatch]  검사·도구 예산 나누기·agent_start
                            │     │ Send × N (병렬)
                            │     ▼
                            │  [specialist] × N  전문 에이전트 그래프(위 agent ⇄ tools) 실행, tool_* 에 agent 붙여 중계, agent_end
                            │     │
                            └─ [merge]  위임 호출 순서대로 tool_calls·lsoa_codes·boroughs 합치기 + ToolMessage
```

한도: 위임 깊이 1(전문 에이전트는 위임 불가), `max_rounds` 2, `max_delegations` 4, 전문 에이전트 도구 호출 합계 `max_tool_calls` 10.

### 오류 처리

도구는 HTTP 오류를 예외로 던지지 않고 JSON 결과로 돌려준다. LLM은 이를 읽고 파라미터를 고치거나 사용자에게 설명한다.

| 상황 | 도구 결과 `error` | LLM에게 주는 안내 |
|---|---|---|
| 400 | `invalid_parameters` | Spring `message`(가능한 값 목록 포함) 그대로 + "고쳐서 다시 호출" |
| 404 + `LSOA를 찾을 수 없습니다…` | `not_found` | 메시지 그대로 |
| 그 밖의 404 (map-only) | `spatial_api_disabled` | 공간 데이터 서버 비활성, 반복 호출 금지 |
| 연결 실패·타임아웃 | `connection_failed` | Spring이 실행 중인지 확인, 반복 호출 금지 |
| 5xx / JSON 아님 | `server_error` | |
| 스키마 위반(예: `limit=500`)·모르는 도구 | `invalid_parameters` / `unknown_tool` | tools 노드가 예외를 결과로 바꿈 |
| 도구 코드 자체의 예외 | `tool_error` | 같은 호출 반복 금지 |
| 호출 한도 초과 | `tool_limit_reached` | 지금까지의 결과로 답하라 |

### 스트리밍 구현 (`/chat/stream`)

`graph.astream(stream_mode=["custom", "messages", "values"])` 하나로 세 가지를 동시에 받는다.

| 모드 | 출처 | SSE |
|---|---|---|
| `custom` | tools 노드가 `get_stream_writer()`로 도구 실행 직전·직후에 쓴 값 | `tool_start`, `tool_end` |
| `messages` | agent 노드 LLM의 토큰 (도구 호출 조각은 버림) | `token` |
| `values` | 단계별 전체 상태 — 마지막 값 | `done` (`/chat`과 같은 객체) |

- 도구는 `httpx.AsyncClient` 기반 **비동기**다. 스레드로 감싸지 않고 이벤트 루프에서 바로 기다리므로 스트리밍 중 다른 요청을 막지 않고,
  클라이언트가 연결을 끊으면 진행 중인 HTTP 호출까지 취소된다.
- 예외는 스트림 밖으로 던지지 않고 `error` 이벤트로 끝낸다(상세 예외는 서버 로그에만).

## 도구 목록

| 도구 | 호출 | 용도 |
|---|---|---|
| `get_indicator_definitions` | `GET /api/agent/indicators` | 지표 의미·단위·출처·1~5 등급 경계값 |
| `search_lsoas` | `GET /api/agent/lsoas` | 자치구·치안 등급·사건률·중위가격·녹지·인구밀도로 LSOA 거르기·정렬 (최대 50개) |
| `get_lsoa_detail` | `GET /api/agent/lsoas/{lsoaCode}` | LSOA 하나의 모든 지표 |
| `summarize_boroughs` | `GET /api/agent/boroughs` | 33개 자치구 비교·정렬 |
| `search_accommodations` | `GET /api/accommodations/search` | 숙소 검색 (기본 5개, 최대 20개, 좌표 등 화면용 필드는 빼고 LLM에 전달) |

`sort`·`order`·`roomType`은 enum, 자치구는 33개 이름을 설명에 넣어 LLM이 정확한 값을 고르게 했다.

## 에이전트 정의 (`agents/<name>/`)

Orca 봇처럼 **에이전트 하나 = 폴더 하나**다. 코드 수정 없이 폴더를 추가하면 `/agents`에 나타나고 `agent` 필드로 부를 수 있다.

```yaml
# agents/geo-agent/agent.yaml
name: geo-agent                 # 폴더 이름과 같아야 함 (소문자·숫자·하이픈)
display_name: GeoAgent
role: 런던 숙소·동네 공간분석 도우미
# model: gpt-5.4-mini           # (선택) 이 에이전트만 다른 모델
max_tool_calls: 8
tools:                          # 쓸 수 있는 도구: SSE tool_start의 진행 문구
  search_lsoas: "동네 조건 비교 중"
  summarize_boroughs: "자치구 치안·녹지 비교 중"
  ...
```

```markdown
<!-- agents/geo-agent/SOUL.md -->
# {display_name}
나는 … 공간 데이터 도구로 확인한 사실만으로 답하는 SafeStay London의 {role}다.
## How I work      ← 답변 원칙, 도구 사용 지침
## Never           ← 추측한 수치, 안전 보장, 데이터에 없는 정보 지어내기 …
```

- `SOUL.md`의 `{name}`, `{display_name}`, `{role}`, `{tools}`, `{max_tool_calls}`는 `agent.yaml` 값으로 채운다.
- `tools`에 없는 도구는 LLM에 바인딩되지 않는다(못 본다).
- 서버 시작 때 검증하고, 하나라도 잘못되면 뜨지 않는다: 파일 누락, 필수값(`name`·`display_name`·`role`·`tools`) 누락,
  코드에 없는 도구, `max_tool_calls < 1`, 폴더 이름 불일치, `SOUL.md`에 `## How I work`/`## Never` 섹션 누락, 기본 에이전트 없음.
- `.`이나 `_`로 시작하는 폴더(예: `_drafts`)는 건너뛴다.
- 6일 차: 숙소·치안 에이전트를 같은 형식으로 추가하고, 오케스트레이터가 레지스트리에서 이름으로 찾아 부른다.
