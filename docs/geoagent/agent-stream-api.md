# GeoAgent 채팅 API 명세 (`/agents`, `/chat`, `/chat/stream`)

4일 차 채팅 패널 작업용. 이 문서만 보고 화면을 만들 수 있게 썼다.
AI 서버(`ai-server/`, FastAPI) 기본 주소는 `http://localhost:8000`이다. 공간 데이터(Spring) API는 `agent-api.md`.

> 3일 차 기준. 실제 서버 실행 확인은 PC 성능 때문에 하지 않았고, 아래 형식은 오프라인 테스트(가짜 LLM·가짜 Spring)로 검증했다.
> 5일 차: 요청에 선택 필드 `history` 추가(2장), Spring 대화 기록 API 추가(6장).
> 6일 차: 기본 에이전트가 **오케스트레이터**(`orchestrator`)로 바뀌었다. SSE에 `agent_start`/`agent_end` 이벤트, `tool_start`/`tool_end`와
> `tool_calls` 항목에 선택 필드 `agent`가 추가됐다(4장 "오케스트레이터 이벤트"). 모두 **추가만** 했으므로 기존 화면은 그대로 동작한다.
> 7일 차: AI 서버에 **내부 토큰**(`X-Internal-Token`, `/health` 제외)이 생겼다(4장 "스트림 시작 전 오류"). Spring 중계에 **스트림 전체 제한 시간**(기본 120초)이 생겨,
> 넘으면 `error` 이벤트로 끝난다. 화면 쪽 형식 변화는 없다.

## 한눈에 보기

| 메서드 | 경로 | 용도 |
|---|---|---|
| `GET` | `/health` | 서버 상태, 모델 이름, 키 설정 여부, 에이전트 이름 목록 |
| `GET` | `/agents` | 고를 수 있는 에이전트 목록 (이름·표시 이름·역할·도구) |
| `POST` | `/chat` | 질문 하나 → 답 전체를 한 번에 (JSON) |
| `POST` | `/chat/stream` | 질문 하나 → 진행 상황과 답을 **SSE**로 차례로 |

---

## 1. `GET /agents`

```json
{
  "default_agent": "orchestrator",
  "agents": [
    { "name": "accommodation-agent", "display_name": "숙소 에이전트", "role": "런던 숙소 가격·조건 분석 전문가",
      "tools": ["search_accommodations", "search_lsoas", "get_lsoa_detail"], "delegates": [] },
    { "name": "geo-agent", "display_name": "GeoAgent", "role": "런던 숙소·동네 공간분석 도우미",
      "tools": ["get_indicator_definitions", "search_lsoas", "get_lsoa_detail", "summarize_boroughs", "search_accommodations"], "delegates": [] },
    { "name": "orchestrator", "display_name": "GeoAgent 오케스트레이터", "role": "런던 숙소·동네 질문을 전문 에이전트에게 나눠 맡기고 결과를 합치는 조율자",
      "tools": [], "delegates": ["safety-agent", "accommodation-agent"] },
    { "name": "safety-agent", "display_name": "치안 에이전트", "role": "런던 자치구·동네 치안 분석 전문가",
      "tools": ["summarize_boroughs", "search_lsoas", "get_lsoa_detail", "get_indicator_definitions"], "delegates": [] }
  ]
}
```

- `name`: `/chat`·`/chat/stream`의 `agent` 값으로 보낸다. 화면에는 `display_name`을 보여준다.
- (6일 차) 에이전트 4개. `delegates`가 있는 에이전트가 오케스트레이터다(직접 도구를 쓰지 않아 `tools`는 빈 목록).
  전문 에이전트(`safety-agent`, `accommodation-agent`)도 혼자 부를 수 있다. 화면은 지금 기본 에이전트만 쓰므로 선택 UI는 없다.
- OpenAI 키가 없어도 동작한다.

## 2. 요청 본문 (`/chat`, `/chat/stream` 공통)

```json
{ "message": "안전하고 공원 많은 동네 3곳 추천해줘", "session_id": "선택", "agent": "선택", "history": [] }
```

