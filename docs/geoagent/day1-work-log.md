# GeoAgent 1일 차 작업 내역

- 날짜: 2026-12-03
- 브랜치: `jaewon3640/geoagent-day1` (`C:/Users/admin/Desktop/All4Land_4`에 체크아웃되어 있음. main으로 돌아가려면 `git switch main`)
- 상태: 커밋 4개 + 커밋 안 된 테스트 수정 6개 파일, **push·PR 안 함**, 전체 테스트 통과
- 전체 계획: GeoAgent 9일 계획(Python + LangGraph AI 서버, LLM은 OpenAI API) 중 1일 차 = Spring 쪽 준비

## 목표

2일 차부터 만들 Python 에이전트가 **DB에 직접 붙지 않고** 호출할 수 있는 읽기 전용 공간 API를 Spring에 만든다.
그 전제로, 지금까지 JSON 파일에만 있던 LSOA 지표를 DB에 넣는다.

```
Python AI 서버 (2일 차~)          Spring Boot (1일 차)                    PostGIS
┌──────────────────┐  HTTP GET  ┌──────────────────────────┐  JDBC  ┌──────────────────┐
│ LangGraph 에이전트 │──────────▶│ /api/agent/**  (읽기 전용) │──────▶│ lsoa_indicators  │ ← 새 표
│  도구(tool) 호출   │           │ /api/accommodations/search│       │ safety_zones     │
└──────────────────┘           └──────────────────────────┘       │ accommodations   │
                                                                     └──────────────────┘
```

## 커밋

| 커밋 | 내용 |
| --- | --- |
| `b68b4a9` feat | LSOA 주제도 지표를 `lsoa_indicators` 표에 적재 |
| `f4fe516` feat | GeoAgent용 읽기 전용 공간 API 추가 |
| `3e5c6a8` test | 서비스·컨트롤러·map-only·PostgreSQL 테스트 추가 |
| `301bfed` docs | 공간 API 명세 `docs/geoagent/agent-api.md` 추가 |

변경 규모: 파일 28개, +1,717 / −7 줄

## 1. LSOA 지표 DB 적재

- **새 표 `lsoa_indicators`** (`src/main/resources/db/lsoa-indicators.sql`)
  - `lsoa_code`가 기본키이며 `safety_zones`와 1:1
  - 자치구, 면적, 숙소 중위가격 + 표본 수, 인구밀도, 녹지 비율, 각 지표의 1~5 등급
- **적재기 `LsoaIndicatorDataLoader`**: 앱 시작 시 `CREATE TABLE IF NOT EXISTS`, 표가 비어 있을 때만 `london-lsoa-themes.json`에서 4,994개 LSOA를 넣음 (`ON CONFLICT DO NOTHING`, 재실행 안전)
- **왜 `safety_zones`를 늘리지 않았나**: JPA 엔티티가 아닌 별도 표라서 기본 프로필(`ddl-auto: update`)과 `layer-db`(`validate`) 어느 쪽에도 영향이 없고, 기존 `SafetyZone` 엔티티와 쿼리를 건드리지 않음

## 2. 에이전트용 공간 API (`GET`만 허용)

| 엔드포인트 | 용도 | 도구 이름 후보 |
| --- | --- | --- |
| `GET /api/agent/indicators` | 지표 정의·단위·출처·등급 경계값 | 지표 설명 |
| `GET /api/agent/lsoas` | LSOA 필터·정렬 (자치구, 치안 등급·사건률, 중위가격 범위, 최소 녹지 비율, 인구밀도 범위, 가격 있는 곳만 / 정렬: 사건률·가격·인구밀도·녹지, 최대 50개) | LSOA 찾기 |
| `GET /api/agent/lsoas/{lsoaCode}` | LSOA 하나의 모든 지표 | LSOA 상세 |
| `GET /api/agent/boroughs` | 자치구별 요약 (사건률 = 사건 수 합 / 인구 합 × 1,000) | 자치구 비교 |
| `GET /api/accommodations/search` (기존) | `lsoaCode`, `borough` 필터 추가, 응답에 `lsoaCode` 추가 | 숙소 검색 |

- 모든 결과에 `lsoaCode`(자치구 결과는 `borough`)가 있어 지도 GeoJSON의 `properties.code`로 바로 강조 가능
- 400 오류 메시지에 가능한 값 목록이 들어 있어, LLM이 받아서 파라미터를 고쳐 다시 호출할 수 있음
- `SecurityConfig`: `/api/agent/**`는 GET만 허용, 다른 메서드는 거부. 내부 토큰을 붙일 자리는 TODO로 남김
- `map-only` 프로필에서는 `/api/agent/**`가 404

