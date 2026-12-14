# SafeStay London 시스템 구조도

기술 스택이 아니라 **시스템 간 관계**를 기준으로 정리한 구조도입니다. (2026-12-03 기준 main)

```mermaid
flowchart LR
    subgraph Client["사용자 브라우저"]
        UI["Thymeleaf 화면 + JS 패널<br/>주제도 · 숙소 검색/찜 · 맛집<br/>나만의 장소 레이어 · 여행지 순위"]
    end

    GMaps["Google Maps Platform<br/>지도 JS API · 길찾기 링크"]

    subgraph VM["GCP VM (e2-micro, 1GB) · docker compose"]
        subgraph Backend["backend · Spring Boot (80→8080, 512MB)"]
            Auth["인증·회원<br/>세션 폼 로그인"]
            MapPage["지도 페이지 서빙<br/>화면 + 주제도 GeoJSON"]
            AccApi["숙소 검색·찜 API"]
            RestApi["맛집 API"]
            LayerApi["개인 레이어 저장 API<br/>세션 메모리 / DB"]
            Rank["여행지 순위 계산<br/>도형 × 자치구 교차 (JTS)"]
            Loader["시작 시 데이터 적재<br/>숙소 9,993건 · 치안구역"]
        end
        DB[("db · PostgreSQL + PostGIS 17<br/>회원 · 숙소 · 찜 · 치안구역<br/>맛집 · 개인 레이어<br/>VM 내부 전용 · pgdata 볼륨")]
    end

    subgraph CICD["배포 파이프라인"]
        GH["GitHub 저장소<br/>main 머지"] --> GA["GitHub Actions<br/>이미지 빌드 (테스트 없음)"]
        GA --> GHCR["GHCR<br/>컨테이너 이미지"]
    end

    subgraph Offline["오프라인 데이터 준비 (미리 생성해 저장소에 포함)"]
        Src["공공·오픈 데이터<br/>GLA LSOA 경계 · data.police.uk 범죄<br/>ONS 인구 · OS 녹지 · Kaggle Airbnb"]
        Py["Python 전처리<br/>GDAL · Shapely · pyproj<br/>LSOA 집계 → 5단계 등급"]
        Files["앱에 포함되는 데이터 파일<br/>london-lsoa-themes.json<br/>london-airbnb-listings.json"]
        Src --> Py --> Files
    end

    UI <-->|"지도 로드 (API 키)"| GMaps
    UI <-->|"HTTP 페이지 · REST API"| Backend
    Backend <-->|"JPA · 공간 쿼리"| DB
    GA -->|"SSH 배포 지시"| VM
    GHCR -->|"이미지 pull"| Backend
    Files -->|"jar에 포함 → 서빙 · 첫 실행 때 DB 적재"| Backend
```

## 텍스트 구조도

Mermaid가 렌더링되지 않는 곳(터미널, 일반 텍스트 뷰어)에서 보기 위한 같은 구조도입니다. 고정폭 글꼴에서 줄이 맞도록 상자 안은 영문으로 적었습니다.

```text
+-----------------------------+
| Google Maps Platform        |
| Maps JS API / Fonts         |
+-----------------------------+
              ^
              | map load (API key)
              |                         +------------------------------------------------+
              v                         |     GCP VM e2-micro 1GB (docker compose)       |
+-----------------------------+         |                                                |
| User Browser                |  HTTP   |  +------------------------------------------+  |
| Thymeleaf + JS panels       |<------->|  | backend : Spring Boot 80->8080           |  |
|  - LSOA theme maps (x4)     | pages + |  | (mem_limit 512MB)                        |  |
|  - accommodation search/fav |  REST   |  |  - auth (session form login)             |  |
|  - restaurants              |         |  |  - map page + theme GeoJSON              |  |
|  - my custom layer (draw)   |         |  |  - accommodation search/fav API          |  |
|  - travel ranking           |         |  |  - restaurant API                        |  |
|  - login / signup           |         |  |  - custom layer storage API              |  |
+-----------------------------+         |  |  - travel ranking (JTS intersect)        |  |
                                        |  |  - startup data loader                   |  |
                                        |  +------------------------------------------+  |
                                        |                       | JPA / spatial query    |
                                        |                       v                        |
                                        |  +------------------------------------------+  |
                                        |  | db : PostgreSQL + PostGIS 17             |  |
                                        |  |  users, accommodations, favorites,       |  |
                                        |  |  safety_zones, restaurants, layers       |  |
                                        |  |  VM-internal only (127.0.0.1)            |  |
                                        |  |  pgdata volume                           |  |
                                        |  +------------------------------------------+  |
                                        +------------------------------------------------+
                                              ^                    ^            ^
                                              | SSH deploy         | image pull | jar bundle
                                              | (from Actions)     | (from GHCR)| (data files)

 [Deploy pipeline]
+---------------+    +------------------+    +------------------+
| GitHub repo   |--->| GitHub Actions   |--->| GHCR             |
| merge to main |    | build image      |    | container image  |
+---------------+    | (no test step)   |    +------------------+
                     +------------------+
                              | SSH                   | image pull
                              | compose pull/up       |
                              v                       v
                           GCP VM                  GCP VM

 [Offline data prep]  generated beforehand, committed to the repo
+----------------------------+    +-------------------------+    +------------------------------+
| Public / open data         |    | Python preprocessing    |    | Data files bundled in app    |
|  GLA LSOA 2021 boundaries  |--->|  GDAL / Shapely / pyproj|--->|  london-lsoa-themes.json     |
|  data.police.uk 2024 crime |    |  LSOA aggregate ->      |    |  london-airbnb-listings.json |
|  ONS 2024 population       |    |  5-level classes        |    +------------------------------+
|  OS Open Greenspace        |    +-------------------------+
|  Kaggle London Airbnb      |
+----------------------------+
                                                                                |
                                                                                +--> backend: inside the jar -> served to browser,
                                                                                     loaded into DB on first run
```

