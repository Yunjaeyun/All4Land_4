# GeoAgent 2일 차 작업 내역

- 날짜: 2026-12-03
- 위치: `C:/Users/admin/Desktop/All4Land_4` (브랜치 `jaewon3640/geoagent-day1`), 새 폴더 `ai-server/`
- 상태: **커밋 안 함** (오너가 직접 커밋), 오프라인 테스트 25개 통과
- 실제 실행 확인: **보류**. 회사 PC 성능 때문에 DB·Spring·AI 서버를 함께 띄우지 않기로 함. OpenAI 키와 `gpt-5-mini` 모델은 API로 조회해 사용 가능한 것만 확인함
- 전체 계획: GeoAgent 9일 계획(Python + LangGraph, OpenAI) 중 2일 차 = AI 서버 뼈대

## 목표

사용자의 자연어 질문을 받아, LLM이 스스로 도구를 골라 **1일 차에 만든 Spring 공간 API**를 호출하고, 그 결과만 근거로 한국어 답을 내는 에이전트 서버를 만든다.

```
사용자 ─POST /chat─▶ FastAPI (api.py)
                       │
                       ▼
                 LangGraph (graph.py)
          ┌──────────────────────────────┐
          │  START ─▶ agent ──▶ END       │   agent: OpenAI(gpt-5-mini)가 도구를 고르거나 답을 냄
          │            ▲  │               │
          │            │  ▼ tool_calls    │
          │           tools               │   tools: 고른 도구 실행 + 지도 강조용 코드 수집
          └──────────────────────────────┘
                       │ httpx GET
                       ▼
              Spring /api/agent/**, /api/accommodations/search  (1일 차)
                       │
                       ▼
                    PostGIS
```

## 새로 만든 파일

| 파일 | 역할 |
| --- | --- |
| `ai-server/pyproject.toml` | 패키지 정의와 의존성 버전 고정 |
| `ai-server/agents/geo_agent.md` | 에이전트 정의 (YAML 설정 + 시스템 프롬프트) |
| `ai-server/geoagent/config.py` | 환경변수 설정 |
| `ai-server/geoagent/agent_spec.py` | 에이전트 정의 파일 로더 |
| `ai-server/geoagent/spatial_client.py` | Spring API HTTP 클라이언트 |
| `ai-server/geoagent/tools.py` | LLM 도구 5개 |
| `ai-server/geoagent/graph.py` | LangGraph ReAct 루프 |
| `ai-server/geoagent/api.py` | FastAPI 앱 (`POST /chat`, `GET /health`) |
| `ai-server/scripts/smoke_chat.py` | 실제 OpenAI + Spring으로 질문 하나 보내 보는 스크립트 |
| `ai-server/tests/` (`fakes.py`, `test_tools.py`, `test_graph.py`, `test_api.py`) | 오프라인 테스트 25개 |
| `ai-server/README.md` | 설치·실행·테스트 방법 |

기존 파일 변경: `.gitignore`(Python 가상환경·캐시 제외), `.env.example`(`OPENAI_API_KEY`, `OPENAI_MODEL`, `SPATIAL_API_BASE_URL` 키 이름 추가). Spring 코드는 바꾸지 않음.

**의존성 (`pyproject.toml`, 2026-12-03 설치·테스트한 조합으로 고정)**: fastapi 0.165.0, uvicorn 0.55.0, langgraph 1.2.25, langgraph-checkpoint 4.3.2, langchain-core 1.8.5, langchain-openai 1.8.5, openai 3.63.0, httpx 0.29.0, pydantic 2.14.4, pydantic-settings 2.16.3, PyYAML 6.0.4 / 개발용 pytest 9.2.0, respx 0.23.1. Python 3.11 이상.

## 코드 상세 설명

경로는 모두 `ai-server/` 기준이다.

### 1. 설정 — `geoagent/config.py`

`pydantic-settings`의 `BaseSettings`로 환경변수를 읽는다.