| 필드 | 필수 | 설명 |
|---|---|---|
| `message` | O | 1~2000자 |
| `session_id` | X | 대화를 이어가려면 이전 응답의 `session_id`를 그대로 보낸다. 없으면 서버가 새로 만든다 |
| `agent` | X | `GET /agents`의 `name`. 생략하면 기본 에이전트(6일 차부터 `orchestrator`, 설정 `DEFAULT_AGENT`) |
| `history` | X | (5일 차) 이전 대화 `[{ "role": "user" \| "assistant", "content": "…" }]`, 오래된 것부터. 최대 40건, `content`는 1~8000자. **이 세션의 대화 기억이 비어 있을 때만** 질문 앞에 채우고, 이미 있으면 무시한다 |

- 세션은 **에이전트별로** 나뉜다. 같은 `session_id`라도 `agent`가 다르면 다른 대화다.
- 세션 기억은 AI 서버 메모리(`InMemorySaver`)에 있어서 **AI 서버를 다시 켜면 사라진다.** 5일 차부터 대화의 원본은 Spring DB에 있고,
  Spring이 이어 묻는 질문마다 저장된 최근 메시지를 `history`로 함께 보낸다. AI 서버가 다시 켜져 기억이 비어 있으면
  `history`로 맥락을 되살리고(그 뒤로는 서버 기억에 쌓인다), 계속 떠 있었으면 `history`를 무시해 같은 대화가 두 번 들어가지 않는다.
  - 판단 기준: `graph.aget_state(thread)`의 `messages`가 비어 있는가 (`geoagent/graph.py`의 `turn_input`).
  - `history`의 `role`이 `user`/`assistant`가 아니거나, 비었거나, 41건 이상이면 422.
  - 브라우저는 `history`를 보내지 않는다(Spring이 DB에서 만들어 붙인다). 브라우저가 보내도 Spring 요청 형식에 없는 필드라 무시된다.
- `/chat`과 `/chat/stream`은 같은 세션을 공유한다. 섞어서 써도 대화가 이어진다.

## 3. `POST /chat` — 한 번에 응답

```json
{
  "session_id": "3f1c0b6e…",
  "agent": "geo-agent",
  "answer": "…한국어 답변(마크다운)…",
  "lsoa_codes": ["E01004016", "E01004610"],
  "boroughs": ["Southwark", "Wandsworth"],
  "tool_calls": [
    { "name": "search_lsoas", "args": { "maxSafetyLevel": 2, "sort": "greenspacePercent", "limit": 3 } }
  ]
}
```

| 필드 | 설명 |
|---|---|
| `answer` | 최종 답변. 마크다운(목록·굵게)이 섞일 수 있다 |
| `lsoa_codes` | 지도에서 강조할 LSOA 코드. `london-lsoa-themes.json`의 `properties.code` |
| `boroughs` | 지도에서 강조할 자치구. `properties.borough` |
| `tool_calls` | 이번 질문에서 실제로 실행된 도구와 인자 (디버그·"이렇게 찾았어요" 표시용). (6일 차) 오케스트레이터 응답이면 항목마다 `agent`(그 도구를 부른 전문 에이전트 이름)가 있다. 단일 에이전트 응답에는 `agent` 키가 없다 |

강조 목록은 이번 질문에서 **성공한** 도구 결과에서 순서대로, 중복 없이 모은다.
오케스트레이터는 전문 에이전트 결과를 **위임한 순서대로** 합친다(끝난 순서와 무관). 실패한 전문 에이전트의 강조는 넣지 않고, 그 에이전트가 실제로 실행한 도구는 `tool_calls`에 남긴다.
자치구 비교(`summarize_boroughs`)를 필터 없이 했으면 **상위 3곳만**(`limit`을 주었으면 그 수, 최대 5곳) 들어간다.

## 4. `POST /chat/stream` — SSE 스트리밍

응답 `Content-Type: text/event-stream`. 각 이벤트는 다음 모양이고 빈 줄로 구분된다. `data`는 **항상 한 줄 JSON**이다.

```
event: <이름>
data: <JSON>

```

### 이벤트

| 이벤트 | data | 언제 |
|---|---|---|
| `session` | `{session_id, agent}` | 항상 맨 처음 한 번 |
| `tool_start` | `{id, name, args, label, agent?}` | 도구 실행 직전. `label`은 화면에 보여줄 한국어 진행 문구. `agent`는 6일 차 (아래) |
| `tool_end` | `{id, name, ok, error?, summary, agent?}` | 도구 실행 직후. `summary`는 "LSOA 10곳 찾음" 같은 짧은 결과 |
| `agent_start` | `{id, agent, display_name, task}` | (6일 차, 오케스트레이터만) 전문 에이전트에게 일을 맡김 |
| `agent_end` | `{id, agent, display_name, ok, error?, summary}` | (6일 차, 오케스트레이터만) 그 전문 에이전트가 끝남 |
| `token` | `{text}` | 최종 답변 조각. 이어 붙이면 답이 된다 |
| `done` | `/chat` 응답과 **같은 객체** | 정상 종료. 마지막 이벤트. (10일 차) `usage`가 붙을 수 있다(아래) |
| `error` | `{message}` | 도중 실패. 마지막 이벤트 |

