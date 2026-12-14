# GeoAgent 8일 차 작업 내역 (마지막 일차: 서버 확인)

- 날짜: 2026-12-05
- 위치: `C:/Users/MSI/orca/workspaces/All4Land_4/glaucus` (브랜치 `jaewon3640/geoagent-day1`, `origin` `7d3b62b`에서 시작)
- 범위: 7일 차 "마지막 일차 서버 확인 체크리스트"의 **A(로컬) 1~10, B(Docker 이미지) 11~13**. C(운영 VM 14~20)는 오너가 클라우드 위치를 정한 뒤 따로 한다
- 커밋: `0aad9cb fix`(모바일 상단 메뉴), 이 기록(`docs`). **push 안 함**
- 테스트 (서버를 띄운 상태에서 마지막에 전체 한 번):
  - Spring `./gradlew test`: **163개 실행, 0개 실패, 3개 건너뜀**(DB 있을 때만 도는 테스트). 실제 DB로 따로 돌린 `AgentConversationPostgresTests`, `AgentPostgresQueryTests`는 통과(아래 3번)
  - ai-server `pytest`: **150개 모두 통과** (이 PC에서는 Windows 앱 제어가 `uuid_utils` DLL을 막으므로 `python:3.14-slim` 컨테이너 안에서 실행)
  - JS `node --test src/test/js/*.test.cjs`: **68개 모두 통과**
- **1차(오전): OpenAI 키·Google Maps 키 없음**: `Desktop/All4Land_4/.env`(유일한 프로젝트 `.env`)에는 `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `DB_PORT`만 있었다(변수 이름만 확인, 값은 읽지 않음). 그래서 실제 LLM 호출이 필요한 5·6(답변 스트리밍)·9번은 못 했다. OpenAI 호출은 0번
  - Maps 키가 없어도 Google 지도는 "개발 전용(For development purposes only)" 모드로 그려져서, 지도 강조는 화면에서 확인할 수 있었다
- **2차(오후): 오너가 `.env`에 `GOOGLE_MAPS_API_KEY`, `OPENAI_API_KEY`를 넣음**(이번에도 이름만 확인, 값은 읽거나 출력하지 않음) → 5·6·9를 다시 했다. 결과는 아래 "2차: 키 넣은 뒤 5·6·9" 절
  - AI 서버는 `docker run --env-file Desktop/All4Land_4/.env -e GEOAGENT_INTERNAL_TOKEN=… -e SPATIAL_API_BASE_URL=http://host.docker.internal:8080 -p 127.0.0.1:8000:8000 geoagent-ai`, Spring은 같은 토큰을 환경변수로만 넣은 `bootRun`
  - 실제 OpenAI 질문은 **6번**(스모크 1, 시간 측정 3, 화면 질문 2 — 두 번째가 SOUL 표 지침 확인). 화면 확인은 될 수 있으면 저장된 대화 복원으로 해서 호출을 아꼈다
  - 2차 커밋: `6f5a5ca`(제한 300초), `dec935e`(위임 줄 미리보기), `8be86d9`(표 넘침), `3941280`(SOUL 표 지침), 이 기록. **push 안 함**
  - 2차 테스트: JS **69개 모두 통과**, Spring `./gradlew test --tests '*AgentChat*'` 통과

## 목표

1. 실제 DB(PostGIS 컨테이너 `all4land_4-db-1`) + Spring `bootRun` + AI 서버 Docker 이미지로 1~7일 차 기능이 함께 도는지 확인한다.
2. 배포 이미지·compose 설정을 로컬에서 확인한다.
3. 오케스트레이터 실제 응답 시간으로 스트림 제한 120초를 판단한다 (→ 키 없음으로 못 함).

```
브라우저(Chrome headless, Playwright) ──▶ Spring bootRun :8080 ──JDBC──▶ all4land_4-db-1 (PostGIS, 127.0.0.1:5433)
   1440×900 / 390×844                     GEOAGENT_INTERNAL_TOKEN=시험값(프로세스 환경변수만)
                                              │ X-Internal-Token
                                              ▼
                                  docker run geoagent-ai (ai-server/Dockerfile 이미지) :8000
                                  SPATIAL_API_BASE_URL=http://host.docker.internal:8080
```