## 3. 테스트

| 구분 | 결과 |
| --- | --- |
| 새 테스트 17개 | 모두 통과 |
| 실제 PostgreSQL 17 테스트 (`AgentPostgresQueryTests`, `AGENT_DB_TEST_URL` 있을 때만) | 실제 themes JSON 적재 후 자치구 33곳 사건률·등급이 기존 `RegionCatalog`와 일치 |
| 전체 `./gradlew test` (수정 후) | **53개 실행, 0개 실패**, 2개 건너뜀 (DB가 있을 때만 도는 테스트) |
| 기존 실패 7개 | 로그인 기능 추가(`a1d40cb`) 이후 테스트가 따라가지 못한 것. 앱 버그 아님 → **테스트만 수정**, 보안 설정·앱 코드는 그대로 |

### 기존 실패 7개 원인과 수정

| 테스트 | 원인 | 수정 |
| --- | --- | --- |
| 지도 페이지 | 지도가 `/`에서 `/map`으로 옮겨졌고, `/custom-layers`는 `/map?menu=custom-layer`로 리다이렉트됨 | 새 주소 기준으로 기대값 변경 |
| 레이어 순위 | CSRF 토큰 없이 POST → 403 (실제 화면은 `csrf.js`로 토큰을 보냄) | 화면처럼 토큰을 읽어 보내는 테스트 도우미 `BrowserSession` 추가 |
| 레이어 저장 | 로그인 없이 호출 → 401 (이제 로그인 필수) | 테스트 전용 사용자 `TestLoginUser`로 로그인 후 호출 |

비로그인 401, CSRF 없는 POST 403, `/`가 첫 화면을 보여주는지도 함께 검증하도록 추가했다.
숙소 검색의 `lsoaCode`·`borough` 필터 테스트 `AccommodationLocationFilterTests`도 추가했다.

### 커밋 안 된 파일 (오너가 직접 커밋)

- 수정: `src/test/java/com/example/AllForLand_SideProj/MapPageIntegrationTests.java`, `LayerRankingIntegrationTests.java`, `LayerStorageIntegrationTests.java`
- 새 파일: `src/test/java/com/example/AllForLand_SideProj/BrowserSession.java`, `TestLoginUser.java`, `domain/accommodation/service/AccommodationLocationFilterTests.java`

## 4. 코드 상세 설명

경로의 `…/`는 `src/main/java/com/example/AllForLand_SideProj/`를 줄인 것이다.

### 4-1. 전체 흐름

```
[앱 시작]
  LsoaIndicatorDataLoader.run()
    ├─ db/lsoa-indicators.sql 실행 (CREATE TABLE IF NOT EXISTS)
    ├─ SELECT COUNT(*) → 0이면
    └─ london-lsoa-themes.json 읽기 → 4,994행 batchUpdate

[요청]  GET /api/agent/lsoas?borough=Camden&minGreenspacePercent=10&sort=crimeRate
  SecurityConfig        GET /api/agent/** 허용 (다른 메서드는 denyAll)
  AgentController       쿼리 문자열 → AgentLsoaQuery 레코드로 바인딩
  AgentQueryService     입력 검증·정규화 (자치구 이름, 정렬 기준, limit, 범위)
                        → LsoaSearchCriteria (검증 끝난 값만 담은 레코드)
  AgentLsoaRepository   safety_zones JOIN lsoa_indicators 로 SQL 조립·실행
  GlobalExceptionHandler  IllegalArgumentException → 400, NoSuchElementException → 404 (기존 핸들러 재사용)
```

계층별 책임을 나눈 이유: **검증은 서비스, SQL은 리포지토리**에만 둔다. 그래서 리포지토리는 검증된 값만 받고, 서비스 테스트는 DB 없이 목(mock) 리포지토리로 돌릴 수 있다.

### 4-2. 데이터 적재 — `…/domain/lsoa/init/LsoaIndicatorDataLoader.java`

