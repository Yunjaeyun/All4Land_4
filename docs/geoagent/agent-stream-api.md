# GeoAgent 채팅 API 명세 (`/agents`, `/chat`, `/chat/stream`)

4일 차 채팅 패널 작업용. 이 문서만 보고 화면을 만들 수 있게 썼다.
AI 서버(`ai-server/`, FastAPI) 기본 주소는 `http://localhost:8000`이다. 공간 데이터(Spring) API는 `agent-api.md`.

> 3일 차 기준. 실제 서버 실행 확인은 PC 성능 때문에 하지 않았고, 아래 형식은 오프라인 테스트(가짜 LLM·가짜 Spring)로 검증했다.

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
  "default_agent": "geo-agent",
  "agents": [
    {
      "name": "geo-agent",
      "display_name": "GeoAgent",
      "role": "런던 숙소·동네 공간분석 도우미",
      "tools": ["get_indicator_definitions", "search_lsoas", "get_lsoa_detail", "summarize_boroughs", "search_accommodations"]
    }
  ]
}
```

- `name`: `/chat`·`/chat/stream`의 `agent` 값으로 보낸다. 화면에는 `display_name`을 보여준다.
- 지금은 `geo-agent` 하나뿐이다. 6일 차에 숙소·치안 에이전트가 같은 형식으로 추가될 예정이므로, 목록이 여러 개라고 가정하고 만든다
  (하나뿐이면 선택 UI를 숨겨도 된다).
- OpenAI 키가 없어도 동작한다.

## 2. 요청 본문 (`/chat`, `/chat/stream` 공통)

```json
{ "message": "안전하고 공원 많은 동네 3곳 추천해줘", "session_id": "선택", "agent": "선택" }
```

| 필드 | 필수 | 설명 |
|---|---|---|
| `message` | O | 1~2000자 |
| `session_id` | X | 대화를 이어가려면 이전 응답의 `session_id`를 그대로 보낸다. 없으면 서버가 새로 만든다 |
| `agent` | X | `GET /agents`의 `name`. 생략하면 `geo-agent` |

- 세션은 **에이전트별로** 나뉜다. 같은 `session_id`라도 `agent`가 다르면 다른 대화다.
- 세션은 서버 메모리에 있어서 **AI 서버를 다시 켜면 사라진다**(5일 차에 DB 저장 예정).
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
| `tool_calls` | 이번 질문에서 실제로 실행된 도구와 인자 (디버그·"이렇게 찾았어요" 표시용) |

강조 목록은 이번 질문에서 **성공한** 도구 결과에서 순서대로, 중복 없이 모은다.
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
| `tool_start` | `{id, name, args, label}` | 도구 실행 직전. `label`은 화면에 보여줄 한국어 진행 문구 |
| `tool_end` | `{id, name, ok, error?, summary}` | 도구 실행 직후. `summary`는 "LSOA 10곳 찾음" 같은 짧은 결과 |
| `token` | `{text}` | 최종 답변 조각. 이어 붙이면 답이 된다 |
| `done` | `/chat` 응답과 **같은 객체** | 정상 종료. 마지막 이벤트 |
| `error` | `{message}` | 도중 실패. 마지막 이벤트 |

순서: `session` → (`tool_start` → `tool_end`) × 0~8번 → `token` × 0~N번 → `done` **또는** `error`

- 스트림은 **반드시 `done` 또는 `error` 하나로 끝난다.** 둘 다 없이 연결이 끊기면 네트워크 문제로 보고 "연결이 끊겼어요"를 띄운다.
- `tool_start`·`tool_end`는 같은 `id`로 짝이 맞는다(도구 호출 ID). 한 번에 여러 도구를 부르면 시작·끝이 차례로 반복된다.
- `tool_end.ok=false`는 **도구 하나의 실패**이지 스트림 실패가 아니다. 에이전트가 그 결과를 읽고 다른 방법으로 답을 이어간다.
  `error` 코드: `invalid_parameters`, `not_found`, `spatial_api_disabled`, `connection_failed`, `server_error`, `tool_error`, `tool_limit_reached`, `unknown_tool`.
- `token`은 OpenAI 토큰 스트리밍에서 온다. **화면의 최종 답은 `done.answer`로 바꿔 쓴다**(토큰을 이어 붙인 값과 같지만, 드물게 모델이
  도구를 부르기 전에 쓴 문장이 토큰으로 섞일 수 있다. 토큰 뒤에 `tool_start`가 오면 그때까지의 토큰 영역을 비워도 된다).
- `label`이 정의되지 않은 도구는 `"도구 실행 중"`이 온다.

### 스트림 시작 전 오류 (HTTP 상태 코드)

스트림을 열기 전에 확인하는 오류는 SSE가 아니라 일반 JSON 오류로 온다. **`response.ok`를 먼저 확인한다.**

| 상태 | 원인 | 본문 |
|---|---|---|
| 422 | `message`가 비었거나 2000자 초과 | FastAPI 검증 오류 |
| 404 | 없는 `agent` | `{"detail": "알 수 없는 에이전트: 'x'. 가능한 값: ['geo-agent']"}` |
| 503 | 서버에 OpenAI 키가 없음 | `{"detail": "OPENAI_API_KEY가 설정되지 않았습니다…"}` |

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
> | 429 | 로그인 세션당 분당 호출 수 초과 (`geoagent.chat.requests-per-minute`, 기본 10) + `Retry-After` 헤더 | `{"message": "…"}` |
> | 502 | AI 서버 연결 실패, 또는 JSON이 아닌 AI 서버 오류 | `{"message": "…"}` |
> | 404 / 422 / 503 | AI 서버 오류를 상태·본문 그대로 전달 | `{"detail": …}` |
>
> - `session_id`는 **그 로그인 세션이 시작한 대화만** 이어 쓸 수 있다. 모르는 값을 보내면 Spring이 새 ID로 바꾸고, 새 ID는 `session` 이벤트로 온다.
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
| `tool_start` | 진행 줄 추가: `label` + 스피너 (`id`로 찾을 수 있게) |
| `tool_end` | 같은 `id`의 줄을 ✓ `summary` 또는 ⚠ `summary`로 바꿈 |
| `token` | 답변 말풍선에 `text` 이어 붙임 |
| `done` | 말풍선을 `answer`로 확정, `lsoa_codes`·`boroughs`로 지도 강조, 입력창 다시 활성화 |
| `error` | 말풍선에 `message` 표시, 입력창 다시 활성화 |

CORS: AI 서버에는 CORS 설정이 없다. 4일 차에 Spring 중계로 정해서 브라우저는 같은 출처(8080)만 부르므로 CORS가 필요 없다.

## 5. `GET /health`

```json
{ "status": "ok", "model": "gpt-5-mini", "openai_key_configured": true, "spatial_api_base_url": "http://localhost:8080", "agents": ["geo-agent"] }
```

키 값은 절대 내보내지 않는다.
