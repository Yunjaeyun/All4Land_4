# GeoAgent 3일 차 작업 내역

- 날짜: 2026-12-03
- 위치: `C:/Users/admin/Desktop/All4Land_4` (브랜치 `jaewon3640/geoagent-day1`), `ai-server/`
- 커밋: `61dcba4 feat: GeoAgent AI 서버(Python + LangGraph) 추가` (2·3일 차 코드를 함께 커밋), `f99df10 docs`(스트리밍 API 명세 포함)
- 테스트: 오프라인 pytest **69개 통과** (테스트 함수 54개, 일부는 여러 입력으로 반복)
- 실제 실행 확인: **하지 않음.** PC 성능 때문에 DB·Spring·AI 서버를 띄우지 않았고, 실제 OpenAI도 호출하지 않았다.
- 참고: 작업 도중 PC가 꺼져 워커가 멈췄다. 코드·테스트·명세는 이미 끝나 있었고, 이 기록만 나중에 코드를 읽고 작성했다.

## 목표

1. **Orca식 에이전트 정의**: 에이전트를 코드가 아닌 **폴더(설정 + SOUL)** 로 정의하고, 여러 에이전트를 이름으로 고를 수 있게 한다. 6일 차 멀티 에이전트의 바탕.
2. **SSE 스트리밍**: 답이 다 만들어질 때까지 기다리지 않고 "자치구 치안·녹지 비교 중 → 자치구 5곳 비교 → 답변 글자 조각 → 완료"를 실시간으로 보낸다. 4일 차 채팅 화면의 바탕.
3. **지도 강조 다듬기**: 자치구 비교를 조건 없이 부르면 33곳이 모두 강조되던 문제 해결.

```
                       POST /chat          POST /chat/stream (SSE)        GET /agents
                           │                       │                          │
                           ▼                       ▼                          │
                 ┌────────────────────── api.py ──────────────────────┐       │
                 │ prepare(): 에이전트 찾기(404) → 그래프 준비(503) → session_id │
                 └───────────────┬───────────────────────┬────────────┘       │
                                 │ ainvoke               │ astream            │
                                 ▼                       ▼                    ▼
                       AgentRuntime (runtime.py) ── AgentRegistry (registry.py)
                       에이전트별 그래프 캐시          agents/<name>/ 폴더 읽기·검증
                                 │                       │
                                 ▼                       ▼
                       LangGraph (graph.py, async)   agents/geo-agent/
                       agent ⇄ tools                 ├─ agent.yaml (설정·도구·진행 문구)
                         │ tools 노드가 tool_start/   └─ SOUL.md   (How I work / Never)
                         │ tool_end 이벤트를 씀
                         ▼
                   tools.py (async) → spatial_client.py (httpx.AsyncClient) → Spring API
```

## 새로 만든 / 바뀐 / 지운 파일

| 구분 | 파일 | 내용 |
| --- | --- | --- |
| 새 파일 | `ai-server/agents/geo-agent/agent.yaml` | 에이전트 설정 |
| 새 파일 | `ai-server/agents/geo-agent/SOUL.md` | 에이전트 역할·지침 (시스템 프롬프트) |
| 새 파일 | `ai-server/geoagent/registry.py` | 에이전트 레지스트리 |
| 새 파일 | `ai-server/geoagent/runtime.py` | 레지스트리 + 에이전트별 그래프 캐시 |
| 새 파일 | `ai-server/geoagent/schemas.py` | 요청·응답 모델 (api.py에서 분리) |
| 새 파일 | `ai-server/geoagent/streaming.py` | SSE 이벤트 생성 |
| 새 파일 | `ai-server/geoagent/tool_results.py` | 도구 결과 요약 문구 + 지도 강조 규칙 |
| 새 파일 | `ai-server/tests/test_registry.py`, `test_stream.py`, `test_tool_results.py` | 새 테스트 |
| 새 파일 | `docs/geoagent/agent-stream-api.md` | `/chat`, `/chat/stream`, `/agents` 명세 (4일 차 화면용) |
| 바뀜 | `geoagent/agent_spec.py` | 파일 하나 → 폴더 하나 로더로 변경 |
| 바뀜 | `geoagent/graph.py` | 노드를 `async`로, 도구 노드가 진행 이벤트를 씀 |
| 바뀜 | `geoagent/tools.py`, `geoagent/spatial_client.py` | 동기 → 비동기(`httpx.AsyncClient`) |
| 바뀜 | `geoagent/api.py` | `/agents`, `/chat/stream` 추가, `agent` 선택 |
| 바뀜 | `geoagent/config.py` | `agents_dir`, `default_agent` 설정 추가 |
| 바뀜 | `tests/*`, `scripts/smoke_chat.py`, `README.md`, `pyproject.toml` | 새 구조에 맞춤 |
| 지움 | `ai-server/agents/geo_agent.md` | 2일 차 단일 파일 정의 → 폴더 구조로 옮김 |

