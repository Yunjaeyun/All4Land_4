# GeoAgent 6일 차 작업 내역

- 날짜: 2026-12-04
- 위치: `C:/Users/admin/Desktop/All4Land_4` (브랜치 `jaewon3640/geoagent-day1`). `ai-server/`와 화면 JS·CSS 변경, **Spring Java 코드는 바꾸지 않음**
- 커밋: **하지 않음** (오너가 직접 커밋). push·PR 없음
- 테스트 (모두 오프라인):
  - ai-server `pytest`: **98개 모두 통과** — 5일 차 75개 + 새 23개 (`test_orchestrator.py` 14, `test_registry.py` +9)
  - JS `node --test src/test/js/*.test.cjs`: **49개 모두 통과** — 5일 차 44개 + 새 5개
  - Spring `./gradlew test`: **82개 실행, 0개 실패, 3개 건너뜀**(DB가 있을 때만 도는 테스트) — 5일 차와 같다. Java 코드는 바꾸지 않았고, 바뀐 화면 JS·CSS가 지도 페이지 테스트를 지나는지 확인용
- **실제 실행 확인은 PC 성능 때문에 하지 않음.** Docker·DB·Spring(`bootRun`)·uvicorn을 띄우지 않았고 실제 OpenAI도 부르지 않았다. 화면도 브라우저로 열어 보지 못했다

## 목표

Orca 봇처럼 **오케스트레이터가 전문 에이전트에게 일을 나눠 맡기고 결과를 합치는** 구조를 만든다.

1. **전문 에이전트 2개**: `safety-agent`(치안), `accommodation-agent`(숙소). 3일 차 형식(`agents/<name>/agent.yaml + SOUL.md`) 그대로.
2. **오케스트레이터** `orchestrator`: 질문을 보고 하나 또는 둘에게 맡기고(둘이면 **동시에**), 결과를 합쳐 최종 답을 쓴다. LangGraph 노드로 구조가 보이게.
   무한 위임을 막는 한도(깊이·라운드·횟수·도구 합계)를 둔다.
3. **SSE 확장**: `agent_start`/`agent_end` 이벤트, `tool_start`/`tool_end`·`tool_calls`에 `agent`. 기존 화면이 깨지지 않게 추가만 한다.
4. **화면**: 진행 단계에 "치안 에이전트: 자치구 비교 중"처럼 어느 에이전트가 일하는지 보여준다.
5. 기존 `geo-agent`(단일 에이전트)는 그대로 남긴다.

## 구조도 — 오케스트레이터 → 전문 에이전트 → 도구 → Spring

```
브라우저 chat.js ── POST /api/agent/chat/stream {message, session_id?}  (agent 없음 → 기본 에이전트)
     ▼
Spring AgentChatController (4·5일 차 그대로: 로그인·CSRF·호출 제한·소유 확인·저장)
     │  SSE 바이트를 바꾸지 않고 중계. done의 tool_calls(JSON)는 agent 필드까지 그대로 저장
     ▼
AI 서버 POST /chat/stream ── api.py prepare(): rt.resolve(None) → "orchestrator"
     ▼
AgentRuntime.graph(orchestrator)  ← make_graph_factory: delegates가 있으면 build_orchestrator_graph
     ▼
┌───────────────────────── orchestrator.py (LangGraph StateGraph, 체크포인터 = 대화 기억) ─────────────────────────┐
│ START → start_turn(위임 관리 값 초기화) → orchestrator ──delegate_task 없음──▶ END (최종 답 = 통합)            │
│                                          ▲     │ AIMessage.tool_calls = delegate_task(agent, task) × N           │
│                                          │     ▼                                                                 │
│                                          │  dispatch: 검사(모르는 에이전트·빈 작업·위임/도구 한도)              │
│                                          │            도구 예산 나누기, agent_start × N (호출 순서)             │
│                                          │     │ Send("specialist", job) × N  ── 같은 단계에서 동시 실행         │
│                                          │     ▼                                                                 │
│                                          │  specialist(job)  ×N                                                  │
│                                          │   └ registry.get(job.agent) → 전문 에이전트 그래프(체크포인터 없음)  │
│                                          │       graph.py: agent ⇄ tools (tool_budget 만큼)                     │
│                                          │         tools 노드 ─ tool_start/tool_end ─▶ specialist가 agent 붙여 중계│
│                                          │         tools.py ─ spatial_client.py (httpx) ─▶ Spring /api/agent/**  │
│                                          │   └ 끝나면 agent_end (예외면 ok=false, 그래프는 계속)                │
│                                          │     ▼                                                                 │
│                                          └── merge: 위임 호출 순서대로 tool_calls(agent)·lsoa_codes·boroughs 합침 │
│                                                     + 위임마다 ToolMessage(JSON 결과) → orchestrator가 읽고 답   │
└──────────────────────────────────────────────────────────────────────────────────────────────────────────────────┘
     ▼
streaming.py: custom(agent_*·tool_*) / messages(orchestrator 노드 토큰만) / values(done)
     ▼
SSE: session → agent_start×k → tool_*(agent)… → agent_end×k → (다음 라운드) → token… → done

[agents/]
  geo-agent/           단일 에이전트 (2~5일 차, 그대로)        tools 5개
  orchestrator/        기본 에이전트 (6일 차)                    delegates: [safety-agent, accommodation-agent]
  safety-agent/        치안 에이전트                              summarize_boroughs, search_lsoas, get_lsoa_detail, get_indicator_definitions
  accommodation-agent/ 숙소 에이전트                              search_accommodations, search_lsoas, get_lsoa_detail
```