- DB 연결값은 `Desktop/All4Land_4/.env`를 셸에서 읽어 환경변수로만 넘겼다(값 출력 없음).
- 시험용 내부 토큰은 명령줄 환경변수로만 넣었고 파일에 쓰지 않았다.
- DB 사용자가 0명이라 화면 확인용 계정 `day8_tester`를 가입 화면으로 만들었다(아래 "남은 점" 참고).

## 체크리스트 결과

| # | 항목 | 결과 | 확인 내용 |
| --- | --- | --- | --- |
| 1 | db → bootRun → AI 서버 | **통과 (방식 변경)** | db는 이미 떠 있던 `all4land_4-db-1` 사용. Spring 시작 약 9~11초. AI 서버는 uvicorn 직접 실행 대신 **`ai-server/Dockerfile` 이미지**로 실행(Windows 앱 제어 때문). 키는 없어서 `/health`의 `openai_key_configured: false` |
| 2 | 토큰 경고 | **통과** | 토큰을 비우면 Spring `AgentChatClient` WARN 1번, AI 서버 "GEOAGENT_INTERNAL_TOKEN이 비어 있어…" WARNING 1번. 채우면 둘 다 0번 |
| 3 | 대화 표·인덱스, 실제 SQL | **통과** | `agent_conversations`, `agent_messages`와 인덱스 `ix_agent_conversations_deleted`·`_user_updated`·`ix_agent_messages_conversation`·`_user_questions` 모두 있음. `AGENT_DB_TEST_URL=…`로 `AgentConversationPostgresTests`·`AgentPostgresQueryTests` 1+1 통과. ※ 체크리스트의 `\di agent_*`는 이름이 `ix_`로 시작하는 인덱스를 못 보여준다 → `\di *agent*` 또는 `pg_indexes`로 봐야 함 |
| 4 | `/health`·`/agents` 토큰 | **통과** | `/health` 200(토큰 없이), `/agents` 토큰 없음 401·틀린 토큰 401·맞는 토큰 200. 에이전트 4개(`accommodation-agent`, `geo-agent`, `orchestrator`, `safety-agent`) |
| 5 | `smoke_chat.py --stream` | **통과 (2차)** | 1차는 키 없음으로 못 함. 2차: "Camden 치안 + 숙소" 질문에 오케스트레이터가 치안·숙소 에이전트 둘에 위임(agent_start/agent_end 2쌍) → 도구 이벤트 → 토큰 → `done`. **196.2초** (아래 "2차" 절) |
| 6 | 화면: 질문 → 단계·토큰·강조·목록·표·모바일 | **일부 통과** | 질문 스트리밍은 키 없음으로 못 함. 대신 DB에 넣은 저장 대화(오케스트레이터, 목록 2줄 + 5열 표 + `lsoa_codes` 2개 + 도구 3개)를 "내 대화"에서 복원해 확인: **목록 2항목·표 3행 렌더링, 근거 "도구 3번 사용", "지도에 동네 2곳 · 자치구 1곳 강조", 지도에 보라색 강조 + fitBounds** 동작. 모바일(390px): 시트에서 표가 래퍼(`agent-answer-table`, `overflow-x: auto`) 안에 그려지고 **페이지 가로 스크롤 없음**. 이 표는 셀 줄바꿈으로 폭(345px)에 맞아 가로 스크롤까지는 생기지 않았다. **2차: 실제 질문으로 통과** — 단계·토큰·표·지도 강조·근거·모바일 모두 확인, 결함 3건 고침 (아래 "2차" 절) |
| 7 | "내 대화" 에이전트 표시 | **통과** | 오케스트레이터 대화는 표시 없음, 예전 `geo-agent` 대화에 "GeoAgent" 표시. 데스크톱·모바일 모두 |
| 8 | 토큰 불일치 | **통과** | AI 서버 토큰을 다르게 띄우고 화면에서 질문 → 0.3초 만에 "AI 분석 서버 설정 오류입니다. 관리자에게 알려 주세요.", Spring 로그 `ERROR … AgentChatController`, AI 서버 `POST /chat/stream 401`. OpenAI 호출 없음. 이 경우 대화 기록이 남지 않는 것도 7일 차 설계와 같음 |
| 9 | 시간 초과 + 실제 응답 시간 | **통과 (2차) — 120초는 짧아 300초로 올림** | 시간 초과 동작은 Spring 통합 테스트(가짜 AI 서버, 2초 설정)가 계속 통과. 2차 실측 6번: 평균 **96초**, 최대 **196초**. 120초였다면 6번 중 2번이 잘린다 → 기본값 **300초** (`6f5a5ca`) |
| 10 | 숨긴 대화 정리 | **통과** | `GEOAGENT_CONVERSATIONS_PURGE_AFTER=2d`, `…_PURGE_CRON="0 * * * * *"`로 띄우고 3일 전에 숨긴 대화 1개 + 30분 전에 숨긴 대화 1개를 넣음 → 1분 안에 `AgentConversationPurger` INFO 로그(기준 시각 = 지금 − 2일), **3일 전 대화만 메시지와 함께 삭제**(고아 메시지 0), 오늘 숨긴 대화·보통 대화는 유지 → 오늘 질문 수에 들어가는 행 그대로 |
| 11 | 이미지 빌드·크기·캐시 | **통과** | 첫 빌드 52초, 이미지 **357MB**(압축 77MB). 코드 파일만 바꿔 다시 빌드하면 의존성 설치 레이어가 `CACHED`, 3초 |
| 12 | 비루트·헬스 | **통과** | `docker run --rm geoagent-ai id` → `uid=999(app) gid=999(app)`. 컨테이너 헬스 `healthy` (start-period 30초 뒤) |
| 13 | compose config | **통과** | `docker compose -f docker-compose.yml -f docker-compose.prod.yml config`: 토큰이 없으면 "required variable GEOAGENT_INTERNAL_TOKEN is missing a value: VM .env에 GEOAGENT_INTERNAL_TOKEN을 넣으세요 (docs/deploy.md)"로 실패. 넣으면 성공 — ai-server는 **포트 없음**, `SPATIAL_API_BASE_URL=http://backend:8080`, backend `GEOAGENT_AI_SERVER_URL=http://ai-server:8000`, `mem_limit` ai-server 256m·backend 448m·db 256m, db 포트는 `127.0.0.1`만 (가짜 값으로 확인) |

