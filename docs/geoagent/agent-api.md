# GeoAgent 공간 API 명세 (1일 차)

GeoAgent(Python + LangGraph AI 서버)의 도구(tool)가 HTTP로 호출하는 **읽기 전용** Spring REST API다.
AI 서버는 DB에 직접 붙지 않고 이 문서의 엔드포인트만 쓴다.

- Base URL: 로컬 `http://localhost:8080`, 배포 환경은 앱 주소와 같다.
- 모든 엔드포인트는 `GET`이며 로그인·토큰이 필요 없다. `POST/PUT/DELETE /api/agent/**`는 401/403으로 거부된다.
- DB가 연결된 기본 프로필(및 `layer-db`)에서만 동작한다. `map-only` 프로필에서는 `/api/agent/**`가 **404**를 반환한다
  (도구는 404를 "공간 데이터 서버 비활성"으로 처리하면 된다).
- 응답은 UTF-8 JSON. 값이 없으면 필드를 빼지 않고 `null`로 준다.
- 각 LSOA 결과에는 `lsoaCode`(예: `E01000001`)가, 자치구 결과에는 `borough`가 있다. 지도 강조는 이 값으로 한다.
  `lsoaCode`는 지도 GeoJSON(`/data/london-lsoa-themes.json`)의 `properties.code`, `borough`는 `properties.borough`와 같다.

## 오류 형식

| 상태 | 언제 | 본문 |
|---|---|---|
| 400 | 파라미터 형식·범위 오류, 모르는 정렬 기준·자치구 | `{"message": "알 수 없는 자치구입니다: 'Gotham'. 가능한 값: Barking and Dagenham, ..."}` |
| 404 | 없는 LSOA 코드 / `map-only` 프로필 | `{"message": "LSOA를 찾을 수 없습니다: E01999999"}` |

`message`는 사람이 읽는 한국어 문장이며, 정렬 기준·자치구 오류에는 **가능한 값 목록**이 들어 있다.
도구는 400의 `message`를 그대로 LLM에 돌려주면 LLM이 파라미터를 고쳐 다시 호출할 수 있다.

## 지표와 등급

| 응답 필드 | 등급 필드 | 의미 | 단위 |
|---|---|---|---|
| `medianPrice` | `priceLevel` | LSOA 안 Airbnb 숙소 총가격 중위값. **표본 5건 미만이면 `null`** (4,994개 중 약 4,270개가 `null`) | 데이터셋 총가격(통화·박수 불명, 상대 비교용) |
| `crimeRate` | `safetyLevel` | 연간 인구 1,000명당 기록 사건 수 (2024-01~12) | 건/1,000명/년 |
| `populationDensity` | `populationLevel` | 인구밀도 (ONS 2024 인구 / 면적) | 명/km² |
| `greenspacePercent` | `greenspaceLevel` | 면적 중 공공 녹지 비율 (근사값) | % |

- 등급은 모두 1~5 분위. 1=낮음 … 5=높음. **치안(`safetyLevel`)은 1=매우 안전 … 5=위험** (사건률이 높을수록 큰 값).
- 녹지 등급 1은 녹지 0%, 2~5는 양수값의 사분위다.
- 구간 경계값은 `GET /api/agent/indicators`로 얻는다.
- 치안 값은 안전을 보장하지 않는다. LLM 답변에서 "기록된 사건 기준"이라고 밝히는 것이 좋다.

---

## 1. `GET /api/agent/indicators` — 지표 설명

파라미터 없음. 지표 정의·단위·출처·등급 경계값을 준다. 에이전트 시작 시 한 번 읽어 시스템 프롬프트에 넣거나,
"3등급이 무슨 뜻이야?" 같은 질문에 쓴다.

```json
[
  {
    "key": "crimeRate",
    "field": "crimeRate",
    "levelField": "safetyLevel",
    "description": "연간 인구 1,000명당 경찰 기록 사건 수 (2024-01~2024-12)",
    "unit": "건/1,000명/년",
    "source": "data.police.uk, ONS 2024 인구",
    "breaks": [50.84, 73.57, 100.38, 147.06],
    "levelMeaning": "1=매우 안전 … 5=위험"
  }
]
```

`breaks`가 `[a, b, c, d]`이면 값 ≤ a → 1등급, ≤ b → 2, ≤ c → 3, ≤ d → 4, 그 위 → 5. 녹지는 경계가 3개(0%가 1등급)다.

---

## 2. `GET /api/agent/lsoas` — LSOA 순위·필터

모든 파라미터는 선택이며 주어진 조건만 AND로 적용한다.

