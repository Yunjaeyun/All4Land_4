# SafeStay London QA·QC 1차 보고서

- 작성: 2026-12-09
- 대상: 브랜치 `jaewon3640/geoagent-day1`, 계획 `docs/testing/qa-plan.md`의 1차(① 빠진 기능 테스트·정적 분석·커버리지, ② 데이터 품질 검사)
- 짝 보고서: 데이터 품질·ai-server 정적 분석·커버리지·JS 회귀는 `docs/testing/qa-report-1209-data.md`
- 앞선 테스트: `docs/testing/test-report.md` (맛집·AI 봇 중심, 기준 429개)

## 1. 요약

| 항목 | 결과 |
| --- | --- |
| 새 Java 테스트 | 249개 (파일 9개 + 도우미 1개): 통과 239 · 결함 재현으로 꺼 둠 10 · 실패 0 |
| 찾은 결함 (Java 기능) | 9건: 중간 2 · 낮음 7 (높음 없음). 5절 참고 |
| 데이터 품질 문제 (짝 보고서) | 9건: 중간 4 · 낮음 5 |
| `javac -Xlint:all` | 앱 코드 경고 0건. 새 테스트 코드 경고 2건은 정리해서 0건 |
| Java 커버리지 (JaCoCo) | 줄 81.3% (1,512줄 중 283줄 안 닿음) · 분기 79.9% (807곳 중 162곳 안 닿음) |
| 전체 회귀 | **691개, 실패 0**: Spring 419 · pytest 182 · JS 90. 기준 429개에서 262개 늘었다 |
| 건너뜀 | Spring 13개: DB가 있어야 도는 3개 + 결함 재현 10개 |

앱 코드는 고치지 않았다. 서버·Docker·실제 DB·OpenAI는 쓰지 않았다. 커밋도 하지 않았다.

**먼저 볼 결함 2건 (중간)**

- **U-2**: 한글·이모지 비밀번호가 글자 수 제한(72자) 안이어도 가입이 안 되고, 아이디 칸에 영어 오류 문구가 뜬다. 재현 값: 비밀번호 `"가" × 25`.
- **L-2**: 순위 API(`POST /api/custom-layers/ranking`)는 로그인 없이 부를 수 있는데, 큰 요청 하나가 CPU를 몇 분씩 쓴다. 재현 값: 꼭짓점 10,000개짜리 선 1,000개.

**짝 보고서 요약 (데이터 품질, 워커 B)**: 데이터 품질 검사 36개(통과 33 · 알려진 문제로 표시 3 · 실패 0)를 pytest로 만들었다. LSOA 4,994곳과 숙소 9,993건의 개수·형식·범위·중복·1:1 연결은 기대대로였다. 문제는 9건으로, 사건 0건인 LSOA 13곳이 치안 1등급으로 나오는 것(D-1), LSOA 도형이 겹쳐 숙소 38건이 두 구역에 드는 것(D-2), 숙소 34건이 어느 구역에도 안 드는 것(D-3), 숙소가 15개 자치구에만 있는 것(D-4)이 중간이다. ai-server는 커버리지 97%(182개 통과), `pip-audit` 취약점 0건, `ruff` 19건(모두 스타일)이고, JS는 90개 모두 통과했다. 자세한 수치는 `docs/testing/qa-report-1209-data.md`에 있다.

## 2. 수행 과정

| 순서 | 한 일 | 명령·도구 |
| --- | --- | --- |
| 1 | 계획과 앞선 보고서, 대상 코드 읽기 | `qa-plan.md`, `test-report.md`, `domain/user`, `domain/accommodation`, `domain/agent`, `customlayer`, `SecurityConfig`, `GlobalExceptionHandler` |
| 2 | 빠진 기능 테스트 작성 (파일 9개) | JUnit 5, MockMvc(`@WebMvcTest` + 실제 `SecurityConfig`), Bean Validation, Mockito |
| 3 | 새 테스트만 실행 | `./gradlew test --offline --tests '*SignupRequestValidationTests' …` (9개 클래스, 1분 1초) |
| 4 | 정적 분석 | Gradle 초기화 스크립트로 `-Xlint:all`을 붙여 `compileJava compileTestJava` (`build.gradle`은 안 바꿈) |
| 5 | 커버리지 설정 | `build.gradle`에 `jacoco` 플러그인 추가. `-Pcoverage`를 줄 때만 측정 |
| 6 | 전체 회귀 + 커버리지 (1회) | `./gradlew clean test jacocoTestReport -Pcoverage` (54초) |
| 7 | ai-server 회귀 | `ai-server/.venv/Scripts/python.exe -m pytest -q` |
| 8 | JS 회귀, 데이터 품질 | 워커 B 결과를 씀 (다시 돌리지 않음) |

테스트 방식

- **통합 테스트**: `@WebMvcTest`에 실제 `SecurityConfig`·컨트롤러·서비스·`GlobalExceptionHandler`를 묶고, DB(저장소)만 메모리 Map으로 바꿨다. 포트를 열지 않는다.
- **로그인과 CSRF**: `spring-security-test`가 의존성에 없어서, 세션에 `SecurityContext`와 CSRF 토큰을 넣고 화면과 같은 방식(폼은 `_csrf` 파라미터, fetch는 `X-CSRF-TOKEN` 헤더)으로 보낸다. 공용 코드는 `src/test/java/com/example/AllForLand_SideProj/qa/QaWebSupport.java`.
- **주제도 파일**: 기존 `MapPageIntegrationTests`처럼 `map-only` 프로필(DB 없음)을 테스트 컨텍스트 안에서만 임시 포트로 띄운다. 따로 서버를 실행하지 않는다.
- **결함 표시**: 결함마다 "고쳐지면 통과할 테스트"를 `@Disabled`(이유·재현 값·제안 포함)로 두고, 그 옆에 "지금 동작을 기록하는 테스트"(`…_currentBehavior…`)를 통과 상태로 뒀다. 고친 뒤에는 `@Disabled`를 풀고 현재 동작 테스트를 지운다.

설치한 것: JaCoCo 0.8.14 (Gradle이 처음 한 번 내려받음). 그 밖에는 없다.

도구 버전: JDK 21.0.12, Gradle 9.7.1, Spring Boot 4.1.1, JUnit 5.

## 3. 영역별 결과

| 영역 | 테스트 파일 | 케이스 | 통과 | 결함 표시 | 실패 |
| --- | --- | --- | --- | --- | --- |
| 회원가입·로그인 | `SignupRequestValidationTests`, `AuthFlowIntegrationTests` | 60 | 56 | 4 | 0 |
| 숙소 찜 | `AccommodationFavoriteApiIntegrationTests` | 14 | 13 | 1 | 0 |
| 숙소 검색 | `AccommodationSearchApiBoundaryTests`, `AccommodationSearchFilterTests` | 114 | 112 | 2 | 0 |
| 주제도·LSOA | `ThemeMapStaticDataIntegrationTests`, `LsoaAgentApiSecurityTests` | 29 | 28 | 1 | 0 |
| 나만의 장소 레이어·순위 | `LayerDocumentBoundaryTests`, `LayerRankingLargeShapeTests` | 32 | 30 | 2 | 0 |
| **합계** | 9개 | **249** | **239** | **10** | **0** |

케이스 수는 JUnit이 센 수다(값 목록 테스트는 값마다 1개). 아래 표의 결과 칸은 ✅ 통과, ⚠ 결함(번호는 5절)이다.

### 3-1. 회원가입·로그인