## 코드 상세 설명

경로는 모두 `ai-server/` 기준이다.

### 1. 에이전트 정의 폴더 — `agents/geo-agent/`

Orca 봇의 `SOUL.md`처럼 **에이전트 하나 = 폴더 하나**다. 설정(기계가 읽음)과 성격·지침(LLM이 읽음)을 두 파일로 나눴다.

**`agent.yaml`**

```yaml
name: geo-agent                 # API 식별자 (/chat의 "agent" 값). 폴더 이름과 같아야 함
display_name: GeoAgent          # 화면 표시 이름
role: 런던 숙소·동네 공간분석 도우미
language: ko
# model: gpt-5-mini             # (선택) 이 에이전트만 다른 모델
max_tool_calls: 8
tools:                          # 도구 이름: SSE tool_start에 보여줄 진행 문구
  get_indicator_definitions: "지표 뜻과 등급 기준 확인 중"
  search_lsoas: "동네 조건 비교 중"
  get_lsoa_detail: "동네 상세 지표 확인 중"
  summarize_boroughs: "자치구 치안·녹지 비교 중"
  search_accommodations: "숙소 찾는 중"
```

- `tools`에 없는 도구는 LLM이 **아예 보지 못한다** (그래프가 이 목록만 LLM에 붙임). 에이전트마다 쓸 도구를 파일로 제한할 수 있다.
- 진행 문구를 설정에 둔 덕분에, 화면 문구를 바꿀 때 코드를 고치지 않아도 된다.

**`SOUL.md`** (시스템 프롬프트)

- 첫 문단: 존재 이유 한 문장 ("런던 여행자가 동네와 숙소를 고를 수 있도록, 공간 데이터 도구로 확인한 사실만으로 답하는 …").
- `## How I work`: 답변 원칙(한국어, 도구로 확인한 값만, 치안은 "기록된 사건 기준", 가격 데이터는 약 720개 LSOA에만 있음, 결론 → 근거 → 주의사항)과 도구 사용 지침(권장 순서, 표현 → 파라미터 변환, 오류 코드별 대응, 호출 한도). 3일 차에 "자치구 순위를 물으면 `limit`을 주라"는 지침을 추가했다(아래 강조 규칙과 연결).
- `## Never`: 추측한 수치 금지, 데이터에 없는 정보(맛집·교통·실시간 범죄·예약 가능 여부) 지어내기 금지, 안전 보장 금지, 도구 결과에 없는 LSOA 코드·숙소 이름 만들기 금지, 오류 난 도구를 같은 파라미터로 반복 호출 금지.
- `{display_name}`, `{role}`, `{tools}`, `{max_tool_calls}` 자리표시자는 `agent.yaml` 값으로 채워진다.

### 2. 정의 로더 — `geoagent/agent_spec.py`

`load_agent_dir(directory, available_tools)`가 폴더 하나를 읽어 불변 dataclass `AgentSpec`을 돌려준다.

검증 순서 (하나라도 틀리면 `AgentSpecError`에 이유를 담아 멈춤):

