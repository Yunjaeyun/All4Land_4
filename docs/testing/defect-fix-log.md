# 결함 수정 기록 — 테스트에서 찾은 결함 6건

- 날짜: 2026-12-04 · 브랜치 `jaewon3640/geoagent-day1` · 커밋 **하지 않음** (오너가 직접 커밋)
- 근거: [test-report.md](test-report.md) 4장(결함 설명)·8장(고친 뒤 켤 테스트), [test-summary.md](test-summary.md) 3장
- 확인 방법: 서버·Docker·DB·실제 OpenAI 없이 **테스트 프레임워크 안에서만** (JUnit + MockMvc, pytest, `node --test`). 바꾼 부분 테스트를 먼저 돌리고 전체 스위트는 마지막에 한 번.
- 고침은 최소한으로: 결함과 관계없는 리팩터링은 하지 않았다.

## 0. 한눈에 보기

| ID | 심각도 | 고친 파일 | 한 줄 | 켠 테스트 |
| --- | --- | --- | --- | --- |
| R-2 | 중간 | `RestaurantCreateRequest.java`, `GlobalExceptionHandler.java` | 위도·경도·평점 소수 자릿수 상한(`@Digits`) + `ArithmeticException` → 400 | `expected_hugeExponentValuesAreRejected` |
| B-3 | 중간 | `static/js/agent-chat/markdown.js` | 제목 줄을 정규식 하나 대신 "앞은 선형 정규식, 뒤는 직접 자르기"로 | "expected: heading parsing stays linear" |
| B-1 | 낮음 | `ai-server/geoagent/tools.py`, `spatial_client.py` | `lsoaCode` 형식 `^E0[0-9]{7}$` + 경로 조각 인코딩 | `test_expected_lsoa_code_outside_the_format_is_rejected_without_a_request` |
| B-2 | 낮음 | `ai-server/geoagent/orchestrator.py` | 위임 `task` 1000자 초과 → `invalid_parameters` | `test_expected_overlong_task_is_rejected_as_invalid_parameters` |
| R-1 | 낮음 | `RestaurantCreateRequest.java` | 이름·주소에 보이는 글자 1개 이상 (`@Pattern`) | `expected_invisibleCharacterOnlyNameIsRejected` |
| B-4 | 낮음 | `AgentChatTurn.java` | 제목·history를 코드 포인트 기준으로 자르기 | `expected_titleNeverEndsWithAHalfCharacter` |

**전체 회귀 (수정 후 1회)**

| 스위트 | 명령 | 실행 | 통과 | 실패 | 건너뜀 |
| --- | --- | --- | --- | --- | --- |
| Spring | `./gradlew test` | 163 | 160 | **0** | 3 (DB 필요: `AgentPostgresQueryTests`, `AgentConversationPostgresTests`, `LayerPostgisRepositoryTests`) |
| ai-server | `.venv/Scripts/python -m pytest` | 150 | 150 | **0** | 0 (xfail 0) |
| JS | `node --test src/test/js/*.test.cjs` | 68 | 68 | **0** | 0 |
| **합계** | | **381** | 378 | **0** | 3 — 결함 때문에 건너뛴 테스트 0 (수정 전 358개, 건너뜀·xfail 9) |

---

## 1. R-2 (중간) — 지수 표기 숫자로 500·CPU 소모

**원인**: 위도·경도·평점은 `@DecimalMin/@DecimalMax` 범위만 봤다. `1E-999999999`는 0에 아주 가까워 범위를 통과하고,
서비스의 `setScale(8, HALF_UP)`이 10^999999991을 계산하려다 `ArithmeticException`(처리기 없음 → 500)을 내거나,
지수가 조금 작으면 계산을 끝까지 해서 요청 하나가 수십 초 CPU를 썼다.

**고친 코드** — `src/main/java/.../restaurant/dto/RestaurantCreateRequest.java:21,26,34,45`

```java
// 전
@DecimalMin("-90") @DecimalMax("90")
BigDecimal latitude,
...
@DecimalMax(value = "5.0", message = "평점은 0~5 사이로 입력해 주세요.")
BigDecimal rating

// 후
@DecimalMin("-90") @DecimalMax("90")
@Digits(integer = 3, fraction = COORDINATE_FRACTION, message = "위도 형식이 올바르지 않습니다.")   // 경도도 같음
BigDecimal latitude,
...
@DecimalMax(value = "5.0", message = "평점은 0~5 사이로 입력해 주세요.")
@Digits(integer = 1, fraction = 2, message = "평점은 소수 둘째 자리까지 입력해 주세요.")
BigDecimal rating
...
static final int COORDINATE_FRACTION = 30;
```

