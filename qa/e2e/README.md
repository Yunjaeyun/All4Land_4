# E2E 스모크 (Playwright)

서버가 떠 있는 곳을 브라우저로 직접 눌러 보는 테스트다. **2026-12-09 QA 2차에서 운영 서버에 처음 돌렸다**(Edge 158, Playwright 1.65.2). 선택자는 고칠 곳이 없었다. 결과는 `docs/testing/qa-report-1209-phase2.md`.

```
 tests/guards.spec.js      읽기 전용 · 비용 없음   비로그인 401, CSRF 없음 403, 남의 대화·맛집 접근
 tests/responsive.spec.js  읽기 전용 · 비용 없음   화면 크기 5종에서 지도·메뉴·패널
 tests/smoke.spec.js       로그인 필요             로그인 → 지도 → 주제도 → 숙소 검색 → [찜] → [맛집] → AI 질문 → 로그아웃
                                                   [ ]는 QA_ALLOW_WRITE=1일 때만, AI 질문은 QA_SKIP_AI=1이면 건너뜀
```

## 설치 (실행할 PC나 VM에서 한 번)

```bash
cd qa/e2e
npm install                      # @playwright/test 하나만 받는다
npx playwright install chromium  # 브라우저 약 150MB. Edge를 쓰려면 설치된 Edge를 그대로 쓴다(추가 설치 없음)
# 내려받기가 막힌 망(cdn.playwright.dev 연결 시간 초과)에서는 QA_BROWSERS=msedge 로 설치된 Edge를 쓴다. 2차는 이렇게 돌렸다
```

- 운영 VM(e2-micro) **안에서는 실행하지 않는다.** 브라우저가 메모리를 300MB 넘게 써서 서비스가 느려진다. 다른 PC에서 `BASE_URL`만 운영 주소로 준다.
- 회사 PC에서는 계획(`docs/testing/qa-plan.md`)대로 로컬 서버를 띄우지 않으므로, 운영 주소나 GitHub Actions에서만 돌린다.

## 환경변수

| 이름 | 필수 | 설명 |
| --- | --- | --- |
| `BASE_URL` | O | 대상 주소. 예: `http://<VM 외부 IP>` (기본 `http://localhost:8080`) |
| `QA_LOGIN_ID`, `QA_PASSWORD` | 스모크에 필요 | **QA 전용 계정.** 개인 계정을 쓰지 않는다(찜·대화가 섞인다) |
| `QA_LOGIN_ID_B`, `QA_PASSWORD_B` | 선택 | 두 번째 QA 계정. 있으면 "남의 데이터 접근" 검사를 한다. 스모크 5·6번도 찜·맛집이 살아 있는 동안 B로 로그인해 "B의 찜 목록에 없음", "B가 지우면 403"을 본다(2차에서 추가) |
| `QA_ALLOW_WRITE` | 선택 | `1`이면 찜·맛집 등록까지 한다. 없으면 그 두 단계는 건너뛴다 |
| `QA_SKIP_AI` | 선택 | `1`이면 AI 질문을 보내지 않는다(OpenAI 비용 0) |
| `QA_AI_QUESTION` | 선택 | AI 질문 문장. 기본 "가장 안전한 자치구 3곳은 어디야?"(빠른 경로) |
| `QA_XSS_NAME` | 선택 | `1`이면 6번에서 맛집 이름 뒤에 `<img src=x onerror=…>`를 붙여, 글자 그대로 보이고 실행되지 않는지 함께 본다(보안 M-5-1). 맛집을 따로 더 만들지 않는다 |
| `QA_KEEP_CONVERSATION` | 선택 | `1`이면 AI 대화를 지우지 않고 남긴다(남의 대화 접근 검사에 쓸 때) |
| `QA_BROWSERS` | 선택 | `chromium`(기본), `msedge`, `webkit`, `firefox`를 쉼표로 |

비밀번호는 파일에 적지 않는다. 셸에서만 넣는다.