1. `agent.yaml` 존재·YAML 형식·`키: 값` 형태인지
2. `SOUL.md` 존재
3. 필수값 `name`, `display_name`, `role`, `tools`
4. `name`이 소문자·숫자·하이픈(`^[a-z][a-z0-9-]*$`)이고 **폴더 이름과 같은지**
5. `tools` 파싱 (`_parse_tools`): `{도구: 문구}` 매핑(권장) 또는 도구 이름 목록(문구는 기본값 "도구 실행 중") 모두 허용, 비어 있으면 오류
6. 코드에 없는 도구 이름이 있으면 가능한 값 목록과 함께 오류 (오타를 서버 시작 때 잡음)
7. `max_tool_calls`가 1 이상의 정수인지
8. `SOUL.md`에 `## How I work`, `## Never` 섹션이 모두 있는지 (Orca SOUL 형식 강제)
9. 자리표시자를 치환해 `system_prompt` 완성

`AgentSpec`의 도우미:
- `label_for(tool_name)`: SSE `tool_start`에 실을 진행 문구 (없으면 "도구 실행 중")
- `summary()`: `GET /agents`에 내보낼 공개 정보(이름·표시 이름·역할·도구). **프롬프트 본문은 내보내지 않는다.**

### 3. 레지스트리 — `geoagent/registry.py`

`AgentRegistry.load(agents_dir, available_tools)`:

- `agents/` 아래 폴더를 이름순으로 모두 읽는다. `.`이나 `_`로 시작하는 폴더는 건너뛴다(임시·비활성 정의용).
- **하나라도 잘못되면 전체가 실패한다.** 잘못된 에이전트가 조용히 빠져서 나중에 "없는 에이전트" 오류로 발견되는 일을 막기 위해서다.
- 같은 이름이 두 번 나오면 오류. 폴더가 없거나 비어 있어도 오류.
- `get(name)`: 없으면 `UnknownAgentError`(가능한 이름 목록 포함) → API에서 404로 바뀐다.
- 6일 차 오케스트레이터는 이 레지스트리에서 숙소·치안 에이전트를 이름으로 찾아 부르게 된다. 새 에이전트는 `agents/<name>/` 폴더만 추가하면 된다.

### 4. 런타임 — `geoagent/runtime.py`

`AgentRuntime`은 레지스트리(정의)와 그래프(실행기)를 묶는다.

- **정의는 시작 때, 그래프는 처음 쓸 때 만든다.** 그래서 OpenAI 키가 없어도 `/health`, `/agents`는 동작하고 `/chat`만 503을 돌려준다.
- `resolve(name)`: 이름이 없으면 기본 에이전트(`geo-agent`, 설정 `default_agent`).
- `graph(spec)`: 에이전트별 그래프를 한 번 만들어 캐시한다.
- **체크포인터 하나를 모든 에이전트가 공유**하고, `run_config()`가 `thread_id`를 `"<agent>:<session_id>"`로 만든다. 같은 `session_id`로 다른 에이전트를 불러도 대화가 섞이지 않는다.
- `build_default_runtime(settings)`: 실제 조립. `SpatialApiClient`(비동기) → `build_tools()` → `AgentRegistry.load()`(도구 이름 검증) → 에이전트별로 `ChatOpenAI(model=spec.model or OPENAI_MODEL, timeout=60, max_retries=2)` → `build_graph()`. `langchain_openai`는 팩토리 안에서 import해서 테스트가 키 없이 돈다.

### 5. 비동기 전환 — `spatial_client.py`, `tools.py`, `graph.py`

**왜 바꿨나**: SSE는 응답을 흘려보내는 동안 이벤트 루프가 계속 돌아야 한다. 2일 차처럼 동기 HTTP·동기 LLM 호출이면 도구가 도는 동안 루프가 막혀 이벤트가 한꺼번에 몰려 나간다. 스레드로 돌리는 방법도 있지만, LangGraph `astream`과 자연스럽게 맞물리도록 **전 구간을 async로** 바꿨다.

