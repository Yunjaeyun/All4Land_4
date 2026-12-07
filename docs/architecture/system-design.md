# SafeStay London 시스템 설계도

- 기준: 2026-12-07. GeoAgent가 PR #19로 팀 main에 합쳐지고(2026-12-05) 자동 배포된 상태
- 이전 그림(2026-12-03 main, GeoAgent 7일 차)은 `system-architecture.md`에 그대로 있다
- 함께 볼 문서: `geoagent-ai-structure.md`(AI 봇 구조), `database-structure.md`(DB 구조), `docs/deploy.md`(배포)

## 1. 전체 구성

```mermaid
flowchart LR
    subgraph Client["사용자 브라우저"]
        UI["Thymeleaf 화면 + JS 패널<br/>주제도 · 숙소 검색/찜 · 맛집<br/>나만의 장소 · 여행지 순위<br/>AI 분석 채팅 · 답변 PDF"]
    end
    GMaps["Google Maps Platform"]
    OpenAI["OpenAI API<br/>gpt-5-mini"]

    subgraph VM["GCP VM e2-micro (RAM 1GB + 스왑 2GB) · docker compose"]
        BE["backend · Spring Boot (Java 21)<br/>:80 → 8080 · mem 448m"]
        AI["ai-server · FastAPI + LangGraph<br/>:8000 내부 전용 · mem 256m"]
        DB[("db · PostgreSQL + PostGIS 17<br/>내부 전용 · mem 256m · pgdata")]
    end

    subgraph CI["GitHub Actions (main push)"]
        T["test-spring · test-ai-server · test-js"] --> IMG["image: backend · ai-server"] --> GHCR["GHCR"]
        IMG --> DEP["deploy: SSH"]
    end

    UI <-->|"지도 JS API (키)"| GMaps
    UI <-->|"HTTP · REST · SSE"| BE
    BE <-->|"JPA · JDBC · 공간 쿼리"| DB
    BE -->|"POST /chat/stream + X-Internal-Token"| AI
    AI -->|"도구: GET /api/agent/** · /api/accommodations/search"| BE
    AI -->|"HTTPS"| OpenAI
    GHCR -->|"compose pull"| VM
    DEP -->|"compose up -d"| VM
```

```text
                    ┌───────────────────────┐
                    │ Google Maps Platform  │
                    └───────────▲───────────┘
                                │ 지도 로드
┌──────────────────────┐        │        ┌─────────── GCP VM e2-micro (docker compose) ───────────┐
│ 사용자 브라우저        │────────┘        │                                                        │
│ 지도·숙소·맛집·레이어  │  HTTP/REST/SSE  │  backend (Spring Boot) :80→8080 ─JDBC─▶ db (PostGIS)  │
│ AI 분석 채팅·PDF      │────────────────▶│      │  ▲                              내부 전용        │
└──────────────────────┘                 │      │  │ 도구 호출 (GET /api/agent/**)                  │
                                         │      ▼  │                                                │
                                         │  ai-server (FastAPI + LangGraph) :8000 내부 전용 ──────┼──▶ OpenAI API
                                         └────────────────────────────────────────────────────────┘
                                                      ▲ compose pull / up
GitHub main push ─▶ Actions: [test-spring | test-ai-server | test-js] ─▶ image ×2 ─▶ GHCR ─▶ deploy(SSH)
```

## 2. 구성 요소별 역할