```bash
# bash
export BASE_URL=http://<VM 외부 IP> QA_LOGIN_ID=<아이디> QA_PASSWORD=<비밀번호>
```
```powershell
# PowerShell
$env:BASE_URL = "http://<VM 외부 IP>"; $env:QA_LOGIN_ID = "<아이디>"; $env:QA_PASSWORD = "<비밀번호>"
```

## 실행 순서

```bash
npm run check            # 1. 문법 확인 (서버 필요 없음)
npm run test:readonly    # 2. 읽기 전용 두 파일 (비용·흔적 없음)
QA_SKIP_AI=1 npm run test:smoke                  # 3. 스모크, 쓰기·AI 없이
QA_ALLOW_WRITE=1 npm run test:smoke              # 4. 전체 (찜·맛집·AI 질문 1개)
QA_BROWSERS=chromium,msedge npm test             # 5. 브라우저를 늘려 호환성 확인
npm run report           # 실패 화면·trace 보기 (playwright-report/)
```

걸리는 시간: 읽기 전용 약 1~2분, 스모크 약 2~4분(AI 답변 대기 포함, 최대 5분).

## 운영 서버에 쓸 때 주의

| 위험 | 내용 | 줄이는 방법 |
| --- | --- | --- |
| 운영 DB에 쓰기 | 맛집 1개를 등록했다가 지운다. 찜 1개를 넣었다 뺀다. 중간에 실패하면 남을 수 있다 | 이름이 `QA-E2E …`라 눈에 띈다. 테스트 끝에 `QA-E2E`로 시작하는 내 맛집을 한 번 더 지운다. 남았으면 화면 "내 맛집"에서 삭제 |
| 맛집이 다른 사용자에게 보임 | 등록~삭제 사이 몇 초 동안 전체 맛집 목록에 보인다 | 사람이 적은 시간에 실행 |
| OpenAI 비용 | 질문 1개(빠른 경로). 10일 차 실측 한 건이 약 6천 토큰, 약 $0.002 | `QA_SKIP_AI=1`로 끌 수 있다 |
| 하루 질문 수 | 질문 1개가 QA 계정의 하루 한도(기본 100)에서 빠진다. 대화를 지워도 줄지 않는다 | QA 전용 계정 사용 |
| 서버 부하 | `/map`을 열 때마다 GeoJSON 5.4MB를 받는다. 읽기 전용 스펙은 화면 크기 5종이라 5번 받는다 | 워커 1개로 순서대로만 실행한다(설정에 고정) |
| 지도 키 | Google Maps 키가 그 주소를 허용하지 않으면 2번에서 "Google Maps API 키를 확인해 주세요"로 실패한다 | 키의 웹사이트 제한에 운영 주소가 있는지 먼저 확인 |
| 확인 창 | 맛집·대화 삭제의 `confirm` 창은 테스트가 자동으로 수락한다 | — |

## 테스트가 보는 것과 못 보는 것

- 지도 폴리곤과 마커는 캔버스에 그려져 DOM으로 볼 수 없다. 주제도는 **범례·순위 목록**, AI 강조는 **"지도에 … 강조" 줄, "강조 지우기" 버튼, `done` 이벤트의 `lsoa_codes`·`boroughs`**로 확인한다. 색이 실제로 칠해졌는지는 실패 화면 캡처나 사람이 본다.
- AI 답변의 내용(수치가 맞는지, 금지 표현)은 여기서 보지 않는다. 7번 단계가 `test-results/ai-smoke.sse`를 남기므로 `qa/ai-eval/evaluate.mjs`로 채점할 수 있다.
- 맛집 등록은 지도 오른쪽 5곳을 차례로 눌러 본다. 4번(숙소 검색) 뒤라 지도가 Camden 근처에 있어야 런던 LSOA 안에 찍힌다. 6번만 따로 돌리면 실패할 수 있다(스모크는 순서대로 한 번에 돌린다).
