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

---

# 2026-12-09 회차 — QA 1차에서 찾은 결함 9건 + 데이터 적재 2건

- 날짜: 2026-12-09 · 브랜치 `jaewon3640/geoagent-day1` · 커밋 **하지 않음**
- 근거: [qa-report-1209.md](qa-report-1209.md) 5절(결함 표), [qa-report-1209-data.md](qa-report-1209-data.md) 3절의 D-2·D-3
- 확인 방법: 서버·Docker·실제 DB·OpenAI 없이 테스트 프레임워크 안에서만. 바꾼 부분 테스트를 먼저 돌리고 전체 회귀는 마지막에 한 번.
- 고치지 않은 것: D-1(원본 CSV 없음), D-4(자료 자체가 없음), 낮음 데이터 문제 D-5~D-9.

## 9. 한눈에 보기

| ID | 심각도 | 고친 파일 | 한 줄 | 켠 테스트 |
| --- | --- | --- | --- | --- |
| U-2 | 중간 | `SignupRequest.java`, `MaxUtf8Bytes.java`(새로), `AuthController.java`, `UserService.java`, `DuplicateLoginIdException.java`(새로) | 비밀번호를 UTF-8 72바이트로 검증, 오류는 비밀번호 칸에 한국어로. 아이디 중복은 전용 예외로만 | `AuthFlowIntegrationTests.u2_…` (기대를 바꿈, 10절) |
| L-2 | 중간 | `LayerRankingService.java`, `RankingRequestSizeFilter.java`(새로), `ranking.js` | 순위 요청에 꼭짓점 합계·비교 횟수·본문 크기 상한, 넘으면 400 | `LayerRankingLargeShapeTests.l2_maxSizedRankingRequestIsRejectedOrFast` |
| U-1 | 낮음 | `SignupRequest.java`, `VisibleText.java`(새로) | 닉네임에 보이는 글자 1개 이상 | `SignupRequestValidationTests.u1_invisibleOnlyNicknameIsRejected` (9개 값) |
| L-1 | 낮음 | `LayerDocumentValidator.java` | 레이어 이름에 보이는 글자 1개 이상 | `LayerDocumentBoundaryTests.l1_invisibleOnlyNameIsRejected` (6개 값) |
| U-3 | 낮음 | `AuthController.java` | 저장에서 난 유니크 제약 오류 → "이미 사용 중인 아이디입니다." (기존 중복 응답과 같은 화면) | `AuthFlowIntegrationTests.u3_…` |
| F-1 | 낮음 | `AccommodationFavoriteController.java` | 저장에서 난 유니크 제약 오류 → "이미 찜함", 201 (기존 중복 찜과 같은 응답) | `AccommodationFavoriteApiIntegrationTests.f1_…` |
| A-1 | 낮음 | `AccommodationSearchRequest.java` | `page` 상한 10,000 → 넘으면 400 | `AccommodationSearchApiBoundaryTests.a1_pageOffsetBeyondIntRangeIsBadRequest` |
| A-2 | 낮음 | `GlobalExceptionHandler.java` | 형 변환 실패 문구를 "입력값의 형식이 올바르지 않습니다."로 | `AccommodationSearchApiBoundaryTests.a2_…` (5개 값), `LsoaAgentApiSecurityTests.a2_…` |
| U-4 | 낮음 | `SignupRequest.java`, `signup.html` | 길이 문구를 "비밀번호는 8~72자로 입력해 주세요."로 | `SignupRequestValidationTests.u4_…` |
| D-2 | 중간(데이터) | `AccommodationDataLoader.java` | `ST_Covers … ORDER BY lsoa_code LIMIT 1`로 결과 고정 | SQL 문자열 테스트 (실제 확인은 2차) |
| D-3 | 중간(데이터) | `AccommodationDataLoader.java`, `london-lsoa-themes.json`, `build_thematic_geojson.py` | 덮는 구역이 없으면 200m 안 가장 가까운 LSOA. 메타데이터에 바른 이름 `unmatchedLsoaRowCount` 추가 | SQL 문자열 테스트 (실제 확인은 2차) |

**정한 상한값**

| 대상 | 값 | 넘으면 |
| --- | --- | --- |
| 순위 요청: 보이는 선·다각형의 꼭짓점 합계 | 50,000개 | 400 `{"message": "도형이 너무 많거나 복잡해서 순위를 계산할 수 없습니다. 도형 수나 꼭짓점 수를 줄여 주세요."}` |
| 순위 요청: 도형과 LSOA 구역을 비교한 횟수 (원은 1번을 4회로 셈) | 600,000회 | 위와 같음 |
| 순위 요청: 본문 크기 | 4MB (4,194,304바이트) | 400 `{"message": "순위 요청이 너무 큽니다. 도형 수나 꼭짓점 수를 줄여 주세요."}` |
| 순위 요청: 도형 수 | 1,000개 (전과 같음, 저장 한도와 같음) | 400 |
| 숙소 검색 `page` | 10,000 | 400 "페이지는 10,000 이하로 입력해 주세요." |
| 비밀번호 | 8~72자 그리고 UTF-8 72바이트 | 비밀번호 칸에 문구 |
| 가까운 LSOA에 붙이는 거리 (D-3) | 200m | `safety_zone_id` NULL |

**전체 회귀 (수정 후 1회)**

| 스위트 | 명령 | 실행 | 통과 | 실패 | 건너뜀 | 수정 전 (qa-report-1209) |
| --- | --- | --- | --- | --- | --- | --- |
| Spring | `./gradlew test --offline` | 454 | 451 | **0** | 3 (DB 필요: `AgentPostgresQueryTests`, `AgentConversationPostgresTests`, `LayerPostgisRepositoryTests`) | 419 (통과 406, 건너뜀 13) |
| ai-server | `.venv/Scripts/python -m pytest` | 182 | 182 | **0** | 0 | 182 |
| JS | `node --test src/test/js/*.test.cjs` | 90 | 90 | **0** | 0 | 90 |
| **합계** | | **726** | 723 | **0** | 3 | 691 (통과 678, 건너뜀 13) |
| 데이터 품질 (따로) | `pytest -c scripts/qa/pytest.ini scripts/qa` | 36 | 33 | **0** | xfail 3 (D-2, D-3, D-7: 데이터 파일은 그대로라 표시도 그대로) | 36 (33 + xfail 3) |

결함 때문에 꺼 둔 테스트는 10개 → 0개다. Spring은 35개 늘었다(11절).

---

## 10. 결함별 기록

### U-2 (중간) — 한글·이모지 비밀번호가 72바이트를 넘으면 영어 오류가 아이디 칸에

**원인**: BCrypt는 UTF-8 72바이트까지만 받는데 `@Size(max = 72)`는 글자 수(UTF-16 단위)를 센다. `"가" × 25`는 25자라 검증을 통과하고, `BCryptPasswordEncoder`가 `IllegalArgumentException("password cannot be more than 72 bytes")`을 던진다. `AuthController`는 `catch (IllegalArgumentException)`을 "아이디 중복"으로 보고 그 문구를 아이디 칸에 붙였다.

**고친 방법**