순서(단일 에이전트, 예: `geo-agent`): `session` → (`tool_start` → `tool_end`) × 0~8번 → `token` × 0~N번 → `done` **또는** `error`  
오케스트레이터(기본 에이전트)의 순서는 아래 "오케스트레이터 이벤트".

- 스트림은 **반드시 `done` 또는 `error` 하나로 끝난다.** 둘 다 없이 연결이 끊기면 네트워크 문제로 보고 "연결이 끊겼어요"를 띄운다.
- `tool_start`·`tool_end`는 같은 `id`로 짝이 맞는다(도구 호출 ID). 한 번에 여러 도구를 부르면 시작·끝이 차례로 반복된다.
- `tool_end.ok=false`는 **도구 하나의 실패**이지 스트림 실패가 아니다. 에이전트가 그 결과를 읽고 다른 방법으로 답을 이어간다.
  `error` 코드: `invalid_parameters`, `not_found`, `spatial_api_disabled`, `connection_failed`, `server_error`, `tool_error`, `tool_limit_reached`, `unknown_tool`.
- `token`은 OpenAI 토큰 스트리밍에서 온다. **화면의 최종 답은 `done.answer`로 바꿔 쓴다**(토큰을 이어 붙인 값과 같지만, 드물게 모델이
  도구를 부르기 전에 쓴 문장이 토큰으로 섞일 수 있다. 토큰 뒤에 `tool_start`가 오면 그때까지의 토큰 영역을 비워도 된다).
- `label`이 정의되지 않은 도구는 `"도구 실행 중"`이 온다.

### 오케스트레이터 이벤트 (6일 차)

기본 에이전트 `orchestrator`는 직접 도구를 부르지 않고 전문 에이전트에게 일을 맡긴다. 순서:

```
session
→ ( agent_start × k                       ← 이번에 맡긴 위임들, 위임 호출 순서대로 먼저 전부
    → 전문 에이전트들의 tool_start/tool_end  ← 둘 이상이면 동시에 실행되어 서로 섞여 올 수 있다
    → agent_end × k                       ← 끝난 순서대로
  ) × 0~2라운드                            ← 앞 결과를 보고 한 번 더 맡길 수 있다(최대 2라운드)
→ token × 0~N                              ← 오케스트레이터의 최종(통합) 답만. 전문 에이전트의 중간 답은 token으로 오지 않는다
→ done | error
```

보장하는 규칙 (테스트로 확인):

- 한 라운드의 `agent_start`는 그 라운드의 어떤 `tool_*`보다 먼저, 위임 호출 순서대로 온다.
- 같은 `agent`의 이벤트는 항상 `agent_start` → (`tool_start` → `tool_end`)* → `agent_end` 순서다. 다른 에이전트끼리는 섞일 수 있다.
- 그 라운드의 모든 `agent_end`가 온 뒤에 다음 라운드 또는 `token`/`done`이 온다.
- `tool_start`/`tool_end`의 `agent`는 그 도구를 부른 전문 에이전트 이름이다. 서로 다른 에이전트의 도구 호출 `id`가 같을 수 있으므로 **`agent` + `id`로 짝을 맞춘다.**
  `agent`가 없으면 요청한 에이전트 자신의 도구다(`geo-agent` 등 단일 에이전트는 6일 차 전과 똑같은 이벤트).
- `agent_start`·`agent_end`는 같은 `id`(위임 호출 ID)로 짝이 맞는다. `agent_end.ok=false`도 스트림 실패가 아니다. 오케스트레이터가 나머지 결과로 답을 이어간다.
  `agent_end.error`: `agent_error`(전문 에이전트 실행 중 예외), `unknown_agent`(위임 목록에 없는 이름), `invalid_parameters`(빈 작업),
  `delegation_limit_reached`(위임 한도), `tool_limit_reached`(도구 예산 소진). 거절된 위임은 `agent_start` 바로 뒤에 `agent_end(ok=false)`가 온다.