| 설정 | 환경변수 | 기본값 |
| --- | --- | --- |
| `openai_api_key` | `OPENAI_API_KEY` | 없음 (`SecretStr`로 감싸 로그·repr에 값이 찍히지 않음) |
| `openai_model` | `OPENAI_MODEL` | `gpt-5-mini` |
| `spatial_api_base_url` | `SPATIAL_API_BASE_URL` | `http://localhost:8080` |
| `spatial_api_timeout_seconds` | — | 10초 |
| `agent_file` | — | `agents/geo_agent.md` |

- 읽는 순서: 실제 환경변수 > 저장소 루트 `.env` > `ai-server/.env` > 기본값. Spring과 **같은 루트 `.env`를 같이 쓴다**.
- `extra="ignore"`: 루트 `.env`의 `POSTGRES_*` 같은 다른 키는 무시한다.
- `env_ignore_empty=True`: `.env.example`을 복사해 `OPENAI_MODEL=`처럼 비워 둬도 기본값을 쓴다.
- `get_settings()`는 `@lru_cache`로 한 번만 만든다.

### 2. 에이전트 정의 파일 — `agents/geo_agent.md` + `geoagent/agent_spec.py`

Orca의 SOUL.md처럼 **에이전트의 정체성을 코드 밖 파일로** 둔다. 3일 차에 이 구조를 키운다.

```markdown
---
name: GeoAgent
role: 런던 숙소·동네 공간분석 도우미
language: ko
max_tool_calls: 8
tools:
  - get_indicator_definitions
  - search_lsoas
  - get_lsoa_detail
  - summarize_boroughs
  - search_accommodations
---
너는 **{name}**, SafeStay London의 {role}다. ...   ← 본문 = 시스템 프롬프트
```

- **front matter(위쪽 YAML)**: 기계가 읽는 설정. 이름, 역할, 쓸 수 있는 도구, 한 질문당 최대 도구 호출 수.
- **본문(아래 Markdown)**: 시스템 프롬프트. 주요 지침은 다음과 같다.
  - 항상 한국어, 자치구·LSOA 이름은 영문 그대로
  - 추측 금지, 수치는 도구로 확인한 값만
  - 치안은 "기록된 사건 기준"이고 안전을 보장하지 않는다고 밝힘
  - 숙소 중위가격은 약 720개 LSOA에만 있음, 가격 조건으로 0건이면 조건을 완화해 다시 찾기
  - 답변 형식: 결론 → 근거(지표, LSOA 코드) → 주의사항
  - 권장 도구 순서: 자치구 비교로 좁힘 → LSOA 찾기 → (상세) → 숙소 검색
  - 표현을 파라미터로 바꾸는 법: "안전한" → `maxSafetyLevel=2`, "조용한" → `sort=populationDensity, order=asc`, "공원 많은" → `sort=greenspacePercent`
  - 오류 코드별 대응: `invalid_parameters`면 고쳐서 재호출, `connection_failed`/`spatial_api_disabled`면 반복하지 말고 사용자에게 알림
- **`load_agent_spec(path, available_tools)`**:
  1. 파일을 `---`로 나눠 front matter와 본문을 분리한다.
  2. `name`, `role`, `tools`가 없으면 `AgentSpecError`.
  3. `tools`에 실제로 없는 도구 이름이 있으면 가능한 값 목록과 함께 `AgentSpecError` (오타를 앱 시작 때 잡음).
  4. `max_tool_calls`가 1보다 작으면 오류.
  5. 본문의 `{name}`, `{role}`, `{tools}`, `{max_tool_calls}`를 설정값으로 치환해 `AgentSpec`(불변 dataclass)으로 돌려준다.

### 3. Spring API 클라이언트 — `geoagent/spatial_client.py`

`SpatialApiClient`는 `httpx.Client` 하나를 들고 1일 차 API 5개를 부른다.

| 메서드 | 호출하는 API |
| --- | --- |
| `indicators()` | `GET /api/agent/indicators` |
| `search_lsoas(params)` | `GET /api/agent/lsoas` |
| `lsoa_detail(code)` | `GET /api/agent/lsoas/{code}` |
| `boroughs(params)` | `GET /api/agent/boroughs` |
| `search_accommodations(params)` | `GET /api/accommodations/search` |

**핵심 설계: HTTP 오류를 예외로 던지지 않고 항상 dict로 돌려준다.** 결과가 그대로 LLM에게 가기 때문에, 오류도 LLM이 읽고 대응할 수 있는 형태여야 한다.