- `global/validation/MaxUtf8Bytes.java` (새 제약): 값을 UTF-8로 바꾼 바이트 수가 상한 이하인지 본다. 글자 수가 이미 상한을 넘은 값은 `@Size`가 안내하므로 통과시킨다(같은 칸에 문구가 두 번 뜨지 않게).
- `SignupRequest.password`: `@MaxUtf8Bytes(value = 72, message = "비밀번호가 너무 깁니다. 영문·숫자는 72자, 한글은 24자까지 쓸 수 있어요.")` 추가. 검증에서 걸리므로 BCrypt까지 가지 않고, 오류는 `password` 필드에 붙는다.
- `UserService.signup`: 중복 아이디에 `DuplicateLoginIdException`(새로)을 던진다. `AuthController`는 이 예외(와 U-3의 유니크 제약 오류)만 아이디 칸에 붙인다. 다른 `IllegalArgumentException`은 더는 "아이디 중복"으로 바뀌지 않는다.

**재현 테스트의 기대를 바꾼 점**: 꺼 둔 테스트 `u2_multibytePasswordWithinLengthLimitCanSignUp`의 기대는 "`가` × 25도 가입된다"였다. 이번 수정 방침은 "72바이트를 넘으면 검증에서 막고 비밀번호 칸에 한국어로 안내"이므로(25자를 받으려면 해시 방식을 바꿔야 하고, 그러면 기존 계정 로그인에 영향이 간다) 테스트를 `u2_multibytePasswordOver72BytesIsRejectedOnThePasswordFieldInKorean`으로 바꿨다.

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| 비밀번호 `"가" × 24` (72바이트) | 가입됨, 같은 값으로 BCrypt 일치 | ✅ |
| `"가" × 25` (25자, 75바이트) | 200, 비밀번호 칸에 "비밀번호가 너무 깁니다. …", 영어 문구·"이미 사용 중인 아이디" 없음, 비밀번호 입력란만 `aria-invalid="true"`, 저장 안 함 | ✅ |
| `"😀" × 18` (72바이트) / `× 19` (76바이트) | 통과 / 거부 | ✅ |
| `"é" × 36` (72바이트) / `× 37` (74바이트) | 통과 / 거부 | ✅ |
| `"p" × 69 + "가"` (72바이트) / `"p" × 70 + "가"` (71자, 73바이트) | 통과 / 거부 | ✅ |
| `"p" × 73` | 문구 하나만: "비밀번호는 8~72자로 입력해 주세요." | ✅ |
| 서비스를 바로 호출: `"가" × 25` / 이미 있는 `tester_01` | `IllegalArgumentException`(아이디 문구 아님) / `DuplicateLoginIdException` | ✅ |

### L-2 (중간) — 비로그인 순위 API에 큰 도형을 보내면 CPU를 오래 씀

**원인**: 순위 계산은 보이는 도형마다 "외접 사각형이 겹치는 LSOA"를 모두 꺼내 하나씩 교차 검사를 한다. 런던을 감싸지만 어디에도 닿지 않는 선은 LSOA 4,994개와 모두 비교하고 끝까지 간다. 입력 한도가 저장 한도(항목 1,000개 × 꼭짓점 10,000개)와 같아서 요청 하나가 몇 분씩 CPU를 썼다. JSON 본문 크기에도 제한이 없었다.

**수정 전에 다시 잰 값** (이 PC, 2026-12-09, 어디에도 안 닿는 도형)

| 도형 | 개수 | 시간 | 도형 1개 |
| --- | --- | --- | --- |
| 꼭짓점 5개 고리 선 | 100 | 1,827ms | 약 18ms |
| 꼭짓점 20개 | 100 | 1,382ms | 약 14ms |
| 꼭짓점 100개 | 100 | 1,927ms | 약 19ms |
| 꼭짓점 200개 | 100 | 1,816ms | 약 18ms |
| 꼭짓점 10,000개 | 2 | 464ms | 약 232ms |
| 런던에 닿지 않는 큰 원 (반지름 150km) | 50 | 3,305ms | 약 66ms |
| 런던을 가로지르는 선 (9개 자치구에 닿음, 정상 사용) | 100 | 1,372ms | 약 14ms |

알게 된 점: 시간은 꼭짓점 수보다 **비교 횟수**(도형 수 × 후보 구역 수)에 비례한다. 비교 1회는 선·다각형이 약 3.5µs, 원이 약 13µs다(원은 구역 경계의 모든 선분과 구면 거리를 잰다). 꼭짓점이 10,000개면 비교 1회가 약 46µs로 늘어난다. 그래서 보고서가 제안한 "꼭짓점 합계 상한"만으로는 막을 수 없다: 꼭짓점 5개짜리 선 1,000개(꼭짓점 5,000개)도 약 18초가 걸린다.

**고친 방법**

1. `LayerRankingService.rank`
   - 보이는 선·다각형의 꼭짓점 합계가 `MAX_TOTAL_VERTICES = 50,000`을 넘으면 계산 전에 거절.
   - 교차 검사를 할 때마다 횟수를 센다(원은 4회). `MAX_COMPARISON_UNITS = 600,000`을 넘으면 그 자리에서 거절.
   - 거절은 `IllegalArgumentException` → `GlobalExceptionHandler`가 400 `{"message": …}`로 답한다(정렬 기준 오류와 같은 형식).
2. `RankingRequestSizeFilter` (새 필터, `POST /api/custom-layers/ranking`에만): 본문을 4MB + 1바이트까지만 읽어 보고, 넘으면 JSON으로 바꾸기 전에 400. `Content-Length`가 없거나 틀려도 실제 읽은 크기로 막는다. 거절할 때 남은 본문을 최대 8MB까지 읽어 버린 뒤 답한다(읽지 않고 답하면 서버가 연결을 끊어 브라우저가 400 대신 연결 오류를 본다). 보안 필터 뒤에 있어서 CSRF 토큰이 없는 요청은 본문을 읽기 전에 403이다. 저장 요청(`PUT /api/custom-layers`, 사진 포함)은 건드리지 않는다.
3. `ranking.js`: 400 응답에 `message`가 있으면 그 문구를 보여 준다(없으면 전과 같은 "도형 좌표를 확인하세요…").

**상한값의 근거**

| 상한 | 값 | 정상 사용 | 근거 |
| --- | --- | --- | --- |
| 꼭짓점 합계 | 50,000 | 손으로 그린 도형은 수십~수백 개. 예시 데이터 8개 항목 | 도형 하나의 한도(10,000)는 그대로. 기존 테스트의 가장 큰 정상 입력(10,000개 × 5)을 막지 않는 값 |
| 비교 횟수 | 600,000 | 마커 1,000개 = 수천 회, 지구 전체 사각형 1,000개 = 33,000회(자치구 33곳이 다 잡히면 건너뜀), 런던을 가로지르는 선 100개 = 최대 약 45만 회(어림값, 테스트에서 통과 확인) | LSOA 4,994개 × 120 = 599,280. 어디에도 안 닿는 선 120개 분량. 기존 테스트의 100개(499,400회)를 막지 않는 값 |
| 원 가중치 | 4 | 닿지 않는 큰 원 30개까지 | 실측 13µs ÷ 3.5µs ≈ 4 |
| 본문 | 4MB | 예시 데이터 2KB. 화면은 순위 요청에 사진을 넣지 않는다 | 꼭짓점 50,000개 × 좌표 하나 약 55바이트 = 2.75MB + 항목 1,000개의 나머지 필드 |
| 도형 수 | 1,000 (그대로) | 화면이 저장된 항목(최대 1,000개)을 그대로 보낸다 | 줄이면 마커를 많이 가진 사용자가 순위를 못 쓴다. 비용은 비교 횟수 상한이 막는다 |