- `agent_end.summary`: 성공이면 `"도구 2번 사용 · 지도 강조 3곳"`, 실패면 `"에이전트 실행 오류"` 같은 짧은 문구.

**빠른 경로 (9일 차)**: 질문이 한 분야 키워드(`agents/orchestrator/agent.yaml`의 `fast_routes`)에만 걸리면 오케스트레이터 LLM(위임 결정·통합)을
부르지 않고 그 전문 에이전트가 바로 답한다. 이벤트 모양은 같고 순서만 이렇게 다르다:

```
session → agent_start(id="fast-…") → 그 에이전트의 tool_start/tool_end → token × N(그 에이전트의 답) → agent_end → done | error
```

- `agent_start.id`가 `fast-`로 시작하면 빠른 경로다(화면은 이 값으로 예상 시간 기록을 나눈다). `task`는 질문 그대로.
- 위 규칙 중 "모든 `agent_end` 뒤에 `token`"만 다르다: 빠른 경로에서는 `token`이 `agent_end`보다 **먼저** 온다(답을 다 쓴 뒤에 `agent_end`).
- 빠른 경로의 전문 에이전트가 토큰을 보내기 전에 실패하면 `agent_end(ok=false)` 뒤에 보통 경로(오케스트레이터)로 이어간다.
- 두 분야에 걸리거나 아무 키워드에도 안 걸리는 질문은 위의 보통 경로. AI 서버 `GEOAGENT_FAST_PATH=false`로 끌 수 있다.

한도 (`agents/orchestrator/agent.yaml`): 위임 깊이 1(전문 에이전트는 다시 위임하지 못함), 라운드 `max_rounds` 2, 위임 총횟수 `max_delegations` 4,
전문 에이전트들의 도구 호출 합계 `max_tool_calls` 10(위임마다 남은 예산을 나눠 줌 — 둘이면 5회씩). 한도에 닿으면 오케스트레이터는 지금까지의 결과로 답한다.

예시 (질문: "Camden에서 치안 괜찮은 동네의 숙소 찾아줘", 형식 설명용 값):

```
event: session
data: {"session_id": "9b2e4c…", "agent": "orchestrator"}

event: agent_start
data: {"id": "call_a", "agent": "safety-agent", "display_name": "치안 에이전트", "task": "Camden에서 치안 등급 2 이하인 동네 3곳"}

event: agent_start
data: {"id": "call_b", "agent": "accommodation-agent", "display_name": "숙소 에이전트", "task": "Camden의 숙소 5개, 가격 낮은 순"}

event: tool_start
data: {"id": "call_1", "name": "search_lsoas", "args": {"borough": ["Camden"], "maxSafetyLevel": 2, "limit": 3}, "label": "치안 기준으로 동네 찾는 중", "agent": "safety-agent"}

event: tool_start
data: {"id": "call_2", "name": "search_accommodations", "args": {"borough": "Camden", "sort": "PRICE_ASC"}, "label": "숙소 찾는 중", "agent": "accommodation-agent"}

event: tool_end
data: {"id": "call_2", "name": "search_accommodations", "ok": true, "summary": "숙소 5개 찾음 (전체 412개)", "agent": "accommodation-agent"}

event: tool_end
data: {"id": "call_1", "name": "search_lsoas", "ok": true, "summary": "LSOA 3곳 찾음 (조건에 맞는 곳 41곳)", "agent": "safety-agent"}

event: agent_end
data: {"id": "call_b", "agent": "accommodation-agent", "display_name": "숙소 에이전트", "ok": true, "summary": "도구 1번 사용 · 지도 강조 4곳"}

event: agent_end
data: {"id": "call_a", "agent": "safety-agent", "display_name": "치안 에이전트", "ok": true, "summary": "도구 1번 사용 · 지도 강조 4곳"}

event: token
data: {"text": "치안 에이전트가 찾은 …"}

event: done
data: {"session_id": "9b2e4c…", "agent": "orchestrator", "answer": "…", "lsoa_codes": ["E01000…", "…"], "boroughs": ["Camden"], "tool_calls": [{"name": "search_lsoas", "args": {…}, "agent": "safety-agent"}, {"name": "search_accommodations", "args": {…}, "agent": "accommodation-agent"}]}

```