안전망 — `src/main/java/.../global/exception/GlobalExceptionHandler.java:56-60`

```java
@ExceptionHandler(ArithmeticException.class)
@ResponseStatus(HttpStatus.BAD_REQUEST)
public Map<String, String> handleArithmetic(ArithmeticException e) {
    return Map.of("message", "입력값의 형식이 올바르지 않습니다.");
}
```

**보고서 제안과 다른 점 — 위도·경도 소수 자릿수 8 → 30**: 화면 `restaurant.js:325-326`은 `picked.lat()`·`picked.lng()`(JS double)를
반올림 없이 보낸다. `51.50735091234567`처럼 소수 14자리 이상이 보통이고, 그리니치 근처 경도는 `-0.0000012345678901234567`처럼 22자리까지 나온다.
`fraction = 8`이면 **정상적인 지도 클릭 등록이 400**이 된다. 서비스가 8자리로 반올림하는 원래 설계를 살리려고 상한을 30으로 했다.
30자리를 8자리로 반올림하는 비용은 무시할 수준이다(테스트로 확인). 평점은 화면 입력이 `step="0.1"`이라 제안대로 2자리.

`@Digits` 검사는 `BigDecimal`의 `precision()`·`scale()`만 보므로 `1E-999999999`도 즉시 거부된다(scale 999,999,999 > 30).

**확인한 테스트**

| 테스트 | 무엇을 |
| --- | --- |
| `RestaurantCreateRequestValidationTests.expected_hugeExponentValuesAreRejected` | (켬) `1E-600000000` 위도·평점 거부 |
| `…r2_hugeExponentValuesAreRejectedByDigits` | (`defectR2_…`에서 바꿈) `1E-999999999`·`-1E-600000000` 위도·경도·평점 거부 |
| `…r2_digitsBoundaries` (14개) | 소수 8자리 통과, JS double·22자리·`1.2345678901234567E-7` 통과, 30자리 통과 / 31자리 거부, `1E-30` 통과 / `1E-31` 거부, 평점 4.5·4.55·4.50 통과 / 4.555 거부 |
| `RestaurantServiceCreateAndFindTests.r2_longestAllowedFractionIsRoundedQuickly` | (바꿈) 소수 30자리 값도 8자리 반올림이 1초 안에 끝남 |
| `RestaurantApiIntegrationTests.r2_hugeExponentNumbersAreBadRequests` | (바꿈) API로 보내면 400 + 메시지, 저장 0건, 즉시 끝남 / 지도 클릭 JS double은 201 |

---

## 2. B-3 (중간) — 마크다운 제목 정규식 ReDoS

**원인**: `HEADING = /^\s{0,3}#{1,6}\s+(.*?)\s*#*\s*$/`. `# a` 뒤에 공백이 길게 있고 끝이 공백·`#`이 아니면
`(.*?)`·`\s*`·`\s*`가 공백을 나눠 갖는 모든 경우를 시도해 시간이 세제곱으로 늘었다(공백 5,000개 ≈ 18초, 탭 멈춤).

**고친 코드** — `src/main/resources/static/js/agent-chat/markdown.js:20,25-37,81`

```js
// 전
const HEADING = /^\s{0,3}#{1,6}\s+(.*?)\s*#*\s*$/;
...
const heading = HEADING.exec(line);
if (heading) { ... parseInline(heading[1]) ... }

// 후
const HEADING_START = /^\s{0,3}#{1,6}\s+/;          // 앞부분만: 뒤에 아무것도 없어 역추적이 없다
function headingText(line) {
    const start = HEADING_START.exec(line);
    if (!start) return null;
    let end = line.trimEnd().length;                                    // 뒤 공백
    while (end > start[0].length && line[end - 1] === "#") end--;     // 닫는 #
    const text = line.slice(start[0].length, end).trimEnd();            // 그 앞 공백
    return /[  ]/.test(text) ? null : text;   // 예전 (.*?)는 줄 구분 문자를 못 넘었다
}
...
const heading = headingText(line);
if (heading !== null) { ... parseInline(heading) ... }
```

