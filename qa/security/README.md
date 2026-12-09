# 보안 점검 (OWASP ZAP 기본 스캔 + 수동 점검)

**2026-12-09에 절차만 작성했고 실행하지 않았다.** ZAP도 설치하지 않았다. 아래 "예상"은 코드와 설정(`SecurityConfig.java`, `docker-compose.prod.yml`, `application.yml`)을 읽고 적은 것이라, 실제 값은 실행해서 확인한다.

```
 점검하는 PC (Docker 있음, VM 밖)                          운영 VM
 ┌──────────────────────────────┐                      ┌──────────────────────────────────────┐
 │ ① ZAP 기본 스캔 (읽기만)       │ ──HTTP 80──────────▶ │ backend :8080  (외부 80)              │
 │ ② curl·nc 수동 점검           │ ──8000/5432/5433 ✕──▶ │ ai-server :8000 (외부 포트 없음)       │
 │ ③ Playwright guards.spec.js   │                      │ db :5432 (127.0.0.1:5433만)           │
 └──────────────────────────────┘                      └──────────────────────────────────────┘
```

## 1. ZAP 기본 스캔 (baseline)

기본 스캔은 사이트를 따라가며(spider) 응답을 **읽기만** 한다. 공격 요청(SQL 주입 시도 등)은 보내지 않는다. 헤더·쿠키·노출 경로를 본다.

```bash
mkdir -p zap-out && docker run --rm -t -v "$(pwd)/zap-out:/zap/wrk:rw" ghcr.io/zaproxy/zaproxy:stable zap-baseline.py -t http://<VM 외부 IP> -m 2 -I -r zap-baseline.html -J zap-baseline.json -z "-config spider.postform=false -config spider.processform=false"
```

PowerShell에서는 `$(pwd)`를 `${PWD}`로 바꾼다.

| 옵션 | 뜻 |
| --- | --- |
| `-t` | 대상 주소 |
| `-m 2` | 따라가기 최대 2분 (사이트가 작아 충분하다) |
| `-I` | 경고만 있으면 실패로 끝내지 않는다 (처음에는 목록을 보는 것이 목적) |
| `-r`, `-J` | HTML·JSON 보고서 (`zap-out/`) |
| `-z "… spider.postform=false … processform=false"` | **폼을 제출하지 않는다.** 빼면 ZAP이 회원가입 폼을 기본값으로 제출해 운영 DB에 쓰레기 계정이 생길 수 있다 |

주의:

- **운영 VM 안에서 돌리지 않는다.** ZAP 이미지는 2GB가 넘고 Java 메모리를 1GB 가까이 쓴다. e2-micro에서는 서비스가 멈춘다. Docker가 있는 다른 PC나 GitHub Actions(`zaproxy/action-baseline`, CI 변경은 오너 확인 뒤)에서 돌린다. 회사 PC는 계획대로 Docker를 띄우지 않는다.
- **전체 스캔(`zap-full-scan.py`)과 API 스캔은 쓰지 않는다.** 실제 공격 요청을 수천 개 보내 e2-micro가 버티지 못하고, 맛집·계정 데이터를 건드릴 수 있다.
- 로그인 뒤 화면은 기본 스캔에 들어가지 않는다. 로그인이 필요한 부분은 아래 수동 점검과 `qa/e2e/tests/guards.spec.js`로 본다.
- 걸리는 시간 3~5분. 요청은 수백 개 수준이라 부하는 작지만, 부하 테스트와 같은 시간에 하지 않는다.

### ZAP 결과에서 확인할 항목

