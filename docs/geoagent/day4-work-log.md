# GeoAgent 4일 차 작업 내역

- 날짜: 2026-12-03
- 위치: 브랜치 `jaewon3640/geoagent-day1` (upstream `origin/jaewon3640/geoagent-day1`), Spring 쪽(`src/`)만 변경. `ai-server/` 코드는 바꾸지 않음
- 커밋: `feat`(중계 + 채팅 패널), `test`(중계·JS 테스트), `docs`(이 기록 + 스트리밍 명세 보강). **push 안 함**
- 테스트: `./gradlew test` **65개 실행, 0개 실패, 2개 건너뜀**(DB 있을 때만 도는 테스트) — 3일 차 53개 + 새 12개.
  JS `node --test src/test/js/*.test.cjs` 새 테스트 **15개 모두 통과** (기존 `custom-layer-ranking` 4개 실패는 이번 작업 전부터 있던 것, 아래 참고)
- ai-server `pytest`: **실행 못 함.** 이 PC의 Windows 애플리케이션 제어 정책이 `uuid_utils`(langsmith가 import)의 DLL을 막아 테스트 수집 단계에서 `ImportError`. Python 코드는 바꾸지 않았으므로 3일 차 결과(69개 통과)와 같다고 봄
- 실제 실행 확인: **하지 않음.** Docker·DB·AI 서버를 띄우지 않았고 실제 OpenAI도 부르지 않았다. 화면은 브라우저로 열어 보지 못했다

## 목표

1. **Spring 중계**: 브라우저 → Spring `/api/agent/chat/stream` → AI 서버 `/chat/stream`. 로그인·CSRF·호출 제한을 Spring에서 처리해 OpenAI 비용을 보호한다 (3일 차 권장안).
2. **채팅 패널**: 지도 화면에 기존 패널 방식으로 "AI 분석" 메뉴를 붙이고, SSE를 읽어 단계 → 답변 조각 → 완료를 보여준다. 답변의 `lsoa_codes`·`boroughs`를 지도에 강조하고, 근거(도구·출처)를 보여준다. 모바일 하단 시트에서도 열린다.

```
브라우저 (map.html · AI 분석 패널)
  chat.js ─ stream.js: fetch POST + ReadableStream → SSE 해석
     │  X-CSRF-TOKEN (csrf.js), 세션 쿠키
     ▼
Spring  POST /api/agent/chat/stream  (AgentChatController)
  SecurityConfig: 로그인 필수 · CSRF 검사
  @Valid AgentChatRequest: message 1~2000자, session_id·agent 형식   → 400
  AgentChatRateLimiter: 로그인 세션당 분당 N회                        → 429 + Retry-After
  ownedSessionId(): 이 로그인 세션이 시작한 대화 ID만 이어 쓰기
  AgentChatClient (JDK HttpClient) ──────────────────────────────┐
     │ 연결 실패 → 502                                            │ POST /chat/stream
     │ 200 이외 → 상태·JSON 그대로 (404/422/503)                  ▼
     │ 200 → SSE 바이트를 받는 대로 write + flush        AI 서버 (FastAPI, 3일 차)
     ▼
브라우저: session → tool_start/tool_end → token → done | error
  done.lsoa_codes / boroughs → "agent-chat:highlight" 이벤트 → highlight.js (별도 Data 레이어)
```

## 새로 만든 / 바뀐 파일

