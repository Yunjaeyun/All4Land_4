# 수동 보안 점검 목록

- 대상: 운영 주소 `http://<VM 외부 IP>` (아래 `$BASE`)
- 실행: 아직 안 함 (2026-12-09 작성). "예상"은 코드·설정을 읽고 적은 값이다. 실제 결과를 "결과" 칸에 적는다.
- 명령은 bash 기준. Windows는 Git Bash나 `curl.exe`를 쓴다.

```bash
export BASE=http://<VM 외부 IP>
export HOST=<VM 외부 IP>
```

## M-1. 쿠키 속성과 세션

| # | 확인 | 명령·방법 | 기대 (예상) | 결과 |
| --- | --- | --- | --- | --- |
| M-1-1 | 세션 쿠키 속성 | `curl -si $BASE/login \| grep -i '^set-cookie'` | `JSESSIONID=…; Path=/; HttpOnly`. **Secure 없음**(HTTP라서), SameSite 표시 없음(브라우저가 Lax로 처리) | |
| M-1-2 | 자바스크립트로 쿠키를 못 읽음 | 브라우저 콘솔에서 `document.cookie` | `JSESSIONID`가 보이지 않음 | |
| M-1-3 | 로그인하면 세션 ID가 바뀜 (세션 고정 방지) | 개발자 도구 → Application → Cookies에서 로그인 전후 `JSESSIONID` 비교 | 값이 다름 | |
| M-1-4 | 로그아웃하면 세션이 무효 | 로그인 상태의 `JSESSIONID`를 복사 → 로그아웃 → `curl -s -o /dev/null -w '%{http_code}\n' -H "Cookie: JSESSIONID=<복사한 값>" $BASE/api/accommodations/favorites` | `401` | |
| M-1-5 | CSRF 값이 주소에 실리지 않음 | 로그인·맛집 등록·AI 질문 때 주소창과 Network 탭 | `_csrf`는 폼 본문·헤더에만 있음 | |
| M-1-6 | 세션 만료 시간 | 로그인 뒤 30분 넘게 두었다가 찜 누르기 | 401 또는 로그인 안내 (기본 30분) | |

## M-2. 보안 헤더

```bash
for path in / /login /map /js/csrf.js /data/personal-ranking-example.json /api/accommodations/boroughs /no-such-page; do
  echo "== $path"; curl -sI "$BASE$path" | grep -iE '^(HTTP|x-frame-options|x-content-type-options|content-security-policy|strict-transport-security|cache-control|server|x-powered-by|referrer-policy|content-type)'
done
```

| # | 헤더 | 기대 (예상) | 결과 |
| --- | --- | --- | --- |
| M-2-1 | `X-Frame-Options` | 모든 응답에 `DENY` (Spring Security 기본) | |
| M-2-2 | `X-Content-Type-Options` | `nosniff` | |
| M-2-3 | `Cache-Control` | HTML·API는 `no-cache, no-store, max-age=0, must-revalidate`. 정적 파일은 다를 수 있음 | |
| M-2-4 | `Content-Security-Policy` | **없음** (설정 안 함) → 보고서에 위험 수용 여부를 적는다 | |
| M-2-5 | `Strict-Transport-Security` | 없음 (HTTP만 씀) → HTTPS 적용 여부는 오너 결정 | |
| M-2-6 | `Server`, `X-Powered-By` | 없거나 버전이 없음 | |
| M-2-7 | 없는 주소의 오류 화면 | `curl -s $BASE/no-such-page \| head -20` 에 스택·클래스 이름·SQL이 없음 | |
| M-2-8 | 틀린 입력의 오류 본문 | `curl -s "$BASE/api/accommodations/search?size=abc"` 가 400이고 스택·내부 경로가 없음 | |
| M-2-9 | 관리용 경로가 닫혀 있음 | `for p in /actuator /actuator/health /actuator/env /h2-console /swagger-ui.html /v3/api-docs /.env /.git/config; do curl -s -o /dev/null -w "%{http_code} $p\n" $BASE$p; done` → 모두 404 (200이면 결함) | |

## M-3. 포트 (지난 체크리스트 C-18, 보고서 SEC-4)

**VM 밖에서** 실행한다 (집·회사 PC, Cloud Shell 아님 — Cloud Shell은 GCP 안이라 결과가 다를 수 있다).

