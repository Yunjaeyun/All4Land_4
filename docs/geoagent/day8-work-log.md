# GeoAgent 8일 차 작업 내역 (마지막 일차: 서버 확인)

- 날짜: 2026-12-05
- 위치: `C:/Users/MSI/orca/workspaces/All4Land_4/glaucus` (브랜치 `jaewon3640/geoagent-day1`, `origin` `7d3b62b`에서 시작)
- 범위: 7일 차 "마지막 일차 서버 확인 체크리스트"의 **A(로컬) 1~10, B(Docker 이미지) 11~13**. C(운영 VM 14~20)는 오너가 클라우드 위치를 정한 뒤 따로 한다
- 커밋: `0aad9cb fix`(모바일 상단 메뉴), 이 기록(`docs`). **push 안 함**
- 테스트 (서버를 띄운 상태에서 마지막에 전체 한 번):
  - Spring `./gradlew test`: **163개 실행, 0개 실패, 3개 건너뜀**(DB 있을 때만 도는 테스트). 실제 DB로 따로 돌린 `AgentConversationPostgresTests`, `AgentPostgresQueryTests`는 통과(아래 3번)
  - ai-server `pytest`: **150개 모두 통과** (이 PC에서는 Windows 앱 제어가 `uuid_utils` DLL을 막으므로 `python:3.14-slim` 컨테이너 안에서 실행)
  - JS `node --test src/test/js/*.test.cjs`: **68개 모두 통과**
- **OpenAI 키·Google Maps 키 없음**: `Desktop/All4Land_4/.env`(유일한 프로젝트 `.env`)에는 `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `DB_PORT`만 있다(변수 이름만 확인, 값은 읽지 않음). 그래서 실제 LLM 호출이 필요한 5·6(답변 스트리밍)·9번은 **키 없음으로 못 했다**. OpenAI 호출은 0번
  - Maps 키가 없어도 Google 지도는 "개발 전용(For development purposes only)" 모드로 그려져서, 지도 강조는 화면에서 확인할 수 있었다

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
| 5 | `smoke_chat.py --stream` | **못 함 (키 없음)** | OpenAI 키 필요 |
| 6 | 화면: 질문 → 단계·토큰·강조·목록·표·모바일 | **일부 통과** | 질문 스트리밍은 키 없음으로 못 함. 대신 DB에 넣은 저장 대화(오케스트레이터, 목록 2줄 + 5열 표 + `lsoa_codes` 2개 + 도구 3개)를 "내 대화"에서 복원해 확인: **목록 2항목·표 3행 렌더링, 근거 "도구 3번 사용", "지도에 동네 2곳 · 자치구 1곳 강조", 지도에 보라색 강조 + fitBounds** 동작. 모바일(390px): 시트에서 표가 래퍼(`agent-answer-table`, `overflow-x: auto`) 안에 그려지고 **페이지 가로 스크롤 없음**. 이 표는 셀 줄바꿈으로 폭(345px)에 맞아 가로 스크롤까지는 생기지 않았다 |
| 7 | "내 대화" 에이전트 표시 | **통과** | 오케스트레이터 대화는 표시 없음, 예전 `geo-agent` 대화에 "GeoAgent" 표시. 데스크톱·모바일 모두 |
| 8 | 토큰 불일치 | **통과** | AI 서버 토큰을 다르게 띄우고 화면에서 질문 → 0.3초 만에 "AI 분석 서버 설정 오류입니다. 관리자에게 알려 주세요.", Spring 로그 `ERROR … AgentChatController`, AI 서버 `POST /chat/stream 401`. OpenAI 호출 없음. 이 경우 대화 기록이 남지 않는 것도 7일 차 설계와 같음 |
| 9 | 시간 초과 + 실제 응답 시간 | **못 함 (키 없음)** | 5초 제한 동작은 Spring 통합 테스트(가짜 AI 서버, 2초 설정)가 계속 통과. **오케스트레이터 실제 평균 응답 시간은 재지 못했다** → 120초 판단 보류 |
| 10 | 숨긴 대화 정리 | **통과** | `GEOAGENT_CONVERSATIONS_PURGE_AFTER=2d`, `…_PURGE_CRON="0 * * * * *"`로 띄우고 3일 전에 숨긴 대화 1개 + 30분 전에 숨긴 대화 1개를 넣음 → 1분 안에 `AgentConversationPurger` INFO 로그(기준 시각 = 지금 − 2일), **3일 전 대화만 메시지와 함께 삭제**(고아 메시지 0), 오늘 숨긴 대화·보통 대화는 유지 → 오늘 질문 수에 들어가는 행 그대로 |
| 11 | 이미지 빌드·크기·캐시 | **통과** | 첫 빌드 52초, 이미지 **357MB**(압축 77MB). 코드 파일만 바꿔 다시 빌드하면 의존성 설치 레이어가 `CACHED`, 3초 |
| 12 | 비루트·헬스 | **통과** | `docker run --rm geoagent-ai id` → `uid=999(app) gid=999(app)`. 컨테이너 헬스 `healthy` (start-period 30초 뒤) |
| 13 | compose config | **통과** | `docker compose -f docker-compose.yml -f docker-compose.prod.yml config`: 토큰이 없으면 "required variable GEOAGENT_INTERNAL_TOKEN is missing a value: VM .env에 GEOAGENT_INTERNAL_TOKEN을 넣으세요 (docs/deploy.md)"로 실패. 넣으면 성공 — ai-server는 **포트 없음**, `SPATIAL_API_BASE_URL=http://backend:8080`, backend `GEOAGENT_AI_SERVER_URL=http://ai-server:8000`, `mem_limit` ai-server 256m·backend 448m·db 256m, db 포트는 `127.0.0.1`만 (가짜 값으로 확인) |