동작은 예전과 같다: 닫는 `#` 제거(`## 요약 ##` → `요약`), `### C#` → `C`(예전과 같은 동작), `#### a # b` → `a # b`,
`####### 일곱`·4칸 들여쓰기·`#x`는 제목 아님. `trimEnd()`와 정규식 `\s`는 같은 공백 집합을 쓴다.

**흐름도 — 제목 줄 처리**

```
  한 줄 (line)
     │
     ▼
  빈 줄인가? ──예──▶ 문단 나눔 (제목 검사 안 함)
     │아니오
     ▼
  HEADING_START  /^\s{0,3}#{1,6}\s+/   ← 앞쪽 최대 3칸 + # 1~6개 + 공백 1개 이상
     │                                    (끝 고정 없음 → 실패도 성공도 선형)
     ├── 안 맞음 ──▶ null → 표 / 목록 / 문단 검사로
     │
     ▼ 맞음 (start = "## " 같은 앞부분)
  end = line.trimEnd().length              ← ① 뒤 공백 잘라냄   O(n)
     │
     ▼
  while line[end-1] == '#' 그리고 end > start.length
        end--                              ← ② 닫는 # 잘라냄    O(n), 앞부분 #은 건드리지 않음
     │
     ▼
  text = line.slice(start.length, end).trimEnd()   ← ③ # 앞 공백 잘라냄
     │
     ▼
  text 안에 U+2028/U+2029? ──예──▶ null (예전 정규식과 같게 제목 아님)
     │아니오
     ▼
  { type: "heading", inline: parseInline(text) }  →  h4 (textContent로만 그림)
```

**확인한 테스트** (`src/test/js/agent-chat-report.test.cjs`)

| 테스트 | 무엇을 |
| --- | --- |
| "expected: heading parsing stays linear (5,000 spaces under 50 ms)" | (`skip` 지움) |
| "B-3 regression: a heading followed by many spaces is as fast as a normal line" | ("defect B-3"에서 바꿈) 공백 5,000개 0.008 ms(일반 줄 0.014 ms), 가운데 공백 유지, ` #`×5,000·`#`×10,000 줄도 50 ms 안 |
| "B-3 regression: heading results are identical to the old regex" | (새로) 손으로 고른 줄 18개 + 무작위 짧은 줄 5,000개에서 예전 정규식과 결과가 같음 |
| `agent-chat-markdown.test.cjs` 기존 테스트 | 제목 동작 포함 모두 통과 |

---

## 3. B-1 (낮음) — `lsoaCode` 경로 조작

**원인**: `LsoaDetailArgs.lsoaCode`에 형식 제한이 없고, `spatial_client.lsoa_detail`이 값을 인코딩 없이 URL 경로에 붙였다.
`../../accommodations/search`를 넣으면 httpx가 경로를 정리해 `/api/accommodations/search`를 불렀다.

**고친 코드** — `ai-server/geoagent/tools.py:83-89`, `ai-server/geoagent/spatial_client.py:60`

```python
# 전
lsoaCode: str = Field(description="LSOA 코드. 'E0' + 숫자 7자리, 예: E01004016.")
...
code = lsoa_code.strip()
return await self._get(f"/api/agent/lsoas/{code}")

# 후
lsoaCode: str = Field(pattern=r"^E0[0-9]{7}$", description="LSOA 코드. 'E0' + 숫자 7자리, 예: E01004016.")

@field_validator("lsoaCode", mode="before")
@classmethod
def _normalize_code(cls, value: Any) -> Any:
    return value.strip().upper() if isinstance(value, str) else value   # Spring처럼 공백·소문자는 받아 줌
...
code = quote(lsoa_code.strip(), safe="")          # 2차 방어: '/'·'..'가 경로가 되지 않게
return await self._get(f"/api/agent/lsoas/{code}")
```

**Spring과 형식 맞춤**: Spring `AgentQueryService.java:25` `LSOA_CODE = ^E0\d{7}$`, `:61`에서 `strip().toUpperCase()` 후 검사.
ai-server도 같은 형식이고 같은 정리(공백·소문자)를 한다. Java `\d`는 ASCII 숫자만이지만 pydantic(Rust regex)의 `\d`는 유니코드 숫자(`١٢٣`)도 받으므로 `[0-9]`로 썼다.
도구 검증 실패는 기존 경로대로 `invalid_parameters`가 되어 LLM이 고쳐서 다시 부를 수 있다.

**확인한 테스트** (`ai-server/tests/test_report_security.py`)