| # | ZAP 경고 (이름은 버전에 따라 조금 다름) | 예상 | 판단 기준 |
| --- | --- | --- | --- |
| Z-1 | Content Security Policy (CSP) Header Not Set | **나올 것** (CSP 설정 없음) | 인라인 스크립트(`map.html`)와 Google Maps 때문에 바로 넣기 어렵다. 위험 수용 또는 `script-src` 허용 목록 검토 |
| Z-2 | Missing Anti-clickjacking Header (X-Frame-Options) | 안 나올 것 (Spring Security 기본 `DENY`) | 나오면 어느 경로인지 확인 (정적 파일 포함 모든 응답에 있어야 함) |
| Z-3 | X-Content-Type-Options Header Missing | 안 나올 것 (기본 `nosniff`) | 〃 |
| Z-4 | Strict-Transport-Security Header Not Set | 해당 없음 (HTTP만 씀) | **HTTPS가 없다는 것 자체가 가장 큰 항목.** 로그인 비밀번호와 세션 쿠키가 평문으로 간다. 도메인 + 인증서(Caddy·Certbot 등) 적용 여부를 오너가 정한다 |
| Z-5 | Cookie No HttpOnly Flag / Cookie Without Secure Flag / Cookie without SameSite Attribute | `JSESSIONID`: HttpOnly 있음, Secure 없음(HTTP), SameSite 표시 없음 예상 | Secure는 HTTPS 뒤에 가능. SameSite는 `server.servlet.session.cookie.same-site=lax`로 명시 가능 |
| Z-6 | Absence of Anti-CSRF Tokens | 로그인·회원가입 폼에 `_csrf`가 있어 안 나올 것 | 나오면 어떤 폼인지 확인 |
| Z-7 | Server Leaks Version Information / X-Powered-By | 안 나올 것 (Tomcat은 기본으로 버전을 내보내지 않음) | 나오면 헤더 제거 |
| Z-8 | Information Disclosure – Debug Error Messages / Application Error Disclosure | `/error` 응답에 스택이 없어야 함 | 스택·SQL·내부 경로가 보이면 결함 |
| Z-9 | Timestamp Disclosure, Suspicious Comments, Modern Web Application | 나올 수 있음 (정보성) | 주석에 비밀값·내부 주소가 없는지만 본다 |
| Z-10 | Cross-Domain JavaScript Source File Inclusion | **나올 것** (Google Maps, Google Fonts) | 의도한 외부 스크립트인지 확인. SRI는 Maps에 쓸 수 없다 |
| Z-11 | Re-examine Cache-control Directives / Storable and Cacheable Content | 나올 수 있음 | 로그인 뒤 API 응답(`/api/agent/usage`는 `no-store`)이 캐시되지 않는지만 본다 |
| Z-12 | 스파이더가 찾은 주소 목록 (보고서의 "URLs") | `/`, `/login`, `/signup`, `/map`, `/css/**`, `/js/**`, `/images/**` | `/actuator`, `/h2-console`, `/swagger`, `.env`, `.git` 같은 **의도하지 않은 경로**가 없어야 함 |

결과는 `docs/testing/qa-report-<MMDD>.md`에 경고 이름·위험도·경로·판단(고침/수용/해당 없음)으로 옮겨 적는다.

## 2. 수동 점검

전체 목록과 결과 적는 칸은 [`manual-checklist.md`](manual-checklist.md). 요약:

| 묶음 | 내용 | 도구 |
| --- | --- | --- |
| M-1 쿠키 속성 | `JSESSIONID`의 HttpOnly·Secure·SameSite·Path, 로그인 전후 세션 ID 바뀜, 로그아웃 뒤 무효 | `curl -i`, 브라우저 개발자 도구 |
| M-2 보안 헤더 | `X-Frame-Options`, `X-Content-Type-Options`, `Cache-Control`, CSP, HSTS, 서버 버전 | `curl -I` |
| M-3 포트 | 8000(AI 서버)·5432·5433(DB)·8080이 밖에서 닫혀 있음, 방화벽 규칙 | `nc`, `Test-NetConnection`, `gcloud` |
| M-4 남의 데이터 | 다른 계정의 대화·맛집·찜, 비로그인 접근, CSRF | `qa/e2e/tests/guards.spec.js` (자동) |
| M-5 입력 | 맛집 이름 XSS(SEC-2), 숫자 지수 표기(SEC-1), AI 프롬프트 주입(SEC-3) | 화면, `curl`, `qa/ai-eval` Q27~Q29 |
| M-6 비용 보호 | 분당 10번 한도(SEC-5), 내부 토큰 불일치(SEC-4), 비밀값 노출 | 화면, VM |

## 3. 실행 순서

1. `qa/e2e`의 `npm run test:readonly` (자동, 비용 없음) → M-4 대부분.
2. `manual-checklist.md`의 M-1 ~ M-3 (`curl`·`nc`, 5분).
3. ZAP 기본 스캔 (3~5분).
4. M-5, M-6 중 쓰기·비용이 드는 것은 오너가 시간대를 정한 뒤.