요약: **통과 10개**(1은 AI 서버를 Docker로 실행), **일부 통과 1개**(6), **키 없음으로 못 함 2개**(5, 9).

## 응답 시간

| 측정 | 값 |
| --- | --- |
| Spring 시작 (`Started … in`) | 8.8 ~ 10.9초 |
| AI 서버 이미지 첫 빌드 / 코드만 바꾼 재빌드 | 52초 / 3초 |
| 토큰 불일치 → 화면 오류 표시 | 0.3초 |
| **오케스트레이터 질문 실제 응답 시간** | **못 잼 (OpenAI 키 없음)** |

120초 판단: 근거가 될 실측이 없어 **기본값 120초를 그대로 둔다.** 키를 넣은 뒤 오케스트레이터 질문 3~5개의 `done`까지 시간을 재서, 가장 느린 값의 2배 정도가 120초보다 크면 `GEOAGENT_CHAT_STREAM_TIMEOUT`을 올린다(6일 차 기록 기준 질문당 LLM 6~8번 → 30~60초 예상이지만 추정).

## 고친 결함

| 커밋 | 결함 | 수정 |
| --- | --- | --- |
| `0aad9cb fix` | 모바일(390px)에서 상단 메뉴가 가로 스크롤(스크롤바 숨김)이라 `/map?menu=agent-chat`으로 열면 선택된 "AI 분석" 탭이 화면 밖(x=429, 메뉴 폭 243)에 있어 어느 메뉴인지 보이지 않았다. "나만의 장소 지도"도 같음 | `custom-layer/panel.js` `selectMenu()`가 선택한 메뉴 버튼이 보이도록 메뉴 줄만 가로로 옮긴다(`scrollIntoView`는 페이지 세로 위치까지 움직여서 쓰지 않음). 고친 뒤 버튼 x=232로 메뉴 안에 보임 |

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

## 남은 점 / 다음에 알아야 할 것

- **OpenAI 키·Maps 키를 `.env`에 넣고 5, 6(질문 스트리밍), 9를 다시 해야 한다.** 특히 9의 실측으로 120초를 정한다. 6은 실제 답변의 표가 모바일에서 가로 스크롤이 생기는지(열이 많거나 긴 숫자) 함께 본다.
- **로컬 DB에 남긴 것**: 화면 확인용 계정 `day8_tester`(닉네임 "8일차테스터"). 확인용으로 넣은 대화 행은 지웠다. 필요 없으면 `DELETE FROM users WHERE login_id='day8_tester'`(대화는 CASCADE).
- 체크리스트 3번 명령은 `\di *agent*`로 고쳐 읽는다(`\di agent_*`는 `ix_` 인덱스를 안 보여줌).
- **C(운영 VM, 14~20)는 아직 안 함**: 스왑, VM `.env`(키·토큰), main 머지 후 CI 첫 실행(Python 3.14 휠), GHCR 패키지 공개, `docker stats`로 실제 메모리(ai-server 256m 추정값 검증), 8000 포트 비공개, 롤백 연습.
- 이전 일차에서 이어지는 것: 분당 제한은 메모리(서버 여러 대면 따로), 전문 에이전트는 대화 기억 없음, 비용(질문당 LLM 6~8번), OpenAI 키 교체 권장(2일 차).