**수정 뒤 가장 오래 걸리는 요청** (이 PC): 상한까지 채운 선 120개 1.4~2.2초, 닿지 않는 원 30개 1.3~2.5초, 꼭짓점 10,000개 × 5 = 0.8~1.2초. 섞어서 상한을 모두 채워도 3~4초 안이다. 수정 전에는 8~16분이었다.

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| 꼭짓점 10,000개 선 × 1,000개 (재현 값) | 5초 안에 끝나거나 400 | ✅ 400 (계산 전에 거절) |
| 10,000각형 × 5 (꼭짓점 50,000개) | 통과, 5개 모두 집계 | ✅ |
| 위 + 꼭짓점 2개 선 1개 (50,002개) | 400, 2초 안 | ✅ |
| 위 + 숨긴 10,000각형 1개 | 숨긴 항목은 세지 않음, 통과 | ✅ |
| 꼭짓점 5개 고리 선 × 120 (599,280회) | 통과, 120개 모두 "밖" | ✅ 1.4~2.2초 |
| × 121 / × 1,000 | 400 | ✅ |
| 닿지 않는 큰 원(중심 53.50, 3.30 · 반지름 270km) × 30 / × 31 | 통과 / 400 | ✅ 30개 2.5초 |
| 마커 1,000개 / 런던을 가로지르는 선 100개 | 통과 | ✅ |
| HTTP: 꼭짓점 10,000개 × 6 (본문 약 3MB) | 400 + 한국어 `message` | ✅ |
| HTTP: 꼭짓점 5개 × 1,000개 | 400, 15초 안 | ✅ 2.1~2.3초 |
| HTTP: 꼭짓점 10,000개 × 10 (본문 약 5MB) | 400 "순위 요청이 너무 큽니다. …" | ✅ |
| HTTP: 꼭짓점 10,000개 × 5 (본문 약 2.6MB) | 200, 5개 모두 "밖" | ✅ |
| 필터: 본문 4MB / 4MB + 1바이트 / `Content-Length` 없음·10으로 속임 | 통과(본문 그대로) / 400 / 400 | ✅ |
| 필터: `PUT /api/custom-layers` 4MB + 1바이트, `GET …/ranking`, `POST …/ranking/extra` | 건드리지 않음 | ✅ |
| 화면(JS): 400 + `message` / 400 + JSON 아님 / 500 + `message` | 서버 문구 / 기본 문구 / "서버 연결을 확인" | ✅ |

기존 순위 테스트(`LayerRankingTests`, `LayerRankingIntegrationTests`, `LayerRankingLargeShapeTests`의 처리 시간 테스트 4개, `custom-layer-ranking.test.cjs`)는 기대를 바꾸지 않고 모두 통과한다.

### U-1, L-1 (낮음) — 보이지 않는 글자만 있는 닉네임·레이어 이름

**원인**: `@NotBlank`·`isBlank()`·`strip()`은 `Character.isWhitespace` 기준이라 폭 없는 공백(U+200B), 줄바꿈 없는 공백(U+00A0), BOM(U+FEFF) 등을 빈 값으로 보지 않는다. 맛집 R-1과 같은 종류다.

**고친 방법**: `global/validation/VisibleText.java`(새로)에 "보이는 글자 1개 이상" 규칙을 한곳에 뒀다.

- 보이지 않는 글자 = `\s` · `\p{Z}` · `\p{C}` + 화면에 아무것도 그리지 않는 채움 문자(U+3164·U+115F·U+1160·U+FFA0 한글 채움, U+2800 빈 점자, U+034F, U+17B4·U+17B5, U+180B~U+180F, U+FE00~U+FE0F).
- 맛집 R-1의 규칙(`[^\s\p{Z}\p{C}]`)은 **U+3164(한글 채움 문자)를 보이는 글자로 봤다**(유니코드 분류가 "글자"다). 재현 테스트에 U+3164가 있어서 목록을 더했다. 맛집의 `VISIBLE_TEXT`도 같은 상수를 쓰게 해서 세 곳의 규칙이 같다.
- `SignupRequest.nickname`: `@Pattern(regexp = VisibleText.PATTERN, message = "닉네임을 입력해 주세요.")`.
- `LayerDocumentValidator`: `!name.isBlank()` → `VisibleText.hasVisibleCharacter(name)`. 문구는 그대로 "이름은 1~100자여야 합니다."

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| 닉네임 U+200B, U+200B × 2, U+00A0, U+FEFF, U+2060, U+200D, U+00AD, U+3164, 섞은 값 | 거부, "닉네임을 입력해 주세요." | ✅ 9종 |
| 닉네임 `U+200B + 닉`, `닉 + U+3164`, `U+00A0 A U+00A0`, `❤ + U+FE0F`, `ㄱ`, `·`, `"가" × 49 + U+200B` | 통과 | ✅ |
| 레이어 이름 U+200B, U+200B × 2, U+00A0, U+FEFF, U+2060, U+3164 | 400 "이름은 1~100자여야 합니다." | ✅ 6종 |
| 레이어 이름 `U+200B + Spot`, `집 + U+3164`, `U+00A0 7 U+00A0`, `❤ + U+FE0F`, `·` | 통과 | ✅ |
| `VisibleText`: 보이지 않는 글자 21종 + 섞은 값 / 보이는 글자가 섞인 12종 / U+200B × 100만 자 | 없음 / 있음 / 2초 안 | ✅ |
| 기존 맛집 R-1 테스트 전부 | 그대로 통과 | ✅ |

### U-3, F-1 (낮음) — 동시 가입·동시 찜에서 500

**원인**: 두 요청이 모두 "아직 없음"을 확인한 뒤 저장하면 늦은 쪽이 유니크 제약(`users.login_id`, `uk_accommodation_favorite`)에 걸려 `DataIntegrityViolationException`이 나는데 처리하는 곳이 없었다.

**고친 방법**: 두 곳 모두 **컨트롤러**에서 잡는다. 서비스는 `@Transactional`이라 그 안에서 예외를 삼키면 트랜잭션이 이미 "롤백 전용"으로 표시되어 커밋할 때 다시 실패한다(PostgreSQL도 제약 오류 뒤에는 그 트랜잭션을 더 쓰지 못한다). 컨트롤러에서 잡으면 저장 때 난 오류와 커밋 때 난 오류를 모두 받는다.

- U-3 `AuthController.signup`: `catch (DuplicateLoginIdException | DataIntegrityViolationException)` → 아이디 칸에 "이미 사용 중인 아이디입니다." (순서대로 온 중복 가입과 같은 화면, 200). `users` 테이블의 유니크 제약은 `login_id` 하나뿐이다.
- F-1 `AccommodationFavoriteController.add`: `catch (DataIntegrityViolationException)` → "이미 찜함"으로 보고 201(순서대로 온 중복 찜과 같은 응답). 사용자와 숙소가 있는 것은 저장 전에 확인하므로 남는 제약은 유니크 하나다.

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| `tester_01` 가입: 중복 확인은 통과, 저장에서 `DataIntegrityViolationException("uk_users_login_id")` | 200 + "이미 사용 중인 아이디입니다." | ✅ |
| alice가 숙소 1번 찜: 저장에서 `DataIntegrityViolationException("uk_accommodation_favorite")` | 201 | ✅ |
| 같은 상태에서 없는 숙소 999999번 | 404 (다른 오류를 가리지 않음) | ✅ |