요약: 1차는 통과 10개, 일부 통과 1개(6), 키 없음으로 못 함 2개(5, 9). **2차에서 5·6·9까지 통과해 A·B 13개 모두 통과**(1은 AI 서버를 Docker로 실행).

## 2차: 키 넣은 뒤 5·6·9

### 5. 오케스트레이터 질문 스트리밍

`smoke_chat.py --stream`을 AI 서버 컨테이너 안에서 실행(`docker exec -w /app -e PYTHONPATH=/app`, Git Bash에서는 `MSYS_NO_PATHCONV=1` 필요). 이벤트 순서 `session` → `agent_start`×2(safety-agent, accommodation-agent, 병렬) → 각 에이전트의 `tool_start`/`tool_end` → `agent_end`×2 → `token`… → `done`. 답은 한국어, 결론→근거→주의 순서. 196.2초.

### 6. 화면 (Chrome headless, 1440×900 / 390×844)

질문 "안전한 자치구 3곳의 녹지 비율과 인구밀도를 표로 비교해줘"를 화면에서 2번 보냄(두 번째는 SOUL 표 지침을 고친 뒤 확인용).

| 확인 | 결과 |
| --- | --- |
| 단계 표시 | 8.0초에 첫 줄 "치안 에이전트 · …"(돌아가는 아이콘) → 그 아래 "치안 에이전트: 자치구 비교 중" → "치안 에이전트 완료 — 도구 1번 사용 · 지도 강조 3곳" |
| 토큰 | 56.3초에 첫 토큰, 답이 이어 붙으며 그려짐. 중지 버튼은 `done`에 숨음 |
| 표 | 첫 질문은 모델이 구분 줄 없이 `|`만 이어 써서 표가 안 그려짐 → SOUL 지침 고침(`3941280`) → 두 번째는 4열 3행 표로 그려짐 |
| 지도 강조 | "지도에 자치구 3곳 강조"(Sutton, Richmond upon Thames, Harrow) + "지도에서 보기", 지도에 보라색 경계 |
| 근거 | "근거 · 도구 1번 사용" 펼치면 에이전트·도구·출처 |
| 모바일 | "내 대화"에서 복원. 처음엔 표 때문에 답 말풍선이 494px로 넓어져 오른쪽 글이 잘림 → CSS 고침(`8be86d9`) → 말풍선 오른쪽 371px(패널 390px 안), 표는 래퍼(332px) 안에서 가로 스크롤(494px), 글 잘림 없음 |
| Google 지도 | 첫 화면 질문 때는 "죄송합니다. 문제가 발생했습니다."(콘솔 `RefererNotAllowedMapError`: 키의 HTTP 리퍼러 제한에 `localhost:8080`이 없음). 같은 날 뒤 확인(복원)에서는 지도가 정상으로 그려지고 강조도 보임 → 키 설정 반영이 늦었던 것으로 보임. 코드 문제 아님 |