- `spatial_client.py`: `httpx.Client` → `httpx.AsyncClient`, 메서드 5개와 `_get()`이 `async`. 종료는 `aclose()`. 오류를 dict로 돌려주는 규칙(2일 차)은 그대로.
- `tools.py`: 도구 함수 5개가 모두 `async def`. 그래프는 `tool.ainvoke()`로 부른다 (동기 `invoke`는 지원하지 않음).
- `graph.py`:
  - `agent` 노드: `await llm_with_tools.ainvoke(...)`. 호출 한도에 닿으면 도구 없는 LLM으로 마무리하는 규칙은 그대로.
  - `tools` 노드(`run_tools`):
    - `get_stream_writer()`로 얻은 `emit`으로 도구마다 실행 **직전** `tool_start`(`id`, `name`, `args`, `label`), **직후** `tool_end`(`id`, `name`, `ok`, `error?`, `summary`)를 쓴다. 이 값은 `astream(stream_mode=[..., "custom"])`일 때만 밖으로 나가고, `ainvoke`(`/chat`)에서는 아무 일도 하지 않는다.
    - 도구 호출은 **순서대로 하나씩** 실행한다. 병렬로 돌리면 빠르지만 호출 한도 계산과 이벤트 순서가 흔들린다.
    - 한도 초과·모르는 도구도 `tool_start`/`tool_end`는 똑같이 보내서 화면에서 단계가 빠지지 않는다.
  - `_invoke_tool()`: 예외를 둘로 나눴다. Pydantic `ValidationError` → `invalid_parameters`(LLM이 고쳐서 재호출), 그 밖의 예외 → `tool_error`("같은 호출을 반복하지 마세요"). 어느 쪽이든 그래프와 스트림은 끊기지 않는다.

### 6. SSE 스트리밍 — `geoagent/streaming.py`

`chat_events(graph, agent, session_id, message)`가 `(이벤트 이름, data)`를 차례로 내보낸다. LangGraph `astream`을 **세 모드로 동시에** 듣는다.

| stream_mode | 받는 것 | 내보내는 SSE 이벤트 |
| --- | --- | --- |
| `custom` | tools 노드가 `emit()`으로 쓴 값 | `tool_start`, `tool_end` |
| `messages` | agent 노드 LLM의 토큰 조각(`AIMessageChunk`) | `token` |
| `values` | 단계마다 전체 상태 | 마지막 값으로 `done` |

- 이벤트 순서: `session` → (`tool_start` → `tool_end`)* → `token`* → `done`.
- `_answer_token()`: `token`으로 보낼 조각을 고른다. `agent` 노드에서 나온 `AIMessage`만, 그리고 **도구 호출 조각은 버린다**. 그래서 사용자에게는 최종 답변 글자만 흘러간다.
- `done`의 본문은 `/chat` 응답과 **같은 객체**(`schemas.chat_response()`)다. 화면은 스트림을 쓰든 안 쓰든 같은 형태로 최종 결과를 받는다.
- 오류 처리:
  - 도구 오류(`ok=false`)는 예외가 아니라 `tool_end(ok=false)`이고 스트림은 계속된다.
  - LLM 예외 등 스트림 도중의 예외는 `try`로 잡아 `error` 이벤트 하나로 끝낸다. 내부 오류 내용은 로그에만 남기고, 사용자에게는 예외 종류와 "잠시 후 다시 시도" 문구만 보낸다.
  - 아무 상태도 안 나오면 `error`("에이전트가 아무 결과도 내지 않았습니다").
- `format_sse()`: `event: <이름>\ndata: <한 줄 JSON>\n\n`. `ensure_ascii=False`로 한글 그대로, JSON이 한 줄이라 줄바꿈 이스케이프가 필요 없다.

### 7. 도구 결과 해석 + 지도 강조 규칙 — `geoagent/tool_results.py`

2일 차 `graph.py` 안에 있던 강조 수집을 분리하고, `tool_end` 요약 문구를 추가했다.

**`summarize_tool_result(tool_name, content)`** → `{ok, error?, summary}`