기본 가입 데이터: 아이디 `tester_01`, 비밀번호 `password1`, 닉네임 `테스터`. 케이스마다 한 필드만 바꿨다.

`src/test/java/com/example/AllForLand_SideProj/domain/user/SignupRequestValidationTests.java` (38개, 입력 검증만)

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 아이디 길이 | `"a" × 3 / 4 / 50 / 51` | 거부 / 통과 / 통과 / 거부, 문구 "아이디는 4~50자로 입력해 주세요." | ✅ |
| 아이디 허용 글자 | `abcd`, `ABCD`, `user_01`, `____`, `0000`, `a1_B2` | 통과 | ✅ |
| 아이디 금지 글자 | 빈 값, 공백 4개, 탭·줄바꿈, `user 01`, ` user`, `user-01`, `user.01`, `user@01`, `홍길동입니다`, `ユーザー名`, 폭 없는 공백이 낀 아이디, 전각 `ｕｓｅｒ`, `user😀`, `<script>`, `' OR '1'='1`, `admin'--`, `a;b;c` (19종) | 모두 거부 | ✅ |
| 아이디 없음 | `null` | 거부, "아이디를 입력해 주세요." | ✅ |
| 비밀번호 길이 | `"p" × 7 / 8 / 72 / 73` | 거부 / 통과 / 통과 / 거부 | ✅ |
| 비밀번호 빈 값 | `null`, 빈 값, 공백 8개, 탭 8개 | 거부 | ✅ |
| 비밀번호 글자 종류 | `pass word`, `비밀번호비밀번호`, `😀😀😀😀`, `' OR 1=1 --`, `<b>12345` | 통과 | ✅ |
| 비밀번호 확인 빈 값 | `null`, 빈 값, 공백 3개 | 거부 | ✅ |
| 73자 비밀번호의 안내 문구 | `"p" × 73` | 최대 길이(72)를 알려 줌 | ⚠ U-4: "8자 이상 입력해 주세요"로 안내 |
| 닉네임 길이 | `"가" × 1 / 50 / 51` | 통과 / 통과 / 거부 | ✅ |
| 닉네임 빈 값 | `null`, 빈 값, 공백 3개, 탭·줄바꿈, 전각 공백(U+3000), em space(U+2003) | 거부 | ✅ |
| 닉네임 보이는 글자 | `테스터`, `Tester`, `7`, `😀`, `<img src=x onerror=alert(1)>` | 통과 (화면에서 이스케이프) | ✅ |
| 보이지 않는 글자만 있는 닉네임 | U+200B, U+200B × 2, U+00A0, U+FEFF, U+2060, U+200D, U+00AD, U+3164, 섞은 값 (9종) | 거부 | ⚠ U-1: 통과함 |

`src/test/java/com/example/AllForLand_SideProj/domain/user/AuthFlowIntegrationTests.java` (22개, 실제 보안 설정 + 실제 BCrypt + 실제 화면)

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 로그인·가입 화면 | `GET /login`, `/signup`, `/login?error`, `/login?signup` | 로그인 없이 200, `_csrf` 입력란, 안내 문구 | ✅ |
| 비밀번호 해시 저장 | 가입 `password1`, 닉네임 `"  테스터  "` | 저장값이 BCrypt(`$2a$10$…`), 원문과 다름, 닉네임 공백 정리, 역할 USER | ✅ |
| 같은 비밀번호 두 계정 | `tester_01`, `tester_02` 모두 `password1` | 해시가 서로 다름 (솔트) | ✅ |
| 역할 조작 | 가입 요청에 `role=ADMIN`, `id=1` 추가 | 무시, USER로 가입 | ✅ |
| 중복 아이디 | `tester_01`을 두 번 가입 | 200 + "이미 사용 중인 아이디입니다.", 첫 계정 유지 | ✅ |
| 비밀번호 확인 불일치 | `password1` / `password2` | "비밀번호가 서로 달라요. 다시 확인해 주세요.", 저장 안 함 | ✅ |
| 잘못된 입력 11종 | `abc`, `"a" × 51`, `홍길동입니다`, `user name`, 빈 아이디, `"p" × 7`, 빈 비밀번호, 빈 확인, 빈 닉네임, 공백 닉네임, `"가" × 51` | 필드별 한국어 문구, 저장 안 함 | ✅ |
| 경계 길이 가입 | 아이디 `"a" × 4`·비밀번호 `"p" × 8`·닉네임 `가` / 아이디 `"a" × 50`·비밀번호 `"p" × 72`·닉네임 `"가" × 50` | 둘 다 가입됨 | ✅ |
| 실패 화면 | 아이디 `ab`, 비밀번호 `s3cret-PASSWORD`, 닉네임 `<script>alert(1)</script>` | 비밀번호가 다시 실리지 않음, 닉네임은 `&lt;script&gt;`로 이스케이프 | ✅ |
| CSRF 없는 가입 | 토큰 없음 / `_csrf=wrong` | 403, 저장 안 함 | ✅ |
| 아이디 대소문자 | `tester_01`, `Tester_01` | (현재 동작 기록) 서로 다른 계정 2개 | ✅ 관찰 U-5 |
| 다바이트 비밀번호 | `"가" × 24`(72바이트) / `"가" × 25`(25자, 75바이트) | 둘 다 가입됨 | ⚠ U-2: 25자는 실패, 영어 문구 표시 |
| 같은 아이디 동시 가입 | 중복 확인은 통과, 저장에서 유니크 제약 오류 | "이미 사용 중인 아이디입니다." | ⚠ U-3: 예외가 그대로 나감(500) |
| 로그인 성공 | `tester_01` / `password1` | 302 `/map`, 세션 ID가 바뀜 (세션 고정 방지) | ✅ |
| 로그인 실패 10종 | 틀린 비밀번호 `password2`, `PASSWORD1`, `"password1 "`, 빈 비밀번호, 없는 아이디 `nobody`, `TESTER_01`, 빈 아이디, `tester_01' OR '1'='1`, 비밀번호 `' OR '1'='1`, 아이디·비밀번호 10,000자 | 모두 302 `/login?error` (아이디가 있는지 알려 주지 않음), 로그인 안 됨 | ✅ |
| CSRF 없는 로그인 | 토큰 없음 | 403 | ✅ |
| 열린 리다이렉트 | 로그인 요청에 `continue=https://evil.example`, `redirect=…` | 항상 `/map` | ✅ |
| 로그아웃 | `POST /logout` 토큰 없음 / 있음 | 403(로그인 유지) / 302 `/`, 세션 무효 | ✅ |
| GET 로그아웃 | `GET /logout` | 로그아웃되지 않음 | ✅ |
| 비로그인 보호 API | `/api/accommodations/favorites`, `/api/custom-layers`, `/api/agent/usage`, `/api/agent/conversations` | 401 (로그인 화면으로 보내지 않음) | ✅ |

### 3-2. 숙소 찜

`src/test/java/com/example/AllForLand_SideProj/domain/accommodation/AccommodationFavoriteApiIntegrationTests.java` (14개)