가짜 DB로 상황만 만든 확인이다. 실제 DB에서 요청 2건을 동시에 보내는 확인은 2차 항목 그대로다.

### A-1 (낮음) — 매우 큰 `page`가 500

**원인**: `page`에 상한이 없어 `page × size`가 int 범위를 넘으면 Spring Data JPA가 `InvalidDataAccessApiUsageException`을 던졌다.

**고친 방법**: `AccommodationSearchRequest.page`에 `@Max(10_000)`(`MAX_PAGE`). `size`는 100 이하이므로 오프셋은 최대 1,000,000이라 넘칠 수 없다. 전체 숙소는 9,993건이다.

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| `page=21474837&size=100` (재현 값), `page=2147483647` | 400 | ✅ |
| `page=10001` | 400 "페이지는 10,000 이하로 입력해 주세요.", DB 호출 없음 | ✅ |
| `page=10000&size=100` | 200, 오프셋 1,000,000 (Spring Data JPA의 int 변환 통과) | ✅ |

### A-2 (낮음) — 형식 오류 문구에 내부 클래스 이름

**원인**: 쿼리 값의 형 변환 실패는 `MethodArgumentNotValidException`으로 와서 `handleValidation`이 기본 문구(`Failed to convert value of type 'java.lang.String' to required type '…AccommodationSort'…`)를 그대로 내보냈다. 구분하는 코드(`bindMessage`)는 실행되지 않는 `handleBind`에만 있었다.

**고친 방법**: `GlobalExceptionHandler.handleValidation`도 `bindMessage()`를 쓴다. 형 변환 실패면 "입력값의 형식이 올바르지 않습니다.", 그 밖의 검증 오류는 전과 같이 필드 문구.

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| `/api/accommodations/search?minPrice=abc`, `guests=1.5`, `roomType=HOTEL`, `sort=PRICE`, `superhostOnly=maybe` | 400 "입력값의 형식이 올바르지 않습니다." | ✅ 5종 |
| `/api/agent/lsoas?limit=abc`, `maxCrimeRate=ten` | 같은 문구 | ✅ |
| `/api/agent/lsoas?limit=51` (범위 밖) | 400, 검증 문구는 그대로 | ✅ |

### U-4 (낮음) — 73자 비밀번호 안내 문구

`@Size(min = 8, max = 72)`의 문구를 "비밀번호는 8자 이상 입력해 주세요." → "비밀번호는 8~72자로 입력해 주세요."로 바꿨다. 7자일 때도 같은 문구가 나온다. 가입 화면 입력란의 안내 글(`placeholder`)도 "8자 이상" → "8~72자 (한글은 24자까지)"로 맞췄다. 기존 테스트 `invalidSignupInputsShowFieldMessagesAndSaveNothing`의 7자 기대 문구도 새 문구로 고쳤다.

### D-2, D-3 (데이터 적재) — 겹치는 LSOA와 어느 LSOA에도 안 들어가는 숙소

**원인**: `AccommodationDataLoader`의 `(SELECT safety_zone_id FROM safety_zones WHERE ST_Covers(…) LIMIT 1)`은 정렬이 없어 도형이 겹치는 곳(38건)에서 어느 구역이 나올지 정해져 있지 않았고(D-2), 도형 사이 틈에 놓인 숙소 34건은 NULL이 됐다(D-3).

**고친 SQL** (`AccommodationDataLoader.INSERT_SQL`, 파라미터 순서는 전과 같이 경도·위도 + 12개)

```sql
VALUES (
    (SELECT COALESCE(
                (SELECT z.safety_zone_id FROM safety_zones z
                 WHERE ST_Covers(z.geometry, p.point)
                 ORDER BY z.lsoa_code LIMIT 1),                                   -- D-2: lsoa_code가 앞선 구역으로 고정
                (SELECT z.safety_zone_id FROM safety_zones z
                 WHERE z.geometry && ST_Expand(p.point, 0.005)                    -- 공간 인덱스용 사전 조건 (위도 556m · 런던 경도 346m)
                   AND ST_DWithin(z.geometry::geography, p.point::geography, 200) -- D-3: 200m 안
                 ORDER BY ST_Distance(z.geometry::geography, p.point::geography), z.lsoa_code LIMIT 1))
     FROM (SELECT ST_SetSRID(ST_MakePoint(?, ?), 4326) AS point) p),
    ?, ?, …)
```

- 200m: 틈에 놓인 숙소는 모두 런던 안쪽 좌표라 가장 가까운 도형이 몇 m 안에 있을 것으로 본다. 200m는 런던 밖 좌표가 엉뚱한 구역에 붙지 않게 하는 한도다. 200m 안에 없으면 전과 같이 NULL(이름은 "London · …").
- 주제도 파일의 표본 수와의 차이: 파일을 만드는 스크립트는 겹치는 곳에서 `tree.query`가 먼저 준 구역을 쓰고 틈의 숙소는 세지 않는다. 그래서 DB의 연결과 파일의 `accommodationSampleCount`가 최대 38 + 34건 다를 수 있다(파일은 이번에 다시 만들지 않았다).

**메타데이터**: `london-lsoa-themes.json`의 `metadata.quality.accommodation.outsideLondonRowCount: 34`는 "런던 밖"이 아니라 "어느 LSOA 도형에도 안 들어간 행"이다. 읽는 코드(`scripts/qa/test_link_quality.py`)가 있어 옛 이름은 그대로 두고, `unmatchedLsoaRowCount: 34`와 설명 `unmatchedLsoaNote`를 더했다. 파일의 다른 부분은 한 글자도 바꾸지 않았다. 생성 스크립트 `scripts/build_thematic_geojson.py`도 두 이름을 함께 쓰게 했다. `quality.crime.outsideLondonRowCount`(3,451)는 실제로 런던 밖 행이라 그대로다.

**테스트**: SQL은 PostGIS가 있어야 실행되므로 `AccommodationDataLoaderSqlTests`(4개)로 문자열만 봤다: 모든 `LIMIT 1` 앞에 `lsoa_code` 정렬, `ST_Covers`가 먼저고 `ST_DWithin … 200`이 다음, 사전 조건이 200m보다 넓음, 파라미터 14개와 순서, 괄호 짝.

**2차로 넘김 (DB 필요)**

- 빈 DB에 적재한 뒤 `SELECT COUNT(*) FROM accommodations WHERE safety_zone_id IS NULL` → 0 예상(수정 전 34). 34건이 붙은 구역과 거리 확인.
- 겹치는 38건(예: `london-01481`)이 두 번 적재해도 같은 구역(`lsoa_code`가 앞선 쪽)에 붙는지.
- 적재 SQL이 실제 PostGIS에서 오류 없이 도는지(문법은 문자열로만 확인했다)와 적재 시간.
- **이미 적재된 DB는 바뀌지 않는다**: 적재기는 `accommodations`가 비어 있을 때만 돈다. 운영 DB에 반영하려면 테이블을 비우고 다시 적재해야 한다(찜 `accommodation_favorites`가 숙소 ID를 참조하므로 오너 결정). 시작할 때 자동으로 고치는 SQL은 DB 없이 확인할 수 없어 넣지 않았다.