### 스트림 시작 전 오류 (HTTP 상태 코드)

스트림을 열기 전에 확인하는 오류는 SSE가 아니라 일반 JSON 오류로 온다. **`response.ok`를 먼저 확인한다.**

| 상태 | 원인 | 본문 |
|---|---|---|
| 422 | `message`가 비었거나 2000자 초과 | FastAPI 검증 오류 |
| 404 | 없는 `agent` | `{"detail": "알 수 없는 에이전트: 'x'. 가능한 값: ['geo-agent']"}` |
| 503 | 서버에 OpenAI 키가 없음 | `{"detail": "OPENAI_API_KEY가 설정되지 않았습니다…"}` |
| 401 | (7일 차) `GEOAGENT_INTERNAL_TOKEN`이 설정돼 있는데 `X-Internal-Token` 헤더가 없거나 다름. `/health`만 예외 | `{"detail": "내부 토큰이 없거나 올바르지 않습니다."}` |

내부 토큰: AI 서버와 Spring이 같은 `GEOAGENT_INTERNAL_TOKEN` 값을 읽는다. Spring 중계는 매 요청에 `X-Internal-Token: <값>`을 붙인다.
값이 비어 있으면 AI 서버는 검사하지 않고 시작할 때 경고 로그를 남긴다(로컬 개발용). curl로 직접 시험할 때 토큰을 켜 두었다면 `-H "X-Internal-Token: …"`를 붙인다.

### 예시 스트림

질문: "안전한 자치구에서 공원 많은 동네 2곳 알려줘"

```
event: session
data: {"session_id": "9b2e4c…", "agent": "geo-agent"}

event: tool_start
data: {"id": "call_1", "name": "summarize_boroughs", "args": {"sort": "crimeRate", "limit": 3}, "label": "자치구 치안·녹지 비교 중"}

event: tool_end
data: {"id": "call_1", "name": "summarize_boroughs", "ok": true, "summary": "자치구 3곳 비교"}

event: tool_start
data: {"id": "call_2", "name": "search_lsoas", "args": {"borough": ["Richmond upon Thames"], "sort": "greenspacePercent", "limit": 2}, "label": "동네 조건 비교 중"}

event: tool_end
data: {"id": "call_2", "name": "search_lsoas", "ok": true, "summary": "LSOA 2곳 찾음 (조건에 맞는 곳 115곳)"}

event: token
data: {"text": "Richmond upon"}

event: token
data: {"text": " Thames의 "}

…

event: done
data: {"session_id": "9b2e4c…", "agent": "geo-agent", "answer": "Richmond upon Thames의 …", "lsoa_codes": ["E01003…", "E01003…"], "boroughs": ["Richmond upon Thames", "Kingston upon Thames", "Sutton"], "tool_calls": [{"name": "summarize_boroughs", "args": {"sort": "crimeRate", "limit": 3}}, {"name": "search_lsoas", "args": {"borough": ["Richmond upon Thames"], "sort": "greenspacePercent", "limit": 2}}]}

```

(숫자·코드는 형식 설명용 예시다.)

도중 실패 예시 (OpenAI 장애 등):

```
event: session
data: {"session_id": "9b2e4c…", "agent": "geo-agent"}

event: tool_start
data: {"id": "call_1", "name": "search_lsoas", "args": {}, "label": "동네 조건 비교 중"}

event: tool_end
data: {"id": "call_1", "name": "search_lsoas", "ok": false, "error": "connection_failed", "summary": "공간 데이터 서버 연결 실패"}

event: error
data: {"message": "답변을 만드는 중 오류가 발생했습니다 (APIConnectionError). 잠시 후 다시 시도해 주세요."}

```

### 브라우저에서 읽기