준비 데이터: 숙소 1번 `Camden · 전체 집 · 침실 1개`(120.00), 2번 `Hackney · 개인실 · 침실 1개`(60.00), 3번 `Newham · 공용실 · 스튜디오`(25.00). 사용자 `alice`, `bob`은 있고 `ghost`는 DB에 없다.

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 비로그인 | 목록 GET, 찜 POST, 해제 DELETE (CSRF 토큰 있음) | 모두 401 | ✅ |
| CSRF 없음 | alice가 토큰 없이 / `X-CSRF-TOKEN: wrong`으로 POST·DELETE | 403, 찜 수 그대로 | ✅ |
| 찜 → 목록 → 해제 | alice가 1번, 3번 찜 후 3번, 1번 해제 | 201, 목록은 최근 순 `[3, 1]`·`favorited=true`, 해제 204, 마지막에 빈 목록 | ✅ |
| 중복 찜 | 1번을 3번 연속 찜 | 매번 201, 저장은 1건 | ✅ |
| 찜하지 않은 것 해제 | 2번, 999999번, 같은 것 두 번 해제 | 모두 204 | ✅ |
| 없는 숙소 | `999999`, `0`, `-1`, `9223372036854775807` | 404 "숙소를 찾을 수 없습니다." | ✅ |
| 숫자가 아닌 ID | `abc`, `1.5`, `9223372036854775808`, `1e3`, `1 OR 1=1`, `1;DROP` | 400 | ✅ |
| 느슨한 숫자 표기 | `0x1`, `１`(전각), `+1`, `#1`, `01` | (현재 동작 기록) 모두 1번 숙소로 처리, 201 | ✅ 관찰 |
| 세션은 있는데 DB에 없는 사용자 | `ghost` | 404 "로그인 정보를 찾을 수 없습니다." (500 아님) | ✅ |
| 남의 찜 | alice가 1·2번, bob이 2번 찜. bob이 1번, 2번 해제 | alice의 찜 2건 그대로, bob은 0건 | ✅ |
| 사용자 바꿔치기 | bob이 `?loginId=alice`로 목록·해제 | alice 것은 안 보이고 안 지워짐 | ✅ |
| 검색 결과의 찜 표시 | alice가 2번 찜 후 alice·bob·비로그인이 검색 | alice만 `[false, true, false]`, 나머지는 모두 false | ✅ |
| 동시에 두 번 찜 | 저장에서 유니크 제약 오류 | 201 (이미 찜함으로 처리) | ⚠ F-1: 예외가 그대로 나감(500) |

### 3-3. 숙소 검색

`src/test/java/com/example/AllForLand_SideProj/domain/accommodation/AccommodationSearchApiBoundaryTests.java` (97개, `GET /api/accommodations/search`)

DB는 빈 결과를 주는 가짜다. 그래서 "어떤 값이 400이고 어떤 값이 DB까지 가는지"와 "DB에 넘기는 페이지·정렬"을 본다.

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 조건 없음 | 파라미터 없음, 비로그인 | 200, `total·page·size·hasNext·items`, 기본 30건, 정렬 `priceTotal ASC, id ASC` | ✅ |
| 통과하는 경계값 44종 | `minPrice` 0 / 0.00 / 0.01 / 99999999.99 / 1E+3, `maxPrice` 0 / 43955.62 / 99999999999999999999, `guests` 1 / 20, `minBedrooms` 0 / 20, `maxSafetyLevel` 1 / 5, `minSatisfaction` 0 / 100 / 99.9, `page` 0 / 1, `size` 1 / 100, `superhostOnly` true / false / on / 1, `safestTop` true / false, `roomType` 3종, `sort` 5종, `lsoaCode` E01000001 / e01000001, `borough` Camden / Kensington and Chelsea, `keyword` camden / `%` / `_` / `' OR 1=1 --` / `<script>alert(1)</script>` | 200, DB 호출 | ✅ |
| 통과하는 길이 | `keyword` `"가" × 100`, `borough` `"a" × 50`, 빈 값들 | 200 | ✅ |
| 최소 = 최대 | `minPrice=100&maxPrice=100`, `0 / 0`, `100.00 / 100` | 200 | ✅ |
| 거부하는 경계값 22종 | `minPrice` -1 / -0.01, `maxPrice` -1, `guests` 0 / -1 / 21, `minBedrooms` -1 / 21, `maxSafetyLevel` 0 / 6, `minSatisfaction` -0.1 / 100.1, `page` -1, `size` 0 / -1 / 101 / 9999, `lsoaCode` `Camden 001A` / `E0100000` / `E010000011` / `W01000001` / `E01000001' OR '1'='1` | 400 + 한국어 문구, DB 호출 없음 | ✅ |
| 형식이 틀린 값 18종 | `minPrice` abc / 1,000 / NaN / Infinity, `maxPrice` £100, `guests` 1.5 / 2147483648 / two, `minBedrooms` 1e1, `page` abc, `size` ten, `roomType` HOTEL / entire_home, `sort` PRICE / `priceTotal; DROP TABLE accommodations` / price_asc, `superhostOnly` maybe, `safestTop` 2 | 400, DB 호출 없음 | ✅ |
| 형식이 틀린 값의 문구 | `minPrice=abc`, `guests=1.5`, `roomType=HOTEL`, `sort=PRICE`, `superhostOnly=maybe` | "입력값의 형식이 올바르지 않습니다." | ⚠ A-2: 내부 클래스 이름이 영어로 나감 |
| 거부하는 길이 | `keyword` `"가" × 101`, `borough` `"a" × 51`, `keyword` 10만 자 | 400 + 문구 | ✅ |
| 최소 > 최대 | `minPrice=500&maxPrice=100`, `100.01 / 100` | 400 "최소 가격이 최대 가격보다 클 수 없습니다." | ✅ |
| 아주 큰 지수 | `minPrice=1E-999999999`, `maxPrice=1E+999999999`, `minSatisfaction=1E+999999999` | 3초 안에 200 또는 400 (멈추지 않음) | ✅ |
| 빈 `lsoaCode` | `lsoaCode=` | (현재 동작 기록) 400 "LSOA 코드 형식이 아닙니다" | ✅ 관찰 |
| 페이지·정렬 전달 | `page=3&size=100&sort=METRO_ASC` | DB에 3쪽·100건·`distanceMetroKm ASC, id ASC` | ✅ |
| 가장 안전한 순 | `safestTop=true&sort=PRICE_DESC` | `sort`를 무시하고 조건식 안에서 정렬 | ✅ |
| 아주 큰 페이지 | `page=21474837&size=100`, `page=2147483647` | 400 | ⚠ A-1: 200으로 DB까지 감. 실제 DB에서는 500 |
| 쓰기 요청 | `POST /api/accommodations/search` 토큰 없음 | 403 | ✅ |