| 구분 | 파일 | 내용 |
| --- | --- | --- |
| 새 파일 | `…/domain/agent/chat/AgentChatController.java` | 중계 엔드포인트 |
| 새 파일 | `…/domain/agent/chat/AgentChatClient.java` | AI 서버 호출 (JDK HttpClient), 설정 클래스 등록 |
| 새 파일 | `…/domain/agent/chat/AgentChatRateLimiter.java` | 세션당 분당 호출 제한 |
| 새 파일 | `…/domain/agent/chat/AgentChatProperties.java` | `geoagent.chat.*` 설정 |
| 새 파일 | `…/domain/agent/chat/AgentChatRequest.java` | 요청 본문 + 검증 |
| 새 파일 | `templates/agent-chat/panel.html` | 패널 조각 (`th:fragment="panel"`) |
| 새 파일 | `static/js/agent-chat/stream.js` | SSE 해석기 + `streamChat()` |
| 새 파일 | `static/js/agent-chat/highlight.js` | 지도 강조 (feature 고르기 + Data 레이어) |
| 새 파일 | `static/js/agent-chat/chat.js` | 패널 화면 동작 |
| 새 파일 | `static/css/agent-chat/panel.css` | 패널 스타일 |
| 새 파일 | `src/test/java/…/AgentChatRelayIntegrationTests.java` | 가짜 AI 서버로 실제 HTTP 중계 검증 (7) |
| 새 파일 | `src/test/java/…/domain/agent/chat/AgentChatControllerTests.java`, `AgentChatRateLimiterTests.java` | 단위 테스트 (2 + 3) |
| 새 파일 | `src/test/js/agent-chat-stream.test.cjs`, `agent-chat-view.test.cjs` | JS 단위 테스트 (10 + 5) |
| 바뀜 | `global/config/SecurityConfig.java` | `POST /api/agent/chat/stream`은 로그인 필수 (기존 `/api/agent/**` denyAll보다 앞) |
| 바뀜 | `application.yml` | `geoagent.chat.*` 설정 추가 |
| 바뀜 | `templates/map.html` | 패널·CSS·JS 연결, 강조 레이어 붙이기, AI 분석 메뉴에서 주제도 옅게 |
| 바뀜 | `templates/fragments/navigation.html` | 상단 메뉴 "AI 분석" 버튼 |
| 바뀜 | `static/js/custom-layer/panel.js` | 메뉴 전환 목록에 `agent-chat` 추가 |
| 바뀜 | `static/js/mobile.js`, `static/css/mobile.css` | "지도에서 보기"를 누르면 시트 접기, textarea 16px (iOS 확대 방지) |
| 바뀜 | `src/test/java/…/BrowserSession.java` | `streamJson()`, `postJsonWithoutCsrf()` 도우미 |
| 바뀜 | `src/test/java/…/MapPageIntegrationTests.java` | 새 패널·리소스가 지도 페이지에 있는지 확인 |
| 바뀜 | `docs/geoagent/agent-stream-api.md` | Spring 중계 주소·추가 상태 코드, CORS 문단 정리 |

## 코드 상세 설명

`…/`는 `src/main/java/com/example/AllForLand_SideProj/`, 화면 파일은 `src/main/resources/` 기준이다.

### 1. 설정 — `AgentChatProperties` + `application.yml`

```yaml
geoagent:
  chat:
    ai-server-url: ${GEOAGENT_AI_SERVER_URL:http://localhost:8000}
    connect-timeout: 5s
    response-timeout: 30s        # 응답 "헤더"까지. 스트림 전체 시간이 아님
    requests-per-minute: ${GEOAGENT_CHAT_REQUESTS_PER_MINUTE:10}
```

- `@ConfigurationProperties` 레코드. 값이 없으면 `@DefaultValue`로 위와 같은 기본값을 쓴다. `requests-per-minute`가 1보다 작으면 앱 시작 때 실패.
- `streamUri()`: 주소 끝의 `/` 유무와 관계없이 `<주소>/chat/stream`.
- 등록은 `AgentChatClient`의 `@EnableConfigurationProperties`로 한다 (앱 클래스는 건드리지 않음).

### 2. AI 서버 호출 — `AgentChatClient`

- JDK `HttpClient`(HTTP/1.1, 연결 제한 시간)로 `POST /chat/stream`을 보내고 `BodyHandlers.ofInputStream()`으로 받는다.
  **응답 헤더(상태 코드)를 먼저 받고, 본문은 나중에 조금씩 읽을 수 있어서** "스트림 시작 전 오류"와 "SSE 본문"을 나눠 중계하기 쉽다. 새 의존성 없음.
- 본문은 `{message, session_id, agent?}` (명세와 같은 이름). `agent`가 없으면 넣지 않아 AI 서버 기본값(`geo-agent`)을 쓴다.
- 연결 실패·헤더 시간 초과는 `IOException`으로 던진다.

### 3. 중계 컨트롤러 — `AgentChatController`

`POST /api/agent/chat/stream` (JSON 본문). 처리 순서:

1. **로그인·CSRF**: `SecurityConfig`에서 `.requestMatchers(HttpMethod.POST, "/api/agent/chat/stream").authenticated()`. 기존 `/api/agent/**` denyAll보다 **앞에** 둬야 한다. 비로그인 401, CSRF 없으면 403 (기존 규칙 그대로).
2. **입력 검증** (`@Valid AgentChatRequest`): `message` 공백 불가·2000자 이하, `session_id` 100자 이하 `[A-Za-z0-9_-]`, `agent` 소문자·숫자·하이픈. 틀리면 기존 `GlobalExceptionHandler`가 400 `{"message": …}`. **검증에 실패한 요청은 호출 수에 세지 않고 AI 서버로도 가지 않는다.**
3. **호출 제한** (`AgentChatRateLimiter.tryAcquire(세션 ID)`): 넘으면 429 + `Retry-After: <초>` + `{"message": "질문이 너무 많아요. N초 뒤에 다시 시도해 주세요."}`.
4. **대화 ID 소유 확인** (`ownedSessionId`): HTTP 세션 속성에 "이 로그인 세션이 시작한 AI 대화 ID" 목록을 둔다.
   - 보낸 `session_id`가 목록에 있으면 그대로 이어 쓴다.
   - 없거나 모르는 값이면 **새 UUID를 만들어** AI 서버에 보낸다. 새 ID는 AI 서버의 `session` 이벤트로 화면에 돌아간다.
   - 이유: AI 서버는 `session_id`만으로 대화 기억을 찾으므로, 그대로 통과시키면 남의 ID를 알아낸 사용자가 남의 대화를 이어 읽을 수 있다. 오류로 막지 않고 새 대화로 바꾸는 이유는 AI 서버만 재시작된 경우에도 화면이 그냥 계속 쓸 수 있게 하기 위해서다.
   - 세션당 최대 50개, 넘으면 가장 오래된 것부터 잊는다. 동시 요청을 위해 `WebUtils.getSessionMutex()`로 잠근다.
5. **AI 서버 호출**: 연결 실패 → 502 `{"message": "AI 분석 서버에 연결하지 못했습니다…"}`.
6. **스트림 시작 전 오류**: 상태가 200이 아니면 본문(최대 64KB)이 JSON이면 상태·본문을 **그대로** 전달(404 없는 에이전트, 422, 503 키 없음 → `{"detail": …}`), JSON이 아니면 502(또는 그 4xx) + Spring 문구.
7. **SSE 중계**: `text/event-stream`, `Cache-Control: no-cache`, `X-Accel-Buffering: no`. 응답을 먼저 `flushBuffer()`하고, AI 서버에서 읽은 바이트를 **바꾸지 않고** 쓰고 매번 `flush()`한다.
   - 도중에 AI 서버 연결이 끊기면(IOException) 브라우저에 `event: error` 한 건을 덧붙여 "끝"을 알린다. 브라우저가 먼저 떠났으면 조용히 끝낸다 (AI 서버 쪽 스트림은 try-with-resources로 닫힘).

**왜 동기 복사인가**: `StreamingResponseBody`(비동기)로 하면 서블릿 비동기 제한 시간(Tomcat 기본 30초)에 걸려, 도구를 여러 번 부르는 긴 답변이 중간에 끊길 수 있다. 전역 `spring.mvc.async.request-timeout`을 늘리는 대신 요청 스레드에서 끝까지 복사하는 쪽을 골랐다. 대가로 질문 하나가 끝날 때까지 Tomcat 스레드 하나를 쓴다 (호출 제한이 있어 지금 규모에선 문제없음).

**압축**: `server.compression.mime-types`에 `text/event-stream`이 없어 gzip 버퍼링이 걸리지 않는다. 나중에 이 목록에 추가하면 스트림이 모여서 나가므로 주의.

**프로필**: DB가 필요 없어 `map-only`에서도 켜져 있다 (테스트도 `map-only`로 돈다). 단, `map-only`에는 `/api/agent/**` 공간 API가 없으므로 실제 에이전트 도구는 실패한다.

### 4. 호출 제한 — `AgentChatRateLimiter`

- 키(로그인 세션 ID)마다 최근 요청 시각을 `ArrayDeque`에 두는 **슬라이딩 윈도**(1분). 1분이 지난 시각은 앞에서부터 버린다.
- 한도를 넘은 요청은 세지 않는다 (계속 눌러도 대기 시간이 늘지 않음). 대기 초는 올림, 최소 1초.
- 키가 1만 개를 넘으면 빈 항목을 한 번 청소한다. `synchronized`로 단순하게 보호.
- 한계: 메모리에만 있으므로 서버를 다시 켜면 초기화되고, 서버를 여러 대 띄우면 서버마다 따로 센다. 로그인 시 세션 ID가 바뀌므로(세션 고정 방지) 로그아웃·재로그인하면 새로 센다 → 5일 차 이후 사용자 ID 기준·일일 한도 검토.