### 9. 응답 시간 (`done`까지)

| # | 질문 | 경로 | 에이전트 / 도구 | 첫 도구 | 첫 토큰 | 전체 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | Camden 치안과 숙소 (smoke_chat) | AI 직접 | 2 / 여러 개 | – | – | **196.2초** |
| 2 | 안전한 자치구에서 공원 많은 동네 2곳 알려줘 | AI 직접 | 1 / 3 | 33.5초 | 114.6초 | 124.4초 |
| 3 | Camden 숙소 중 저렴한 곳 3개 알려줘 | AI 직접 | 1 / 1 | 13.8초 | 77.8초 | 77.9초 |
| 4 | 그 두 곳 중에 인구밀도가 낮은 곳은 어디야? (2의 이어 묻기) | AI 직접 | 1 / 3 | 13.4초 | 41.3초 | 41.3초 |
| 5 | 안전한 자치구 3곳 녹지·인구밀도 표 비교 | 화면(Spring 경유) | 1 / 1 | 8.0초(첫 단계) | 56.3초 | 68.3초 |
| 6 | 같은 질문 (SOUL 수정 뒤) | 화면(Spring 경유) | 1 / 1 | – | – | 67.4초 |

- **평균 95.9초, 최대 196.2초**(AI 직접 4개만 보면 평균 110.0초).
- 시간은 거의 LLM(gpt-5-mini)이다. 도구 자체는 0.1초 안팎, LLM 한 단계가 10~40초, 마지막 종합 답이 40초 안팎. 에이전트를 둘 쓰는 질문이 가장 느리다.
- **판단: 120초는 짧다**(2·1번이 잘림). 최대 196초에 여유를 둬 기본값을 **300초**로 올렸다(`GEOAGENT_CHAT_STREAM_TIMEOUT`로 바꿀 수 있음). 체감 대기를 줄이려면 다음에 모델·프롬프트 길이·위임 횟수를 줄이는 쪽을 본다.

## 응답 시간

| 측정 | 값 |
| --- | --- |
| Spring 시작 (`Started … in`) | 8.8 ~ 10.9초 |
| AI 서버 이미지 첫 빌드 / 코드만 바꾼 재빌드 | 52초 / 3초 |
| 토큰 불일치 → 화면 오류 표시 | 0.3초 |
| **오케스트레이터 질문 실제 응답 시간 (2차)** | **평균 95.9초, 최대 196.2초** (6번, 위 "9. 응답 시간") |

120초 판단: 1차에는 실측이 없어 보류했고, 2차 실측으로 **300초로 올렸다**(`6f5a5ca`). 6일 차 추정(30~60초)보다 실제가 훨씬 느렸다.