| 테스트 | 무엇을 |
| --- | --- |
| `test_expected_lsoa_code_outside_the_format_is_rejected_without_a_request` | (`xfail` 지움) |
| `test_b1_lsoa_code_path_traversal_is_rejected_without_a_request` | (`test_defect_b1_…`에서 바꿈) `../../…`, `E01004016/../../../logout`, `?x=1`, 8·10자리, `W0…`, 유니코드 숫자, `%2F..`, 빈 값 → 모두 `invalid_parameters`, Spring 요청 0건 |
| `test_b1_valid_lsoa_codes_still_reach_the_detail_endpoint` (3개) | `E01004016`, `E09000001`, `" e01000907 "` → `/api/agent/lsoas/E0…` |
| `test_b1_spatial_client_encodes_the_path_segment` | 클라이언트를 바로 불러도 `..%2F..%2Faccommodations%2Fsearch`로 인코딩 |
| 기존 `test_graph.py`·`test_stream.py`의 `get_lsoa_detail` 테스트 | 통과 |

---

## 4. B-2 (낮음) — 위임 `task` 1000자 미검사

**원인**: `delegate_task` 스키마의 `max_length=1000`은 LLM에게 보여 주는 설명일 뿐이고, 그래프의 `dispatch` 노드는 LLM이 낸 인자를
스키마로 검증하지 않고 그대로 썼다. 7,500자 작업이 전문 에이전트 LLM에 그대로 갔다(비용).

**고친 코드** — `ai-server/geoagent/orchestrator.py:58,115,188-191`

```python
# 전
elif not job["task"]:
    job["error"] = "invalid_parameters"
    job["message"] = "task가 비어 있습니다. ..."
elif rounds >= spec.max_rounds or ...

# 후
MAX_TASK_LENGTH = 1000      # 스키마 max_length=MAX_TASK_LENGTH 와 같은 값
...
elif not job["task"]:
    ...
elif len(job["task"]) > MAX_TASK_LENGTH:
    job["error"] = "invalid_parameters"
    job["message"] = f"task가 너무 깁니다({len(job['task'])}자). {MAX_TASK_LENGTH}자 이하로 줄여 다시 위임하세요."
elif rounds >= spec.max_rounds or ...
```

길이는 앞뒤 공백을 지운 뒤 센다(빈 작업 검사와 같은 값). 거절된 위임은 위임 횟수에 세지 않는다(빈 작업과 같음).

**확인한 테스트** (`ai-server/tests/test_report_security.py`)

| 테스트 | 무엇을 |
| --- | --- |
| `test_expected_overlong_task_is_rejected_as_invalid_parameters` | (`xfail` 지움) |
| `test_b2_overlong_task_is_rejected_before_the_specialist_llm` | (`test_defect_b2_…`에서 바꿈) 7,500자 → `invalid_parameters`, 전문 에이전트 LLM 호출 0, 스트림은 `done`으로 끝남 |
| `test_b2_task_length_boundary` (2개) | 정확히 1000자(앞뒤 공백 제외) 위임됨 / 1001자 거절 |
| 기존 `test_orchestrator.py` | 통과 |

---

## 5. R-1 (낮음) — 보이지 않는 글자만 있는 이름·주소

**원인**: `@NotBlank`와 서비스의 `strip()`은 `Character.isWhitespace` 기준이다. 폭 없는 공백(U+200B, 서식 문자)·줄바꿈 없는 공백(U+00A0)은
공백으로 치지 않아 이것만 있는 이름이 저장됐다 → 목록·정보창에 빈 칸처럼 보이는 맛집.

**고친 코드** — `src/main/java/.../restaurant/dto/RestaurantCreateRequest.java:11,16,38`

```java
// 전
@NotBlank(message = "상호명을 입력해 주세요.")
@Size(max = 150, message = "상호명은 150자 이하로 입력해 주세요.")
String name,

// 후 (주소도 같음, 메시지 "주소를 입력해 주세요.")
@NotBlank(message = "상호명을 입력해 주세요.")
@Size(max = 150, message = "상호명은 150자 이하로 입력해 주세요.")
@Pattern(regexp = VISIBLE_TEXT, message = "상호명을 입력해 주세요.")
String name,
...
static final String VISIBLE_TEXT = "(?s).*[^\\s\\p{Z}\\p{C}].*";
```

