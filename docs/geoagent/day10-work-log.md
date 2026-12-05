# GeoAgent 10일 차 작업 내역 (남은 사용량 표시 · 답변 PDF로 받기)

- 날짜: 2026-12-05
- 위치: `C:/Users/MSI/orca/workspaces/All4Land_4/glaucus` (브랜치 `jaewon3640/geoagent-day1`, 9일 차 `4107398`에서 시작)
- 요청(오너): ① AI 분석 패널에 남은 사용량(오늘 남은 질문, 한도에 걸리면 언제 다시 되는지, 답변별·오늘 토큰과 대략 비용, 잔액 또는 예산) ② 답변(또는 대화)을 지도 포함 PDF로 받기
- 커밋 (**push 안 함**):
  - `feat` 답변별 토큰 사용량 기록과 남은 사용량 표시 (done.usage, agent_messages.usage, /api/agent/usage, 패널 띠)
  - `feat` 답변 PDF로 받기 (인쇄용 보고서 페이지, 강조 지역 SVG 지도)
  - 이 기록(`docs`)
- 테스트 (모두 통과):
  - ai-server `pytest` **169개**(164 → +5, `tests/test_usage.py`). `python:3.14-slim` 컨테이너에서 실행
  - JS `node --test src/test/js/*.test.cjs` **90개**(75 → +15, `agent-chat-usage.test.cjs`)
  - Spring `./gradlew test` **170개 실행, 실패 0, 건너뜀 3**(163 → +7). 건너뛴 3개는 DB 환경변수가 있을 때만 도는 테스트이고, 그중 대화 저장소 테스트(`AgentConversationPostgresTests`)는 로컬 DB로 따로 돌려 통과했다(자체 임시 스키마를 만들고 지움, 기존 표는 건드리지 않음)
- 실행 환경: 9일 차와 같음. 키 값은 읽거나 출력하지 않았다(.env는 변수 이름만 확인).
- OpenAI 질문: **1번**(화면 확인용 한 분야 질문, 빠른 경로). 잔액 확인은 LLM 호출 없이 HTTP 상태만 봤다(3장).

## 0. 기존 "보고서" 기능 확인

요청에 적힌 `src/test/js/agent-chat-report.test.cjs`(와 `AgentChatReportTests.java`)는 **테스트 보고서**(`docs/testing/test-report.md`)용
XSS 퍼징·성능 측정 테스트였고, PDF·인쇄 기능은 저장소에 없었다. 그래서 새로 만들되, 그 테스트가 지키는 안전한 부품을 그대로 썼다:
답변 그리기는 `markdown.js`의 `render`(허용 태그만, innerHTML 없음), 강조 고르기는 `highlight.js`의 `pickFeatures`, 근거 목록은 `chat.js`의 `buildEvidence`.

## 1. 토큰 사용량 기록 (AI 서버 → Spring DB)

- **AI 서버** `geoagent/usage.py`: `UsageCollector`(langchain 콜백)를 그래프 실행 config의 `callbacks`에 넣는다. 노드 안 `llm.ainvoke`와
  전문 에이전트 하위 그래프 호출까지 콜백이 이어져, `on_llm_end`마다 `usage_metadata`(입력·출력·추론·캐시 입력)를 더한다.
  스트리밍은 9일 차에 켠 `stream_usage=True` 덕분에 마지막 조각에 usage가 온다.
- `done`(와 `POST /chat` 응답)에 `usage`가 붙는다: `{model, input_tokens, output_tokens, reasoning_tokens, cached_input_tokens, total_tokens, llm_calls}`.
  usage를 하나도 못 받으면(가짜 LLM 등) 키 자체가 없어 예전 응답과 같다.
- 테스트: 단일 에이전트 2번 호출 합계, **오케스트레이터 2번 + 전문 에이전트 2번 = 4번**(하위 그래프 포함 확인), 스트리밍 모델(마지막 조각에만 usage), usage 없음 → 키 없음.
- **Spring** `AgentChatTurn`이 `done.usage`(객체일 때만)를 답변 행에 함께 저장한다.
- **DB**: `agent_messages.usage JSONB`(NULL 허용) 새 열. `db/agent-conversations.sql` 끝에
  `ALTER TABLE agent_messages ADD COLUMN IF NOT EXISTS usage JSONB;` — 앱 시작 때 실행되므로 **로컬 DB에는 이미 추가됐다**(확인: `usage|jsonb`).
  VM DB도 새 코드로 Spring을 띄우면 같은 스크립트가 열을 추가한다. 기존 열은 바꾸지 않았다(10-24 장애 같은 타입 변경 없음).
  **ERD Cloud에 `agent_messages.usage (jsonb, null)`을 추가해 주세요**(저는 ERD Cloud에 접근할 수 없음).