```python
성공: {"ok": True,  "data": <Spring 응답 JSON>}
실패: {"ok": False, "error": <코드>, "message": <사람이 읽는 문장>, ...}
```

| 상황 | `error` 코드 | 처리 |
| --- | --- | --- |
| 400 | `invalid_parameters` | Spring의 `message`(가능한 값 목록 포함)를 그대로 전달 + "고쳐서 다시 호출하라"는 `hint` |
| 404 + 메시지가 `LSOA…`로 시작 | `not_found` | 없는 LSOA 코드 |
| 그 밖의 404 | `spatial_api_disabled` | Spring이 `map-only`(DB 없음) 모드라 `/api/agent/**`가 없음 |
| 연결 실패·타임아웃 | `connection_failed` | "Spring 서버가 실행 중인지 확인, 같은 도구 반복 호출 금지" |
| 5xx, JSON 아닌 응답 | `server_error` | 상태 코드 포함 |

- 404를 둘로 나누는 방법: 1일 차 컨트롤러가 던지는 404는 본문이 `{"message": "LSOA를 찾을 수 없습니다: ..."}`이고, `map-only`의 404는 Spring 기본 오류 응답이라 이 메시지가 없다.
- `_clean_params()`: `None`인 값은 빼고, 리스트는 쉼표로 합치고(`["Camden","Islington"]` → `Camden,Islington`), bool은 `true`/`false` 문자열로 바꾼다.
- 생성자에 `transport`를 받을 수 있어서, 테스트에서는 가짜 HTTP(`httpx.MockTransport`)를 끼운다.

### 4. 도구 5개 — `geoagent/tools.py`

LangChain `StructuredTool`로 만든다. **LLM이 도구를 고르는 단서는 이름·설명·파라미터 설명뿐**이라 이 셋을 구체적으로 썼다.

| 도구 | 호출 API | 언제 쓰나 (설명 요약) |
| --- | --- | --- |
| `get_indicator_definitions` | indicators | 지표 뜻, 단위, 등급 경계값. "3등급이 뭐야?" |
| `search_lsoas` | lsoas | 동네 추천. 조건 필터 + 정렬 + 상위 N개. 0건이면 가격 조건부터 완화 |
| `get_lsoa_detail` | lsoas/{code} | 동네 하나의 모든 지표 |
| `summarize_boroughs` | boroughs | 33개 자치구 비교, 후보 자치구 좁히기 |
| `search_accommodations` | accommodations/search | 동네를 정한 뒤 그 안의 숙소 |

- **파라미터 스키마**는 Pydantic 모델(`SearchLsoasArgs`, `LsoaDetailArgs`, `SummarizeBoroughsArgs`, `SearchAccommodationsArgs`, `NoArgs`)이다.
  - 범위는 `ge`/`le`로 제한한다 (예: `maxSafetyLevel` 1~5, `limit` 1~50).
  - 정렬처럼 값이 정해진 파라미터는 `Literal`로 고정해 LLM이 엉뚱한 값을 못 넣게 했다.
  - 각 필드 설명에 "어떤 표현일 때 쓰는지"를 적었다 (예: `maxPopulationDensity` → "'조용한/한적한' 조건").
- **자치구 목록**: `LONDON_BOROUGHS` 33개를 상수로 두고 `borough` 파라미터 설명에 넣어, LLM이 한국어 지명을 정확한 영문 이름으로 바꾸게 한다.
- **숙소 결과 줄이기** `_trim_accommodations()`: 좌표 같은 화면용 필드는 빼고 `ACCOMMODATION_FIELDS` 13개만 남겨 토큰을 아낀다. `size` 기본값은 5, 최대 20.
- 모든 도구는 결과를 `json.dumps(..., ensure_ascii=False)` 문자열로 돌려준다 (한글이 깨지지 않게).

### 5. LangGraph 에이전트 — `geoagent/graph.py`

`create_react_agent` 같은 기성 함수를 쓰지 않고 **`StateGraph`로 직접 짰다**. 노드와 분기가 코드에 그대로 보이게 하려는 것이다.

**상태 `AgentState`**