- `ApplicationRunner`라서 앱이 뜬 직후 한 번 실행된다. `@Profile("!map-only")`로 DB 없는 모드에서는 빠지고, `@Order(1)`로 다른 로더보다 먼저 돈다.
- 처리 순서:
  1. `createSchema()`: `src/main/resources/db/lsoa-indicators.sql`을 읽어 그대로 실행한다. `CREATE TABLE IF NOT EXISTS`, `CREATE INDEX IF NOT EXISTS`라서 몇 번 돌려도 안전하다.
  2. `SELECT COUNT(*) FROM lsoa_indicators`가 0보다 크면 바로 끝낸다 (이미 적재됨).
  3. `load()`: GeoJSON의 `features[].properties`에서 `code`, `borough`, `areaKm2`, `accommodationMedianPrice`, `accommodationSampleCount`, `accommodationLevel`, `populationDensity`, `populationLevel`, `greenspacePercent`, `greenspaceLevel`을 꺼내 `Object[]` 행 목록을 만든다. 경계(geometry)는 읽지 않는다.
  4. `jdbcTemplate.batchUpdate(INSERT_SQL, rows)`로 한 번에 넣는다. SQL 끝의 `ON CONFLICT (lsoa_code) DO NOTHING` 덕분에 중간에 일부만 들어간 상태에서 다시 돌아도 중복 오류가 나지 않는다.
- 값이 숫자가 아니면(`null`) 그대로 `NULL`로 넣는다 (`decimal()`, `integer()` 헬퍼). 숙소 표본 5건 미만 LSOA의 중위가격이 이렇게 `NULL`이 된다.
- 코드나 자치구가 비어 있는 feature는 건너뛴다.

**표 구조 — `src/main/resources/db/lsoa-indicators.sql`**

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `lsoa_code` | VARCHAR(10) PK | `safety_zones.lsoa_code`와 1:1 |
| `borough` | VARCHAR(50) | 자치구 (인덱스 `ix_lsoa_indicators_borough`) |
| `area_km2` | NUMERIC(8,3) | 면적 |
| `accommodation_median_price` / `_sample_count` / `_level` | NUMERIC / INT / SMALLINT | 숙소 중위가격·표본 수·등급 |
| `population_density` / `population_level` | NUMERIC / SMALLINT | 인구밀도·등급 |
| `greenspace_percent` / `greenspace_level` | NUMERIC(5,2) / SMALLINT | 녹지 비율·등급 |
| `loaded_at` | TIMESTAMP | 적재 시각 |

JPA 엔티티로 만들지 않고 `JdbcTemplate`로 다루는 이유: 엔티티로 만들면 `layer-db` 프로필의 `ddl-auto: validate`가 표 구조를 검사하고, 기본 프로필의 `update`가 컬럼을 마음대로 바꿀 수 있다. 엔티티가 아니면 두 설정 어디에도 걸리지 않는다.

### 4-3. 컨트롤러 — `…/domain/agent/controller/AgentController.java`

- `@RestController @RequestMapping("/api/agent") @Profile("!map-only")`
- 메서드 4개는 서비스 호출만 한다. 쿼리 파라미터는 `@RequestParam`을 하나하나 쓰지 않고 레코드(`AgentLsoaQuery`, `AgentBoroughQuery`)로 한 번에 받는다.
- `map-only`에서는 이 빈 자체가 없어서 `/api/agent/**`가 404가 된다.

| 메서드 | 주소 | 반환 DTO |
| --- | --- | --- |
| `indicators()` | `/indicators` | `List<IndicatorInfo>` |
| `searchLsoas(AgentLsoaQuery)` | `/lsoas` | `LsoaSearchResponse` (total, returned, sort, order, items) |
| `lsoa(String)` | `/lsoas/{lsoaCode}` | `LsoaDetail` |
| `boroughs(AgentBoroughQuery)` | `/boroughs` | `BoroughSummaryResponse` |

### 4-4. 서비스 — `…/domain/agent/service/AgentQueryService.java`

`@Transactional(readOnly = true)`인 읽기 전용 서비스. 입력 검증과 집계 규칙이 모두 여기 있다.