| 파라미터 | 타입 | 설명 |
|---|---|---|
| `borough` | 문자열(반복 또는 쉼표 구분) | 자치구 이름. 대소문자 무시, 여러 개면 OR. 예: `borough=Camden,Islington` |
| `maxSafetyLevel` | 정수 1~5 | 치안 등급 상한. `2`면 1~2등급(안전한 편)만 |
| `maxCrimeRate` | 숫자 ≥ 0 | 사건률 상한 (건/1,000명) |
| `minMedianPrice`, `maxMedianPrice` | 숫자 ≥ 0 | 숙소 중위가격 범위. 지정하면 가격이 `null`인 LSOA는 빠진다 |
| `minGreenspacePercent` | 숫자 ≥ 0 | 녹지 비율 하한 (%) |
| `minPopulationDensity`, `maxPopulationDensity` | 숫자 ≥ 0 | 인구밀도 범위 (명/km²) |
| `hasPrice` | `true`/`false` | `true`면 숙소 중위가격이 있는 LSOA만 |
| `sort` | `crimeRate`(기본) · `medianPrice` · `populationDensity` · `greenspacePercent` | 정렬 기준. `crime_rate`, `CRIME_RATE`도 허용 |
| `order` | `asc` · `desc` | 생략 시 기준별 기본값: `crimeRate`·`medianPrice`는 `asc`(안전한/싼 순), `populationDensity`·`greenspacePercent`는 `desc`(조밀한/녹지 많은 순) |
| `limit` | 정수 1~50 | 기본 10 |

정렬값이 `null`인 LSOA(주로 가격)는 방향과 관계없이 **마지막**에 온다. 동률은 `lsoaCode` 순.

예: 치안 2등급 이하, 숙소 중위가격 300 이하, 녹지 5% 이상에서 녹지 많은 순 2개

`GET /api/agent/lsoas?maxSafetyLevel=2&maxMedianPrice=300&minGreenspacePercent=5&sort=greenspacePercent&limit=2`

```json
{
  "total": 27,
  "returned": 2,
  "sort": "greenspacePercent",
  "order": "desc",
  "items": [
    {
      "lsoaCode": "E01004016",
      "lsoaName": "Southwark 029B",
      "borough": "Southwark",
      "medianPrice": 48.92,
      "priceLevel": 1,
      "crimeRate": 54.46,
      "safetyLevel": 2,
      "populationDensity": 4373.65,
      "populationLevel": 1,
      "greenspacePercent": 60.78,
      "greenspaceLevel": 5
    },
    {
      "lsoaCode": "E01004610",
      "lsoaName": "Wandsworth 033C",
      "borough": "Wandsworth",
      "medianPrice": 152.21,
      "priceLevel": 2,
      "crimeRate": 49.88,
      "safetyLevel": 1,
      "populationDensity": 7280.57,
      "populationLevel": 2,
      "greenspacePercent": 48.26,
      "greenspaceLevel": 5
    }
  ]
}
```

- `total`: 조건에 맞는 전체 LSOA 수 (limit과 무관). `returned`: 이번에 준 개수.
- 지도 강조: `items[].lsoaCode` 목록을 그대로 쓴다.

---

## 3. `GET /api/agent/lsoas/{lsoaCode}` — LSOA 상세

`lsoaCode`는 `E0` + 숫자 7자리 (대소문자·앞뒤 공백 무시). 형식이 아니면 400, 없으면 404.

`GET /api/agent/lsoas/E01000001`

```json
{
  "lsoaCode": "E01000001",
  "lsoaName": "City of London 001A",
  "borough": "City of London",
  "areaKm2": 0.130,
  "population": 2172,
  "populationDensity": 16714.38,
  "populationLevel": 5,
  "crimeCount": 175,
  "crimeRate": 80.57,
  "safetyLevel": 3,
  "medianPrice": null,
  "priceSampleCount": 3,
  "priceLevel": null,
  "greenspacePercent": 3.69,
  "greenspaceLevel": 3,
  "listingCount": 3
}
```

- `priceSampleCount`: 중위가격 계산에 쓴 숙소 표본 수 (5 미만이면 `medianPrice`가 `null`).
- `listingCount`: DB `accommodations`에서 이 LSOA에 연결된 숙소 수 (숙소 검색 결과 수와 같은 기준).

---

## 4. `GET /api/agent/boroughs` — 자치구 요약