| 필드 | 범위 | 내용 |
| --- | --- | --- |
| `messages` | 세션 전체 누적 (`add_messages` 리듀서) | 사용자·AI·도구 메시지 |
| `tool_call_count` | 질문마다 초기화 | 이번 질문에서 쓴 도구 호출 수 |
| `tool_calls` | 질문마다 초기화 | 호출한 도구 이름·인자 기록 |
| `lsoa_codes` | 질문마다 초기화 | 도구 결과에서 모은 LSOA 코드 (지도 강조용) |
| `boroughs` | 질문마다 초기화 | 도구 결과에서 모은 자치구 |

`new_turn_input(message)`가 새 질문을 넣을 때 턴 단위 필드를 0과 빈 목록으로 초기화한다. 대화(`messages`)는 이어지고 집계만 새로 시작된다.

**그래프 구성 (`build_graph`)**

```python
graph.add_edge(START, "agent")
graph.add_conditional_edges("agent", route_after_agent, {"tools": "tools", END: END})
graph.add_edge("tools", "agent")
graph.compile(checkpointer=checkpointer)
```

- 처음에 에이전트 정의의 `tools`에 적힌 도구만 골라 `llm.bind_tools(allowed)`로 LLM에 붙인다. 정의 파일에서 도구를 빼면 LLM이 그 도구를 아예 못 본다.
- **`agent` 노드**: `[시스템 프롬프트, *대화]`로 LLM을 부른다. 도구 호출 수가 한도(`max_tool_calls`, 8)에 닿았으면 **도구를 붙이지 않은 LLM**에 "지금까지 결과로 답을 마무리하라"는 메시지를 덧붙여 부른다. 그래서 반드시 답으로 끝난다.
- **`route_after_agent`**: 마지막 AI 메시지에 `tool_calls`가 있으면 `tools`로, 없으면 `END`.
- **`tools` 노드 (`run_tools`)**: LLM이 요청한 도구 호출을 하나씩 처리한다.
  - 한도 초과 → `tool_limit_reached` 오류 결과
  - 모르는 도구 이름 → `unknown_tool` 오류 결과 (가능한 이름 목록 포함)
  - 정상 → `_invoke_tool()`로 실행하고 `tool_calls`에 기록, `_collect_highlights()`로 지도 강조 값 수집
  - 건너뛴 호출에도 반드시 `ToolMessage`를 남긴다. OpenAI API는 모든 `tool_call`에 대응하는 결과 메시지를 요구하기 때문이다.
- **`_invoke_tool()`**: 도구 실행 중 예외(예: Pydantic 파라미터 검증 실패)가 나도 서버가 죽지 않고 `invalid_parameters` 결과로 바꿔 LLM에 돌려준다.
- **`_collect_highlights()`**: 도구 결과 JSON이 `ok`면 `data.items`(목록 응답) 또는 `data`(단건 응답)에서 `lsoaCode`·`borough`를 순서대로, 중복 없이 모은다.
- **체크포인터**: `compile(checkpointer=...)`에 `InMemorySaver`를 넣는다. `thread_id`(= `session_id`)별로 상태가 저장되어, 같은 세션으로 다시 물으면 앞 대화가 이어진다. 메모리 저장이라 서버를 다시 켜면 사라진다 (DB 저장은 5일 차).

### 6. FastAPI 앱 — `geoagent/api.py`

| 엔드포인트 | 요청 | 응답 |
| --- | --- | --- |
| `GET /health` | — | `status`, `model`, `openai_key_configured`(키 값은 노출 안 함), `spatial_api_base_url` |
| `POST /chat` | `{"message": "1~2000자", "session_id": "선택"}` | `{"session_id", "answer", "lsoa_codes", "boroughs", "tool_calls": [{"name", "args"}]}` |