| 구성 요소 | 기술 | 역할 |
| --- | --- | --- |
| 브라우저 | Thymeleaf, 바닐라 JS 패널, Google Maps JS API | 주제도 색칠, 숙소·맛집·레이어 패널, AI 채팅(SSE 읽기·마크다운·지도 강조), 답변 PDF 인쇄 화면 |
| backend | Spring Boot, Java 21, Gradle, Spring Security, JPA, JTS | 화면 서빙, 로그인(세션 폼), 숙소·맛집·레이어·순위 API, **AI용 공간 API**, **AI 채팅 중계·대화 저장·호출 제한·사용량**, 시작할 때 데이터 적재 |
| ai-server | Python 3.14, FastAPI, LangGraph, langchain-openai | 오케스트레이터와 전문 에이전트 2개, 도구 호출, SSE 생성. DB 접근 없음 |
| db | PostgreSQL + PostGIS 17 | 회원·찜·맛집·레이어·AI 대화 / 치안구역(LSOA 경계)·LSOA 지표·숙소 |
| OpenAI | `gpt-5-mini`, 에이전트별 `reasoning_effort: low` | 위임 결정, 도구 선택, 답 작성 |
| Google Maps | Maps JS API | 지도 표시, 도형 그리기. 키는 서버 설정에서 화면으로 주입 |
| CI/CD | GitHub Actions, GHCR | 테스트 3종 → 이미지 2개 → VM 배포 |

## 3. backend 도메인 구성

```text
com.example.AllForLand_SideProj
├─ domain
│   ├─ user           회원가입·로그인 (세션 폼 로그인)
│   ├─ safetyzone     치안구역(LSOA 경계·사건률) 적재·조회
│   ├─ lsoa           주제도 GeoJSON·LSOA 지표 적재
│   ├─ accommodation  숙소 검색·찜
│   ├─ restaurant     맛집 등록·목록·삭제 (좌표 → safety_zone 매칭)
│   ├─ layer          나만의 장소 레이어 (세션 메모리 / layer-db)
│   ├─ greenspace     녹지 (엔티티만)
│   └─ agent          GeoAgent
│       ├─ controller   /api/agent/indicators · lsoas · lsoas/{code} · boroughs  (AI 도구용)
│       ├─ service      AgentQueryService, AgentLsoaRepository (정렬 enum 고정)
│       ├─ chat         AgentChatController(/api/agent/chat/stream), RateLimiter, DailyLimit,
│       │               SseEventTap(done 읽기), AgentUsageController(/api/agent/usage), 리포트 화면
│       └─ conversation /api/agent/conversations (목록·열기·삭제), Jdbc/Memory Store, Purger
└─ global           SecurityConfig, GlobalExceptionHandler, BaseEntity
```

## 4. 주요 요청 흐름

### 4-1. 지도와 숙소

```text
브라우저 ─GET /─▶ backend: 화면 + 주제도 GeoJSON(london-lsoa-themes.json)
브라우저 ─GET /api/accommodations/search?...─▶ backend ─공간 쿼리─▶ db.accommodations ⋈ safety_zones
브라우저 ─POST 찜 (로그인·CSRF)─▶ backend ─▶ db.accommodation_favorites
```

### 4-2. 맛집 저장

```text
브라우저 지도 클릭 → 이름·주소·종류·평점 입력
 └ POST /api/restaurants (로그인·CSRF)
     ├ Bean Validation: 길이, 위도·경도 범위와 소수 8자리, 평점 0~5와 소수 2자리, 보이는 글자 필수  → 400
     ├ 좌표를 포함하는 safety_zone 찾기 (SafetyZoneRepository.findCovering, ST_Covers) → 없으면(런던 밖) 400
     └ restaurants 저장 (user_id = 로그인 사용자) → 목록 응답(mine 표시), 삭제는 본인 것만
```

### 4-3. AI 분석 채팅

```text
브라우저 chat.js ─POST /api/agent/chat/stream {message, session_id?}─▶ Spring
   Spring: 로그인 → CSRF → 입력 검증 → 분당 10회 → 하루 100회 → 대화 소유 확인 → 질문 저장
   Spring ─POST /chat/stream + X-Internal-Token (+ history 10개)─▶ ai-server
   ai-server: 빠른 경로 또는 orchestrator → 전문 에이전트(동시) ─도구─▶ Spring /api/agent/** ─▶ db
   ai-server ─SSE─▶ Spring ─바이트 그대로 중계─▶ 브라우저 (진행 단계 → 답 조각 → done)
   Spring: done을 읽어 답변·근거·강조·usage 저장 (스트림 제한 300초)
```