| 파라미터 | 설명 |
|---|---|
| `borough` | 특정 자치구만 (반복·쉼표 구분, 대소문자 무시). 생략 시 33개 전체 |
| `sort` | `crimeRate`(기본) · `medianPrice` · `populationDensity` · `greenspacePercent` · `listingCount` · `borough` |
| `order` | `asc`/`desc`. 기본: `crimeRate`·`medianPrice`·`borough`는 `asc`, 나머지는 `desc` |
| `limit` | 1~자치구 수. 기본 전체 |

집계 방식 (지도 순위·`docs/custom-layer-ranking.md`와 같은 규칙):

- `crimeRate` = 자치구 LSOA **사건 수 합 / 인구 합 × 1,000**. LSOA 사건률의 단순 평균이 아니다. 인구가 0인 LSOA는 분자·분모에서 함께 뺀다.
- `safetyLevel` = 위 사건률을 LSOA와 같은 치안 구간(`/indicators`의 `breaks`)으로 등급화. 지도 "여행지 순위"의 자치구 등급과 같다.
- `populationDensity` = 인구 합 / 면적 합.
- `greenspacePercent` = LSOA 면적 가중 평균 녹지 비율.
- `medianPrice` = 자치구 안 **숙소 전체 가격의 중위값** (LSOA 중위값들의 중위값이 아님). 숙소가 없으면 `null`.
- `listingCount` = 자치구 안 숙소 수.

`GET /api/agent/boroughs?borough=Camden`

```json
{
  "total": 1,
  "returned": 1,
  "sort": "crimeRate",
  "order": "asc",
  "items": [
    {
      "borough": "Camden",
      "lsoaCount": 130,
      "population": 216943,
      "crimeCount": 50970,
      "crimeRate": 234.95,
      "safetyLevel": 5,
      "populationDensity": 9954.71,
      "greenspacePercent": 19.43,
      "listingCount": 612,
      "medianPrice": 185.00
    }
  ]
}
```

(`listingCount`, `medianPrice`는 적재된 숙소 데이터에 따라 달라지는 예시 값이다.)

---

## 5. `GET /api/accommodations/search` — 숙소 검색 (기존 API 재사용)

화면이 쓰는 기존 API를 그대로 쓴다. 에이전트용으로 `lsoaCode`, `borough` 필터와 응답의 `lsoaCode` 필드만 추가했다.
나머지 파라미터는 README의 "숙소 검색" 표와 같다.

| 파라미터 | 설명 |
|---|---|
| `lsoaCode` | **(추가)** LSOA 코드 정확히 일치. 예: `E01004016` |
| `borough` | **(추가)** 자치구 정확히 일치 (대소문자 무시). 예: `Camden` |
| `keyword` | 숙소 이름·LSOA 이름 부분 일치 |
| `roomType` | `ENTIRE_HOME` / `PRIVATE_ROOM` / `SHARED_ROOM` |
| `minPrice`, `maxPrice` | 총가격 범위 |
| `guests`, `minBedrooms` | 최대 인원·침실 수 하한 |
| `superhostOnly` | `true`면 슈퍼호스트만 |
| `maxSafetyLevel` | 치안 등급 상한 1~5 |
| `minSatisfaction` | 만족도 하한 0~100 |
| `sort` | `PRICE_ASC`(기본) `PRICE_DESC` `SATISFACTION_DESC` `CITY_CENTER_ASC` `METRO_ASC` (대문자 그대로) |
| `page`, `size` | 0부터, `size` 기본 30·최대 100. 에이전트는 `size=5~10` 권장 |

`GET /api/accommodations/search?lsoaCode=E01004016&maxPrice=100&size=2`

```json
{
  "total": 9,
  "page": 0,
  "size": 2,
  "hasNext": true,
  "items": [
    {
      "id": 1234,
      "name": "Southwark · 개인실 · 침실 1개",
      "roomType": "PRIVATE_ROOM",
      "priceTotal": 41.50,
      "latitude": 51.4501,
      "longitude": -0.0712,
      "maxGuests": 2,
      "bedrooms": 1,
      "cleanlinessScore": 9.0,
      "satisfactionScore": 93.0,
      "isSuperhost": false,
      "distanceCityCenterKm": 6.1,
      "distanceMetroKm": 0.8,
      "dayType": "weekday",
      "lsoaCode": "E01004016",
      "lsoaName": "Southwark 029B",
      "safetyLevel": 2,
      "rank": null,
      "favorited": false
    }
  ]
}
```

- 숙소 이름은 실제 이름이 아니라 `자치구 · 방 유형 · 침실 수`로 만든 값이다.
- 지도 강조는 `items[].latitude/longitude`(마커) 또는 `items[].lsoaCode`(구역).
- 이 API는 `/api/agent/**` 밖이라 형식 오류 시 메시지가 한국어 검증 문구다(`{"message": ...}`).