"보이는 글자" = 공백(`\s`)·구분자(`\p{Z}`: NBSP, 전각 공백 등)·제어·서식 문자(`\p{C}`: U+200B, U+FEFF, U+2060 등)가 **아닌** 글자.
한글(Lo)·영어·숫자·기호·이모지(So)는 보이는 글자다. Java 정규식은 코드 포인트 단위로 보므로 이모지(서로게이트 쌍)도 한 글자로 맞는다.
`.*X.*` 형태라 길이에 선형이고, 길이 상한(`@Size`)과 함께 검사된다. 검증 쪽에서 막았으므로 서비스 코드는 바꾸지 않았다.

**흐름도 — 맛집 등록 입력 검증 (수정 후)**

```
  POST /api/restaurants  (JSON)
     │
     ▼
  SecurityConfig ── 비로그인 → 401 / CSRF 없음·틀림 → 403
     │
     ▼
  Jackson 역직렬화 ── 깨진 JSON·"abc" 숫자 → 400 "요청 형식이 올바르지 않습니다."
     │   (1E-999999999 도 BigDecimal 로 즉시 읽힘: unscaled 1, scale 999,999,999)
     ▼
  @Valid RestaurantCreateRequest
     ├─ name/address : @NotBlank → @Size(150/255) → @Pattern(VISIBLE_TEXT)   ← R-1
     │                   "​", "  " → 400 "상호명을/주소를 입력해 주세요."
     ├─ latitude     : @NotNull → @DecimalMin/Max(±90)  → @Digits(3, 30)      ← R-2
     ├─ longitude    : @NotNull → @DecimalMin/Max(±180) → @Digits(3, 30)      ← R-2
     └─ rating       : @DecimalMin/Max(0~5)             → @Digits(1, 2)       ← R-2
     │      어느 하나라도 실패 → 400 + 첫 오류 메시지 (GlobalExceptionHandler)
     ▼
  RestaurantService.create
     ├─ 로그인 사용자 없음 → 404
     ├─ setScale(8) 위도·경도, setScale(2) 평점   ← 이제 scale ≤ 30 이라 즉시 끝남
     │      (그래도 ArithmeticException 이면 → 400, 안전망)
     ├─ findCovering(경도, 위도) 없음 → 400 "런던 LSOA 구역 밖…"
     └─ strip() 후 저장 → 201
```

**확인한 테스트**

| 테스트 | 무엇을 |
| --- | --- |
| `RestaurantCreateRequestValidationTests.expected_invisibleCharacterOnlyNameIsRejected` | (켬) |
| `…r1_invisibleCharacterOnlyNameAndAddressAreRejected` | (`defectR1_…`에서 바꿈) `​`, `​​`, `  `, `﻿`, `⁠`, 섞인 공백 → 이름·주소 모두 거부 |
| `…r1_namesWithAtLeastOneVisibleCharacterPass` | (새로) `김밥천국`, `Dishoom`, `7`, `😀`, `🍜 라멘`, `Café Nero`, `​김밥 `, `·` 통과 |
| 기존 `unicodeWhitespaceOnlyNameIsRejected`·`requiredFieldsRejectNullEmptyAndAsciiBlank` | 통과 (전각 공백·em space·탭은 원래대로 거부) |
| `RestaurantServiceCreateAndFindTests.r1_visibleNamesWithEmojiAreStoredAsIs` | (바꿈) 검증을 통과한 이모지·한글 이름은 서비스가 그대로 저장 |
| `RestaurantApiIntegrationTests.r1_invisibleCharacterOnlyNameIsRejected` | (바꿈) API로 `​` 이름·` ` 주소 → 400 + 한국어 메시지, 저장 0건 / `🍜` 이름은 201 |

---

## 6. B-4 (낮음) — 이모지가 반쪽으로 잘림

**원인**: 대화 제목(40자)·history 내용(8000자)을 `String.length()`/`substring`(UTF-16 단위)으로 잘랐다. 자르는 자리에 이모지(서로게이트 쌍)가 걸리면
짝 잃은 상위 서로게이트가 남았다(화면 �, DB 드라이버에 따라 `?`).

**고친 코드** — `src/main/java/.../agent/chat/AgentChatTurn.java:135-147,176`

```java
// 전
return flat.length() <= TITLE_LENGTH ? flat : flat.substring(0, TITLE_LENGTH - 1) + "…";
...
map.put("content", content.length() <= maxChars ? content : content.substring(0, maxChars));

// 후
return flat.codePointCount(0, flat.length()) <= TITLE_LENGTH ? flat : cut(flat, TITLE_LENGTH - 1) + "…";
...
map.put("content", cut(content, maxChars));

static String cut(String text, int maxCodePoints) {
    if (text.codePointCount(0, text.length()) <= maxCodePoints) return text;
    return text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
}
```