자세한 그래프와 이벤트는 `geoagent-ai-structure.md`에 있다.

## 5. 배포 구성

| 서비스 | 이미지 | 포트 | 메모리 | 비고 |
| --- | --- | --- | --- | --- |
| `db` | postgis | 내부만 | 256m | healthcheck 통과 후 backend 시작 |
| `backend` | `ghcr.io/<repo>:<tag>` | 80 → 8080 | 448m | JVM 힙 = 75% |
| `ai-server` | `ghcr.io/<repo>-ai-server:<tag>` | `expose 8000` (외부 비공개) | 256m | `/health` healthcheck, OpenAI 키가 없으면 채팅만 503 |

- 메모리 합계 960m가 실제 RAM(약 970MB)보다 커서 스왑 2GB를 전제로 한다.
- 로그는 컨테이너마다 10MB × 3개로 제한한다.
- VM `.env`에 `COMPOSE_FILE=docker-compose.yml:docker-compose.prod.yml`을 넣는다. 비밀값(`OPENAI_API_KEY`, `GEOAGENT_INTERNAL_TOKEN`, DB 비밀번호, Maps 키)은 VM `.env`에만 둔다.

```text
push main
  ├─ test-spring     ./gradlew test
  ├─ test-ai-server  pytest (가짜 LLM)
  └─ test-js         node --test
        ▼ (셋 다 통과해야)
  image   backend · ai-server 이미지 빌드 → GHCR (태그: latest와 커밋 SHA)
        ▼
  deploy  SSH → VM: docker compose pull && up -d   (배포는 겹치지 않게 순서대로)
```

## 6. 실행 모드

| 모드 | DB | AI | 용도 |
| --- | --- | --- | --- |
| `map-only` 프로필 | 없음 | 대화는 메모리 저장 | 주제도만 확인, 테스트 |
| 기본 프로필 | PostGIS | DB 저장 | 로컬 전체 기능 (`docker-compose.yml`은 db만, Spring·uvicorn 따로) |
| `layer-db` 프로필 | PostGIS | DB 저장 | 개인 레이어까지 DB 저장 |
| 운영 | PostGIS 컨테이너 | ai-server 컨테이너 | `docker-compose.prod.yml` 덧씌움 |

## 7. 보안 설계

| 경계 | 장치 |
| --- | --- |
| 인터넷 → backend | Spring Security 세션 로그인, CSRF(`X-CSRF-TOKEN`), 쓰기 API는 로그인 필수, 본인 데이터만 삭제 |
| 입력 | Bean Validation, `GlobalExceptionHandler`가 400으로 정리(`ArithmeticException` 포함) |
| backend → ai-server | 내부 네트워크 + `X-Internal-Token`, 8000 포트 비공개 |
| ai-server → backend | 도구는 정해진 읽기 API만, LSOA 코드 형식 검사, 정렬 열 enum 고정 |
| AI 비용 | 분당 10회, 하루 100회, 에이전트·위임 한도, 사용량 표시 (예산 초과 시 차단은 아직 없음) |
| 화면 | 맛집·답변 렌더링에 `innerHTML`을 쓰지 않음 (XSS) |
| 비밀값 | `.env`만, 저장소에는 `.env.example`. pydantic `SecretStr`로 로그에 남지 않음 |

## 8. 알려진 한계

- 분당 호출 제한과 AI 대화 기억이 서버 메모리에 있다. 서버가 여러 대가 되면 공유 저장소(Redis 등)가 필요하다.
- 두 분야 질문은 아직 1분 안팎 걸린다 (`docs/remaining-work.md` ②).
- 운영 VM 확인 항목 C-14~C-20 중 CI(C-16) 말고는 문서에 결과가 남지 않았다.