## 고친 결함

| 커밋 | 결함 | 수정 |
| --- | --- | --- |
| `0aad9cb fix` | 모바일(390px)에서 상단 메뉴가 가로 스크롤(스크롤바 숨김)이라 `/map?menu=agent-chat`으로 열면 선택된 "AI 분석" 탭이 화면 밖(x=429, 메뉴 폭 243)에 있어 어느 메뉴인지 보이지 않았다. "나만의 장소 지도"도 같음 | `custom-layer/panel.js` `selectMenu()`가 선택한 메뉴 버튼이 보이도록 메뉴 줄만 가로로 옮긴다(`scrollIntoView`는 페이지 세로 위치까지 움직여서 쓰지 않음). 고친 뒤 버튼 x=232로 메뉴 안에 보임 |
| `6f5a5ca fix` (2차) | 스트림 제한 120초가 실제 응답(최대 196초)보다 짧아 긴 질문이 중간에 끊긴다 | `AgentChatProperties` 기본값·`application.yml`·문서를 **300초**로. 테스트 기대값도 300초 |
| `dec935e fix` (2차) | 실제 `agent_start.task`는 오케스트레이터가 쓴 200자 넘는 지시문이라 위임 줄이 여러 줄로 길게 늘어났다 | `chat.js` `taskPreview()`: 공백 정리 후 60자에서 자르고 "…", 전문은 `title`(마우스 올리면 보임). JS 테스트 1개 추가 |
| `8be86d9 fix` (2차) | 넓은 표가 있는 답에서 그리드 항목의 기본 `min-width: auto` 때문에 말풍선이 패널 밖으로 넓어져(모바일 494px > 390px, 데스크톱도 패널 오른쪽 넘침) 글이 잘렸다 | `panel.css`: `.agent-chat-log > *, .agent-turn > * { min-width: 0; }`, 표 래퍼 `max-width: 100%`. 이제 표만 래퍼 안에서 가로 스크롤 |
| `3941280 fix` (2차) | 모델이 비교 결과를 구분 줄(`| --- |`) 없이 `|`만 이어 써서 표로 그려지지 않았다 | 오케스트레이터 `SOUL.md` "결과 합치기"에 마크다운 표 형식 지침(열 이름 → 구분 줄 → 한 줄에 한 곳, 열 5개 이하). 이미지 다시 빌드 후 표로 그려짐 |

그 밖에 본 것(결함 아님 또는 고치지 않음):
- Windows에서 `bootRun` 로그의 한글이 깨져 저장된다(콘솔 코드페이지 문제). 운영(Linux 컨테이너)과는 무관.
- 데스크톱 첫 로드 때 콘솔에 404 한 건이 있었지만 응답 URL이 잡히지 않았고(로그인 후 다시 열면 4xx 없음), 키 없는 Google Maps 로드에서 나온 것으로 보인다. Maps 키를 넣은 뒤 다시 볼 것.
- 모바일 시트를 스크롤하면 손잡이(sticky)가 질문 말풍선 위를 덮는다. 의도된 동작이라 그대로 둠.

## 스크린샷