**`searchLsoas()` — LSOA 찾기**
1. `limit` 기본 10, 1~50 밖이면 400.
2. `AgentLsoaSort.parse(sort)`: `crimeRate`, `CRIME_RATE`, `crime_rate`를 모두 같은 값으로 받아들인다 (밑줄·하이픈 제거 후 소문자 비교). 모르는 값이면 "가능한 값: crimeRate, medianPrice, …" 메시지로 400.
3. `order`가 없으면 기준별 기본 방향: 사건률·가격은 오름차순(안전한/싼 순), 인구밀도·녹지는 내림차순(많은 순).
4. 범위 검증: `maxSafetyLevel` 1~5, 숫자는 0 이상, `min…`이 `max…`보다 크면 400.
5. `resolveBoroughs()`: `"camden, ISLINGTON"`처럼 대소문자가 섞이거나 쉼표로 이어 쓴 값을 실제 자치구 이름 `["Camden", "Islington"]`으로 바꾼다. 자치구 목록은 DB에서 한 번 읽어 `boroughCache`에 둔다. 모르는 이름이면 가능한 자치구 전체 목록을 담아 400.
6. 검증이 끝난 값으로 `LsoaSearchCriteria`를 만들어 리포지토리에 넘긴다.

**`lsoaDetail()` — LSOA 상세**: 코드를 대문자로 바꾸고 정규식 `^E0\d{7}$`로 형식을 검사한다 (아니면 400). 없으면 `NoSuchElementException` → 404.

**`boroughs()` — 자치구 비교**
- 리포지토리의 자치구 합계(`BoroughAggregate`)를 받아 `summarize()`로 지표를 계산한 뒤 메모리에서 정렬한다 (자치구가 33개뿐이라 SQL 정렬이 필요 없다).
- `summarize()`의 계산식:
  - 사건률 = 사건 수 합 × 1000 / 인구 합 (LSOA 사건률의 단순 평균이 아님 → 지도 순위·`RegionCatalog`와 같은 방식)
  - 치안 등급 = `ThemeIndicatorMetadata.safetyLevel(사건률)` (지도와 같은 구간값)
  - 인구밀도 = 인구 합 / 면적 합
  - 녹지 비율 = Σ(녹지 비율 × 면적) / 면적 합 (면적 가중 평균)
- 정렬 기준은 내부 enum `BoroughSort` (사건률·가격·인구밀도·녹지·숙소 수·이름). 값이 `null`인 자치구는 방향과 관계없이 맨 뒤(`nullsLast`), 같으면 이름순.

**`indicators()`**: 지표 4개의 설명·단위·출처와, GeoJSON `metadata`에서 읽은 등급 경계값(`breaks`)을 돌려준다.

### 4-5. 리포지토리 — `…/domain/agent/service/AgentLsoaRepository.java`

`NamedParameterJdbcTemplate`로 SQL을 직접 쓴다. 모든 쿼리의 기본 형태:

```sql
FROM safety_zones z
JOIN lsoa_indicators i ON i.lsoa_code = z.lsoa_code
```

치안(사건 수·사건률·등급·인구)은 기존 `safety_zones`에서, 나머지 지표는 새 `lsoa_indicators`에서 가져온다. 경계(geometry) 컬럼은 읽지 않아서 응답이 가볍다.

**`search()`**
- 값이 들어온 조건만 `WHERE`에 붙인다 (`condition()` 헬퍼). 값은 모두 `:이름` 바인딩 파라미터로 넣는다.
- `COUNT(*) OVER () AS total_matched`: 윈도 함수로 **LIMIT 전 전체 일치 건수**를 같은 쿼리에서 함께 구한다 (쿼리 두 번 안 돌림).
- `ORDER BY <정렬 컬럼> ASC|DESC NULLS LAST, z.lsoa_code`: 값이 없는 LSOA는 맨 뒤, 같은 값이면 코드순으로 결과 순서를 고정한다.
- **SQL 인젝션 방지**: 정렬 컬럼은 문자열로 이어 붙이지만, 그 값은 사용자 입력이 아니라 `AgentLsoaSort` enum에 박아 둔 상수(`z.crime_rate`, `i.accommodation_median_price` 등)뿐이다.

**`findDetail()`**: 한 LSOA의 모든 지표에, 서브쿼리로 그 LSOA 안 숙소 수(`listing_count`)를 더한다.

**`boroughAggregates()`** — CTE 두 개로 자치구 합계를 만든다.
- `zone`: 자치구별 LSOA 수, 인구 합, 사건 수 합, 면적 합, 녹지×면적 합. 인구가 0 이하인 LSOA는 `FILTER (WHERE z.population > 0)`로 분자·분모에서 함께 뺀다.
- `listing`: 자치구별 숙소 수와 `percentile_cont(0.5)`로 구한 숙소 가격 중위값.
- 두 CTE를 `LEFT JOIN`해서 숙소가 없는 자치구도 빠지지 않게 한다.