| 도구 | 성공 요약 예 |
| --- | --- |
| `search_lsoas` | "LSOA 10곳 찾음 (조건에 맞는 곳 37곳)" / "조건에 맞는 LSOA 없음" |
| `summarize_boroughs` | "자치구 5곳 비교" |
| `search_accommodations` | "숙소 5개 찾음 (전체 120개)" / "조건에 맞는 숙소 없음" |
| `get_lsoa_detail` | "Camden 001A 지표 확인" |
| `get_indicator_definitions` | "지표 4개 정의 확인" |

실패하면 `ERROR_SUMMARIES` 표로 바꾼다 (예: `connection_failed` → "공간 데이터 서버 연결 실패", `tool_limit_reached` → "도구 호출 한도 초과").

**`collect_highlights(tool_name, args, content, lsoa_codes, boroughs)`** — 지도 강조 규칙

- `summarize_boroughs`에 `borough` 필터를 **주었으면**: 돌려받은 자치구를 모두 강조 (사용자가 고른 비교 대상).
- 필터가 **없으면**: 정렬된 결과의 **상위 N개만** 강조. N = `limit`(있으면) 또는 3, 최대 5 (`borough_highlight_count`).
  - 이유: 필터 없이 부르면 33개가 모두 오는데, 전부 칠하면 런던 전체가 강조되어 아무 정보도 주지 못한다. 결과는 요청한 지표로 이미 정렬되어 있으므로 앞쪽이 곧 "가장 안전한 자치구는?" 같은 순위 질문의 답이다.
- 그 밖의 도구: 결과의 `lsoaCode`·`borough`를 순서대로, 중복 없이 모두 모은다 (2일 차와 같음).
- 실패한 결과(`ok=false`)에서는 아무것도 모으지 않는다.

### 8. 요청·응답 모델 — `geoagent/schemas.py`

`api.py`에 있던 모델을 분리했다 (`/chat`과 SSE `done`이 같이 쓰기 때문).

| 모델 | 필드 |
| --- | --- |
| `ChatRequest` | `message`(1~2000자), `session_id?`, **`agent?`**(새로 추가, 기본 `geo-agent`) |
| `ChatResponse` | `session_id`, **`agent`**, `answer`, `lsoa_codes`, `boroughs`, `tool_calls[{name, args}]` |
| `AgentInfo` / `AgentList` | `GET /agents` 응답: `default_agent`, `agents[{name, display_name, role, tools}]` |

- `message_text()`: AI 메시지(또는 스트리밍 조각)의 텍스트. 내용이 블록 리스트인 모델이면 `type=text` 블록만 합친다.
- `chat_response()`: 그래프 최종 상태 → `ChatResponse`.

### 9. FastAPI 앱 — `geoagent/api.py`

| 엔드포인트 | 설명 |
| --- | --- |
| `GET /health` | 상태, 모델, 키 설정 여부(값은 숨김), Spring 주소, **에이전트 이름 목록** |
| `GET /agents` | 기본 에이전트와 에이전트 목록 (새로 추가) |
| `POST /chat` | 한 번에 응답. `await graph.ainvoke(...)` (2일 차의 스레드 실행 대신 비동기) |
| `POST /chat/stream` | SSE 응답 (새로 추가). `StreamingResponse(media_type="text/event-stream")` |

- `prepare(request)`: 두 엔드포인트가 공통으로 쓴다. **스트림을 시작하기 전에** 에이전트 찾기(없으면 404) → 그래프 준비(키 없으면 503) → `session_id`(없으면 `uuid4`)를 끝낸다. 그래서 잘못된 요청은 SSE가 아니라 일반 HTTP 오류로 돌아간다.
- SSE 헤더: `Cache-Control: no-cache`, `X-Accel-Buffering: no`(nginx 같은 프록시가 이벤트를 모아서 보내지 않게).
- `create_app(runtime=None)`: 테스트는 가짜 런타임을 넣고, 실제 실행은 설정으로 만든다. 에이전트 정의가 잘못되면 **앱이 만들어질 때** 바로 실패한다.

### 10. 설정 추가 — `geoagent/config.py`