`src/test/java/com/example/AllForLand_SideProj/domain/accommodation/AccommodationSearchFilterTests.java` (17개, 필터가 만드는 조건식)

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 조건 없음 | 빈 요청 | 비교·정렬을 하나도 걸지 않음 | ✅ |
| 가격 범위 | `minPrice=0`, `maxPrice=43955.62` | `priceTotal >= 0`, `priceTotal <= 43955.62` (양 끝 포함) | ✅ |
| 인원·침실·만족도 | `guests=6`, `minBedrooms=0`, `minSatisfaction=100` | 세 값 모두 "이상" | ✅ |
| 치안 등급 | `maxSafetyLevel=3` | 구역의 `safetyLevel <= 3` | ✅ |
| 슈퍼호스트 | `false`, 없음, `true` | `true`일 때만 조건 추가 | ✅ |
| 방 유형 | `SHARED_ROOM` | 정확히 일치 | ✅ |
| 검색어 | `Camden`, `"  CAMDEN  "`, `100%`, `a_b`, `a\b`, `' OR 1=1 --`, `전체 집` | 소문자·공백 정리, `%`·`_`·`\`는 이스케이프, 숙소 이름과 LSOA 이름에서 찾음 | ✅ |
| 공백 검색어 | `"   "` | 조건 없음 | ✅ |
| 가장 안전한 순 | `safestTop=true` | 구역 없는 숙소 제외, 치안 등급 → 사건률 → 가격 → id 순. 개수 쿼리에는 정렬 없음 | ✅ |
| 정렬 5종 | `PRICE_ASC`, `PRICE_DESC`, `SATISFACTION_DESC`, `CITY_CENTER_ASC`, `METRO_ASC` | 값 없는 숙소는 뒤로, 같은 값은 id 순 | ✅ |
| 자치구 목록 | `Westminster 013B`, `Camden 001A`, `Camden 028C`, `Kensington and Chelsea 021D`, `City of London 001F` | 끝 코드를 떼고 중복 없이 가나다순 4곳 | ✅ |
| 자치구별 숙소 수 | `Camden 12`, `Westminster 7` | 이름 → 숫자 | ✅ |

계획 표의 "거리 필터"는 코드에 없다. 거리는 정렬(`CITY_CENTER_ASC`, `METRO_ASC`)로만 쓰여서 정렬 테스트로 확인했다. 필터가 실제 숙소를 맞게 고르는지는 DB가 있어야 확인할 수 있어 2차로 넘긴다.

### 3-4. 주제도·LSOA

`src/test/java/com/example/AllForLand_SideProj/domain/lsoa/ThemeMapStaticDataIntegrationTests.java` (12개, `map-only` 프로필)

지도 화면은 정적 파일 `/data/london-lsoa-themes.json` 하나로 치안·인구·녹지·숙소 가격 주제도를 그린다. 따로 주제도 API는 없다.

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 공개 여부 | `GET /data/london-lsoa-themes.json` 비로그인 | 200, `application/json`, 쿠키를 만들지 않음 | ✅ |
| GeoJSON 형식 | 응답 본문 | `FeatureCollection`, 좌표계 CRS84, `features` 4,994개 = `metadata.featureCount` | ✅ |
| 도형과 속성 | feature 4,994개 | 모두 `Polygon`·`MultiPolygon`, 화면이 읽는 속성 15개가 모두 있음 | ✅ |
| 등급 범위 | 등급 필드 4개 | 치안·인구·녹지는 1~5, 숙소만 null 허용. 숙소 표본 5건 미만이면 가격·등급이 함께 null (4,272곳) | ✅ |
| 범례 경계값 | `metadata.indicators` | 치안·인구·숙소 4개, 녹지 3개, 오름차순 | ✅ |
| 압축 전송 | `Accept-Encoding: gzip` | `Content-Encoding: gzip`, 풀면 원본과 같음, 절반 이하 | ✅ 5,403,467 → 1,046,734바이트 (19%) |
| 조건부 요청 | `If-Modified-Since: <Last-Modified 값>` | 304, 본문 없음 | ✅ |
| 메서드 | `HEAD` / `POST`, `PUT`, `DELETE` | 200 / 403 또는 405 | ✅ |
| 없는 파일 | `/data/london-lsoa-themes.geojson`, `/data/E01999999.json`, `/data/` | 404 | ✅ |
| 노출 범위 | `/data/london-airbnb-listings.json`, `/data/../application.yml`, `/data/..%2f..%2fapplication.yml`, `/data/%2e%2e/%2e%2e/application.yml`, `/application.yml`, `/data/..%5c..%5capplication.yml`, `/db/lsoa-indicators.sql`, `/.env` | 숙소 원본은 404, 나머지는 200이 아니고 설정 내용이 없음 | ✅ |
| 예시 파일 | `/data/personal-ranking-example.json` | 200, 항목 8개 | ✅ |
| DB가 필요한 API | `/api/accommodations/search`, `/boroughs`, `/favorites` | `map-only`에서는 404, 404, 401 | ✅ |

`src/test/java/com/example/AllForLand_SideProj/domain/lsoa/LsoaAgentApiSecurityTests.java` (17개, `/api/agent/lsoas`, `/lsoas/{code}`, `/indicators`)

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 없는 코드 | `E01999999` | 404 "LSOA를 찾을 수 없습니다: E01999999" | ✅ |
| 형식이 틀린 코드 8종 | `E0100000`, `E010000011`, `W01000001`, `abc`, `E01ABCDEF`, `E01000001'--`, `E01 00001`, 전각 `Ｅ01000001` | 400 "LSOA 코드 형식이 아닙니다…", DB 호출 없음 | ✅ |
| 코드 정리 | `" e01034214 "` | 공백·소문자를 정리해 `E01034214`로 조회 | ✅ |
| 상세 응답 형식 | `E01034214` (Newham 038B, 사건 0건, 인구 1,835) | 필드 16개. 사건률 0.0·치안 1등급, 숙소 가격·등급은 null | ✅ (D-1과 이어짐: "자료 없음"으로 바꿀지는 오너 결정) |
| 지표 설명 | `GET /api/agent/indicators` | 치안 경계 `[50.84, 73.57, 100.38, 147.06]`, 녹지 `[1.48, 5.69, 16.66]` (주제도 파일과 같음) | ✅ |
| 등급·개수 범위 | `maxSafetyLevel` 1 / 5 / 0 / 6 / -1, `limit` 1 / 50 / 0 / 51 / -1 / 9999, `maxCrimeRate` -0.01 / 0, `minMedianPrice=200&maxMedianPrice=100`, `borough=Atlantis` | 범위 안은 200, 밖은 400 + 문구 | ✅ |
| 목록 응답 형식 | 조건 없음 | `total·returned·sort(crimeRate)·order(asc)·items` | ✅ |
| 읽기 전용 | 비로그인 GET / 로그인 + CSRF로 POST·PUT·DELETE·PATCH / 비로그인 POST | 200 / 403 / 401 | ✅ |
| 숫자가 아닌 값의 문구 | `limit=abc`, `maxCrimeRate=ten` | "입력값의 형식이 올바르지 않습니다." | ⚠ A-2: `java.lang.Integer`, `java.math.BigDecimal`이 문구에 나감 |

`safetyzone` 패키지에는 API가 없다(적재기와 엔티티만 있음). 치안구역 값은 위 LSOA API와 데이터 품질 검사에서 봤다.

### 3-5. 나만의 장소 레이어·순위

기본 항목: id 1, 이름 `Spot`, 9월, `18:00`, 보임, 사진 없음, 마커, 색 `#247b65`, 위치 (51.5, -0.1).