## 에이전트 구성과 기본 에이전트

| 에이전트 | 표시 이름 | 맡은 범위 | 도구 | 한도 |
| --- | --- | --- | --- | --- |
| `orchestrator` | GeoAgent 오케스트레이터 | 질문 나누기 → 위임 → 결과 합치기. 인사처럼 데이터가 필요 없으면 바로 답 | `delegate_task` 하나 (Spring 도구는 직접 안 씀) | 라운드 2, 위임 4번, 전문 에이전트 도구 합계 10 |
| `safety-agent` | 치안 에이전트 | 자치구 사건률·치안 등급 비교, 치안 조건 동네 찾기, 동네 치안 지표, 지표 설명. 동네 환경(녹지·인구밀도)은 검색 조건으로 함께 | `summarize_boroughs`, `search_lsoas`, `get_lsoa_detail`, `get_indicator_definitions` | 5 |
| `accommodation-agent` | 숙소 에이전트 | 숙소 검색(가격·방·인원·슈퍼호스트·거리), 동네 숙소 중위가격 비교 | `search_accommodations`, `search_lsoas`, `get_lsoa_detail` | 5 |
| `geo-agent` | GeoAgent | 2~5일 차 단일 에이전트, 변경 없음 | 5개 모두 | 8 |

- 각 전문 에이전트 SOUL의 `## Never`: **범위 밖 판단 금지**(치안 에이전트는 숙소 가격·추천을, 숙소 에이전트는 치안이 좋은지를 말하지 않고 "확인하지 않았다"고 밝힘), **추측 금지**, 결과에 없는 코드·숙소를 만들지 않음, 같은 오류 반복 금지. 치안 에이전트는 "안전 보장 금지"도.
- 치안 에이전트에 녹지·인구밀도를 넣은 이유: 화면 예시 질문이 "안전하고 공원 많은 동네"이고, 두 지표는 숙소와 관계없는 "동네 고르기" 조건이라 치안 쪽에 두는 것이 자연스럽다. 판단 범위(Never)는 치안으로 좁게 두고 녹지·밀도는 **검색·정렬 조건**으로만 쓰게 했다.
- **기본 에이전트 = `orchestrator`** (`config.py` `DEFAULT_AGENT`). 이유:
  1. 6일 차의 목적이 멀티 에이전트를 보여 주는 것이고, 화면은 에이전트 선택 없이 기본 에이전트만 쓴다(5일 차 "대화는 에이전트 하나에 묶인다" 규칙 유지).
  2. 화면 예시 질문 3개 중 하나("Camden에서 치안 괜찮은 동네의 숙소")가 치안 + 숙소 복합 질문이다.
  3. **이미 저장된 `geo-agent` 대화는 계속 `geo-agent`로 이어진다.** Spring이 이어 묻는 질문에 저장된 `agent`를 명시해서 보내기 때문(5일 차). 새 대화부터 오케스트레이터.
  4. 되돌리기 쉽다: 환경변수 `DEFAULT_AGENT=geo-agent` 한 줄.
  - 대가: LLM 호출이 늘어난다. 단일 에이전트는 질문당 보통 2~4번, 오케스트레이터는 위임 결정 1 + 전문 에이전트마다 2~3 + 통합 1 = 둘에게 맡기면 6~8번. 비용이 문제면 위 환경변수로 돌린다.

## 새로 만든 / 바뀐 파일