---

## 11. 테스트 수 변화 (Spring 419 → 454)

| 테스트 파일 | 전 | 후 | 바뀐 것 |
| --- | --- | --- | --- |
| `SignupRequestValidationTests` | 38 (꺼 둠 2) | 47 | U-1 9개 값 켬(전에는 꺼 둔 1개로 셈), U-4 켬, U-2 바이트 경계 1개·U-1 통과 1개 추가, 현재 동작 1개 지움 |
| `AuthFlowIntegrationTests` | 22 (꺼 둠 2) | 21 | U-2 기대를 바꿔 켬 + 안전망 1개 추가, U-3 켬, 현재 동작 2개 지움 |
| `AccommodationFavoriteApiIntegrationTests` | 14 (꺼 둠 1) | 13 | F-1 켬, 현재 동작 1개 지움 |
| `AccommodationSearchApiBoundaryTests` | 97 (꺼 둠 2) | 100 | A-2 5개 값 켬, A-1 켬 + 경계 1개 추가, 현재 동작 2개 지움 |
| `LsoaAgentApiSecurityTests` | 17 (꺼 둠 1) | 16 | A-2 켬, 현재 동작 1개 지움 |
| `LayerDocumentBoundaryTests` | 20 (꺼 둠 1) | 25 | L-1 6개 값 켬 + 통과 1개 추가, 현재 동작 1개 지움 |
| `LayerRankingLargeShapeTests` | 12 (꺼 둠 1) | 16 | L-2 켬, 상한 경계 4개 추가 |
| `RankingRequestSizeFilterTests` (새로) | - | 6 | 본문 상한 필터 |
| `LayerRankingRequestLimitIntegrationTests` (새로) | - | 4 | 실제 HTTP 경로에서 상한 400 |
| `AccommodationDataLoaderSqlTests` (새로) | - | 4 | D-2·D-3 SQL 문자열 |
| `VisibleTextTests` (새로) | - | 3 | 보이는 글자 규칙 |
| 그 밖의 Spring 테스트 | 199 | 199 | 그대로 |
| **합계** | **419** (꺼 둠 10 + DB 3) | **454** (DB 3) | +35 |

JS는 90개 그대로다(`custom-layer-ranking.test.cjs`의 기존 테스트 1개에 확인 3줄을 더함). ai-server는 바꾸지 않았다.

## 12. 바뀐 파일

| 구분 | 파일 |
| --- | --- |
| 앱 코드 (새로) | `global/validation/VisibleText.java`, `global/validation/MaxUtf8Bytes.java`, `domain/user/service/DuplicateLoginIdException.java`, `customlayer/ranking/RankingRequestSizeFilter.java` |
| 앱 코드 (고침) | `domain/user/dto/SignupRequest.java`, `domain/user/service/UserService.java`, `domain/user/controller/AuthController.java`, `domain/accommodation/controller/AccommodationFavoriteController.java`, `domain/accommodation/dto/AccommodationSearchRequest.java`, `domain/accommodation/init/AccommodationDataLoader.java`, `domain/restaurant/dto/RestaurantCreateRequest.java`, `customlayer/ranking/LayerRankingService.java`, `customlayer/storage/LayerDocumentValidator.java`, `global/exception/GlobalExceptionHandler.java` |
| 화면 | `templates/auth/signup.html`(비밀번호 안내 글), `static/js/custom-layer/ranking.js`(400 문구) |
| 데이터·스크립트 | `static/data/london-lsoa-themes.json`(메타데이터 키 2개 추가), `scripts/build_thematic_geojson.py` |
| 테스트 (고침) | `SignupRequestValidationTests`, `AuthFlowIntegrationTests`, `AccommodationFavoriteApiIntegrationTests`, `AccommodationSearchApiBoundaryTests`, `LsoaAgentApiSecurityTests`, `LayerDocumentBoundaryTests`, `LayerRankingLargeShapeTests`, `src/test/js/custom-layer-ranking.test.cjs` |
| 테스트 (새로) | `customlayer/ranking/RankingRequestSizeFilterTests`, `LayerRankingRequestLimitIntegrationTests`, `domain/accommodation/init/AccommodationDataLoaderSqlTests`, `global/validation/VisibleTextTests` |
| 문서 | `docs/testing/defect-fix-log.md`(이 회차), `docs/testing/qa-report-1209.md`(결함 표에 "수정됨(12-09)") |

`build.gradle`, `qa/`, `docs/testing/qa-phase2-prep.md`, `qa-plan.md`, `qa-report-1209-data.md`, `scripts/qa/`, ai-server는 바꾸지 않았다. 새 의존성은 없다.

## 13. 남은 점

- **L-2는 요청 하나의 비용만 줄였다**: 상한 안의 요청 하나가 이 PC에서 3~4초까지 쓴다(운영 VM e2-micro에서는 더 길다). 같은 요청을 계속 보내는 것은 막지 않는다. 호출 횟수 제한(IP·세션당)이나 로그인 요구는 넣지 않았다. 2차 부하 테스트에서 e2-micro 응답 시간을 재고, 길면 비교 횟수 상한(`MAX_COMPARISON_UNITS`)을 줄이거나 호출 제한을 더한다. 상한을 200,000으로 줄이면 약 3분의 1이 되지만 기존 처리 시간 테스트 1개(`smallNonMatchingPolylinesTimingIsRecorded`, 선 100개)의 입력을 줄여야 한다.
- **L-2 본문 상한**: 8MB를 넘는 본문은 400 대신 연결이 끊긴다(서버가 남은 본문을 읽지 않음). 화면에서는 "서버 연결을 확인" 문구가 보인다.
- **U-2**: 한글만 쓰면 24자가 최대다. 더 긴 비밀번호를 받으려면 해시 전에 SHA-256을 거치는 식으로 방식을 바꿔야 하고 기존 계정 처리가 필요하다(오너 결정).
- **U-1·L-1·R-1 규칙이 넓어졌다**: 맛집 이름·주소도 이제 U+3164 같은 채움 문자만 있는 값을 거부한다. 이미 저장된 값은 바꾸지 않는다.
- **U-3·F-1의 실제 동시 요청, A-1의 실제 500 → 400, D-2·D-3의 실제 적재 결과**는 DB가 있어야 확인된다(2차).
- **D-2·D-3 주제도 파일**: 파일의 표본 수·중앙값은 그대로다. 겹침이 없는 경계로 다시 만드는 일과 파일 재생성은 하지 않았다.
- **보고서 관찰 5건**(U-5 아이디 대소문자 등)은 결함이 아니어서 고치지 않았다.

---

# 2026-12-09 회차 (2) — QA 2차에서 찾은 결함 3건 (N-1 · N-3 · N-5)

- 날짜: 2026-12-09 · 브랜치 `jaewon3640/geoagent-day1` · 커밋 **하지 않음** · 운영에는 **배포되지 않음**
- 근거: [qa-report-1209-phase2.md](qa-report-1209-phase2.md) 7장(새 결함 표), 5장(실패·주의 사례)
- 확인 방법: 서버·Docker·실제 DB·OpenAI 없이 테스트 프레임워크 안에서만(가짜 LLM, 가짜 Spring). 바꾼 부분 테스트를 먼저 돌리고 전체 회귀는 마지막에 한 번.
- 고치지 않은 것: N-2(부하 응답 시간, 다시 재야 함), N-4(순위 숫자·통화 기호, D-9와 함께 정할 일).