`src/test/java/com/example/AllForLand_SideProj/customlayer/LayerDocumentBoundaryTests.java` (20개)

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 빈 문서 | 항목 0개 / 문서 `null` / 목록 `null` / 항목 `null` | 통과 / 나머지는 400 | ✅ |
| 빈 도형 11종 | 도형 없음, 종류 없음, 위치 없는 마커, 위도 없는 마커, 꼭짓점 없는 다각형·선, 좌표 없는 사각형, 반지름 없는 원, `hexagon`, 빈 종류 | 400 + 도형별 문구 | ✅ |
| 꼭짓점 수 | 선 1 / 2, 다각형 2 / 3, 다각형·선 10,000 / 10,001 | 거부 / 통과, 거부 / 통과, 통과 / 거부 | ✅ |
| 좌표 | (90, 180), (-90, -180), (0, 0), (-0.0, -0.0) / 90.0000001, -180.0000001, NaN, ±무한대 | 통과 / 400 | ✅ |
| 원 반지름 | `Double.MIN_VALUE`, 0.001, 20,000,000 / 0, -0.0, -1, 20,000,000.01, NaN, 무한대 | 통과 / 400 | ✅ |
| 사각형 | 지구 전체, 아주 작은 사각형 / 높이 0, 너비 0, 남북 뒤집힘, 날짜변경선 넘김, 위도 91 | 통과 / 400 | ✅ |
| 이름 길이 | `"가" × 1 / 100 / 101`, `null`, 빈 값, 공백, 탭·줄바꿈, 전각 공백 | 통과 / 통과 / 거부, 빈 값은 거부 | ✅ |
| 이름 정리 | `"  Spot  "`, 공백 포함 101자, `"😀" × 50 / 51` | `Spot`으로 저장, 정리 전 길이로 세서 거부, 이모지는 2칸으로 셈(통과 / 거부) | ✅ 관찰 |
| 보이지 않는 글자만 있는 이름 | U+200B, U+200B × 2, U+00A0, U+FEFF, U+2060, U+3164 | 거부 | ⚠ L-1: 저장됨 |
| 월·시간 | 월 1 / 12 / 0 / 13 / -1 / 최댓값, 시간 `00:00`, `23:59`, `09:05` / `24:00`, `23:60`, `9:00`, `09:5`, `09:00:00`, 앞 공백, 뒤 줄바꿈, 전각 숫자, `ab:cd`, 빈 값 | 범위 안은 통과, 밖은 400 | ✅ |
| 색 | `#000000`, `#FFFFFF`, `#aBcDeF` / `#fff`, `247b65`, `#247b6`, `#247b650`, `#gggggg`, `red`, `#247b65;background:url(x)`, 뒤 줄바꿈 | 통과 / 400 | ✅ |
| 항목 ID | 1, `Long.MAX_VALUE` / 0, -1, `Long.MIN_VALUE` | 통과 / 400 | ✅ |
| 항목 수 한도 | 1,000개 / 1,001개 | 통과 / 400 "최대 1,000개까지" | ✅ |
| 사진 형식 | png·jpeg·webp / 빈 값, `blob:`, `https://`, gif, svg, `text/html`, 내용 없음, 공백 포함, 줄바꿈, base64 표시 없음, 대문자, `<script>` | 통과 / 400 | ✅ |
| 사진 한 장 크기 | 7,000,000자 / 7,000,001자 | 통과 / 400, 10초 안에 끝남 | ✅ |
| 사진 총 크기 | 7,000,000 + 7,000,000 + 6,000,000 / 6,000,001 | 통과 / 400 "사진 총 용량이 너무 큽니다" | ✅ |
| 실패한 저장 | 1,000개 저장 뒤 1,001개 저장 시도 | 이전 1,000개가 그대로, 다른 세션에는 안 보임 | ✅ |
| 세션 종료 | 세션 두 개에 저장 후 하나 종료 | 끝난 세션의 저장본만 지움 | ✅ |
| 조회 필터 | 월 1 / 12 / 0 / 13 / -1, 시간 `00:00~23:59`, `00:00~00:00`, `23:59~00:00`, 시작만, 종료만, `24:00~25:00` | 범위 안은 맞는 개수, 밖은 400 | ✅ |

`src/test/java/com/example/AllForLand_SideProj/customlayer/LayerRankingLargeShapeTests.java` (12개, 실제 지도 데이터로 순위 계산)

| 케이스 | 넣은 데이터 | 기대 | 결과 |
| --- | --- | --- | --- |
| 아주 큰 도형 | 지구 전체 사각형, 런던 중심 반지름 20,000km 원, 적도 (0, 0) 반지름 20,000km 원 | 자치구 33곳 모두와 겹침 | ✅ |
| 지구 반대편 원 | (-51.5, 179.9) 반지름 20,000km | 바깥쪽 자치구만 닿음 (구면 거리 계산) | ✅ 19곳. Havering·Hillingdon 포함, City of London·Westminster 제외 |
| 런던 밖 도형 | 파리 마커, (0, 0), 북극, 호주 사각형, 파리 1km 원 | 겹치는 곳 0, 밖 5개 | ✅ |
| 아주 작은 도형 | 버킹엄 궁전 근처 반지름 0.001m 원, 0.0000001도 사각형 | Westminster 1곳, 2개 | ✅ |
| 면적·길이 없는 도형 | 한 점에 모인 다각형, 일직선 다각형, 한 점에 모인 선 | 400 "교차하거나 면적·길이가 없는 도형을 확인하세요." | ✅ |
| 숨긴 항목 | 숨긴 지구 전체 사각형 | 분석 0개 | ✅ |
| 빈 문서 | 항목 0개 / 문서 `null` / 정렬 기준 `INTEREST`, 빈 값 | 빈 순위 / 400 / 거부 | ✅ |
| 처리 시간: 지구 사각형 1,000개 | 항목 1,000개 | 30초 안 | ✅ 816ms |
| 처리 시간: 10,000각형 1개 | 런던을 덮는 다각형 | 30초 안 | ✅ 85ms |
| 처리 시간: 작은 선 100개 | 꼭짓점 100개, 어느 구역과도 안 겹침 | 60초 안, 시간 기록 | ✅ 2,211ms |
| 처리 시간: 가장 비싼 선 5개 | 꼭짓점 10,000개, 런던을 감싸지만 안 겹침 | 60초 안, 시간 기록 | ✅ 2,439ms (1개에 487ms) |
| 한도까지 채운 요청 | 꼭짓점 10,000개 선 × 1,000개 | 5초 안에 끝나거나 400으로 거절 | ⚠ L-2: 몇 분 걸림 |

지도 데이터를 읽는 시간(`RegionCatalog` 생성)은 573ms였다.

## 4. 정적 분석·커버리지

### 4-1. `javac -Xlint:all`

| 대상 | 결과 |
| --- | --- |
| `src/main/java` (92개 파일) | 경고 0건 |
| `src/test/java` (새 테스트 포함) | 경고 2건 → 정리해서 0건. `AccommodationSearchFilterTests.java:115`의 제네릭 경고(`unchecked`)에 `@SuppressWarnings`를 붙임 |

컴파일러가 따로 내는 "No processor claimed any of these annotations" 알림은 Lombok만 어노테이션을 처리해서 나오는 것으로, 코드 문제가 아니라서 세지 않았다. 지난 보고서와 같다.

Gradle 의존성 주요 버전 (참고): Spring Boot 4.1.1, Spring Framework 7.0.9, Spring Security 7.1.1, Tomcat 11.0.24, Hibernate 7.4.5, PostgreSQL 드라이버 42.7.13, Jackson 3.1.5, Thymeleaf 3.1.5, JTS 1.20.0, Logback 1.5.38. 취약점 DB와 대조하는 도구(OWASP Dependency-Check)는 무거워서 돌리지 않았다. 2차의 CI 항목으로 넘긴다.

### 4-2. JaCoCo 커버리지

명령: `./gradlew test jacocoTestReport -Pcoverage`. 리포트는 `build/reports/jacoco/test/html/index.html`.

**전체: 줄 81.3% (1,512줄 중 283줄 안 닿음) · 분기 79.9% (807곳 중 162곳 안 닿음) · 명령 82.2%**