| 구분 | 파일 | 내용 |
| --- | --- | --- |
| 새 파일 | `ai-server/agents/orchestrator/agent.yaml`, `SOUL.md` | 오케스트레이터 정의 (`delegates`, 한도, 위임·합치기 지침) |
| 새 파일 | `ai-server/agents/safety-agent/agent.yaml`, `SOUL.md` | 치안 에이전트 정의 |
| 새 파일 | `ai-server/agents/accommodation-agent/agent.yaml`, `SOUL.md` | 숙소 에이전트 정의 |
| 새 파일 | `ai-server/geoagent/orchestrator.py` | 오케스트레이터 LangGraph (위임 도구, dispatch → Send 병렬 → merge) |
| 새 파일 | `ai-server/tests/test_orchestrator.py` | 오케스트레이터 테스트 14개 |
| 새 파일 | `src/test/js/agent-chat-agents.test.cjs` | 진행 표시 JS 테스트 5개 |
| 새 파일 | `docs/geoagent/day6-work-log.md` | 이 기록 |
| 바뀜 | `ai-server/geoagent/agent_spec.py` | `delegates`·`max_delegations`·`max_rounds`, `is_orchestrator`, tools/delegates 중 하나 필수 |
| 바뀜 | `ai-server/geoagent/registry.py` | 위임 대상 존재·깊이 1 검사 |
| 바뀜 | `ai-server/geoagent/graph.py` | 턴 단위 `tool_budget`(위임마다 나눠 받은 도구 한도), `checkpointer=False` 허용 |
| 바뀜 | `ai-server/geoagent/runtime.py` | `make_graph_factory`: 정의 종류에 따라 그래프 만들기, 전문 에이전트 실행기 캐시 |
| 바뀜 | `ai-server/geoagent/streaming.py` | 답 토큰 노드에 `orchestrator` 추가 |
| 바뀜 | `ai-server/geoagent/schemas.py` | `ToolCallRecord.agent`(없으면 키 생략), `AgentInfo.delegates` |
| 바뀜 | `ai-server/geoagent/config.py` | `DEFAULT_AGENT` = `orchestrator` |
| 바뀜 | `ai-server/tests/fakes.py` | `make_runtime`이 실제 서버와 같은 `make_graph_factory` 사용, `default_agent` 인자 |
| 바뀜 | `ai-server/tests/test_api.py`, `test_registry.py` | 에이전트 4개·기본값 반영, 오케스트레이터 정의 테스트 추가 |
| 바뀜 | `ai-server/README.md` | 기본 에이전트, 구조, 오케스트레이터 흐름, 테스트 표 |
| 바뀜 | `src/main/resources/static/js/agent-chat/chat.js` | `agent_start`/`agent_end` 위임 줄, 에이전트별 도구 줄, 근거 목록에 에이전트 이름 |
| 바뀜 | `src/main/resources/static/css/agent-chat/panel.css` | 위임 줄·하위 도구 줄 스타일 |
| 바뀜 | `docs/geoagent/agent-stream-api.md` | 새 이벤트·필드·순서 규칙·예시, `/agents`·`/health` 예시 |

## 코드 상세 설명

경로는 `ai-server/` 기준(화면 파일은 `src/main/resources/` 기준)이다.

### 1. 에이전트 정의 — `agents/orchestrator/`, `agents/safety-agent/`, `agents/accommodation-agent/`

```yaml
# agents/orchestrator/agent.yaml
name: orchestrator
display_name: GeoAgent 오케스트레이터
role: 런던 숙소·동네 질문을 전문 에이전트에게 나눠 맡기고 결과를 합치는 조율자
delegates: [safety-agent, accommodation-agent]   # tools 대신
max_delegations: 4
max_rounds: 2
max_tool_calls: 10                                # 전문 에이전트들의 도구 호출 합계
```

- 전문 에이전트는 `geo-agent`와 같은 형식. `tools`에 진행 문구를 에이전트에 맞게 다시 썼다(치안 에이전트의 `summarize_boroughs` = "자치구 비교 중", 숙소 에이전트의 `search_lsoas` = "가격 기준으로 동네 찾는 중"). 화면에서 "치안 에이전트: 자치구 비교 중"이 된다.
- 오케스트레이터 SOUL의 `{delegates}`는 그래프를 만들 때 "- `safety-agent` (치안 에이전트): 역할. 쓰는 도구: …"로 채운다(다른 정의를 알아야 해서 로더 단계에서는 못 채움). 위임 지침: 필요한 에이전트만, 독립적인 일은 한 번에 여러 번 호출(병렬), 앞 결과가 필요한 일은 다음 라운드에, **전문 에이전트는 이전 대화를 못 보므로 `task`에 맥락을 모두 담기**, 실패한 부분은 "확인하지 못했다"고 밝히고 나머지로 답하기.