- 오늘 토큰 합계: 저장소에 `tokensSince(loginId, since)`(JDBC는 `usage->>'input_tokens'` 등을 숫자일 때만 합산, 메모리 저장소도 같은 규칙). 대화를 지워도(숨김) 줄지 않는다.

## 2. 남은 사용량 표시

### Spring `GET /api/agent/usage` (로그인 필수, `Cache-Control: no-store`)

질문을 세지 않고 지금 상태만 준다. 명세: `agent-stream-api.md` 7장.

- `questions`: 하루 한도 기준 used/limit/remaining, `resets_at`(다음 자정, Asia/Seoul), 다 썼으면 `retry_after_seconds`
  (`AgentChatDailyLimit.status`, 질문을 막는 계산과 같은 값인지 테스트로 확인)
- `per_minute`: 분당 한도 remaining과 다 썼으면 창이 풀리는 초(`AgentChatRateLimiter.status`, 보기만 해서는 줄지 않음)
- `tokens_today`: 오늘 토큰 합계와 대략 비용(`cost_usd`)
- `daily_token_budget`: `GEOAGENT_DAILY_TOKEN_BUDGET`(선택). 없거나 0이면 `null`
- `pricing`: `geoagent.usage.*` 단가

### 단가 설정 (`application.yml` → `AgentUsageProperties`)

| 설정 | 환경변수 | 기본값 |
|---|---|---|
| `geoagent.usage.model` | - | `gpt-5-mini` |
| `input-price-per-1m` | `GEOAGENT_INPUT_PRICE_PER_1M` | `0.25` (달러/100만 토큰) |
| `cached-input-price-per-1m` | `GEOAGENT_CACHED_INPUT_PRICE_PER_1M` | `0.025` |
| `output-price-per-1m` | `GEOAGENT_OUTPUT_PRICE_PER_1M` | `2.00` (추론 토큰 포함) |
| `daily-token-budget` | `GEOAGENT_DAILY_TOKEN_BUDGET` | `0` = 막대 숨김 |

비용 = (입력 − 캐시 입력) × 입력 단가 + 캐시 입력 × 캐시 단가 + 출력 × 출력 단가. **추정치**이며 실제 청구액은 OpenAI 대시보드 기준이다.
기본값은 제가 아는 gpt-5-mini 공개 단가이고, 바뀌면 설정만 고치면 된다. 예산은 **표시만** 한다(질문을 막는 것은 기존 하루·분당 질문 한도).

### 화면 (`js/agent-chat/usage.js`, `chat.js`, `panel.html`, `panel.css`)

- 패널 위 띠: **"오늘 남은 질문 92/100"**, "오늘 쓴 토큰 5,986 · 약 $0.0017", 예산을 정했으면 막대("오늘 예산 5,986 / 200,000 토큰 (3%)", `role=meter`, 넘으면 빨강·100%에서 멈춤).
- 한도에 걸리면 띠가 붉어지고 언제 다시 되는지 쓴다: "오늘 질문을 다 썼어요 · 내일 00:00에 다시 쓸 수 있어요" / "1분에 10번까지예요 · 23초 뒤 다시 보낼 수 있어요".
- 답변 아래 작은 줄: **"토큰 입력 5,386 · 출력 600 · 약 $0.0017"**(복원한 답변도). 9일 차 이전 답변·오류는 줄이 없다.
- 띠는 패널을 열 때, 답변이 끝날 때, 429 등 실패 뒤에 다시 받는다. 사용량 API가 실패해도 질문은 그대로 되고 띠만 숨는다(단가를 모르면 답변 줄은 토큰만).
- 실측(화면): 한 분야 질문 1개 = LLM 2번, 입력 5,386(그중 캐시 3,840)·출력 600(추론 256) → **약 $0.0017**. 프롬프트 캐시 덕분에 캐시 없이 계산한 값($0.0025)보다 싸다.
- 한도 확인(실제 서버, OpenAI 호출 없음): Spring을 잠시 `GEOAGENT_CHAT_REQUESTS_PER_DAY=8`(오늘 이미 8번 질문)로 띄워 띠 안내와,
  그래도 보냈을 때 `429` → "오늘 질문 한도(8회)를 다 썼어요…" 안내를 확인했다(스크린샷 08). 확인 뒤 원래 한도(100)로 다시 띄웠다.