| 표기 | 뜻 |
| --- | --- |
| LSOA theme maps (x4) | 숙소·치안·인구·녹지 주제도 |
| startup data loader | 첫 실행 때 숙소 9,993건·치안구역 DB 적재 |
| SSH deploy / image pull | Actions가 VM에 SSH로 배포를 지시하고, VM이 GHCR에서 이미지를 받음 |
| jar bundle | 저장소의 데이터 파일이 jar에 들어가 화면에 서빙되고 DB 적재에 쓰임 |

## 시스템별 역할

| 시스템 | 역할 |
| --- | --- |
| 사용자 브라우저 | 서버 렌더링 화면(Thymeleaf) + 기능별 JS 패널. 주제도 GeoJSON을 받아 직접 색칠 |
| Google Maps Platform | 지도 표시·도형 그리기. API 키는 서버 설정에서 화면으로 주입 |
| backend (Spring Boot) | 단일 서버. 화면 서빙, 숙소·맛집·개인 레이어 API, 순위 계산, 초기 데이터 적재 |
| db (PostGIS) | 회원·숙소·찜·치안구역(LSOA 경계 + 인구·사건률)·맛집·개인 레이어. 외부 비공개 |
| 배포 파이프라인 | main 머지 → Actions가 이미지 빌드 → GHCR 업로드 → VM에 SSH로 compose pull/up |
| 오프라인 데이터 준비 | 공공 데이터를 Python으로 LSOA 단위 집계해 JSON으로 만들어 저장소에 포함 |

## 실행 모드

| 프로필 | DB | 동작 |
| --- | --- | --- |
| `map-only` | 없음 | 주제도만. 숙소 검색은 비활성 안내 |
| 기본 | PostGIS | 전체 기능. 개인 레이어는 세션 메모리 저장 |
| `layer-db` | PostGIS | 개인 레이어를 DB에 저장 |

## 참고 사항

- 녹지 비율·인구밀도·숙소 중위가격 같은 LSOA 지표는 `london-lsoa-themes.json`에만 있고, DB에는 치안구역(인구·사건 수·사건률·등급)과 숙소만 적재됩니다. `green_spaces` 테이블은 엔티티만 있고 적재 코드는 없습니다.
- 배포 워크플로에 테스트 단계가 없습니다. 컴파일만 통과하면 운영 VM에 반영됩니다. → **GeoAgent 7일 차에 테스트 단계를 추가했습니다** (아래 "GeoAgent를 포함한 구조").

## GeoAgent를 포함한 구조 (GeoAgent 7일 차, 브랜치 `jaewon3640/geoagent-day1`)

위 그림(2026-12-03 main)은 그대로 두고, GeoAgent(자연어 공간분석 에이전트)가 들어간 운영 구성을 덧붙입니다.
compose·Dockerfile·CI는 작성만 했고, 서버·Docker 실행 확인은 마지막 일차에 합니다. 자세한 설명: `docs/geoagent/day7-work-log.md`.

```mermaid
flowchart LR
    Browser["사용자 브라우저<br/>지도 + AI 분석 채팅 패널"]
    OpenAI["OpenAI API<br/>(gpt-5.4-mini, Responses API)"]

    subgraph VM["GCP VM (e2-micro, 1GB + 스왑 2GB) · docker compose"]
        Backend["backend · Spring Boot<br/>80→8080, mem 448m<br/>로그인·호출 제한·SSE 중계·대화 저장<br/>공간 API /api/agent/**"]
        AI["ai-server · FastAPI + LangGraph<br/>:8000 외부 비공개, mem 256m<br/>오케스트레이터 → 치안·숙소 에이전트"]
        DB[("db · PostGIS<br/>mem 256m<br/>회원·숙소·치안구역·대화 기록")]
    end

    subgraph CI["GitHub Actions (main push)"]
        T["테스트<br/>gradle test · pytest · node --test"] --> I["이미지 2개 빌드"] --> R["GHCR<br/>all4land_4 · all4land_4-ai-server"]
    end

    Browser -->|"POST /api/agent/chat/stream (세션·CSRF)"| Backend
    Backend -->|"POST /chat/stream + X-Internal-Token"| AI
    AI -->|"도구: GET /api/agent/**, /api/accommodations/search"| Backend
    AI -->|"HTTPS"| OpenAI
    Backend <-->|"JDBC"| DB
    R -->|"docker compose pull"| VM
    I -.->|"SSH 배포"| VM
```

```text
Browser --POST /api/agent/chat/stream--> backend (Spring, :8080 public as :80)
                                           |  login / CSRF / per-minute + daily limit
                                           |  SSE relay (bytes unchanged) + save Q/A (stream timeout 300s)
                                           |--POST /chat/stream + X-Internal-Token--> ai-server (:8000, internal only)
                                           |                                            |--HTTPS--> OpenAI API
                                           |<--GET /api/agent/** (tools)----------------|
                                           |--JDBC--> db (PostGIS, internal only)

CI: push main -> [test-spring | test-ai-server | test-js] -> image (backend, ai-server) -> GHCR -> SSH deploy -> compose pull + up
```