| 패키지 | 줄 | 안 닿은 줄 | 줄 % | 분기 | 안 닿은 분기 | 분기 % |
| --- | --- | --- | --- | --- | --- | --- |
| (루트: `MapController`, 시작 클래스) | 10 | 2 | 80.0 | 0 | 0 | - |
| `config` | 1 | 1 | 0.0 | 0 | 0 | - |
| `customlayer` | 2 | 0 | 100.0 | 0 | 0 | - |
| `customlayer.ranking` | 126 | 1 | 99.2 | 85 | 15 | 82.4 |
| `customlayer.storage` | 76 | 0 | 100.0 | 131 | 3 | 97.7 |
| `customlayer.storage.db` | 82 | 29 | 64.6 | 49 | 14 | 71.4 |
| `domain.accommodation.controller` | 13 | 3 | 76.9 | 2 | 1 | 50.0 |
| `domain.accommodation.dto` | 25 | 0 | 100.0 | 6 | 0 | 100.0 |
| `domain.accommodation.enums` | 2 | 0 | 100.0 | 0 | 0 | - |
| `domain.accommodation.init` | 32 | 32 | 0.0 | 7 | 7 | 0.0 |
| `domain.accommodation.service` | 88 | 0 | 100.0 | 54 | 1 | 98.1 |
| `domain.agent.chat` | 412 | 29 | 93.0 | 178 | 32 | 82.0 |
| `domain.agent.controller` | 4 | 0 | 100.0 | 0 | 0 | - |
| `domain.agent.conversation` | 196 | 66 | 66.3 | 106 | 36 | 66.0 |
| `domain.agent.dto` | 32 | 0 | 100.0 | 8 | 2 | 75.0 |
| `domain.agent.service` | 201 | 45 | 77.6 | 113 | 22 | 80.5 |
| `domain.lsoa.init` | 34 | 34 | 0.0 | 14 | 14 | 0.0 |
| `domain.restaurant.controller` | 8 | 0 | 100.0 | 4 | 0 | 100.0 |
| `domain.restaurant.dto` | 15 | 0 | 100.0 | 2 | 0 | 100.0 |
| `domain.restaurant.entity` | 1 | 0 | 100.0 | 6 | 0 | 100.0 |
| `domain.restaurant.service` | 29 | 0 | 100.0 | 10 | 0 | 100.0 |
| `domain.safetyzone.init` | 20 | 20 | 0.0 | 4 | 4 | 0.0 |
| `domain.user.controller` | 21 | 0 | 100.0 | 12 | 2 | 83.3 |
| `domain.user.dto` | 1 | 0 | 100.0 | 0 | 0 | - |
| `domain.user.enums` | 2 | 0 | 100.0 | 0 | 0 | - |
| `domain.user.service` | 18 | 0 | 100.0 | 4 | 1 | 75.0 |
| `global.config` | 25 | 0 | 100.0 | 0 | 0 | - |
| `global.entity` | 1 | 0 | 100.0 | 0 | 0 | - |
| `global.exception` | 16 | 7 | 56.2 | 2 | 2 | 0.0 |
| `global.init` | 14 | 14 | 0.0 | 4 | 4 | 0.0 |
| `global.security` | 5 | 0 | 100.0 | 6 | 2 | 66.7 |

Lombok이 만든 코드와 엔티티의 getter도 숫자에 들어 있다. 이번에 테스트를 넣은 `domain.user`, `domain.accommodation.service`, `customlayer.storage`는 줄 100%다.

테스트가 닿지 않는 중요한 코드

| 위치 | 안 닿은 줄 | 내용 | 중요도 | 제안 |
| --- | --- | --- | --- | --- |
| `domain/agent/conversation/JdbcAgentConversationStore.java` | 63줄 전부 | 운영에서 대화를 저장·조회·삭제하는 SQL. 테스트는 메모리 저장소만 쓴다 | 높음. 운영 경로인데 SQL이 한 번도 실행되지 않는다 | 2차: PostGIS 서비스 컨테이너에서 `AgentConversationPostgresTests`(지금 건너뜀)를 돌린다 |
| `domain/agent/service/AgentLsoaRepository.java` | 67줄 중 44줄 | LSOA 검색·자치구 집계 SQL 실행과 결과 변환. SQL 문자열을 만드는 부분만 테스트됨 | 높음. AI 답변의 수치가 여기서 나온다 | 2차: `AgentPostgresQueryTests`(지금 건너뜀)를 DB와 함께 돌린다 |
| `domain/accommodation/init/AccommodationDataLoader.java` | 32줄 전부 | 숙소 9,993건 적재, 좌표로 LSOA를 찾는 SQL(`ST_Covers … LIMIT 1`) | 높음. 데이터 문제 D-2, D-3이 여기서 생긴다 | 2차: 적재 뒤 행 수와 `safety_zone_id IS NULL` 개수를 확인한다 |
| `domain/lsoa/init/LsoaIndicatorDataLoader.java`, `domain/safetyzone/init/SafetyZoneDataLoader.java` | 34줄, 20줄 전부 | LSOA 지표·치안구역 적재 | 중간. 시작할 때 한 번 돌고, 틀리면 지도 전체가 틀린다 | 2차: 적재 뒤 4,994행과 1:1 연결을 확인한다 |
| `customlayer/storage/db/DatabaseLayerRepository.java` | 24줄 전부 | 로그인 사용자의 레이어를 DB에 저장·조회 | 중간. `LayerPostgisRepositoryTests`가 DB가 없어 건너뜀 | 2차: DB와 함께 돌린다 |
| `global/init/SchemaPatchRunner.java` | 14줄 전부 | 시작할 때 스키마를 고치는 SQL | 중간. 운영 DB를 바꾸는 코드 | 2차: 빈 DB와 기존 DB에서 한 번씩 시작해 본다 |
| `domain/agent/chat/AgentChatController.java` | 141줄 중 20줄 (123-126, 192-194, 220-238, 257-273) | AI 서버 연결 실패·중간 끊김 같은 오류 처리 길 | 중간. 사용자에게 보이는 복구 경로 | 가짜 AI 서버가 중간에 끊는 테스트를 추가한다 |
| `global/exception/GlobalExceptionHandler.java:33-41` | 6줄 | `handleBind`와 `bindMessage`. 전체 419개 테스트에서 한 번도 실행되지 않는다 | 낮음. 결함 A-2의 근거다: "형식이 틀린 값" 문구를 바꾸는 코드가 있지만 실제 요청은 `handleValidation`으로 간다 | A-2를 고치면 함께 해결된다 |
| `domain/accommodation/controller/AccommodationController.java:31, 36` | 2줄 | 자치구 목록·자치구별 숙소 수 엔드포인트 | 낮음. 서비스 쪽은 테스트됨 | MockMvc 테스트 2개 |

안 닿은 줄 283줄 가운데 약 230줄은 DB가 있어야 도는 코드다(적재기, JDBC 저장소, SQL 실행). 로컬 오프라인 테스트로 채울 수 있는 것은 `AgentChatController`의 오류 길 정도다.

## 5. 발견한 결함 (심각도 순)