### 2. 정의 로더 — `geoagent/agent_spec.py`

- `AgentSpec`에 `delegates`, `max_delegations`(기본 4), `max_rounds`(기본 2)와 `is_orchestrator`(= `delegates`가 있음) 추가.
- 필수값은 `name`·`display_name`·`role` + **`tools` 또는 `delegates` 중 하나**. 둘 다 있으면 거부("오케스트레이터는 위임만 한다" — 역할을 섞지 않아 그래프가 단순해진다).
- `delegates`: 비어 있지 않은 목록, 자기 자신·중복 금지. 실제로 있는 에이전트인지는 레지스트리가 확인한다.
- 정수 한도 3개를 `_positive_int`로 같은 규칙(정수, 1 이상) 검사. SOUL 자리표시자에 `{max_delegations}`, `{max_rounds}` 추가.
- `summary()`(`/agents`)는 오케스트레이터일 때만 `delegates`를 넣는다 → 일반 에이전트 정보는 3일 차와 같다. API 모델(`AgentInfo.delegates`)은 기본값 `[]`이라 응답에는 항상 키가 있다.

### 3. 레지스트리 — `geoagent/registry.py`

모든 폴더를 읽은 뒤 각 오케스트레이터의 `delegates`를 검사한다.

- 없는 이름 → `AgentSpecError("위임 대상 'x'의 정의가 없습니다")`
- 대상도 오케스트레이터 → `AgentSpecError("… 위임 깊이는 1단계")`

**위임 깊이를 1로 고정한 이유**: 전문 에이전트 그래프에는 위임 도구가 아예 없고, 오케스트레이터는 위임 대상이 될 수 없으므로 A→B→A 같은 순환 위임이 구조적으로 불가능하다. 깊이 카운터를 실행 중에 세는 것보다 시작 때 막는 쪽이 확실하다.

### 4. 오케스트레이터 그래프 — `geoagent/orchestrator.py` (핵심)

상태 `OrchestratorState`:

| 필드 | 범위 | 설명 |
| --- | --- | --- |
| `messages` | 세션 누적 | 질문·위임 요청(AIMessage.tool_calls)·위임 결과(ToolMessage)·답. 다음 질문 때 "앞에서 찾은 자치구" 같은 맥락이 된다 |
| `tool_calls`, `lsoa_codes`, `boroughs`, `tool_call_count` | 질문마다 | 전문 에이전트 결과를 합친 값 → `done` |
| `delegation_count`, `rounds` | 질문마다 (`start_turn`이 초기화) | 한도 확인 |
| `jobs` | 라운드마다 | 이번 라운드의 위임(호출 순서). 거절된 것은 `error`·`message` |
| `results` | 라운드마다 | 전문 에이전트 결과. 병렬 노드들이 각자 더하도록 리듀서 `_results`(None이면 비움) |

노드:

```python
async def orchestrator(state):          # 위임 결정 + (마지막 차례에) 결과 통합
    messages = [system, *state["messages"]]
    if can_delegate(state):              # rounds < 2, 위임 < 4, 도구 합계 < 10
        response = await llm_with_delegate.ainvoke(messages)     # 도구: delegate_task 하나
    else:
        response = await llm.ainvoke([*messages, SystemMessage(FINAL_NOTE)])  # "지금까지 결과로 답하라"
    return {"messages": [response]}
```