- **`build_default_agent(settings)`**: 실제 구성요소를 조립한다. `SpatialApiClient` → `build_tools()` → `load_agent_spec()`(도구 이름 검증 포함) → `ChatOpenAI(model, api_key, timeout=60, max_retries=2)` → `build_graph(..., checkpointer=InMemorySaver())`. `langchain_openai`는 이 함수 안에서 import해서, 테스트가 키나 import 비용 없이 돈다.
- **`create_app(graph=None)`**: 테스트에서는 가짜 그래프를 넣고, 실제 실행에서는 **첫 요청 때** 그래프를 만든다. 키가 없으면 `/chat`이 503과 이유를 돌려준다.
- **`/chat` 처리**: `session_id`가 없으면 `uuid4`로 새로 만든다 → `config = {"configurable": {"thread_id": session_id}, "recursion_limit": 50}` → `graph.invoke`는 동기 함수라 `run_in_threadpool`로 실행해 이벤트 루프를 막지 않는다 → 마지막 AI 메시지의 텍스트를 `answer`로 꺼낸다(`_answer_text`, 내용이 블록 리스트인 모델도 처리).
- 실행: `ai-server`에서 `uvicorn geoagent.api:app --port 8000`

### 7. 확인용 스크립트 — `scripts/smoke_chat.py`

```
python scripts/smoke_chat.py "안전하고 공원 많은 동네 3곳 추천해줘"
```

- 키가 없거나 Spring(`/api/agent/indicators`)이 응답하지 않으면 아무것도 호출하지 않고 `[skip]`으로 끝난다 (종료 코드 0).
- 기본 질문: "치안이 좋은 편이고 공원이 많은 런던 동네 3곳을 추천하고, 그중 한 곳의 숙소를 2개 보여줘."
- Windows 콘솔(cp949)에서 한글이 깨지지 않게 출력 인코딩을 UTF-8로 바꾼다. 키 값은 출력하지 않는다.

### 8. 테스트 — `tests/` (25개, 네트워크·API 키 없이 통과)

가짜 LLM(`tests/fakes.py`: 미리 정한 응답을 순서대로 돌려줌)과 가짜 HTTP(`respx`, `httpx.MockTransport`)를 쓴다.

| 파일 | 개수 | 검증 내용 |
| --- | --- | --- |
| `test_tools.py` | 11 | 도구 이름·스키마, 파라미터 정리(None 제거·리스트 합치기), 400 메시지 전달, 404를 `not_found`/`spatial_api_disabled`로 구분, 연결 실패·타임아웃·500 처리, 숙소 필드 줄이기·기본 개수, 스키마 검증 오류 |
| `test_graph.py` | 8 | 도구 호출 → 결과 → 답변 한 바퀴와 `lsoa_codes` 수집, 도구 오류가 LLM에게 돌아감, 잘못된 인자가 결과로 바뀜, 호출 한도에서 강제 마무리, 모르는 도구 이름, 세션 기억과 턴 단위 초기화, 정의 파일 치환, 모르는 도구가 적힌 정의 파일 거부 |
| `test_api.py` | 6 | `/health`, `/chat` 응답(답변·강조·도구 기록), 세션 이어가기, 메시지 검증, 키 없을 때 503, 빈 환경변수일 때 기본값 사용 |

실행: `ai-server`에서 `pip install -e ".[dev]"` 후 `pytest`.

## 남은 점 / 3일 차에 알아야 할 것

- **실제 질문 응답 확인 못 함**: PC 성능 때문에 보류. 성능 좋은 PC에서 DB(Docker) → Spring → AI 서버를 띄운 뒤 `scripts/smoke_chat.py`로 확인해야 한다.
- **API 키 노출**: OpenAI 키가 채팅에 그대로 붙여졌다. 지금 키는 루트 `.env`(git 제외)에만 저장되어 있지만, 대시보드에서 **새 키로 교체하고 이전 키는 폐기**하는 것을 권장한다.
- **세션은 메모리 저장**이라 서버를 다시 켜면 사라진다 → 5일 차 DB 저장.
- **`summarize_boroughs`를 필터 없이 부르면** 33개 자치구가 모두 `boroughs`(지도 강조 목록)에 들어간다 → 상위 몇 개만 강조하도록 다듬어야 한다.
- **스트리밍(SSE)**: 지금은 `graph.invoke`(동기)라 답이 다 만들어진 뒤에 한 번에 온다. 3일 차에 "숙박 가격 분석 중…" 같은 단계 표시를 하려면 `astream`과 비동기 도구로 바꿔야 한다.
- 3일 차 예정: 에이전트 정의 파일을 Orca SOUL처럼 확장 + SSE 스트리밍.