글자 수도 코드 포인트로 센다. AI 서버의 history 검증(pydantic `max_length`, Python `len`)도 코드 포인트 기준이라 기준이 같아졌다.
PostgreSQL `varchar(n)`도 글자(코드 포인트) 수로 센다.

**확인한 테스트** (`src/test/java/.../agent/chat/AgentChatReportTests.java`)

| 테스트 | 무엇을 |
| --- | --- |
| `expected_titleNeverEndsWithAHalfCharacter` | (`@Disabled` 지움) |
| `b4_titleAndHistoryAreCutByCodePointsNotHalfCharacters` | (`defectB4_…`에서 바꿈) `a×38 + 😀😀😀` → `a×38 + 😀 + …`(40글자), history `a×9 + 😀😀`를 10글자로 → `a×9 + 😀` |
| `emojiTitleBoundaryAtFortyCodePoints` | (새로) 이모지 40개 그대로, 41개 → 39개 + `…`, 한글·이모지 섞여도 40글자, `cut` 경계 |
| 기존 `titleBoundaryAtExactlyFortyCharacters`, `AgentChatTurnTests` | 통과 |

---

## 7. 바뀐 파일

| 구분 | 파일 |
| --- | --- |
| 앱 코드 (Spring) | `src/main/java/.../domain/restaurant/dto/RestaurantCreateRequest.java`, `src/main/java/.../global/exception/GlobalExceptionHandler.java`, `src/main/java/.../domain/agent/chat/AgentChatTurn.java` |
| 앱 코드 (화면) | `src/main/resources/static/js/agent-chat/markdown.js` |
| 앱 코드 (ai-server) | `ai-server/geoagent/tools.py`, `ai-server/geoagent/spatial_client.py`, `ai-server/geoagent/orchestrator.py` |
| 테스트 | `RestaurantCreateRequestValidationTests.java`, `RestaurantServiceCreateAndFindTests.java`, `RestaurantApiIntegrationTests.java`, `AgentChatReportTests.java`, `ai-server/tests/test_report_security.py`, `src/test/js/agent-chat-report.test.cjs` |
| 문서 | `docs/testing/test-report.md`(결함 표 상태 열, 4장 수정 줄, 5장 재실행 표, 8장 상태 열, 9장 새로), `docs/testing/test-summary.md`(결함 표 상태 열, 회귀 표), `docs/testing/defect-fix-log.md`(이 문서) |

기존 테스트 파일(보고서 작업 전부터 있던 것)·`build.gradle`·`pyproject.toml`은 바꾸지 않았다.

## 8. 남은 점

- **서버에서 한 번 확인 필요** (마지막 일차, test-report.md 7장): 실제 지도 클릭으로 맛집 등록이 계속 201인지(R-2 상한 30자리 판단의 실제 확인),
  저장된 긴 제목·이모지 대화가 화면·DB에 깨지지 않는지(B-4), 실제 모델이 `get_lsoa_detail`에 소문자·공백 코드를 내도 동작하는지(B-1).
- **R-2 안전망 범위**: `ArithmeticException` → 400 처리는 전역이다. 다른 기능의 코드 버그(예: 0으로 나누기)도 500 대신 400으로 보이게 된다. 지금 앱에 그런 계산은 없지만, 생기면 처리기를 맛집 컨트롤러로 좁히는 것을 검토.
- **R-1 범위**: 이름·주소만 검사한다. 선택 항목인 음식 종류(`cuisineType`)는 보이지 않는 글자만 넣어도 저장된다(빈 칸 태그로 보임, 영향 작음). 앞뒤에 붙은 보이지 않는 글자(`​김밥`)는 지우지 않고 그대로 저장한다.
- **B-2**: 거절된 긴 작업도 `agent_start` 이벤트에는 전체 글자가 그대로 실린다(기존 `unknown_agent` 거절과 같은 방식). 화면·저장 크기가 문제되면 이벤트용으로 자르는 것을 검토.
- 보고서 3-2의 참고 사항 8건(N-1~N-8: 맛집 목록 페이지 나눔, 등록 횟수 제한, 도구 오류 문구의 내부 주소, `session_id` 길이 등)은 결함이 아니어서 이번에 고치지 않았다.