## 14. 한눈에 보기

| ID | 심각도 | 고친 파일 | 한 줄 | 새 테스트 |
| --- | --- | --- | --- | --- |
| N-1 | 중간 | `ai-server/geoagent/llm_retry.py`(새로), `graph.py`, `orchestrator.py`, `runtime.py`(주석) | LLM 호출이 일시적 오류로 실패하면 2초 뒤 한 번만 다시 부른다. 영구 오류·이미 답 글자가 나간 경우는 그대로 실패 | `tests/test_llm_retry.py` 39개 |
| N-3 | 낮음 | `ai-server/geoagent/tools.py`, `tool_results.py`, `agents/accommodation-agent/SOUL.md`, `agents/geo-agent/SOUL.md` | 숙소 0건의 이유를 도구 결과(`emptyReason`)로 구분하고, 지침에 "자료가 없는 지역이라고 답한다"를 넣음 | `tests/test_empty_borough.py` 20개 |
| N-5 | 낮음 | `RestaurantCreateRequest.java` | 위도·경도 범위 문구를 한국어로 | `RestaurantCreateRequestValidationTests` +17, `RestaurantApiIntegrationTests` 값 5개 |

**전체 회귀 (수정 후 1회)**

| 스위트 | 명령 | 실행 | 통과 | 실패 | 건너뜀 | 수정 전 (앞 회차) |
| --- | --- | --- | --- | --- | --- | --- |
| Spring | `./gradlew test --offline` | 471 | 468 | **0** | 3 (DB 필요, 앞 회차와 같은 3개) | 454 |
| ai-server | `.venv/Scripts/python -m pytest` | 241 | 241 | **0** | 0 | 182 |
| JS | `node --test src/test/js/*.test.cjs` | 90 | 90 | **0** | 0 | 90 |
| **합계** | | **802** | 799 | **0** | 3 | 726 (통과 723, 건너뜀 3) |
| 데이터 품질 (따로) | `pytest -c scripts/qa/pytest.ini scripts/qa` | 36 | 33 | **0** | xfail 3 (D-2, D-3, D-7 그대로) | 36 (33 + xfail 3) |

늘어난 76개는 모두 이번 결함의 테스트다(Spring +17, ai-server +59). 기존 테스트의 기대를 바꾼 것은 1곳이다: `RestaurantApiIntegrationTests`의 위도 91 사례가 "문구는 보지 않음"에서 한국어 문구 확인으로 바뀌었다.

---

## 15. 결함별 기록

### N-1 (중간) — 쉬다가 받은 첫 질문에서 `OpenAIAPIError`

**먼저 확인한 것 — 이미 있는 재시도·타임아웃 설정**

`runtime.py`의 `ChatOpenAI(timeout=60, max_retries=2)`가 이미 있었다. 이 값은 OpenAI SDK로 그대로 넘어가고, SDK는 408·409·429·5xx·연결 오류·타임아웃을 0.5초 → 1초 간격으로 두 번 더 보낸다(`openai/_base_client.py`의 `_should_retry`, `_constants.py`의 `INITIAL_RETRY_DELAY = 0.5`). 설정 자체는 틀린 곳이 없어 값은 바꾸지 않았다.

화면에 나온 `OpenAIAPIError`는 langchain-openai가 **HTTP 5xx**(`openai.InternalServerError`)를 감싼 클래스다(`langchain_openai/chat_models/base.py`의 `_handle_openai_api_error`). 즉 운영에서 본 실패는 **SDK가 세 번 보내고도 5xx였던 경우**이고, "약 10초 뒤 실패"와도 맞는다. 다만 이것은 코드와 화면 문구로 추론한 것이고 운영 로그로 확인한 것은 아니다.

SDK 재시도가 막지 못하는 두 가지:

1. 간격이 짧다(합쳐 1.5초 남짓). 몇 초 이어지는 장애는 세 번 모두 실패한다.
2. 요청을 보내는 단계에서만 다시 보낸다. HTTP 200으로 스트림이 열린 뒤 중간에 오는 오류(`OpenAIStreamServerError`)는 다시 보내지 않는다. 이 서버는 항상 스트리밍으로 LLM을 부른다.

**고친 방법** — `ai-server/geoagent/llm_retry.py`(새로)의 `ainvoke_with_retry`를 전문 에이전트·단일 에이전트의 `agent` 노드(`graph.py`)와 오케스트레이터 노드(`orchestrator.py`)가 쓴다.

```
  llm.ainvoke(messages) ──성공──▶ 응답 (전과 같음)
       │실패
       ▼
  일시적 오류인가?  ──아니오──▶ 그대로 던짐 (인증 401·권한 403·잘못된 요청 400·모델 없음 404·
       │예                      문맥 초과·한도 소진 insufficient_quota·코드 버그)
       ▼
  이 시도에서 답 글자가 이미 나갔는가? ──예──▶ 그대로 던짐 (다시 부르면 같은 답이 화면에 두 번 나온다)
       │아니오
       ▼
  첫 시도가 30초를 넘겼는가? ──예──▶ 그대로 던짐 (Spring 스트림 한도 300초, 이미 오래 기다림)
       │아니오
       ▼
  로그 "llm retry agent=… error=…" → 2초 쉼 → llm.ainvoke 한 번 더
       ├─ 성공 ──▶ 응답 (화면에는 실패가 보이지 않는다)
       └─ 실패 ──▶ 그대로 던짐 → 전과 같은 처리 (전문 에이전트: agent_error, 스트림: error 이벤트)
```

| 구분 | 무엇을 | 근거 |
| --- | --- | --- |
| 다시 시도하는 오류 | langchain-core `ModelError` 중 `is_retryable`인 것: rate limit(429), 서버 오류(5xx, 스트림 중 `server_error`), 연결 오류, 타임아웃. 그리고 파이썬 `TimeoutError`·`ConnectionError`, `httpx.TransportError` | langchain-core가 공급자와 상관없이 붙여 주는 분류를 그대로 썼다. `openai`를 직접 import하지 않아 키 없이도 모듈이 뜬다 |
| 다시 시도하지 않는 오류 | 인증·권한·잘못된 요청·모델 없음·문맥 초과, `insufficient_quota`, 그 밖의 예외 | 다시 보내도 결과가 같다 |
| 대기 시간 | 2초 (`RETRY_DELAY_SECONDS`) | SDK가 이미 0.5초·1초를 쉬었으므로 그보다 길게. 길수록 사용자가 더 기다린다 |
| 횟수 | 1번 | 과제 조건. LLM 호출 하나가 최악의 경우 OpenAI에 6번 간다(SDK 3번 × 2) |
| 첫 시도 시간 한도 | 30초 (`MAX_FIRST_ATTEMPT_SECONDS`) | 타임아웃(60초 × SDK 3번)까지 다시 하면 Spring의 스트림 한도 300초를 넘는다. 운영에서 본 실패는 약 10초였다 |