## 3. OpenAI 계정 잔액 — 프로젝트 API 키로는 조회할 수 없음

컨테이너 안에서 .env의 `OPENAI_API_KEY`로 상태 코드만 확인했다(키·본문 출력 없음, LLM 호출 없음):

| 엔드포인트 | 결과 |
|---|---|
| `GET /v1/organization/costs` (Costs API) | **403** |
| `GET /v1/organization/usage/completions` (Usage API) | **403** |
| `GET /dashboard/billing/credit_grants` (예전 대시보드 잔액) | **403** |
| `GET /v1/dashboard/billing/subscription` | **403** |
| `GET /v1/models` (대조: 키 자체는 유효) | 200 |

- Costs/Usage API는 **조직 Admin 키**(`sk-admin-…`)가 있어야 하고, 잔액(크레딧) 조회는 공개 API가 없다(대시보드 세션 전용).
- 그래서 잔액 대신 요청대로 `GEOAGENT_DAILY_TOKEN_BUDGET`(선택) "오늘 예산 대비 사용량" 막대를 만들었다. 로컬 서버는 지금 `200000`으로 띄워 두었다(환경변수, 파일에 쓰지 않음).
- 나중에 Admin 키를 쓰기로 하면 Spring에서 Costs API를 하루 한 번 불러 "이번 달 조직 비용"을 보여줄 수 있다(키를 AI 서버·브라우저에 두지 말 것).

## 4. 답변 PDF로 받기

### 방식: 인쇄용 페이지 + 브라우저 "PDF로 저장"

- 패널의 답변마다 **"PDF로 받기"** 버튼(모바일은 36px 높이). 누르면 새 창으로 `/agent-chat/report?id=<대화 ID>&turn=<번호>`가 열린다.
  - 번호는 저장된 대화에서 그 답변을 찾아 정한다(복원한 답변은 이미 앎, 방금 받은 답변은 내용이 같은 묶음). 팝업 차단을 피하려고 창은 클릭 즉시 열고 주소는 찾은 뒤 넣는다.
- 보고서 페이지(`templates/agent-chat/report.html`, `js/agent-chat/report.js`, `css/agent-chat/report.css`):
  제목(첫 질문) · 보고서 생성 시각 · 질문(+시각) · 답변(마크다운 **표 포함**, +답변 시각·토큰·대략 비용) · **강조 지역 지도** · 근거(도구·인자·출처) · 데이터 출처·비용 추정 안내.
  "대화 전체 (N개 답변)" 링크로 `turn=all`(답변마다 새 쪽)도 된다. "PDF로 저장" 버튼 = `window.print()`, 인쇄 CSS는 A4·여백 12mm·도구줄 숨김·표 줄/지도/근거가 쪽에서 잘리지 않게.
- **한글**: 시스템 한글 글꼴(`Noto Sans KR` → `Malgun Gothic` → `Apple SD Gothic Neo`)을 쓰고, 브라우저가 PDF에 글꼴을 넣는다.
  예시 PDF에 `MalgunGothic`, `MalgunGothicBold`가 내장된 것을 PyMuPDF로 확인했다. jsPDF는 한글 글꼴 파일(수 MB)을 따로 넣어야 해서 쓰지 않았다.
- 권한: 페이지는 빈 틀이고 내용은 로그인 사용자의 대화 API로 채운다. 로그인 안 했으면 `/login`으로 보내고, 남의 대화 ID는 대화 API의 소유 확인에 걸려 "찾을 수 없어요"만 보인다.

### 지도 이미지: GeoJSON을 SVG로 직접 그림 (Google Static Maps 안 씀)

