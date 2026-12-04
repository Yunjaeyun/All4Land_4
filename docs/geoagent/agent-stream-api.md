# GeoAgent 채팅 API 명세 (`/agents`, `/chat`, `/chat/stream`)

4일 차 채팅 패널 작업용. 이 문서만 보고 화면을 만들 수 있게 썼다.
AI 서버(`ai-server/`, FastAPI) 기본 주소는 `http://localhost:8000`이다. 공간 데이터(Spring) API는 `agent-api.md`.

> 3일 차 기준. 실제 서버 실행 확인은 PC 성능 때문에 하지 않았고, 아래 형식은 오프라인 테스트(가짜 LLM·가짜 Spring)로 검증했다.
> 5일 차: 요청에 선택 필드 `history` 추가(2장), Spring 대화 기록 API 추가(6장).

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
{ "message": "안전하고 공원 많은 동네 3곳 추천해줘", "session_id": "선택", "agent": "선택", "history": [] }
```

| 필드 | 필수 | 설명 |
|---|---|---|
| `message` | O | 1~2000자 |
| `session_id` | X | 대화를 이어가려면 이전 응답의 `session_id`를 그대로 보낸다. 없으면 서버가 새로 만든다 |
| `agent` | X | `GET /agents`의 `name`. 생략하면 `geo-agent` |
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
> | 429 | 사용자당 분당 호출 수 초과 (`geoagent.chat.requests-per-minute`, 기본 10) 또는 하루 질문 수 초과 (`requests-per-day`, 기본 100, 서울 자정 기준. 5일 차) + `Retry-After` 헤더(초) | `{"message": "…"}` |
> | 502 | AI 서버 연결 실패, 또는 JSON이 아닌 AI 서버 오류 | `{"message": "…"}` |
> | 404 / 422 / 503 | AI 서버 오류를 상태·본문 그대로 전달 | `{"detail": …}` |
>
> - `session_id`는 **그 사용자의 저장된 대화만** 이어 쓸 수 있다 (5일 차부터 DB 기준. 4일 차는 로그인 세션 기준). 남의 ID·지운 대화·모르는 값을 보내면 Spring이 새 ID로 바꾸고, 새 ID는 `session` 이벤트로 온다.
> - Spring은 중계하면서 질문(스트림 시작 때)과 답변(`done`)을 저장한다. `error`나 연결 끊김으로 끝나면 답변 대신 실패 행(`status: "error"`)을 남긴다. 스트림을 열기 전 실패(400/404/422/429/502/503)는 저장하지 않는다. 자세한 내용은 6장과 `day5-work-log.md`.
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

- 답이 없는 질문(드물게 저장 사이에 서버가 꺼진 경우)은 다음 메시지가 다시 `user`다. 화면은 "답변이 저장되지 않았어요"로 보여준다.
- 지워도 하루 질문 수는 줄지 않는다(행을 숨김 처리). 이어 쓰기 규칙은 4장 "브라우저에서 읽기"의 Spring 표 아래 참고.
- 실제 화면 코드: `src/main/resources/static/js/agent-chat/history.js`(API·변환), `chat.js`(목록·복원).