| 번호 | 심각도 | 결함 | 재현 데이터 | 제안 수정 | 재현 테스트 |
| --- | --- | --- | --- | --- | --- |
| U-2 | 중간 · 수정됨(12-09) | 한글·이모지 비밀번호가 글자 수 제한(8~72자) 안인데도 가입이 안 된다. BCrypt는 72**바이트**까지만 받는데 검증은 **글자 수**로 한다. 예외가 "아이디 중복"과 같은 길로 처리되어 아이디 칸 아래에 영어 문구가 뜬다 | 비밀번호 `"가" × 25` (25자, 75바이트) → 아이디 칸에 `password cannot be more than 72 bytes`. `"가" × 24`(72바이트)는 가입됨 | `SignupRequest`의 비밀번호를 UTF-8 바이트 72 이하로 검증하고 한국어 문구를 준다. `AuthController.java`의 `catch (IllegalArgumentException)`을 중복 아이디 전용 예외로 좁힌다 | `AuthFlowIntegrationTests.u2_…` |
| L-2 | 중간 · 수정됨(12-09) | 순위 API는 로그인 없이 부를 수 있고(`SecurityConfig.java`의 `POST /api/custom-layers/ranking` `permitAll`), 입력 한도가 항목 1,000개 × 꼭짓점 10,000개라서 요청 하나가 CPU를 오래 쓴다. CSRF 토큰은 로그인 없이 `/map`에서 받을 수 있다. 운영 VM(e2-micro)에서는 더 오래 걸린다 | 어느 구역과도 겹치지 않는 고리 모양 선. 이번 측정: 꼭짓점 100개 × 100개 = 2.2초(1,000개면 약 22초), 꼭짓점 10,000개는 1개에 0.49초(1,000개면 약 8분). 앞선 측정에서는 꼭짓점 100개 × 1,000개(본문 약 4MB)가 44.8초, 10,000개는 1개에 0.8~1초(1,000개면 13~16분)였다 | 순위 요청에 전체 꼭짓점 수(예: 20,000)와 항목 수(예: 200) 상한을 따로 둔다. 또는 로그인을 요구하거나 호출 횟수를 제한한다 | `LayerRankingLargeShapeTests.l2_…` |
| U-1 | 낮음 · 수정됨(12-09) | 보이지 않는 글자만 있는 닉네임으로 가입된다. `@NotBlank`와 `strip()`이 걸러 내지 못해 화면 상단에 "님"만 보인다. 맛집 R-1과 같은 종류다 | 닉네임 U+200B(폭 없는 공백), U+00A0, U+FEFF, U+2060, U+200D, U+00AD, U+3164 | 맛집에서 쓴 "보이는 글자 1개 이상" 검사를 닉네임에도 적용한다 | `SignupRequestValidationTests.u1_…` |
| L-1 | 낮음 · 수정됨(12-09) | 보이지 않는 글자만 있는 레이어 이름이 저장되어 목록에 빈 줄로 보인다 | 이름 U+200B, U+00A0, U+FEFF, U+2060, U+3164 | 같은 검사를 `LayerDocumentValidator`에도 적용한다 | `LayerDocumentBoundaryTests.l1_…` |
| U-3 | 낮음 · 수정됨(12-09) | 같은 아이디로 두 요청이 동시에 오면 늦은 쪽이 500이 된다. 둘 다 중복 확인을 통과한 뒤 저장에서 유니크 제약에 걸리는데, `DataIntegrityViolationException` 처리기가 없다 | `tester_01` 동시 가입 2건 (테스트는 "중복 확인 통과 후 저장 오류"를 가짜 DB로 만듦) | `UserService.signup`에서 이 예외를 "이미 사용 중인 아이디입니다."로 바꾼다 | `AuthFlowIntegrationTests.u3_…` |
| F-1 | 낮음 · 수정됨(12-09) | 찜 버튼을 빠르게 두 번 누르면 늦은 요청이 500이 된다. 원인은 U-3과 같다(유니크 제약 `uk_accommodation_favorite`) | alice가 숙소 1번을 동시에 두 번 찜 | `AccommodationFavoriteService.add`에서 유니크 제약 오류를 "이미 찜함"으로 보고 정상 응답한다 | `AccommodationFavoriteApiIntegrationTests.f1_…` |
| A-1 | 낮음 · 수정됨(12-09) | 숙소 검색의 `page`에 상한이 없다. `page × size`가 int 범위를 넘으면 Spring Data JPA가 쿼리를 만들다 예외를 던지고, 처리기가 없어 500이 된다. 로그인 없이 부를 수 있다 | `page=21474837&size=100` (21,474,837 × 100 = 2,147,483,700). `page=21474836`까지는 정상 | `page`에 `@Max`(예: 10,000)를 걸거나 `page × size` 상한을 검사해 400으로 답한다 | `AccommodationSearchApiBoundaryTests.a1_…` |
| A-2 | 낮음 · 수정됨(12-09) | 형식이 틀린 쿼리 값의 400 응답 문구에 내부 클래스 이름이 영어로 나간다. `GlobalExceptionHandler.handleValidation`이 변환 실패를 구분하지 않는다. 구분하는 코드(`handleBind`)는 있지만 실제로는 실행되지 않는다(4-2 커버리지) | `/api/accommodations/search?sort=PRICE` → `Failed to convert value of type 'java.lang.String' to required type 'com.example.AllForLand_SideProj.domain.accommodation.dto.AccommodationSort'…`. `/api/agent/lsoas?limit=abc`도 같음 | `handleValidation`에서도 `bindMessage()`를 써서 "입력값의 형식이 올바르지 않습니다."로 답한다 | `AccommodationSearchApiBoundaryTests.a2_…`, `LsoaAgentApiSecurityTests.a2_…` |
| U-4 | 낮음 · 수정됨(12-09) | 비밀번호를 73자 이상 넣으면 "비밀번호는 8자 이상 입력해 주세요."라고 안내해서 원인을 알 수 없다 | 비밀번호 `"p" × 73` | 문구를 "비밀번호는 8~72자로 입력해 주세요."로 바꾼다 (U-2와 함께) | `SignupRequestValidationTests.u4_…` |

관찰 (결함으로 세지 않음, 결정이 필요하면 오너가 정함)

- **U-5 아이디 대소문자 구분**: `tester_01`과 `Tester_01`이 서로 다른 계정이 된다. 헷갈리는 계정을 막으려면 가입할 때 소문자로 통일한다.
- **사건 0건 LSOA**: `E01034214 Newham 038B`의 상세 응답은 사건률 0.0·치안 1등급으로 나간다. 데이터 문제 D-1과 같은 내용이고, "자료 없음"으로 바꿀지는 D-1의 결정을 따른다.
- **빈 `lsoaCode`**: `lsoaCode=`는 형식 검사에 걸려 400이다. 서비스의 "빈 값이면 무시" 분기는 실제로는 타지 않는다. 화면은 빈 값을 보내지 않아 영향은 없다.
- **느슨한 숫자 ID**: `/api/accommodations/0x1/favorite`, 전각 `１`, `+1`, `#1`, `01`이 모두 1번 숙소로 처리된다. Spring의 숫자 변환 동작이고 해는 없다.
- **레이어 이름 길이**: 앞뒤 공백을 정리하기 전 길이로 세고, 이모지는 2칸으로 센다(`"😀" × 50`까지).

## 6. 회귀 결과

| 구분 | 명령 | 테스트 | 통과 | 실패 | 건너뜀 | 이전 기준 대비 |
| --- | --- | --- | --- | --- | --- | --- |
| Spring | `./gradlew clean test jacocoTestReport -Pcoverage` | **419** | 406 | **0** | 13 (DB 필요 3 + 결함 재현 10) | 170 → 419 (+249) |
| ai-server | `python -m pytest -q` | **182** | 182 | **0** | 0 | 169 → 182 (+13, 기준 뒤 개발에서 추가된 테스트. 이번 QA에서 추가한 것은 없음) |
| JS | `node --test src/test/js/*.test.cjs` (워커 B 실행) | **90** | 90 | **0** | 0 | 90 → 90 |
| **합계** | | **691** | 678 | **0** | 13 | 429 → 691 (+262) |