`agents_dir`(기본 `ai-server/agents`), `default_agent`(기본 `geo-agent`)를 추가했다. 나머지(키, 모델, Spring 주소, 타임아웃, `.env` 읽는 순서)는 2일 차와 같다.

### 11. 명세 문서 — `docs/geoagent/agent-stream-api.md`

4일 차에 채팅 패널을 만드는 사람이 이 문서만 보고 구현할 수 있게 `/chat`, `/chat/stream`의 이벤트 형식과 예시 스트림, `GET /agents`를 정리했다.

## 테스트 (pytest, 네트워크·API 키 없이 69개 통과)

| 파일 | 함수 수 | 검증 내용 |
| --- | --- | --- |
| `test_registry.py` (새) | 9 | 실제 `geo-agent` 정의 로드, 폴더 로드와 자리표시자 치환, 도구 목록 형식, 잘못된 정의 거부(파일·필수값·섹션·도구 누락 등), 이름 규칙·폴더 이름 일치, 여러 폴더 로드와 이름 검색, 하나라도 잘못되면 전체 실패, 폴더 없음·빈 폴더, 런타임 기본 에이전트 검증과 그래프 캐시 |
| `test_stream.py` (새) | 9 | 이벤트 순서와 내용(session → tool_start → tool_end → … → done), 토큰 조각 스트리밍, 도구 오류는 `tool_end(ok=false)`이고 스트림 계속, 연결 실패·잘못된 인자·모르는 도구, LLM 예외 → `error`, 도구 실행 뒤 예외도 `error`로 끝남, 검증 실패·모르는 에이전트는 HTTP 오류, `/chat`과 `/chat/stream`의 세션 공유, SSE 한 건이 한 줄 data인지 |
| `test_tool_results.py` (새) | 8 | 필터 없는 자치구 비교는 상위 3개만, `limit`을 따르되 최대 5개, 필터가 있으면 모두, 강조 개수 계산, LSOA 결과는 모두 강조, 상세·실패 결과, 도구별 요약 문구, 오류 요약 문구 |
| `test_tools.py` | 11 | 2일 차 내용을 비동기로 변경 (HTTP 오류 처리, 파라미터 정리, 숙소 필드 줄이기 등) |
| `test_graph.py` | 7 | 2일 차 내용을 비동기·새 정의 구조로 변경 (도구 호출 한 바퀴, 오류 전달, 호출 한도, 세션 기억 등) |
| `test_api.py` | 10 | `/health`, `/agents`, `/chat`의 `agent` 선택, 모르는 에이전트 404, 키 없을 때 503 등 |

실행: `ai-server`에서 `pip install -e ".[dev]"` 후 `pytest`.

## 남은 점 / 4일 차에 알아야 할 것

- **실제 실행 확인 안 함**: 성능 좋은 PC에서 DB(Docker) → Spring → `uvicorn geoagent.api:app --port 8000`을 띄우고 `scripts/smoke_chat.py`와 `curl -N -X POST localhost:8000/chat/stream ...`으로 확인해야 한다. 특히 OpenAI 스트리밍에서 `token` 이벤트가 실제로 조각조각 오는지는 실제 호출로만 확인할 수 있다.
- **4일 차(채팅 패널)**: `docs/geoagent/agent-stream-api.md` 기준으로 지도 화면에 패널을 붙인다. 브라우저 `EventSource`는 GET만 되므로 `POST /chat/stream`은 `fetch` + `ReadableStream`으로 읽어야 한다. `done.lsoa_codes`로 지도 GeoJSON(`properties.code`)을 강조한다.
- **브라우저 → AI 서버 연결 방식 결정 필요**: Spring이 AI 서버로 중계(같은 출처, 로그인·호출 제한을 Spring에서 처리)할지, 브라우저가 AI 서버(8000)를 직접 부를지(CORS 설정 필요). 비용 보호(로그인·호출 제한) 측면에서 Spring 중계를 권장.
- **세션은 메모리 저장**이라 서버를 다시 켜면 사라진다 → 5일 차 DB 저장.
- **OpenAI 키**: 채팅에 노출된 키는 교체 권장 (2일 차 기록 참고).