**과제 범위보다 넓힌 점**: 과제는 "전문 에이전트의 LLM 호출"이었지만 오케스트레이터 노드에도 같은 함수를 썼다. 11:51 KST 첫 질문이 화면에 `OpenAIAPIError`만 남기고 끝난 경로를 코드로 따라가 보면, 빠른 경로의 전문 에이전트 실패는 `agent_error`로 잡히고 그다음 **오케스트레이터 자신의 LLM 호출**이 실패해야 그 문구가 나온다. 전문 에이전트만 고치면 그 화면은 그대로 남는다.

**사용량·비용이 두 번 세지지 않는지**: `UsageCollector`는 `on_llm_end`에서만 더한다. 실패한 시도는 `on_llm_error`로 끝나 더해지지 않고, 성공한 시도 하나만 `llm_calls`와 토큰에 잡힌다(테스트로 확인). 한 가지 한계: 스트림 중간에 끊긴 시도에서 OpenAI가 실제로 청구한 토큰은 사용량을 받지 못해 집계에 없다. 이것은 전에도 같았다.

**넣은 데이터와 결과** (`ai-server/tests/test_llm_retry.py`, 가짜 LLM `FlakyChatModel`·`FlakyStreamingChatModel`)

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| 질문 "가장 안전한 자치구 3곳은 어디야?", 치안 에이전트 LLM 1번째 시도가 서버 오류 / 타임아웃 / 연결 오류 / rate limit / `httpx.ConnectError`, 2번째부터 정상 | 2초 대기 1번, `agent_end ok=true` 1개, `error` 이벤트 없음, 답과 지도 강조 3곳, 로그에 `agent=safety-agent`와 오류 이름 | ✅ 5종 |
| 도구를 고른 뒤 2번째 LLM 호출에서 서버 오류 1번 | 답이 나오고 도구는 다시 부르지 않음 | ✅ |
| 보통 경로: 오케스트레이터 1번째 시도 서버 오류 + 위임받은 치안 에이전트 1번째 시도 타임아웃 | 각각 한 번씩 다시 불러 "종합 답" | ✅ |
| 단일 에이전트(geo-agent) 1번째 시도 서버 오류 | `done` | ✅ |
| 치안 에이전트가 **두 번 연속** 서버 오류 | 시도 2번에서 멈춤, 전과 같이 `agent_error` → 오케스트레이터가 답 | ✅ |
| 단일 에이전트가 두 번 연속 `OpenAIAPIError` | `error` 이벤트 "답변을 만드는 중 오류가 발생했습니다 (OpenAIAPIError). …" (전과 같은 문구) | ✅ |
| 인증 / 잘못된 요청 / 권한 / `insufficient_quota` / `RuntimeError` | 시도 1번, 대기 없음, `error` | ✅ 5종 |
| 첫 시도가 시간 한도를 넘겨 타임아웃 | 다시 부르지 않음 | ✅ |
| 스트리밍: 글자를 하나도 보내기 전에 실패 | 다시 불러 답이 한 번만 나옴 | ✅ |
| 스트리밍: "Richmond upon "까지 보낸 뒤 실패 | 다시 부르지 않음. 화면 글자는 "Richmond upon " + 기존 안내 "답을 끝까지 만들지 못했습니다. …", "Richmond"는 1번 | ✅ |
| 사용량: 4번 시도 중 2번 실패(서버 오류, 타임아웃) | 실패가 없을 때와 같은 값: `llm_calls` 2, 입력 2,000 · 출력 90 · 추론 30 | ✅ |
| 분류: 일시적 8종 / 영구 10종 / langchain-openai의 실제 클래스 10종(`OpenAIAPIError` 포함) | 다시 시도 / 안 함 / 같은 규칙 | ✅ |

재시도 판단 줄을 일부러 지워 보면 13개가 실패하고, "이미 글자가 나갔으면 안 함" 조건만 지우면 1개가 실패한다(테스트가 실제로 그 동작을 본다는 확인. 확인 뒤 되돌렸다).

### N-3 (낮음) — 숙소가 없는 자치구를 물으면 "필터를 완화하라"고 답함

**원인**: 숙소 검색 도구는 0건일 때 `{"total": 0, "items": []}`만 돌려줬다. "조건이 까다로워서 0건"과 "그 자치구에 숙소 자료가 아예 없어서 0건"(숙소 자료는 33개 자치구 중 15곳에만 있다, D-4)을 구분할 단서가 없었고, 숙소 에이전트 지침에는 "0개면 가격 조건을 완화해서 한 번 더 찾는다"만 있었다.

**고친 방법**

1. **도구 결과** (`tools.py`의 `_explain_empty_borough`): `search_accommodations`에 `borough`를 줬고 `total`이 0이면 결과에 이유를 붙인다.

   ```
   search_accommodations(borough=…, 조건들) → total 0
        │
        ▼
   자치구 이름이 33개 목록에 있는가? ──아니오──▶ emptyReason: unknown_borough ("이름을 확인해 다시 호출")
        │예
        ▼
   다른 조건(가격·방 유형·인원·LSOA 등)이 있었나?
        ├─ 없음 ──▶ 자치구 전체가 0건 ──────────────────────────┐
        └─ 있음 ──▶ 자치구만으로 한 번 더 조회(size=1)             │
                     ├─ 실패 ──▶ 아무것도 붙이지 않음(전과 같음)   │
                     ├─ total 0 ─────────────────────────────────┤
                     │                                           ▼
                     │                emptyReason: no_accommodation_data, boroughTotal: 0
                     │                note: "Sutton 자치구에는 숙소 자료가 한 건도 없습니다(조건과 무관). …
                     │                       다시 호출하지 말고 \"Sutton은(는) 숙소 자료가 없는 지역입니다\"라고 답하세요."
                     └─ total N>0 ──▶ emptyReason: no_match_for_filters, boroughTotal: N
                                      note: "Camden 자치구에는 숙소 자료가 902건 있지만 지금 조건에 맞는 숙소는 없습니다. …"
   ```

   자치구 목록을 코드에 적어 두지 않고 그때 Spring에 물어본다(숙소를 다시 적재해도 맞는다). 추가 요청은 0건이고 다른 조건이 있을 때만 1번이다. 결과가 있거나 자치구를 지정하지 않은 검색은 전과 한 글자도 다르지 않다.
2. **도구 설명**: `emptyReason`의 두 값이 무슨 뜻인지 한 문장을 더했다.
3. **화면 단계 문구** (`tool_results.py`): 자료가 없는 자치구면 "조건에 맞는 숙소 없음" 대신 "숙소 자료가 없는 자치구".
4. **지침** (`agents/accommodation-agent/SOUL.md`): "0개면 가격 조건을 완화" 한 줄을 `emptyReason`별 세 줄로 바꿨다 — `no_accommodation_data`면 "○○은(는) 숙소 자료가 없는 지역입니다."라고 답하고 필터 완화·LSOA별 재조회를 권하지 않으며 다시 검색하지 않는다 / `no_match_for_filters`면 전처럼 가격 조건부터 완화 / `unknown_borough`면 이름을 고쳐 한 번만. `## Never`에도 한 줄. 같은 도구를 쓰는 `agents/geo-agent/SOUL.md`에도 한 줄을 넣었다.