### 4-6. 지표 메타데이터 — `…/domain/agent/service/ThemeIndicatorMetadata.java`

- 앱 시작 때 themes JSON에서 `metadata.indicators`만 읽어 보관하고, 경계 데이터는 버린다.
- `breaks(지표)`: 등급 경계값 목록.
- `safetyLevel(사건률)`: 경계값 4개를 넘을 때마다 등급을 1씩 올려 1~5를 매긴다. 기존 `RegionCatalog`와 같은 규칙이라, 자치구 등급이 지도·여행지 순위 화면과 같게 나온다 (PostgreSQL 테스트로 33개 자치구 모두 일치 확인).

### 4-7. 기존 코드 변경

**숙소 검색 — `AccommodationSearchRequest`, `AccommodationService`, `AccommodationResponse`**
- 요청 필드 2개 추가:
  - `lsoaCode`: `@Pattern("^[Ee]0\d{7}$")`로 형식 검사, 대문자로 바꿔 `safetyZone.lsoaCode`와 정확히 비교.
  - `borough`: `@Size(max = 50)`. `safety_zones`에는 자치구 컬럼이 없지만 LSOA 이름이 `Camden 001A`처럼 "자치구 + 공백 + 번호" 형식이라, `lower(lsoaName) LIKE 'camden %'` 접두어 비교로 판별한다. 입력의 `%`, `_`는 `escapeLike()`로 이스케이프한다.
- 응답에 `lsoaCode` 필드 추가 → 에이전트가 숙소 결과를 지도 구역과 바로 연결할 수 있다.

**보안 — `…/global/config/SecurityConfig.java`** (4줄 추가)

```java
.requestMatchers(HttpMethod.GET, "/api/agent/**").permitAll()
.requestMatchers("/api/agent/**").denyAll()
```

GET은 로그인 없이 허용하고, 같은 경로의 POST·PUT·DELETE는 모두 거부한다. 나중에 AI 서버 전용으로 좁힐 때 내부 토큰 필터(예: `X-Agent-Token` 헤더)를 붙일 자리를 TODO 주석으로 남겼다.

### 4-8. 테스트 코드

| 파일 | 검증 내용 | DB 필요 |
| --- | --- | --- |
| `AgentQueryServiceTests` | 입력 검증(범위·limit·정렬·자치구 정규화), 자치구 사건률·밀도·녹지 계산, null 정렬 | 아니오 (목 리포지토리) |
| `AgentControllerTests` | 주소·파라미터 바인딩, 400/404 응답 형식 | 아니오 |
| `AgentApiMapOnlyIntegrationTests` | `map-only`에서 404, 쓰기 메서드 거부 | 아니오 |
| `AgentPostgresQueryTests` | 실제 PostgreSQL 17에 themes JSON 적재 후 SQL 결과, 33개 자치구 사건률·등급이 `RegionCatalog`와 일치 | 예 (`AGENT_DB_TEST_URL` 있을 때만) |
| `AccommodationLocationFilterTests` (커밋 전) | `lsoaCode` 대문자 정규화·정확 일치, `borough` 접두어·이스케이프, 빈 값 무시, 형식 검증, 응답 `lsoaCode` | 아니오 |
| `BrowserSession` (커밋 전, 도우미) | 세션 쿠키 유지 + 지도 페이지 meta 태그에서 CSRF 토큰을 읽어 쓰기 요청에 넣음 (`csrf.js`와 같은 방식), 폼 로그인 | — |
| `TestLoginUser` (커밋 전, 도우미) | `map-only`용 테스트 전용 메모리 사용자. 앱의 `PasswordEncoder`로 비밀번호를 인코딩해 실제 보안 규칙 그대로 로그인 검증 | — |

## 남은 점 / 2일 차에 알아야 할 것

- 실제 PostGIS로 앱 전체를 띄워 보지는 못함 (워커 환경에 Docker 없음)
- 숙소 중위가격은 표본 5건 이상인 약 720개 LSOA에만 있음 → 가격 조건을 걸면 결과가 크게 줄어듦
- `map-only` 프로필(`run.sh`)에는 로그인 화면과 DB 사용자가 없어서 개인 레이어 저장·불러오기를 아예 쓸 수 없음 (순위 계산만 됨). 앱 동작이라 바꾸지 않았고 오너 판단이 필요
- 지금은 GitHub에 올리지 않음. 커밋은 오너가 직접 함