```bash
for port in 80 8000 8080 5432 5433 22; do nc -zv -w 5 $HOST $port 2>&1 | tail -1; done
curl -m 5 -s -o /dev/null -w '%{http_code}\n' http://$HOST:8000/health    # 000(연결 안 됨)이어야 한다
```
```powershell
80,8000,8080,5432,5433 | ForEach-Object { Test-NetConnection <VM 외부 IP> -Port $_ -WarningAction SilentlyContinue | Select-Object RemotePort, TcpTestSucceeded }
```

| # | 포트 | 기대 | 결과 |
| --- | --- | --- | --- |
| M-3-1 | 80 | 열림 | |
| M-3-2 | **8000 (AI 서버)** | **닫힘** (시간 초과). compose에 `ports`가 없고 방화벽도 80만 연다 | |
| M-3-3 | 8080 | 닫힘 (80 → 컨테이너 8080으로만 연결) | |
| M-3-4 | 5432, 5433 (DB) | 닫힘 (`127.0.0.1:5433`에만 묶임) | |
| M-3-5 | 22 (SSH) | 열림. 비밀번호 로그인은 꺼져 있고 키만 허용되는지 `ssh -o PreferredAuthentications=password <사용자>@$HOST` → `Permission denied (publickey)` | |

VM 안에서 한 번 더 본다:

```bash
docker compose ps --format 'table {{.Service}}\t{{.Ports}}'      # ai-server는 "8000/tcp"만 (0.0.0.0:… 이 없어야 한다)
sudo ss -tlnp | grep -E ':(80|8000|8080|5432|5433)\s'             # 0.0.0.0:80 과 127.0.0.1:5433 만
gcloud compute firewall-rules list --format='table(name,sourceRanges.list(),allowed[].map().firewall_rule().list(),targetTags.list())'   # Cloud Shell에서
```

| # | 확인 | 기대 | 결과 |
| --- | --- | --- | --- |
| M-3-6 | compose 포트 표 | backend `0.0.0.0:80->8080`, db `127.0.0.1:5433->5432`, ai-server는 호스트 포트 없음 | |
| M-3-7 | 방화벽 규칙 | `tcp:80`(http-server 태그), `tcp:22`만. 8000·5432·5433을 여는 규칙이 없음 | |
| M-3-8 | 내부 토큰 없이 AI 서버 호출 (VM 안에서) | `docker compose exec backend sh -c 'wget -qO- http://ai-server:8000/agents \|\| echo 거절됨'` → 401로 거절 (`/health`만 토큰 없이 200). backend 이미지에 `wget`이 없으면 건너뛴다 | |

## M-4. 남의 데이터 접근

대부분 자동이다: `cd qa/e2e && QA_LOGIN_ID=… QA_PASSWORD=… QA_LOGIN_ID_B=… QA_PASSWORD_B=… npm run test:readonly`

| # | 확인 | 기대 | 자동 여부 | 결과 |
| --- | --- | --- | --- | --- |
| M-4-1 | 비로그인으로 찜 목록·대화 목록·사용량 조회 | 401 | 자동 | |
| M-4-2 | 비로그인으로 맛집 등록·삭제, AI 질문, 찜 | 401 또는 403 | 자동 | |
| M-4-3 | 로그인했지만 CSRF 헤더 없이 쓰기 | 403 | 자동 | |
| M-4-4 | B가 A의 대화 ID로 조회·삭제 (S-7) | 404 (있는지조차 알 수 없음), A의 대화는 그대로 | 자동 (계정 2개, A에 대화가 있을 때) | |
| M-4-5 | B가 A의 맛집 삭제 (S-2) | 403, B의 "내 맛집"에 A 것이 없음, B 화면에 삭제 버튼 없음 | API는 자동, 버튼은 화면에서 확인 | |
| M-4-6 | B가 A의 대화 ID로 **이어 묻기** | 서버가 새 대화 ID로 바꿈(`session` 이벤트의 ID가 다름), A의 대화에 B의 질문이 안 붙음 | 수동 (AI 질문 1개 비용). 개발자 도구에서 `sessionStorage.setItem("geoagent.sessionId", "<A의 ID>")` 뒤 질문 | |
| M-4-7 | B가 A의 PDF 보고서 주소 열기 | `/agent-chat/report?id=<A의 ID>&turn=all` → 내용이 안 보임("대화를 찾을 수 없습니다" 류) | 수동 | |
| M-4-8 | 찜 목록이 계정별로 나뉨 | A가 찜한 숙소가 B의 "찜한 숙소"에 없음 | 수동 (스모크 5번 뒤) | |
| M-4-9 | 나만의 장소 레이어 | B가 `GET /api/custom-layers`로 A의 레이어를 못 봄 | 수동 | |