**넣은 데이터와 결과** (`ai-server/tests/test_empty_borough.py`, 가짜 Spring: Sutton 0건, Camden 902건이고 `maxPrice` < 50이면 0건)

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| `borough=Sutton, size=3` | `no_accommodation_data`, `boroughTotal` 0, 안내에 "숙소 자료가 없는 지역", "완화하면 결과가 나올 수 있습니다" 없음, Spring 요청 1번 | ✅ |
| `Sutton` + `maxPrice=100` / 방 유형·인원·정렬 / 소문자 `sutton` + 슈퍼호스트 / `" Sutton "` + LSOA 코드 | 같은 판정, Spring 요청 2번(두 번째는 `borough`와 `size=1`만) | ✅ 4종 |
| `borough=Camden, maxPrice=10` | `no_match_for_filters`, `boroughTotal` 902, 안내에 "완화하면 결과가 나올 수 있습니다" | ✅ |
| `borough=Suton` (오타) | `unknown_borough`, "자료가 없는 지역"이라고 하지 않음 | ✅ |
| `Camden`(결과 있음), `Camden`+`maxPrice=100`, 자치구 없음, LSOA 코드만 0건, 인자 없음 | 붙는 것 없음, 요청 1번 | ✅ 5종 |
| 확인 요청이 500 / 404 / 400 | 원래 결과 그대로 | ✅ 3종 |
| Spring이 400 | `invalid_parameters` 그대로 | ✅ |
| 화면 단계 문구 | Sutton "숙소 자료가 없는 자치구" / Camden + 조건 "조건에 맞는 숙소 없음", 지도 강조 없음 | ✅ |
| 지침·도구 설명 | 새 문구가 있고 옛 한 줄은 없음 | ✅ |
| "Sutton 숙소 3개 보여줘" (빠른 경로 → 숙소 에이전트) | 화면 단계 "숙소 자료가 없는 자치구", 숙소 에이전트 LLM이 답을 쓸 때 받는 도구 결과에 `no_accommodation_data`와 안내 | ✅ |

**확인하지 못한 것**: 실제 모델이 이 결과와 지침을 읽고 "자료가 없는 지역"이라고 답하는지는 OpenAI를 부르지 않아 보지 못했다. 테스트는 "모델에게 그 정보가 전달된다"까지다. 배포 뒤 `qa/ai-eval`의 Q30을 다시 보내 답 문구를 확인해야 한다.

### N-5 (낮음) — 위도·경도 범위 오류 문구가 영어

**원인**: `RestaurantCreateRequest`의 `@DecimalMin("-90") @DecimalMax("90")`(경도는 ±180)에 `message`가 없어 Bean Validation 기본 문구 "must be less than or equal to 90"이 그대로 나갔다.

**고친 코드** — `src/main/java/.../restaurant/dto/RestaurantCreateRequest.java`

```java
// 전
@DecimalMin("-90") @DecimalMax("90")
// 후 (경도도 같은 방식: LONGITUDE_RANGE, ±180)
@DecimalMin(value = "-90", message = LATITUDE_RANGE)
@DecimalMax(value = "90", message = LATITUDE_RANGE)
...
static final String LATITUDE_RANGE = "위도는 -90~90 사이로 입력해 주세요.";
static final String LONGITUDE_RANGE = "경도는 -180~180 사이로 입력해 주세요.";
```

평점의 "평점은 0~5 사이로 입력해 주세요."와 같은 말투다. 범위 값은 바꾸지 않았다.

| 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- |
| 위도 `90.00000001`, `-90.00000001`, `91`, `-999` | 문구 하나만: "위도는 -90~90 사이로 입력해 주세요." | ✅ |
| 경도 `180.00000001`, `-180.00000001`, `181`, `-999` | 문구 하나만: "경도는 -180~180 사이로 입력해 주세요." | ✅ |
| 위도 `90`, `-90`, `89.99999999`, `-89.99999999`, `90.000` / 경도 `180`, `-180`, `179.99999999`, `-179.99999999` | 통과 | ✅ 9종 |
| API `POST /api/restaurants` 위도 `91`, `90.00000001`, `-90.00000001` / 경도 `180.00000001`, `-180.00000001` | 400 + 위 문구 | ✅ 5종 |

---

## 16. 바뀐 파일

| 구분 | 파일 |
| --- | --- |
| 앱 코드 (ai-server, 새로) | `ai-server/geoagent/llm_retry.py` |
| 앱 코드 (ai-server, 고침) | `ai-server/geoagent/graph.py`, `orchestrator.py`, `runtime.py`(주석 한 줄), `tools.py`, `tool_results.py` |
| 에이전트 지침 | `ai-server/agents/accommodation-agent/SOUL.md`, `ai-server/agents/geo-agent/SOUL.md` |
| 앱 코드 (Spring) | `src/main/java/.../domain/restaurant/dto/RestaurantCreateRequest.java` |
| 테스트 (새로) | `ai-server/tests/test_llm_retry.py`, `ai-server/tests/test_empty_borough.py` |
| 테스트 (고침) | `ai-server/tests/fakes.py`(가짜 LLM 2개 추가), `RestaurantCreateRequestValidationTests.java`, `RestaurantApiIntegrationTests.java` |
| 문서 | `docs/testing/defect-fix-log.md`(이 회차), `docs/testing/qa-report-1209-phase2.md`(결함 표 상태 열) |

`pyproject.toml`, `build.gradle`, `qa/`, `scripts/qa/`는 바꾸지 않았다. 새 의존성은 없다(`httpx`·`langchain-core`는 이미 쓰는 것).

## 17. 남은 점

- **N-1의 원인은 여전히 모른다.** 이번 수정은 "일시적인 오류였다면 한 번 더 해 본다"이지 원인을 없앤 것이 아니다. 운영에서는 11:51과 11:53(두 번)에 걸쳐 약 3분 동안 실패가 이어졌고 매번 SDK가 이미 세 번씩 보낸 뒤였다. 그렇게 오래 이어지는 장애라면 **2초 뒤 한 번 더 해도 같은 결과였을 수 있다.** VM의 ai-server 로그(qa-report-1209-phase2.md 10장 1번)에서 02:51~02:54 UTC의 `specialist safety-agent failed` 스택을 봐야 한다. 치안 에이전트만 실패하고 1분 뒤 숙소 에이전트는 성공한 점은 "OpenAI 전체 장애"와 잘 맞지 않는다.
- **N-1 배포 뒤 볼 것**: ai-server 로그의 `llm retry agent=…` 줄. 이 줄이 자주 보이면 원인을 따로 찾아야 하고, 이 줄 뒤에도 실패가 이어지면 대기 시간·횟수를 다시 정한다.
- **N-1 대기 시간**: 다시 시도하는 질문은 답이 2초 + 한 번의 호출 시간만큼 늦어진다. 실패한 시도가 OpenAI에서 과금됐다면(스트림 중간 실패) 그 토큰은 집계에 없다.
- **N-1 하루 질문 수**: 실패한 질문도 하루 질문 수를 줄이는 동작은 그대로다(Spring 쪽, 이번 범위 밖).
- **N-3**: 실제 모델의 답 문구는 배포 뒤 Q30으로 확인한다. LSOA 코드만 지정해 0건인 경우와 오케스트레이터가 두 분야 답을 합칠 때의 문구는 손대지 않았다.
- **N-5**: 화면은 지도 클릭으로만 좌표를 넣어 이 문구를 볼 일이 거의 없다. API를 직접 부르는 경우의 문구다.