- Google 지도 타일은 교차 출처라 캔버스로 캡처할 수 없다. Static Maps는 키에 해당 API를 따로 켜야 한다. 그래서 이미 공개된 `/data/london-lsoa-themes.json`(ONS LSOA 2021 경계)으로 **SVG를 직접** 그린다 → Google 키·추가 API 필요 없음.
- 강조한 LSOA(없으면 강조한 자치구) 범위 + 여백으로 확대, 범위 안 다른 LSOA는 옅은 회색, 강조 자치구는 옅은 보라, 강조 동네는 진한 보라(패널 지도와 같은 `#5b3cc4`). 종류별로 경로 하나에 모아 그려 PDF가 가볍다(예시 126KB).
- 투영은 cos(위도)로 경도를 줄인 등장방형(런던 범위에서 왜곡 작음). 배경 지도(도로·지명)는 없다 — 캡션에 동네 이름·코드를 적었다.

### 예시

- PDF: `C:\Users\MSI\AppData\Local\Temp\claude\94d65b36339fd11c\44960ddc-da84-438b-8c86-95be67a2adae\scratchpad\day10-screens\geoagent-report-example.pdf` (2쪽, A4, Playwright `page.pdf()`로 저장 — 브라우저 "PDF로 저장"과 같은 엔진)
- 질문 "Camden에서 치안 좋은 동네 3곳을 표로 비교해줘": 표 1개, 지도(Camden 자치구 + 동네 3곳), 근거 1개(치안 에이전트 `search_lsoas`)

## 5. 스크린샷 (스크래치, 커밋 안 함)

`C:\Users\MSI\AppData\Local\Temp\claude\94d65b36339fd11c\44960ddc-da84-438b-8c86-95be67a2adae\scratchpad\day10-screens\`

| 파일 | 내용 |
|---|---|
| `01-usage-panel-desktop.png` | 데스크톱 패널: 답변 아래 토큰·비용 줄과 "PDF로 받기" |
| `02-usage-desktop.png` | 데스크톱 전체 |
| `03-report-page.png` | 보고서 페이지(화면) |
| `04-report-print-view.png` | 보고서 인쇄 모양 |
| `05-usage-mobile.png` | 모바일 시트: "오늘 남은 질문 92/100", 오늘 토큰·비용, 예산 막대 |
| `06-answer-footer-mobile.png` | 모바일 답변 아래 토큰 줄·PDF 버튼 |
| `07-mobile-report-page.png`, `07-mobile-report-top.png` | 모바일에서 연 보고서 |
| `08-limit-reached-panel.png` | 하루 한도에 걸린 띠("내일 00:00에 다시")와 429 안내 |
| `09-pdf-page1.png`, `09-pdf-page2.png` | **예시 PDF를 PNG로 그린 것**(PyMuPDF) |

브라우저 확인 중 페이지 오류·400 이상 응답 없음(의도한 429 제외).

## 6. 남은 점 / 다음에 알아야 할 것

- 비용은 설정 단가로 계산한 추정치다. OpenAI가 단가를 바꾸면 `GEOAGENT_*_PRICE_PER_1M`을 고쳐야 한다. 실제 잔액·청구액은 Admin 키 없이는 볼 수 없다.
- 토큰 기록은 10일 차 이후 답변부터다. 오늘 합계에는 그 전 답변 토큰이 빠진다(오늘 질문 수 92/100과 토큰 합계가 맞지 않는 이유).
- 실패한 답변(오류·멈추기·시간 초과)은 `done`이 없어 토큰이 저장되지 않는다. 그만큼 실제 사용량보다 적게 보인다.
- 예산은 표시만 하고 막지 않는다. 막아야 하면 `AgentChatController`에서 `tokensSince`와 예산을 비교해 429를 내면 된다.
- 분당 한도 상태는 서버 메모리라 서버가 여러 대면 서버마다 다르다(5일 차부터 같은 한계).
- PDF 지도에는 배경 지도(도로·지명)가 없다. 필요하면 Google Static Maps(키에 Static Maps API 활성화 필요)나 OSM 타일을 붙일 수 있다.
- 모바일 Safari는 새 창에서 공유 → 인쇄로 PDF를 만든다(페이지 위 안내 문구). 실제 iPhone에서는 확인하지 못했고 Chrome 모바일 에뮬레이션으로만 확인했다.
- ERD Cloud: `agent_messages.usage` 열 추가 반영 필요.