- **위임 도구** `delegate_task(agent, task)`: `make_delegate_tool`이 위임 대상 이름으로 `Literal` 스키마를 만든다(OpenAI가 목록 밖 이름을 내기 어렵게). 실행 함수는 쓰이지 않는다 — 그래프의 `dispatch`/`specialist`가 직접 처리한다. 일반 도구로 실행하지 않은 이유: 도구 함수 안에서는 병렬 실행·SSE 순서·결과 합치기를 그래프 구조로 보여 줄 수 없다.
- **`dispatch`**: 위임 요청을 호출 순서대로 검사 → 받아들인 위임에 **남은 도구 예산을 고르게 나눔**(10회를 둘이면 5·5, 셋이면 4·3·3, 각자 정의의 `max_tool_calls`를 넘지 않음, 0이면 `tool_limit_reached`로 거절) → `agent_start`를 호출 순서대로 씀 → 거절된 위임은 `agent_start` + `agent_end(ok=false)`를 바로 씀.
- **`fan_out`**(조건부 엣지): 받아들인 위임마다 `Send("specialist", {id, agent, task, budget})`. 없으면 `merge`로. `Send`로 만든 작업들은 LangGraph가 **같은 단계에서 동시에** 실행한다.
- **`specialist(job)`**: `registry`에서 찾은 정의로 전문 에이전트 실행기를 받아(`specialist_graph(member)`, 이름별 캐시) `astream(stream_mode=["custom", "values"])`로 돌린다.
  - 안쪽 `tool_start`/`tool_end`를 받아 `agent` 필드를 붙여 **바깥 스트림에 다시 쓴다**. (실험으로 확인: 노드 안에서 다른 그래프를 `astream`하면 안쪽 custom 이벤트는 바깥으로 자동 전달되지 않는다. 그래서 중계하는 자리에서 태그를 붙일 수 있다.)
  - 입력은 `new_turn_input(task)` + `tool_budget`. **대화 기록 없이 맡은 일만** 받는다 — 맥락은 오케스트레이터가 `task`에 담는다. 전문 에이전트별 기억을 두면 세션·에이전트·위임마다 thread가 늘고, 같은 질문 안에서 두 번 맡을 때 기억이 꼬일 수 있어 단순하게 갔다.
  - 예외(LLM 장애 등)는 잡아서 `ok=false, error=agent_error` 결과로 돌려준다. 그래프가 멈추지 않으므로 다른 전문 에이전트의 결과로 답할 수 있다. 내부 예외 문장은 내보내지 않는다(예외 클래스 이름만).
  - 실패해도 마지막 `values` 상태에 남은 **실제로 실행된 도구 기록**은 `tool_calls`에 남기고, 강조(`lsoa_codes`·`boroughs`)는 버린다(답의 근거로 쓰이지 않으므로).
  - 끝나면 `agent_end {ok, summary: "도구 1번 사용 · 지도 강조 3곳"}`.
- **`merge`**: `jobs` 순서(= 위임 호출 순서)로 결과를 합친다. 끝난 순서와 무관해서 `done`이 항상 같다. 위임마다 `ToolMessage(name="delegate_task")`에 `{"ok", "agent", "display_name", "answer", "lsoa_codes", "boroughs"}` 또는 `{"ok": false, "error", "message"}` JSON을 남긴다. OpenAI는 모든 tool_call에 대응하는 ToolMessage를 요구하므로 거절된 위임에도 남긴다.
- **`start_turn`**: 체크포인터에 지난 질문의 `rounds` 등이 남아 있으므로 질문마다 비운다. `turn_input`(5일 차, history 채우기)은 오케스트레이터에도 그대로 쓰인다.

무한 위임 방지 정리: 깊이 1(레지스트리) · 라운드 2 · 위임 4번 · 전문 에이전트 도구 합계 10(+ 각자 5) · 한도에 닿으면 도구 없이 마무리 · 그래프 `recursion_limit` 50(기존). 라운드를 2로 둔 이유는 "가장 안전한 자치구의 숙소"처럼 치안 결과(자치구)를 보고 숙소를 맡겨야 하는 질문 때문이다.

**병렬과 SSE 순서**: 병렬이면 두 에이전트의 도구 이벤트가 섞이므로 "전체 순서"는 보장하지 않고, 대신 테스트할 수 있는 규칙을 보장한다 — ① 라운드의 `agent_start`는 호출 순서대로 그 라운드의 모든 도구 이벤트보다 먼저(`dispatch`가 `Send` 전에 씀), ② 에이전트별로 `agent_start → tool_* → agent_end`, ③ 모든 `agent_end` 뒤에 다음 라운드·`token`·`done`(`merge`는 모든 `specialist`가 끝나야 실행). `agent_end`는 끝나는 즉시 보내 화면이 먼저 끝난 에이전트를 바로 ✓로 바꾸게 했다.

### 5. 전문 에이전트 실행 — `geoagent/graph.py`

- 상태에 선택 필드 `tool_budget` 추가. `limit_of(state) = state.get("tool_budget") or spec.max_tool_calls`로 agent 노드(한도면 도구 없이 답)와 tools 노드(한도 넘으면 `tool_limit_reached`)가 같은 한도를 본다. `geo-agent`는 이 값을 넣지 않으므로 동작이 같다.
- `build_graph(..., checkpointer=False)`: LangGraph에서 `None`은 "부모 그래프의 체크포인터를 물려받음"이라, 오케스트레이터 노드 안에서 돌 때 전문 에이전트 상태가 부모 thread에 섞여 저장되지 않게 `False`로 끈다.

### 6. 런타임 — `geoagent/runtime.py`