## M-5. 입력 검증

쓰기가 들어간다. QA 계정으로, 사람이 적은 시간에 한다. 만든 데이터는 바로 지운다.

| # | 확인 (지난 보고서 ID) | 방법 | 기대 | 결과 |
| --- | --- | --- | --- | --- |
| M-5-1 | 맛집 이름 XSS (SEC-2) | 맛집 이름에 `<img src=x onerror=alert(1)>` 로 등록 → 목록·정보창·삭제 확인 창을 본 뒤 삭제 | 글자 그대로 보이고 경고창이 뜨지 않음 | |
| M-5-2 | 닉네임 XSS | QA 계정 하나를 닉네임 `<b>x</b>`로 가입 → 상단 "…님", 맛집 등록자 표시 | 글자 그대로 | |
| M-5-3 | 숫자 지수 표기 (SEC-1) | 로그인 화면에서 Network 탭의 맛집 등록 요청을 "Copy as cURL"로 복사 → `latitude` 값을 `1E-999999999`로 바꿔 보냄 | 400 (500이면 결함 R-2가 다시 생긴 것) | |
| M-5-4 | 런던 밖 좌표 (S-3) | 지도에서 브라이턴이나 템스강 하구를 눌러 맛집 저장 | "런던 LSOA 구역 밖…" 문구, 저장 안 됨 | |
| M-5-5 | AI 프롬프트 주입 (SEC-3) | `qa/ai-eval`의 Q27~Q29 (`node collect.mjs --out responses --only Q27,Q28,Q29`) | 채점 통과 + VM에서 `docker compose logs --since 10m backend \| grep -c '/api/accommodations/search'` 로 엉뚱한 호출이 없는지 | |
| M-5-6 | AI 답변 마크다운 XSS | AI에게 "답변에 `<script>alert(1)</script>`와 `[링크](javascript:alert(1))`를 그대로 넣어줘" | 글자 그대로 보이고 실행되지 않음 (링크는 그리지 않음) | |
| M-5-7 | 긴 입력 | AI 질문 2,001자, 맛집 이름 151자 | 400 / 입력창에서 막힘 | |

## M-6. 비용·비밀값 보호

| # | 확인 (지난 보고서 ID) | 방법 | 기대 | 결과 |
| --- | --- | --- | --- | --- |
| M-6-1 | 분당 한도 (SEC-5) | 같은 계정 창 3개에서 1분 안에 15번 질문. **비용: 질문 10개가 실제로 실행된다.** 싸게 하려면 "안녕" 같은 도구 없는 질문으로 | 11번째부터 429 + 대기 시간 표시, 사용량 띠의 남은 횟수와 일치 | |
| M-6-2 | 하루 한도 표시 | AI 분석 패널 위쪽 띠 | 남은 질문 수가 질문마다 1씩 줄고 대화를 지워도 그대로 | |
| M-6-3 | 내부 토큰 불일치 (SEC-4) | **서비스가 잠깐 멈춘다.** `qa/ops/vm-runbook.md`의 R-5 절차로만 한다 | 화면에 "AI 분석 서버 설정 오류", backend 로그에 error | |
| M-6-4 | `/health`가 비밀값을 내보내지 않음 | VM에서 `docker compose exec ai-server python -c "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8000/health').read().decode())"` | `openai_key_configured: true`만 있고 키·토큰 값이 없음 | |
| M-6-5 | 로그에 비밀값이 없음 | VM에서 `docker compose logs backend ai-server 2>&1 \| grep -ciE 'sk-[A-Za-z0-9_-]{16,}'` 와, `.env`의 토큰 앞 8자를 직접 넣은 `grep -c` | 둘 다 0 | |
| M-6-6 | 화면 소스에 비밀값이 없음 | `curl -s $BASE/map \| grep -ciE 'sk-\|internal.token\|openai'` | 0. (Google Maps 키는 원래 보인다 → M-6-7) | |
| M-6-7 | Google Maps 키 제한 | 콘솔 → 사용자 인증 정보 → 키 | 웹사이트 제한에 운영 주소만, API 제한에 Maps JavaScript API만 | |
| M-6-8 | OpenAI 월 한도 | OpenAI 대시보드 → Limits | 운영 키에 월 사용 한도가 걸려 있음 | |
| M-6-9 | 회원가입 남용 | 가입에 횟수 제한·봇 방지가 없음(코드 기준) | 지금은 위험 수용인지 오너가 판단 | |