### 5. 패널 화면 — `templates/agent-chat/panel.html` + `css/agent-chat/panel.css`

- 기존 패널과 같은 `aside.map-panel` 조각. `map.html`에서 `th:replace="~{agent-chat/panel :: panel}"`로 넣는다.
- 상단 메뉴(`navigation.html`)에 `data-menu="agent-chat"` "AI 분석" 버튼, `custom-layer/panel.js`의 메뉴 목록에 패널 추가 → `/map?menu=agent-chat`으로도 바로 열린다.
- 구성: 설명, 비로그인 안내(로그인 링크), 예시 질문 3개, 대화 기록, 입력창(Enter 보내기 / Shift+Enter 줄바꿈 / 한글 조합 중 Enter 무시), 새 대화·강조 지우기·멈추기·보내기 버튼, 데이터 출처 안내.
- 로그인 여부는 `data-logged-in`(`CurrentUserAdvice`의 `loginId`)으로 판단해 비로그인이면 입력을 막는다 (서버도 401로 막음).
- **모바일**: `mobile.js`가 모든 `aside.map-panel`에 손잡이를 붙이므로 자동으로 하단 시트가 된다. "지도에서 보기"를 누르면 시트가 접혀 강조된 지도가 보인다. textarea도 16px(iOS 확대 방지).
- 데스크톱 너비는 380px (`aside.agent-chat-panel`로 `.map-panel` 340px보다 우선), 모바일은 `mobile.css`가 100%로 덮는다.

### 6. SSE 해석 — `js/agent-chat/stream.js`

`window.AgentChatStream = { createSseParser, streamChat, httpErrorMessage }` (Node 테스트에서는 `module.exports`).

- `createSseParser(onEvent)`: 조각난 텍스트를 받아 이벤트 단위로 `{event, data}`를 넘긴다. 명세 예시의 단순 `indexOf("\n\n")` 대신 SSE 규칙을 따랐다.
  - 줄바꿈 `\n`, `\r\n`, `\r` 모두 허용. 조각 끝이 `\r`이면 다음 조각의 `\n`을 기다린다.
  - `data:` 여러 줄은 `\n`으로 잇고, `:` 주석 줄(keep-alive)은 무시, `event`가 없으면 `message`.
  - data는 JSON이면 객체, 아니면 문자열. 끝에 빈 줄 없이 남은 이벤트는 버린다(완성되지 않은 이벤트).
- `streamChat({url, body, headers, signal, fetchImpl}, handlers)`:
  - `fetch` POST(`credentials: same-origin`) → `response.ok`가 아니면 `httpErrorMessage()`로 문구를 만들어 `error` 한 번 (401 로그인, 403 새로고침, Spring `{message}`, AI 서버 `{detail}` 문자열, 422 배열 detail은 "질문 형식을 확인해 주세요").
  - 본문은 `getReader()` + `TextDecoder(stream: true)` (한글이 바이트 중간에서 잘려도 안전).
  - **반드시 `done` 또는 `error` 한 번으로 끝난다**: 종료 이벤트 뒤 이벤트는 무시하고 읽기를 멈추며, 둘 다 없이 끊기면 "연결이 끊겼어요" `error`를 만든다. 네트워크 실패·멈추기(AbortController)도 `error`.

### 7. 패널 동작 — `js/agent-chat/chat.js`

| 이벤트 | 화면 |
| --- | --- |
| `session` | `session_id`를 `sessionStorage`(`geoagent.sessionId`)에 저장 → 새로고침해도 대화가 이어짐 |
| `tool_start` | 단계 목록에 `label` + 스피너 줄 추가(`id`로 찾음). 이미 받은 토큰은 지움 (명세: 도구 전에 쓴 문장 제거) |
| `tool_end` | 같은 줄을 ✓/⚠ + `summary`로 바꿈 |
| `token` | 답변 말풍선에 이어 붙임 |
| `done` | 답변을 `answer`로 확정(`**굵게**`만 살리고 나머지는 글자 그대로 — `innerHTML`을 쓰지 않음), 지도 강조, "지도에 동네 n곳 · 자치구 m곳 강조 [지도에서 보기]", 근거 펼침 목록 |
| `error` | 말풍선을 오류 문구로, 돌던 단계는 ⚠ |