> **4일 차부터 브라우저는 AI 서버(8000)를 직접 부르지 않고 Spring 중계 `POST /api/agent/chat/stream`을 부른다.**
> 본문·SSE 형식은 이 문서와 똑같고, Spring이 앞에서 다음을 더 한다 (자세한 내용은 `day4-work-log.md`).
>
> | 상태 | 원인 | 본문 |
> |---|---|---|
> | 401 | 로그인 안 함 | 없음 |
> | 403 | CSRF 헤더 없음 (`csrf.js`의 `csrfHeaders()`를 붙인다) | 없음 |
> | 400 | `message` 공백·2000자 초과, `session_id`·`agent` 형식 오류 (AI 서버까지 가지 않음) | `{"message": "…"}` |
> | 429 | 사용자당 분당 호출 수 초과 (`geoagent.chat.requests-per-minute`, 기본 10) 또는 하루 질문 수 초과 (`requests-per-day`, 기본 100, 서울 자정 기준. 5일 차) + `Retry-After` 헤더(초) | `{"message": "…"}` |
> | 502 | AI 서버 연결 실패, JSON이 아닌 AI 서버 오류, 또는 (7일 차) AI 서버가 내부 토큰을 거부(401/403) — 화면이 "로그인 필요"로 오해하지 않게 502 "AI 분석 서버 설정 오류"로 바꾼다 | `{"message": "…"}` |
> | 404 / 422 / 503 | AI 서버 오류를 상태·본문 그대로 전달 | `{"detail": …}` |
>
> - `session_id`는 **그 사용자의 저장된 대화만** 이어 쓸 수 있다 (5일 차부터 DB 기준. 4일 차는 로그인 세션 기준). 남의 ID·지운 대화·모르는 값을 보내면 Spring이 새 ID로 바꾸고, 새 ID는 `session` 이벤트로 온다.
> - Spring은 중계하면서 질문(스트림 시작 때)과 답변(`done`)을 저장한다. `error`나 연결 끊김으로 끝나면 답변 대신 실패 행(`status: "error"`)을 남긴다. 스트림을 열기 전 실패(400/404/422/429/502/503)는 저장하지 않는다. 자세한 내용은 6장과 `day5-work-log.md`.
> - (7일 차) **스트림 전체 제한 시간** `geoagent.chat.stream-timeout`(기본 300초 — 8일 차에 실측 최대 196초를 보고 120초에서 올림, 환경변수 `GEOAGENT_CHAT_STREAM_TIMEOUT`): 스트림이 열린 뒤 이 시간 안에 `done`/`error`가 없으면 Spring이 AI 서버 연결을 닫고
>   `event: error` / `data: {"message": "답변이 너무 오래 걸려 중단했습니다. 질문을 나누어 다시 시도해 주세요."}`로 끝낸다. 기록에는 질문 + 실패 답변(`status: "error"`)이 남는다.
>   (`response-timeout` 30초는 응답 헤더까지의 시간이라 헤더를 보낸 뒤 멈춘 스트림은 못 끊었다.)
> - 실제 화면 코드: `src/main/resources/static/js/agent-chat/stream.js` (아래 예시보다 꼼꼼한 SSE 해석기).

브라우저 `EventSource`는 GET만 되므로 **`fetch` + `ReadableStream`**으로 읽는다. (아래는 AI 서버 직접 호출 예시)

```js
async function streamChat({ message, sessionId, agent }, handlers) {
  const res = await fetch("http://localhost:8000/chat/stream", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ message, session_id: sessionId, agent }),
  });
  if (!res.ok) {                                   // 422 / 404 / 503
    const body = await res.json().catch(() => ({}));
    throw new Error(typeof body.detail === "string" ? body.detail : `HTTP ${res.status}`);
  }
  const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = "";
  let finished = false;
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += value;
    let sep;
    while ((sep = buffer.indexOf("\n\n")) >= 0) {
      const frame = buffer.slice(0, sep);
      buffer = buffer.slice(sep + 2);
      const event = /^event: (.*)$/m.exec(frame)?.[1];
      const data = JSON.parse(/^data: (.*)$/m.exec(frame)?.[1] ?? "{}");
      if (event === "done" || event === "error") finished = true;
      handlers[event]?.(data);  // session, tool_start, tool_end, token, done, error
    }
  }
  if (!finished) handlers.error?.({ message: "연결이 끊겼습니다." });
}
```

화면 처리 권장:

| 이벤트 | 화면 |
|---|---|
| `session` | `session_id` 저장(다음 질문에 보냄) |
| `tool_start` | 진행 줄 추가: `label` + 스피너 (`id`로 찾을 수 있게). `agent`가 있으면 그 위임 줄 아래에 "치안 에이전트: 자치구 비교 중" |
| `tool_end` | 같은 (`agent`,) `id`의 줄을 ✓ `summary` 또는 ⚠ `summary`로 바꿈 |
| `agent_start` | (6일 차) 위임 줄 추가: "치안 에이전트 · 맡은 일" + 스피너. 그때까지 받은 `token`은 비운다 |
| `agent_end` | (6일 차) 같은 `id`의 위임 줄을 "✓ 치안 에이전트 완료 — summary" 또는 "⚠ 숙소 에이전트 — summary"로 바꿈 |
| `token` | 답변 말풍선에 `text` 이어 붙임. (9일 차) 첫 `token`이 오면 로딩 표시(핀이 + 단계 + 예상 남은 시간)를 없애고, 보낸 뒤 첫 글자까지 걸린 시간을 브라우저 기록(localStorage `geoagent.recentDurations`)에 더한다 |
| `done` | 말풍선을 `answer`로 확정, `lsoa_codes`·`boroughs`로 지도 강조, 입력창 다시 활성화 |
| `error` | 말풍선에 `message` 표시, 입력창 다시 활성화 |

CORS: AI 서버에는 CORS 설정이 없다. 4일 차에 Spring 중계로 정해서 브라우저는 같은 출처(8080)만 부르므로 CORS가 필요 없다.

## 5. `GET /health`

```json
{ "status": "ok", "model": "gpt-5.4-mini", "openai_key_configured": true, "spatial_api_base_url": "http://localhost:8080",
  "agents": ["accommodation-agent", "geo-agent", "orchestrator", "safety-agent"] }
```

키 값은 절대 내보내지 않는다. (7일 차) 내부 토큰 검사에서 빠져 있어 컨테이너 헬스체크가 토큰 없이 부른다. 토큰 값·설정 여부도 내보내지 않는다.

## 6. 대화 기록 API (Spring, 5일 차)

브라우저가 부르는 Spring API다 (AI 서버에는 없음). **로그인 필수**(비로그인 401), `DELETE`는 CSRF 헤더 필요(없으면 403, `csrf.js`의 `csrfHeaders()`).
대화 `id`는 AI 서버의 `session_id`와 같은 값이다. **남의 대화·지운 대화·형식이 틀린 ID는 모두 404** `{"message": "대화를 찾을 수 없습니다."}` —
다른 사람의 대화 ID가 있는지조차 알 수 없게 한다.

| 메서드 | 경로 | 용도 |
|---|---|---|
| `GET` | `/api/agent/conversations?page=0&size=20` | 내 대화 목록, 최근에 쓴 것(`updated_at`)부터. `page` 0 이상, `size` 1~50 (틀리면 400) |
| `GET` | `/api/agent/conversations/{id}` | 대화 하나와 메시지 전체(오래된 것부터) |
| `DELETE` | `/api/agent/conversations/{id}` | 대화 삭제 → 204. 지운 대화는 목록·조회·이어 쓰기에서 사라진다 |

목록:

```json
{
  "conversations": [
    { "id": "9b2e4c…", "agent": "geo-agent", "title": "안전하고 공원 많은 동네 3곳 추천해줘",
      "created_at": "2026-12-04T05:10:00Z", "updated_at": "2026-12-04T05:12:31Z" }
  ],
  "page": 0, "size": 20, "has_next": false
}
```

- `title`: 첫 질문의 공백을 하나로 줄여 40자까지(넘으면 `…`).
- 시각은 ISO-8601 UTC 문자열.

대화 하나:

```json
{
  "id": "9b2e4c…", "agent": "geo-agent", "title": "…", "created_at": "…", "updated_at": "…",
  "messages": [
    { "role": "user", "status": "ok", "content": "안전하고 공원 많은 동네 3곳 추천해줘",
      "lsoa_codes": [], "boroughs": [], "tool_calls": null, "created_at": "…" },
    { "role": "assistant", "status": "ok", "content": "…답변(마크다운)…",
      "lsoa_codes": ["E01004016"], "boroughs": ["Southwark"],
      "tool_calls": [{ "name": "search_lsoas", "args": { "limit": 3 } }], "created_at": "…" },
    { "role": "user", "status": "ok", "content": "그 동네 숙소는?", "lsoa_codes": [], "boroughs": [], "tool_calls": null, "created_at": "…" },
    { "role": "assistant", "status": "error", "content": "답변을 만드는 중 오류가 발생했습니다 (…)", "lsoa_codes": [], "boroughs": [], "tool_calls": null, "created_at": "…" }
  ]
}
```