- 기존 Spring 테스트 170개는 수와 결과가 그대로다(통과 167, DB 필요로 건너뜀 3).
- 따로 도는 데이터 품질 검사 36개(통과 33 · xfail 3 · 실패 0)를 더하면 727개다.
- 건너뛴 DB 테스트 3개: `LayerPostgisRepositoryTests`, `AgentPostgresQueryTests`, `AgentConversationPostgresTests`.

## 7. 새 파일·바뀐 파일

새 파일

| 파일 | 내용 | 케이스 |
| --- | --- | --- |
| `src/test/java/com/example/AllForLand_SideProj/qa/QaWebSupport.java` | MockMvc 공용 도우미 (세션 로그인, CSRF 토큰) | - |
| `src/test/java/com/example/AllForLand_SideProj/domain/user/SignupRequestValidationTests.java` | 회원가입 입력 경계값 | 38 |
| `src/test/java/com/example/AllForLand_SideProj/domain/user/AuthFlowIntegrationTests.java` | 가입·로그인·로그아웃 흐름과 보안 | 22 |
| `src/test/java/com/example/AllForLand_SideProj/domain/accommodation/AccommodationFavoriteApiIntegrationTests.java` | 숙소 찜 API | 14 |
| `src/test/java/com/example/AllForLand_SideProj/domain/accommodation/AccommodationSearchApiBoundaryTests.java` | 숙소 검색 파라미터 경계값 | 97 |
| `src/test/java/com/example/AllForLand_SideProj/domain/accommodation/AccommodationSearchFilterTests.java` | 검색 필터 조건식·정렬 | 17 |
| `src/test/java/com/example/AllForLand_SideProj/domain/lsoa/ThemeMapStaticDataIntegrationTests.java` | 주제도 GeoJSON 응답 | 12 |
| `src/test/java/com/example/AllForLand_SideProj/domain/lsoa/LsoaAgentApiSecurityTests.java` | LSOA 지표 API | 17 |
| `src/test/java/com/example/AllForLand_SideProj/customlayer/LayerDocumentBoundaryTests.java` | 레이어 문서 경계값·저장 한도 | 20 |
| `src/test/java/com/example/AllForLand_SideProj/customlayer/LayerRankingLargeShapeTests.java` | 큰 도형 순위 계산과 처리 시간 | 12 |
| `docs/testing/qa-report-1209.md` | 이 보고서 | - |

바뀐 파일

| 파일 | 바꾼 것 |
| --- | --- |
| `build.gradle` | `jacoco` 플러그인과 리포트 설정 추가. `-Pcoverage`를 줄 때만 측정하고, 평소 `./gradlew test`·`build`는 전과 같다 |
| `docs/testing/qa-plan.md` | 1차 상태 추가 (내용 삭제 없음) |

워커 B가 만든 파일(`scripts/qa/` 6개, `docs/testing/qa-report-1209-data.md`)은 짝 보고서 9절에 있다. 앱 코드(`src/main`)는 바꾸지 않았다.

## 8. 구조도: 무엇을 어떤 층에서 테스트했나

```
 층                    회원·로그인        숙소 찜          숙소 검색          주제도·LSOA           레이어·순위
 ──────────────────   ───────────────   ─────────────   ───────────────   ──────────────────   ───────────────────
 화면 (JS, 가짜 DOM)   -                 -               -                 -                    기존 JS 3개 파일
                                                                                               (그리기·순위·저장)
 HTTP + 보안 설정      AuthFlow 22       FavoriteApi 14  SearchApi 97      ThemeMap 12 (정적)    기존 Layer*Integration
 (MockMvc,             로그인·CSRF·       401·403·        400 경계·          LsoaAgentApi 17       (이번에 추가 없음)
  실제 SecurityConfig)  세션 고정·로그아웃   소유권          페이지·정렬         읽기 전용·없는 코드
 서비스·검증 (단위)     SignupValidation  (위 통합에       SearchFilter 17   (위 통합에 실제        DocumentBoundary 20
                       38 길이·글자       실제 서비스 포함)  조건식·정렬        서비스 포함)           RankingLargeShape 12
 DB (PostgreSQL)       가짜 Map          가짜 Map         가짜(빈 결과)       가짜 저장소            메모리 저장소
                       ───────────────── 실제 DB는 2차 (GitHub Actions PostGIS) ─────────────────
 데이터 파일            -                 -               숙소 9,993건       LSOA 4,994곳          실제 LSOA 도형으로 계산
 (pytest, 워커 B)                                        품질 12개          품질 20개 + 연결 4개

 정적 분석: javac -Xlint:all (Java 전체) · ruff · pip-audit (ai-server, 워커 B)
 커버리지: JaCoCo 줄 81.3% (Java) · pytest-cov 97% (ai-server, 워커 B)
 회귀: Spring 419 · pytest 182 · JS 90 = 691개, 실패 0
```

## 9. 2차로 넘길 것 (서버 필요)

| 항목 | 이유 | 확인할 것 |
| --- | --- | --- |
| DB 연동 테스트 3개 | DB가 없어 계속 건너뜀. 커버리지 빈 곳의 대부분(약 230줄)이 여기다 | GitHub Actions의 PostGIS 서비스 컨테이너에서 `LayerPostgisRepositoryTests`, `AgentPostgresQueryTests`, `AgentConversationPostgresTests` 실행 |
| 숙소 검색 필터의 실제 결과 | 1차는 조건식과 400 경계만 봤다 | 실제 데이터에서 가격·인원·침실·치안 등급 필터와 정렬 5종, `safestTop` 결과 |
| A-1 실제 500 확인 | 가짜 저장소에서는 예외가 나지 않는다 | `GET /api/accommodations/search?page=21474837&size=100` 응답 코드 |
| U-3, F-1 동시 요청 | 가짜 DB로 상황만 만들었다 | 같은 아이디 동시 가입, 같은 숙소 동시 찜을 실제 DB에서 2건씩 |
| L-2 운영 VM 처리 시간 | 회사 PC 기준 측정뿐이다 | e2-micro에서 큰 순위 요청 1건의 응답 시간과 그동안 다른 요청의 응답 (부하 테스트 때 함께, 사람 적은 시간) |
| 적재 결과 | 적재기 3개가 테스트되지 않는다 | `safety_zones`·`lsoa_indicators` 4,994행, `accommodations` 9,993행, `safety_zone_id IS NULL` 34건 예상 (D-2, D-3) |
| 큰 지수 가격의 DB 단계 | 검증 단계가 멈추지 않는 것만 봤다 | `minPrice=1E-999999999`를 실제 DB 쿼리까지 보냈을 때 응답 |
| 의존성 취약점 (Java) | 도구가 무거워 로컬에서 안 돌림 | CI에서 OWASP Dependency-Check 또는 GitHub Dependabot 알림 |
| 세션·쿠키 속성 | MockMvc에는 실제 쿠키 설정이 없다 | 운영에서 `JSESSIONID`의 `HttpOnly`·`Secure`·`SameSite` (ZAP 기본 스캔과 함께) |
| E2E 스모크 | 화면과 서버를 함께 본 적이 이번에는 없다 | 가입 → 로그인 → 지도 → 숙소 검색 → 찜 → 로그아웃 (Playwright) |

2차 준비물(E2E·부하·보안 스캔·AI 평가 틀)은 `qa/`와 `docs/testing/qa-phase2-prep.md`에 따로 정리되어 있다.