경로: `C:\Users\MSI\AppData\Local\Temp\claude\94d65b36339fd11c\44960ddc-da84-438b-8c86-95be67a2adae\scratchpad\day8-screens\` (저장소에 커밋하지 않음. 임시 폴더라 재부팅 등으로 지워질 수 있음)

| 파일 | 체크리스트 | 내용 |
| --- | --- | --- |
| `06-restored-answer-desktop.png` | 6 | 1440px, 저장 대화 복원: 목록·표, Richmond 보라색 강조 |
| `06-evidence-panel-desktop.png` | 6 | 패널만, 근거(도구 3개·출처) 펼침 |
| `06-mobile-table.png` | 6 | 390px 하단 시트의 표 |
| `06-mobile-table-scrolled.png` | 6 | 표 래퍼를 오른쪽 끝까지 스크롤한 상태(이 표는 폭에 맞아 변화 없음) |
| `07-my-conversations-desktop.png` | 7 | "내 대화": 오케스트레이터 표시 없음, GeoAgent 표시 |
| `07-mobile-nav-history.png` | 7, 수정 확인 | 390px, 상단 메뉴에 "AI 분석"이 보임 + "내 대화" |
| `08-token-mismatch-desktop.png` | 8 | "AI 분석 서버 설정 오류" 표시 |
| `06-live-steps-desktop.png` | 6 (2차) | 실제 질문 진행 중: 위임 줄·도구 줄 |
| `06-live-tokens-desktop.png` | 6 (2차) | 토큰이 이어 붙는 중 |
| `06-live-done-desktop.png` | 6 (2차) | 완료(수정 전): 표가 패널 밖으로 넘침, 지도는 리퍼러 오류 화면 |
| `06-live-done-panel.png` | 6 (2차) | 패널만, 근거 펼침 |
| `06-live-mobile-table.png`, `…-scrolled.png` | 6 (2차) | 390px 수정 전: 답 글이 오른쪽에서 잘림 |
| `06-live-mobile-map.png` | 6 (2차) | 390px "지도에서 보기" 뒤 |
| `06-live-mobile-table-fixed.png`, `…-scrolled.png` | 6 (2차, 수정 확인) | 390px 수정 뒤: 글 잘림 없음, 표만 가로 스크롤, 지도 정상 |
| `06-live-desktop-fixed.png` | 6 (2차, 수정 확인) | 1440px 수정 뒤: 표가 패널 안, 지도에 자치구 3곳 보라색 강조 |

## 남은 점 / 다음에 알아야 할 것

- ~~OpenAI 키·Maps 키를 넣고 5, 6, 9를 다시 해야 한다~~ → 2차에서 함(위).
- **응답이 느리다**(평균 약 1분 반, 두 에이전트 질문은 3분 넘게). 제한은 300초로 올렸지만 사용자 대기 자체는 그대로다. 다음 후보: 더 빠른 모델, 프롬프트·도구 결과 줄이기, 단순 질문은 위임 없이 전문 에이전트 하나로.
- **Google Maps 키**: 로컬에서 쓰려면 키의 HTTP 리퍼러 허용 목록에 `http://localhost:8080/*`이 있어야 한다(첫 질문 때 `RefererNotAllowedMapError`, 뒤에는 정상). 운영 도메인도 같은 목록에 넣는다.
- 데스크톱 첫 로드 콘솔 404 한 건은 2차에도 있었다(URL 안 잡힘). 화면 동작에는 영향 없음.
- **2차 뒤 서버를 켜 둔 상태**: Spring `bootRun`(:8080, 시험용 내부 토큰 환경변수), AI 서버 컨테이너 `geoagent-ai`(127.0.0.1:8000, `--restart unless-stopped`). 끄기: `docker rm -f geoagent-ai`, PowerShell `Get-NetTCPConnection -LocalPort 8080 -State Listen | Select -Expand OwningProcess | % { Stop-Process -Id $_ -Force }`.
- **로컬 DB에 남긴 것**: 화면 확인용 계정 `day8_tester`(닉네임 "8일차테스터"). 확인용으로 넣은 대화 행은 지웠다. 필요 없으면 `DELETE FROM users WHERE login_id='day8_tester'`(대화는 CASCADE).
- 체크리스트 3번 명령은 `\di *agent*`로 고쳐 읽는다(`\di agent_*`는 `ix_` 인덱스를 안 보여줌).
- **C(운영 VM, 14~20)는 아직 안 함**: 스왑, VM `.env`(키·토큰), main 머지 후 CI 첫 실행(Python 3.14 휠), GHCR 패키지 공개, `docker stats`로 실제 메모리(ai-server 256m 추정값 검증), 8000 포트 비공개, 롤백 연습.
- 이전 일차에서 이어지는 것: 분당 제한은 메모리(서버 여러 대면 따로), 전문 에이전트는 대화 기억 없음, 비용(질문당 LLM 6~8번), OpenAI 키 교체 권장(2일 차).