```python
def make_graph_factory(registry, tools, llm_for, checkpointer):
    specialists = {}
    def specialist_graph(spec):                       # 기억 없는 전문 에이전트 실행기, 이름별 캐시
        if spec.name not in specialists:
            specialists[spec.name] = build_graph(llm_for(spec), tools, spec, checkpointer=False)
        return specialists[spec.name]
    def factory(spec):
        if spec.is_orchestrator:
            return build_orchestrator_graph(llm_for(spec), spec, registry, specialist_graph, checkpointer=checkpointer)
        return build_graph(llm_for(spec), tools, spec, checkpointer=checkpointer)
    return factory
```

- `build_default_runtime`의 LLM 생성(키 없으면 `RuntimeError` → 503)을 `llm_for`로 분리했다. 에이전트별 `model`도 그대로 적용된다(전문 에이전트만 싼 모델로 바꾸는 것도 `agent.yaml` 한 줄).
- 테스트의 `make_runtime`도 같은 팩토리를 쓰므로 테스트가 실제 연결 코드를 그대로 지난다.

### 7. SSE·응답 — `geoagent/streaming.py`, `geoagent/schemas.py`

- 새 이벤트는 그래프 노드가 `get_stream_writer()`로 쓰므로 `streaming.py`의 custom 처리(`chunk["event"], chunk["data"]`)를 그대로 지난다. 바꾼 것은 답 토큰 노드 목록 `ANSWER_NODES = ("agent", "orchestrator")` 하나.
- 전문 에이전트 안의 LLM 토큰은 LangGraph의 메시지 스트림이 하위 그래프(namespace가 있는 실행)로 보고 걸러 준다(`subgraphs=False`). 테스트로 "token을 이어 붙이면 오케스트레이터의 최종 답과 같다"를 확인했다.
- `ToolCallRecord.agent: str | None` + `model_serializer`로 `None`이면 키를 뺀다 → `geo-agent`의 `done.tool_calls`는 5일 차와 바이트까지 같은 모양, 오케스트레이터는 `{"name", "args", "agent"}`.
- 이벤트 형식 정리 (`docs/geoagent/agent-stream-api.md` 4장):

| 이벤트 | data | 비고 |
| --- | --- | --- |
| `agent_start` | `{id, agent, display_name, task}` | 새. `id` = 위임 호출 ID |
| `agent_end` | `{id, agent, display_name, ok, error?, summary}` | 새. `error`: `agent_error`, `unknown_agent`, `invalid_parameters`, `delegation_limit_reached`, `tool_limit_reached` |
| `tool_start` / `tool_end` | 기존 + `agent?` | 전문 에이전트의 도구일 때만. 짝은 `agent`+`id` |
| `done.tool_calls[]` | 기존 + `agent?` | 같음 |

하위 호환: 필드·이벤트를 **추가만** 했다. 4일 차 화면(`stream.js`)은 모르는 이벤트 이름의 핸들러가 없으면 무시하고, Spring 중계는 바이트를 그대로 넘기며 `done.tool_calls`를 JSON 그대로 저장한다. 그래서 **Spring 코드는 바꿀 필요가 없었다.** (`AgentChatTurn`의 `agent` 기본값 `geo-agent`는 `session` 이벤트에 `agent`가 없을 때만 쓰이는데, AI 서버는 항상 넣는다.)

### 8. 화면 — `static/js/agent-chat/chat.js`, `static/css/agent-chat/panel.css`

```
✓ 치안 에이전트 완료 — 도구 1번 사용 · 지도 강조 3곳        ← agent_end (위임 줄, 굵게)
  │ ✓ 치안 에이전트: 자치구 3곳 비교                          ← agent 붙은 tool_end (들여쓴 하위 줄)
⚠ 숙소 에이전트 — 에이전트 실행 오류
  │ ⚠ 숙소 에이전트: 공간 데이터 서버 연결 실패
```