- **근거** (`buildEvidence`): 스트림의 `tool_start`/`tool_end` 짝을 우선 쓰고, 없으면 `done.tool_calls`. 도구마다 한국어 이름, 결과 요약, 인자(`sort=crimeRate · limit=3`), **출처**(LSOA 지표 도구: data.police.uk 2024 · ONS 2024 · OS Open Greenspace · Kaggle Airbnb / 숙소 검색: Kaggle London Airbnb)를 보여준다. 모르는 도구는 이름 그대로 + "공간 데이터 API".
- 새 대화: `session_id`를 지우고 기록·강조를 비운다. 질문 중에는 입력·예시 버튼을 막고 "멈추기"를 보여준다.
- 에이전트 선택 UI는 없다 (지금 `geo-agent` 하나, 명세 권장대로 숨김). `agent`를 보내지 않아 기본 에이전트를 쓴다.

### 8. 지도 강조 — `js/agent-chat/highlight.js` + `map.html`

- `pickFeatures(features, lsoaCodes, boroughs)` (순수 함수): `properties.code`가 `lsoa_codes`에 있는 LSOA(대소문자 무시)와, `properties.borough`가 `boroughs`에 있는 나머지 LSOA를 고른다. 지도에 없는 코드는 `missingCodes`로 돌려준다.
- `attach(map, geojson)`: 주제도(`map.data`)와 **별도의 `google.maps.Data` 레이어**를 만들어 고른 구역만 다시 그린다.
  - LSOA: 보라색(#5b3cc4) 진하게 + 테두리, 자치구: 같은 색 옅게. 주제도 색(초록~빨강·파랑 계열)과 겹치지 않는 색을 골랐다.
  - 별도 레이어인 이유: `map.data`에 `overrideStyle`을 쓰면 숙소 메뉴의 자치구 마우스오버(`revertStyle`)·주제 변경(`setStyle`)과 서로 덮어쓴다.
  - 강조한 LSOA(없으면 자치구)에 맞춰 `fitBounds`.
- `map.html`: 주제도 GeoJSON을 읽은 뒤 `AgentChatHighlight.attach(map, geojson)`. `chat.js`는 `agent-chat:highlight` 이벤트만 보내고, 주제도를 읽기 전에 온 요청은 기억했다가 읽은 뒤 그린다. 강조 레이어는 **AI 분석 메뉴에서만 보이고**, 이 메뉴에서는 주제도를 0.3으로 옅게 해 강조가 잘 보이게 했다 (맛집 메뉴와 같은 방식).

## 테스트

### Spring (`./gradlew test`: 65개, 실패 0, 건너뜀 2)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `AgentChatRelayIntegrationTests` (새) | 7 | `map-only` + 실제 포트 + **가짜 AI 서버(JDK `HttpServer`)**. 비로그인 401·CSRF 없음 403·GET 거부, 거부된 요청은 AI 서버로 안 감 / SSE 본문을 한 글자도 바꾸지 않고 중계, 질문 앞뒤 공백 정리, `agent` 전달, 새 UUID 대화 ID / 자기 대화 ID는 이어 쓰고 다른 로그인 세션의 ID는 새 ID로 바뀜 / **AI 서버가 다음 이벤트를 멈춘 동안 첫 이벤트가 먼저 도착**(버퍼링 안 함) / 404·503은 상태·`detail` 그대로, HTML 500은 502 / 빈 질문·2001자·잘못된 `session_id`·`agent`는 400이고 AI 서버로 안 감 / 분당 한도(테스트 4회) 넘으면 429 + `Retry-After`, 다른 세션은 영향 없음 |
| `AgentChatControllerTests` (새) | 2 | AI 서버가 꺼져 있으면 502 JSON / 대화 ID 소유 목록 재사용·위조 거부·50개 상한 |
| `AgentChatRateLimiterTests` (새) | 3 | 분당 한도와 대기 초, 거부된 요청은 창을 늘리지 않음·정확히 1분 뒤 허용, 설정 검증·주소 조립 |
| `MapPageIntegrationTests` (바뀜) | 3 | 지도 페이지에 AI 분석 메뉴·패널·폼·강조 연결 코드가 있고 새 JS·CSS 4개가 200 |

### JS (`node --test src/test/js/*.test.cjs`)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `agent-chat-stream.test.cjs` (새) | 10 | 명세 예시 스트림 해석, 1~7바이트 단위로 쪼개도 같은 결과, CRLF·CR(조각 경계의 CRLF 포함), 여러 줄 data·주석·기본 이벤트 이름, 끝나지 않은 이벤트 버림 / `streamChat`: POST·CSRF 헤더·본문, 한글 바이트 분할, 종료 이벤트 없이 끊기면 error, 종료 뒤 이벤트 무시, HTTP 401/403/429/503/422/500 문구, 네트워크 실패·취소 |
| `agent-chat-view.test.cjs` (새) | 5 | `pickFeatures`(코드 대소문자, 자치구 중복 제외, 없는 코드), `buildEvidence`(요약·인자·출처, `tool_calls` 대체, 모르는 도구) |

- 모든 JS 테스트 실행 결과: 33개 중 29개 통과. **실패 4개는 `custom-layer-ranking.test.cjs`로 이번 작업 전부터 있던 것**(테스트 컨텍스트에 `csrfHeaders`가 없어 `ranking.js`가 `csrfHeaders is not defined`로 실패). 이번에 건드린 파일과 무관해서 고치지 않았다.

### ai-server (`pytest`)

- 실행 못 함: 새 가상환경에 `pip install -e ".[dev]"`까지는 됐지만, `langsmith` → `uuid_utils`의 DLL을 Windows 애플리케이션 제어 정책이 막아 테스트 수집(import) 단계에서 `ImportError`로 멈췄다. 이번에 Python 코드는 바꾸지 않았다. 다른 PC에서 `cd ai-server && pytest`로 다시 확인 필요.

## 남은 점 / 5일 차에 알아야 할 것

- **실제 실행 확인 안 함**: DB(Docker) → Spring → `uvicorn geoagent.api:app --port 8000`을 띄우고 로그인 후 "AI 분석" 메뉴에서 질문해 봐야 한다. 확인할 것: 단계가 하나씩 나타나는지(프록시 버퍼링 없음), 토큰이 조각으로 오는지, 강조 색·`fitBounds`가 보기 좋은지, 모바일 시트 높이(58vh)에서 입력창이 가려지지 않는지.
- **배포 설정**: 운영 VM에는 AI 서버가 아직 없다. 올릴 때 Spring 컨테이너에 `GEOAGENT_AI_SERVER_URL`(예: `http://ai-server:8000`)을 주고, AI 서버는 외부 포트를 열지 않는다 (Spring만 부르면 됨). VM 메모리(1GB)도 검토 필요. nginx 등을 앞에 두면 `X-Accel-Buffering: no`가 이미 붙어 있다.
- **스트림 전체 시간 제한 없음**: `response-timeout`은 헤더까지만이다. AI 서버가 헤더를 보낸 뒤 멈추면 Spring 요청 스레드가 같이 기다린다 (AI 서버의 LLM 제한 시간 60초·도구 한도에 기대고 있음). 필요하면 전체 시간 감시를 넣는다.
- **호출 제한은 메모리·로그인 세션 기준**: 재로그인하면 새로 세고, 서버 여러 대면 따로 센다. 사용자 ID 기준·하루 한도는 5일 차 DB 저장과 함께 검토.
- **대화 기록**: 화면 기록은 새로고침하면 사라지고 `session_id`만 `sessionStorage`에 남는다(AI 서버 메모리에는 대화가 남음). AI 서버를 다시 켜면 대화도 사라진다 → **5일 차 DB 저장** 때 "대화 목록 불러오기" API(Spring 중계 포함)와 화면 복원을 같이 만든다. 소유 확인(4번)은 지금 HTTP 세션 속성이므로, DB로 옮길 때 사용자 ID ↔ 대화 ID 표로 바꾼다.
- **AI 서버 직접 접근**: AI 서버 8000 포트 자체에는 인증이 없다. 로컬·VM 내부에서만 열고, 필요하면 Spring → AI 서버 내부 토큰을 추가한다 (1일 차의 `X-Agent-Token` TODO와 같은 방식).
- **답변 마크다운**: `**굵게**`만 처리한다. 목록·표가 많이 나오면 안전한 마크다운 렌더러(허용 태그 제한) 도입 검토.
- **기존 JS 테스트 4개 실패**(`custom-layer-ranking`): 이번 작업과 무관, 오너 판단 필요.
- **OpenAI 키**: 채팅에 노출된 키는 교체 권장 (2일 차 기록 참고).