---

## 에이전트 도구 후보 (2일 차)

| 도구 이름 후보 | 호출 | 한 줄 설명 (LLM에게 줄 description) |
|---|---|---|
| `get_indicator_definitions` | `GET /api/agent/indicators` | 가격·치안·인구밀도·녹지 지표의 의미, 단위, 1~5 등급 경계값을 알려준다. |
| `search_lsoas` | `GET /api/agent/lsoas` | 런던 LSOA(소지역)를 치안 등급·사건률·숙소 중위가격·녹지 비율·인구밀도·자치구 조건으로 거르고 한 지표로 정렬해 상위 N개를 돌려준다. |
| `get_lsoa_detail` | `GET /api/agent/lsoas/{lsoaCode}` | LSOA 코드 하나의 모든 지표(인구, 사건 수, 사건률, 가격, 녹지, 숙소 수)를 돌려준다. |
| `summarize_boroughs` | `GET /api/agent/boroughs` | 런던 33개 자치구별 사건률(사건 합/인구 합), 치안 등급, 인구밀도, 녹지 비율, 숙소 수·중위가격을 비교·정렬한다. |
| `search_accommodations` | `GET /api/accommodations/search` | 숙소(Airbnb)를 LSOA 코드·자치구·가격·방 유형·인원·치안 등급 등으로 검색한다. |

권장 흐름: `summarize_boroughs`로 자치구를 좁힘 → `search_lsoas(borough=...)`로 동네 후보 → `get_lsoa_detail`로 확인
→ `search_accommodations(lsoaCode=...)`로 숙소. 지도에 강조할 `lsoaCode` 목록은 마지막 단계 결과에서 모은다.

LLM용 파라미터 스키마 작성 팁:

- `sort`는 enum으로 고정하고(`crimeRate`, `medianPrice`, `populationDensity`, `greenspacePercent`), `order`는 생략 가능하게 둔다.
- "안전한" → `maxSafetyLevel=2` 또는 `sort=crimeRate`, "조용한/한적한" → `sort=populationDensity&order=asc`,
  "공원 많은" → `sort=greenspacePercent` 또는 `minGreenspacePercent`.
- 가격 조건이 있으면 중위가격이 없는 LSOA가 빠져 결과가 크게 줄어든다(가격 있는 LSOA는 약 720개). `total`이 0이면 가격 조건을 먼저 완화하도록 안내한다.

## DB 구성 (참고)

- `safety_zones`: LSOA 경계·이름·인구·사건 수·사건률·치안 등급 (기존).
- `lsoa_indicators` (신규): `lsoa_code`(PK, `safety_zones.lsoa_code`와 1:1) · `borough` · `area_km2` · 숙소 중위가격/표본 수/등급 ·
  인구밀도/등급 · 녹지 비율/등급. DDL은 `src/main/resources/db/lsoa-indicators.sql`.
- `LsoaIndicatorDataLoader`(`!map-only`)가 시작 시 `CREATE TABLE IF NOT EXISTS`를 실행하고, 테이블이 비어 있을 때만
  `london-lsoa-themes.json`에서 4,994건을 적재한다(`ON CONFLICT DO NOTHING`이라 재실행 안전).
- JPA 엔티티가 아니므로 `ddl-auto: update`(기본)·`validate`(`layer-db`) 어느 쪽에서도 스키마 검증에 영향이 없다.
  수동 관리 DB에 미리 만들고 싶으면 위 SQL 파일을 그대로 실행하면 된다.
- 원본 JSON을 교체한 뒤 지표를 다시 적재하려면 `TRUNCATE lsoa_indicators;` 후 재시작한다.

## 테스트

- `AgentQueryServiceTests`, `AgentControllerTests`: DB 없이 검증·정렬·집계 규칙·파라미터 바인딩.
- `AgentApiMapOnlyIntegrationTests`: `map-only`에서 앱이 뜨고 `/api/agent/**`가 404, 쓰기 메서드는 거부.
- `AgentPostgresQueryTests` (opt-in, PostGIS 불필요): 자체 스키마에 실제 GeoJSON을 적재해 SQL과 자치구 사건률이
  지도(`RegionCatalog`)와 일치하는지 확인한다.

  ```bash
  AGENT_DB_TEST_URL=jdbc:postgresql://localhost:5433/all4land AGENT_DB_TEST_USER=... AGENT_DB_TEST_PASSWORD=... \
    ./gradlew test --tests '*AgentPostgresQueryTests'
  ```