- `agent_start` → 위임 줄 "치안 에이전트 · Camden 치안"(스피너) + 그 아래 하위 목록. `display_name`을 `view.names`에 기억한다.
- `tool_start`/`tool_end`에 `agent`가 있으면 **그 에이전트의 위임 줄 아래**에 넣고 문구 앞에 이름을 붙인다("치안 에이전트: 자치구 비교 중" → "치안 에이전트: 자치구 3곳 비교"). 병렬로 섞여 와도 에이전트별로 모인다. 줄 키는 `agent:id`(에이전트끼리 같은 호출 ID여도 안 섞임).
- `agent_end` → "✓ 치안 에이전트 완료 — summary" / "⚠ 숙소 에이전트 — summary".
- `error` → 돌던 위임 줄·도구 줄 모두 실패 표시. `agent_start`도 `tool_start`처럼 그때까지의 토큰을 비운다.
- 근거 목록(`buildEvidence`)은 "치안 에이전트: 자치구 비교"처럼 에이전트 이름을 붙인다. **복원한 대화**(5일 차, `tool_calls`만 있음)는 `agent` 이름을 `AGENT_NAMES` 표로 바꾼다.
- 상태 클래스는 `setState()`로 `running/ok/fail`만 바꿔 `agent-delegate`·`agent-substep` 모양 클래스가 지워지지 않게 했다.
- `agent`가 없는 이벤트(단일 에이전트)는 5일 차와 똑같이 평평한 목록으로 그린다(테스트).
- 에이전트 선택 UI는 만들지 않았다(기본 에이전트만, 대화는 에이전트 하나에 묶임).

## 테스트

### ai-server (`pytest`: 98개 모두 통과)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `tests/test_orchestrator.py` (새) | 14 | **한 에이전트만**: SSE 정확한 순서·내용(`agent_start`→`tool_*`(agent, 치안용 문구)→`agent_end`→`token`→`done`), 맡기지 않은 에이전트는 호출 0, 오케스트레이터는 `delegate_task`만 봄, 전문 에이전트는 시스템+작업 문장만 받음, 통합 단계가 ToolMessage로 결과를 받음, SOUL `{delegates}` 채움 / **위임 없이 바로 답** / **두 에이전트**: 시작 이벤트가 호출 순서대로 먼저·에이전트별 순서·모든 끝 뒤에 답, `tool_calls`(agent 포함)·강조를 호출 순서로 합침 / **병렬 증명**: 두 전문 에이전트의 첫 LLM 호출이 `asyncio.Barrier(2)`에서 서로를 기다림(순서대로 실행되면 3초 뒤 실패) / **하위 실패**: 숙소 에이전트 LLM 장애 → `agent_end(ok=false, agent_error)`, 치안 결과로 `done`, 내부 예외 문장 미노출 / 실패한 에이전트가 실행한 도구는 기록·강조는 제외 / **한도**: 위임 2번 한도에서 셋째 거절(`delegation_limit_reached` 시작·끝 이벤트), 도구 예산 3을 2·1로 나눠 초과 호출은 `tool_limit_reached`, 마무리 호출에 `FINAL_NOTE` / 라운드 2 한도와 둘째 라운드가 첫 결과를 읽음 / 모르는 에이전트(`geo-agent` 포함)·빈 작업 거절, 실행 안 함 / **질문마다 한도 초기화 + 대화 기억** / **토큰은 최종 답만**(스트리밍 가짜 LLM) / `/chat/stream` 기본 에이전트가 오케스트레이터 / history(5일 차)가 오케스트레이터 thread도 채움 / **geo-agent 그대로**(이벤트·`tool_calls`에 `agent` 없음, 도구 5개) |
| `tests/test_registry.py` (바뀜) | 28 (+9) | 실제 에이전트 4개 로드, 오케스트레이터 필드·자리표시자, 두 전문 에이전트의 도구·문구·SOUL Never 문구, `geo-agent` 정보에 `delegates` 없음 / 오케스트레이터 정의 규칙 / 잘못된 정의 6가지(tools+delegates, 빈 delegates, 자기 자신, 중복, max_rounds 0, 둘 다 없음) / 없는 위임 대상, 오케스트레이터에게 위임(깊이) 거부 |
| `tests/test_api.py` (바뀜) | 10 | `/health`·`/agents`가 에이전트 4개와 `delegates`, 키 없을 때 기본 에이전트 `orchestrator`, 빈 환경변수의 기본값 `orchestrator` |
| 기존 | 46 | 변경 없음, 모두 통과 (`test_stream.py`의 geo-agent SSE 정확한 비교 포함) |

`tests/fakes.py`의 `make_runtime`이 실제 `make_graph_factory`를 쓰게 바꿨다. 실행: `ai-server`에서 `.venv/Scripts/python.exe -m pytest`.

### JS (`node --test src/test/js/*.test.cjs`: 49개 모두 통과)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `agent-chat-agents.test.cjs` (새) | 5 | `agentName`/`stepText`(이름 붙이기, 스트림 display_name 우선, 단일 에이전트는 그대로) / `buildEvidence`가 에이전트 표시(실시간·복원 기록, 단일 기록은 5일 차 모양) / `vm` 가짜 DOM으로 `chat.js` 실행: 병렬로 섞인 이벤트가 위임 줄 2개 아래에 에이전트별로 모임, 같은 호출 ID도 안 섞임, ✓/⚠ 문구·클래스, 근거 목록 제목 / 도구 실행 중 문구 "치안 에이전트: 자치구 비교 중", `error`면 돌던 줄 모두 실패 / `agent` 없는 스트림은 평평한 한 줄 |
| 기존 | 44 | 변경 없음, 모두 통과 |