| 필드 | 설명 |
|---|---|
| `role` | `user`(질문) / `assistant`(답변) |
| `status` | `ok` / `error`. `error`면 `content`가 실패 문구(`error` 이벤트의 `message`, 또는 "AI 분석 서버와의 연결이 끊겼습니다…", "답변을 받는 도중 화면 연결이 끊겨…") |
| `lsoa_codes`, `boroughs`, `tool_calls` | 답변의 `done` 이벤트 값 그대로. 화면은 마지막 정상 답변의 강조 목록으로 지도를 복원한다 |
| `usage` | (10일 차) 답변의 `done.usage` 그대로(`agent_messages.usage`, JSONB). 질문·실패·9일 차 이전 답변은 `null` |

- 답이 없는 질문(드물게 저장 사이에 서버가 꺼진 경우)은 다음 메시지가 다시 `user`다. 화면은 "답변이 저장되지 않았어요"로 보여준다.
- 지워도 하루 질문 수는 줄지 않는다(행을 숨김 처리). 이어 쓰기 규칙은 4장 "브라우저에서 읽기"의 Spring 표 아래 참고.
- 실제 화면 코드: `src/main/resources/static/js/agent-chat/history.js`(API·변환), `chat.js`(목록·복원).

## 7. 토큰 사용량 (10일 차)

### `done.usage` (AI 서버 → Spring → 브라우저)

답변 한 번에 쓴 OpenAI 토큰 합계. 오케스트레이터 위임 결정·전문 에이전트(하위 그래프)·통합 답까지 **모든 LLM 호출**을 더한다
(`ai-server/geoagent/usage.py`, 그래프 실행 config의 콜백). LLM이 usage를 주지 않으면(가짜 LLM 등) 키 자체가 없다.

```json
"usage": {"model": "gpt-5-mini-2025-08-07", "input_tokens": 5386, "output_tokens": 600, "reasoning_tokens": 256,
          "cached_input_tokens": 3840, "total_tokens": 5986, "llm_calls": 2}
```

- 위 값은 10일 차 실제 답변 하나(빠른 경로, LLM 2번)다. `model`은 OpenAI가 돌려준 스냅샷 이름이다.
- `output_tokens`에는 추론 토큰(`reasoning_tokens`)이 들어 있다. `cached_input_tokens`는 `input_tokens` 안에 들어 있다.
- `POST /chat` 응답에도 같은 `usage`가 붙는다.

### `GET /api/agent/usage` (Spring, 로그인 필수)

아무것도 세지 않고 지금 상태만 돌려준다. 패널이 열릴 때·답변(또는 429) 뒤에 부른다. `Cache-Control: no-store`.

```json
{ "questions": {"used": 8, "limit": 100, "remaining": 92, "resets_at": "2026-12-05T15:00:00Z", "retry_after_seconds": 0},
  "per_minute": {"limit": 10, "remaining": 10, "retry_after_seconds": 0},
  "tokens_today": {"input_tokens": 5386, "cached_input_tokens": 3840, "output_tokens": 600, "total_tokens": 5986, "answers": 1, "cost_usd": 0.001683},
  "daily_token_budget": 200000,
  "pricing": {"model": "gpt-5-mini", "input_per_1m": 0.25, "cached_input_per_1m": 0.025, "output_per_1m": 2.00} }
```

| 필드 | 설명 |
|---|---|
| `questions` | 하루 한도(저장된 질문 수, `daily-limit-zone` 자정 기준). 다 썼으면 `retry_after_seconds`가 다음 자정까지 |
| `per_minute` | 분당 한도(서버 메모리). 다 썼으면 `retry_after_seconds`가 1분 창이 풀릴 때까지 |
| `tokens_today` | 오늘(같은 자정 기준) 내 답변들의 `usage` 합계와 대략 비용. 대화를 지워도 줄지 않는다 |
| `daily_token_budget` | `GEOAGENT_DAILY_TOKEN_BUDGET`(선택). 0/미설정이면 `null` → 예산 막대 숨김. 질문을 막지는 않는다 |
| `pricing` | `geoagent.usage.*` 단가(1M 토큰당 달러). 비용은 추정치이고 실제 청구액은 OpenAI 대시보드 기준 |

- OpenAI 계정 잔액은 없다: 프로젝트 API 키로는 결제·비용 API가 403이다(`day10-work-log.md`).
- 답변 PDF 보고서: `GET /agent-chat/report?id=<대화 ID>&turn=<번호|all>` (로그인 필요, 아니면 `/login`으로). 내용은 위 대화 API로 채운다.