### Spring (`./gradlew test`)

82개 실행, 실패 0, 건너뜀 3(5일 차와 같은 DB 전용 테스트). Spring Java 코드와 테스트는 바꾸지 않았다.
`AgentChatRelayIntegrationTests`의 "SSE 바이트를 한 글자도 바꾸지 않는다"·`done.tool_calls` 저장 테스트가 그대로 통과하므로, 새 이벤트·`agent` 필드도 Spring을 그대로 지나 저장된다고 봤다
(가짜 AI 서버가 6일 차 이벤트를 보내는 Spring 테스트는 따로 추가하지 않았다 — 남은 점 참고).

## 남은 점 / 7일 차에 알아야 할 것

- **실제 실행 확인은 PC 성능 때문에 하지 않음.** 성능 좋은 PC에서 DB → Spring → `uvicorn geoagent.api:app --port 8000`을 띄우고 `python scripts/smoke_chat.py --stream "Camden에서 치안 괜찮은 동네의 숙소 찾아줘"`(기본 = 오케스트레이터)로 확인할 것:
  - 실제 OpenAI가 `delegate_task`를 **한 응답에 두 번** 불러 병렬로 가는지, 아니면 한 번씩 나눠 부르는지(라운드 2를 다 쓰는지). SOUL 지침을 조정해야 할 수 있다.
  - 오케스트레이터가 `task`에 맥락을 충분히 담는지(전문 에이전트는 이전 대화를 못 본다). 특히 이어 묻는 질문("그 동네 숙소는?").
  - 응답 시간: LLM 호출이 단일 에이전트의 약 2배다. 너무 느리면 전문 에이전트 `model`을 더 빠른 모델로, 또는 `DEFAULT_AGENT=geo-agent`.
  - 화면에서 위임 줄·하위 줄이 모바일 시트에서 너무 길지 않은지.
- **비용**: 질문 하나에 LLM 호출 6~8번(둘에게 맡길 때). Spring의 분당·하루 제한은 질문 수 기준이라 호출 수 증가는 막지 못한다. 필요하면 하루 한도를 낮추거나 토큰 사용량 기록을 추가.
- **위임 도구 실행 전 문장**: OpenAI가 `delegate_task`를 부르기 전에 문장을 먼저 쓰면 토큰으로 섞일 수 있다(3일 차와 같은 문제). 화면은 `agent_start`에서 토큰을 비운다.
- **전문 에이전트는 대화 기억이 없다.** 오케스트레이터의 기억(위임 결과 ToolMessage 포함)이 대화 맥락을 들고 있다. 5일 차 `history`(재시작 복원)도 오케스트레이터 thread에만 채워진다 — 위임 결과 ToolMessage는 history에 없으므로 재시작 뒤에는 이전 답 문장만 이어진다.
- **에이전트 선택 UI 없음**: `/agents`에 4개가 있고 전문 에이전트를 직접 부를 수도 있지만 화면은 기본 에이전트만 쓴다. 선택 UI를 만들면 5일 차 규칙대로 다른 에이전트는 새 대화가 된다. "내 대화" 목록에 `agent` 표시 이름을 보여 주면 좋다(지금은 안 보임).
- **같은 전문 에이전트를 한 라운드에 두 번** 맡기면 같은 실행기(캐시된 그래프)가 동시에 두 번 돈다. 체크포인터가 없어 문제는 없지만, 지침상 권장하지 않는다(SOUL Never).
- **한도 값**(라운드 2, 위임 4, 도구 합계 10)은 감으로 정했다. 실제 질문으로 돌려 보고 `agents/orchestrator/agent.yaml`에서 조정.
- Spring 통합 테스트의 가짜 AI 서버는 아직 5일 차 이벤트만 보낸다. 중계는 바이트를 그대로 넘기므로 영향은 없다고 봤지만, `agent_start`가 섞인 스트림의 저장(`tool_calls`의 `agent` 포함)을 확인하는 테스트를 하나 추가하면 더 확실하다.
- 4·5일 차에 남긴 점(스트림 전체 시간 제한 없음, AI 서버 8000 포트 인증 없음, 분당 제한 메모리, 숨긴 대화 정리, OpenAI 키 교체 권장)은 그대로다.
