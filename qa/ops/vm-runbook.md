# 운영 VM 확인·복구 절차서

- 대상: GCP e2-micro VM `all4land` (`us-central1-a`), `~/All4Land_4`, 컨테이너 `db`·`backend`·`ai-server`
- **2026-12-09에 절차만 작성했고 실행하지 않았다.** "기대"는 `docker-compose.prod.yml`, `.github/workflows/deploy.yml`, `docs/deploy.md`, 7·8일 차 작업 기록을 읽고 적은 값이다. 실제 결과를 "결과" 칸에 적는다.
- 1부(C-14~C-20)는 C-20만 빼고 **읽기만** 한다. 2부(R-1~R-8)는 **서비스가 잠깐 멈춘다.** 오너가 시간대를 정한 뒤에 한다.

```
 0. 시작 전 (꼭)          1부. 확인 (읽기만)                 2부. 복구 (서비스가 멈춤)
 ───────────────────      ─────────────────────────────      ──────────────────────────────────────
 접속                      C-14 스왑                          R-1 AI 서버 중지 → 지도 정상
 지금 이미지 태그 적기  ─▶  C-15 .env 값                    ─▶  R-2 재시작 뒤 데이터 유지
 IMAGE_TAG 고정            C-16 CI                            R-3 답변 도중 AI 서버 종료
 기준 상태 적기            C-17 메모리·재시작 횟수             R-4 답변 도중 DB 중지
                           C-18 8000 포트                     R-5 내부 토큰 불일치
                           C-19 GHCR pull                     R-6 AI 서버 재시작 뒤 이어 묻기
                           C-20 롤백 연습 (= R-7, 멈춤)       R-7 롤백   R-8 숨긴 대화 정리
```

## 0. 시작 전

### 0-1. 접속

```bash
gcloud compute ssh all4land --zone=us-central1-a     # Cloud Shell에서
cd ~/All4Land_4
```

### 0-2. 지금 돌고 있는 이미지 태그를 적고 고정한다 (꼭)

자동 배포는 `IMAGE_TAG=<커밋 SHA>`를 **그 배포 명령에서만** 넣는다(`.env`에는 없다). 그래서 VM에서 그냥 `docker compose up -d`를 치면 태그가 기본값 `latest`로 풀려, VM에 남아 있는 예전 `latest` 이미지로 **컨테이너가 바뀔 수 있다.** 아래처럼 지금 태그를 변수에 넣어 두고, 이 절차서의 `up`·`pull` 명령은 모두 같은 셸에서 실행한다.

```bash
docker inspect -f '{{.Config.Image}}' $(docker compose ps -q backend ai-server)
# 예: ghcr.io/yunjaeyun/all4land_4:3f2a…  /  ghcr.io/yunjaeyun/all4land_4-ai-server:3f2a…
export IMAGE_REPO=<위 backend 이미지에서 ':' 앞부분>
export IMAGE_TAG=<':' 뒷부분 (커밋 SHA 전체)>
docker compose config --images          # 위 두 이미지와 글자까지 같아야 한다. 다르면 여기서 멈춘다
```

`stop`·`start`·`restart`·`kill`은 컨테이너를 다시 만들지 않으므로 태그와 상관없다. `up`·`pull`·`down`만 조심한다.

| 적을 것 | 값 |
| --- | --- |
| 실행 날짜·시각 (KST) / 실행한 사람 | |
| backend 이미지 (저장소:태그) | |
| ai-server 이미지 (저장소:태그) | |
| `.env`에 `IMAGE_TAG`가 있는가 (`grep -c '^IMAGE_TAG=' .env`) | |
| VM 외부 IP | |

### 0-3. 기준 상태

```bash
docker compose ps
docker stats --no-stream
free -h
df -h /
docker inspect -f '{{.Name}} restarts={{.RestartCount}} oom={{.State.OOMKilled}} started={{.State.StartedAt}}' $(docker compose ps -q)
```

| 항목 | 기대 | 결과 |
| --- | --- | --- |
| `docker compose ps` | db `healthy`, backend `running`, ai-server `healthy` | |
| 디스크 | 30GB 중 여유 5GB 이상 | |
| 재시작 횟수 | 셋 다 0 | |

### 0-4. 멈춤 기준과 원래대로 돌리기

- 2부를 하다가 `docker compose ps`가 2분 넘게 정상으로 돌아오지 않으면 더 하지 않는다.
- 원래대로: 같은 셸에서 `docker compose up -d` (0-2에서 고정한 태그로 셋 다 올린다). 그래도 안 되면 GitHub Actions의 Deploy 워크플로를 **Run workflow**로 다시 돌린다.
- **쓰지 않는 명령**: `docker compose down -v` (DB 데이터가 지워진다), `docker volume rm`, `docker system prune -a`.
- VM을 **중지(stop)** 하지 않는다. 중지했다 켜면 외부 IP가 바뀌어 `VM_HOST` 시크릿과 Maps 키 제한을 다시 맞춰야 한다. 재부팅(`sudo reboot`)은 IP가 그대로다.

---

## 1부. 운영 VM 확인 (C-14 ~ C-20)

번호는 7일 차 작업 기록의 "마지막 일차 서버 확인 체크리스트 C"와 `docs/remaining-work.md` ①과 같다.

### C-14. 스왑 2GB · swappiness 10

```bash
free -h
swapon --show
cat /proc/sys/vm/swappiness
grep -n swapfile /etc/fstab
```

| 확인 | 기대 | 결과 |
| --- | --- | --- |
| `free -h`의 Swap total | `2.0Gi` | |
| `swapon --show` | `/swapfile  file  2G` | |
| swappiness | `10` (60이면 `docs/deploy.md` "메모리 계획"의 설정이 빠진 것) | |
| `/etc/fstab` | `/swapfile none swap sw 0 0` 한 줄 (없으면 재부팅 뒤 스왑이 사라진다) | |
| Swap used (평소) | 값만 적는다. 수백 MB를 넘으면 C-17과 함께 본다 | |

### C-15. `.env`의 `OPENAI_API_KEY` · `GEOAGENT_INTERNAL_TOKEN`

값을 화면에 찍지 않는다. 있는지와 길이만 본다.

```bash
grep -c '^OPENAI_API_KEY=.\+' .env                                   # 1
awk -F= '/^GEOAGENT_INTERNAL_TOKEN=/{print length($2)}' .env          # 64 (openssl rand -hex 32)
stat -c '%a %U' .env                                                  # 권한. 600이 좋다
docker compose exec -T ai-server python -c "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8000/health').read().decode())"
# 두 컨테이너가 같은 토큰을 읽었는지: 해시만 비교한다
docker compose exec -T backend   printenv GEOAGENT_INTERNAL_TOKEN | sha256sum
docker compose exec -T ai-server printenv GEOAGENT_INTERNAL_TOKEN | sha256sum
```

| 확인 | 기대 | 결과 |
| --- | --- | --- |
| 키가 있음 | `1` | |
| 토큰 길이 | `64` | |
| `.env` 권한 | `600` (644면 `chmod 600 .env` 권장) | |
| `/health` | `openai_key_configured: true`, 키 값 자체는 없음 | |
| 두 해시 | 같음 (backend 이미지에 `printenv`가 없으면 건너뛴다) | |
| 화면에서 AI 질문 1개 | 답이 `done`까지 온다 (`qa/e2e` 스모크 7번으로 대신할 수 있다) | |

### C-16. main 머지 뒤 CI

이미 확인됨(2026-12-05 Deploy 성공). 가장 최근 실행만 적는다. GitHub → Actions → Deploy, 또는 `gh run list --workflow=deploy.yml -L 3`.

| 확인 | 기대 | 결과 |
| --- | --- | --- |
| 최근 Deploy 실행 | test-spring·test-ai-server·test-js → image → deploy 모두 성공 | |
| 그 실행의 커밋 SHA | 0-2에서 적은 `IMAGE_TAG`와 같음 (다르면 그 뒤에 누가 손으로 바꾼 것) | |

### C-17. 실제 메모리 (`mem_limit` 추정값 검증)

평소 한 번, AI 질문을 하나 보내는 동안 한 번, 부하 테스트(`qa/load`) 전후에 한 번씩 적는다.

```bash
docker stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}\t{{.MemPerc}}\t{{.CPUPerc}}'
docker inspect -f '{{.Name}} restarts={{.RestartCount}} oom={{.State.OOMKilled}}' $(docker compose ps -q)
sudo dmesg -T | grep -iE 'out of memory|oom-kill' | tail -5
free -h
```

| 컨테이너 | 제한 | 평소 | AI 질문 중 | 부하 뒤 | 기대 |
| --- | --- | --- | --- | --- | --- |
| backend | 448m | | | | 제한의 85% 아래 |
| ai-server | 256m | | | | 150~200MB 예상(추정값). 240MB를 넘나들면 320m로 올리는 것을 검토 |
| db | 256m | | | | 제한의 85% 아래 |
| 재시작 횟수 · OOMKilled | — | | | | 0 · false |
| `dmesg` OOM 줄 | — | | | | 없음 |
| Swap used | — | | | | 값만 적는다 |

### C-18. AI 서버 8000 포트가 밖에서 안 열림

VM **밖**(집·회사 PC)에서 한다. Cloud Shell은 GCP 안이라 쓰지 않는다. 자세한 표는 `qa/security/manual-checklist.md` M-3.

```bash
nc -zv -w 5 <VM 외부 IP> 8000
curl -m 5 -s -o /dev/null -w '%{http_code}\n' http://<VM 외부 IP>:8000/health
```
```powershell
Test-NetConnection <VM 외부 IP> -Port 8000 -WarningAction SilentlyContinue | Select-Object RemotePort, TcpTestSucceeded
```

VM 안에서:

```bash
docker compose ps --format 'table {{.Service}}\t{{.Ports}}'
sudo ss -tlnp | grep -E ':(80|8000|8080|5432|5433)\s'
```

| 확인 | 기대 | 결과 |
| --- | --- | --- |
| 밖에서 8000 | 시간 초과 / `000` / `TcpTestSucceeded False` | |
| compose 포트 표 | ai-server는 `8000/tcp`만 (`0.0.0.0:`이 없다) | |
| 호스트가 듣는 포트 | `0.0.0.0:80`, `127.0.0.1:5433`만 | |

### C-19. GHCR 패키지 접근

`pull`은 이미지를 받기만 하고 컨테이너는 건드리지 않는다. **0-2의 `IMAGE_TAG`를 넣은 셸에서** 한다.

```bash
grep -c ghcr.io ~/.docker/config.json 2>/dev/null     # 0이나 "파일 없음"이면 로그인 없이 받는 것 = 공개가 맞다
docker compose pull backend ai-server
```

| 확인 | 기대 | 결과 |
| --- | --- | --- |
| VM이 GHCR에 로그인돼 있는가 | 아니오 (로그인돼 있으면 pull 성공이 "공개"의 증거가 되지 않는다. GitHub → Packages에서 Public인지 직접 본다) | |
| `pull` 결과 | 두 이미지 모두 `Pulled` 또는 `Image is up to date` | |
| `docker compose ps` | pull 뒤에도 그대로 (다시 만들어지지 않음) | |

### C-20. 롤백 연습

**서비스가 두 번 잠깐 멈춘다**(되돌릴 때, 원래대로 올릴 때). 절차와 결과 칸은 2부 [R-7](#r-7-롤백-c-20-rc-4).

### 함께 볼 것

| 확인 | 방법 | 기대 | 결과 |
| --- | --- | --- | --- |
| Google Maps 키 허용 주소 | 콘솔 → 사용자 인증 정보 → 키 → 웹사이트 제한 | `http://<지금 외부 IP>/*`가 있고, 지도 화면에 `RefererNotAllowedMapError`가 없음 | |
| 로그 크기 제한 | `docker inspect -f '{{.HostConfig.LogConfig}}' $(docker compose ps -q)` | `max-size:10m max-file:3` | |
| 최근 오류 로그 | `docker compose logs --since 24h backend ai-server 2>&1 \| grep -ciE ' ERROR \|Traceback'` | 0, 아니면 내용을 적는다 | |
| 예산 알림 | 콘솔 → 결제 → Budgets | 월 5,000원 예산과 알림 | |
| OpenAI 월 한도 | OpenAI 대시보드 → Limits | 운영 키에 한도가 걸려 있음 | |

---

## 2부. 복구 테스트 (R-1 ~ R-8)

공통:

- **0-2를 먼저 한다.** QA 계정으로 브라우저를 하나 열어 둔다(`http://<VM 외부 IP>/map`, 로그인).
- SSH 창 하나는 `docker compose logs -f --since 1m backend ai-server`를 띄워 둔다.
- 하나를 끝내고 `docker compose ps`가 정상(db healthy, backend running, ai-server healthy)으로 돌아온 것을 본 뒤 다음으로 간다.
- AI 질문이 들어가는 항목은 OpenAI 비용이 든다(질문 하나 약 $0.002~0.01 어림).

| # | 무엇을 | 멈추는 것 | 멈추는 시간(어림) | AI 질문 수 | 지난 보고서 |
| --- | --- | --- | --- | --- | --- |
| R-1 | AI 서버 중지 → 지도 정상 | AI 분석만 | 2~3분 | 1 (실패할 질문) | 계획 ⑤ |
| R-2 | 재시작 뒤 데이터 유지 | 전체 | 1~3분 | 0 | 계획 ⑤ |
| R-3 | 답변 도중 AI 서버 종료 | AI 분석만 | 1~2분 | 1 | RC-1 |
| R-4 | 답변 도중 DB 중지 | **전체** | 1~2분 | 1 | RC-2 |
| R-5 | 내부 토큰 불일치 | AI 분석만 | 2~3분 | 1 (OpenAI까지 가지 않음) | SEC-4 |
| R-6 | AI 서버 재시작 뒤 이어 묻기 | AI 분석만 | 1분 | 3 | S-6 |
| R-7 | 롤백 | 전체, 두 번 | 각 1~3분 | 1 | RC-4, C-20 |
| R-8 | 숨긴 대화 정리 | 없음 | — | 0 | RC-3 |

멈추는 시간은 e2-micro에서 잰 값이 없어 어림이다. 실제 시간을 결과 칸에 적는다.

### R-1. AI 서버가 꺼져도 지도는 정상

```bash
docker compose stop ai-server
docker compose ps
```

| # | 화면에서 | 기대 | 결과 |
| --- | --- | --- | --- |
| 1 | `/map` 새로고침 | 지도·주제도·범례·순위가 평소대로 뜬다 | |
| 2 | 주제도 전환, 숙소 검색(자치구 하나) | 정상 | |
| 3 | 찜 넣기·빼기, "내 맛집" 열기 | 정상 | |
| 4 | "내 대화" 열기, 예전 대화 하나 복원 | 정상 (기록은 DB에 있다) | |
| 5 | AI 질문 1개 | 30초 안에 오류 문구가 뜨고 입력창이 다시 열린다. 문구를 그대로 적는다. 화면이 멈추거나 끝없이 기다리면 결함 | |
| 6 | backend 로그 | 연결 실패가 한 번 찍히고 backend는 재시작하지 않는다 | |
| 7 | 사용량 띠의 오늘 질문 수 | 실패한 질문이 세어졌는지 값만 적는다 | |

```bash
docker compose start ai-server
docker compose ps ai-server        # start_period 30초 뒤 healthy
```

| # | 다시 켠 뒤 | 기대 | 결과 |
| --- | --- | --- | --- |
| 8 | healthy까지 걸린 시간 | 1분 안 | |
| 9 | AI 질문 1개 (선택) | 답이 온다 | |

### R-2. 재시작 뒤 데이터 유지

먼저 행 수를 적는다(모든 표의 정확한 행 수).

```bash
docker compose exec -T db psql -U all4land -d all4land -At -F ' ' -c "
SELECT table_name, (xpath('/row/c/text()', query_to_xml(format('select count(*) as c from %I.%I', table_schema, table_name), false, true, '')))[1]::text
FROM information_schema.tables WHERE table_schema='public' AND table_type='BASE TABLE' ORDER BY 1;" | tee ~/qa-rows-before.txt
docker volume ls | grep pgdata
```

사용자 이름·DB 이름이 `.env`와 다르면 `.env`의 `POSTGRES_USER`·`POSTGRES_DB`로 바꾼다.

단계 (가벼운 것부터. 앞 단계가 통과해야 다음으로):

```bash
# (가) 앱 두 개만 재시작
docker compose restart backend ai-server
# (나) 컨테이너를 지웠다 다시 만든다. -v를 붙이지 않는다. IMAGE_TAG가 고정된 셸에서만
docker compose down && docker compose up -d
# (다) 선택: VM 재부팅. restart 정책과 fstab 스왑까지 본다. IP는 바뀌지 않는다
sudo reboot
```

단계마다:

```bash
docker compose ps
docker compose exec -T db psql -U all4land -d all4land -At -F ' ' -c "<위와 같은 질의>" > ~/qa-rows-after.txt
diff ~/qa-rows-before.txt ~/qa-rows-after.txt && echo 같음
docker inspect -f '{{.Config.Image}}' $(docker compose ps -q backend ai-server)     # 0-2의 태그 그대로
```

| 확인 | (가) restart | (나) down → up | (다) reboot |
| --- | --- | --- | --- |
| 정상까지 걸린 시간 | | | |
| 행 수 `diff` (기대: 같음. 그 사이 실제 사용자가 쓴 표만 다를 수 있다) | | | |
| 이미지 태그 (기대: 그대로) | | | |
| 로그인 → 찜 목록·내 맛집·내 대화가 그대로 | | | |
| 로그인 상태 (기대: 풀린다. 세션은 backend 메모리에 있다) | | | |
| 오늘 질문 수 (기대: 그대로. DB의 질문으로 센다) | | | |
| (다)만: `free -h` Swap 2.0Gi, 컨테이너 셋이 저절로 올라옴 | — | — | |

끝나면 `rm ~/qa-rows-*.txt`.

### R-3. 답변 도중 AI 서버 종료 (RC-1)

1. 화면에서 오래 걸리는 질문을 보낸다: "Camden에서 치안 괜찮은 동네의 숙소 찾아줘" (두 분야, 30초 이상).
2. 단계 표시가 나오기 시작하면 바로:

```bash
docker compose kill ai-server
```

| # | 확인 | 기대 | 결과 |
| --- | --- | --- | --- |
| 1 | 화면 | "연결이 끊겼어요. 다시 시도해 주세요." 또는 "AI 분석 서버와의 연결이 끊겼습니다. 다시 시도해 주세요." 가 뜨고 입력창이 다시 열린다 | |
| 2 | "내 대화"에서 그 대화 | 질문과 **실패로 표시된 답**이 남아 있다 | |
| 3 | backend | 재시작하지 않음, 로그에 끊김이 한 번 | |
| 4 | `docker compose ps ai-server` | 꺼져 있거나 저절로 다시 떴는지 적는다 | |

```bash
docker compose start ai-server      # 이미 떠 있으면 아무 일도 없다
```

| # | 다시 켠 뒤 | 기대 | 결과 |
| --- | --- | --- | --- |
| 5 | healthy 뒤 같은 대화에 이어 묻기 | 답이 온다 | |

### R-4. 답변 도중 DB 중지 (RC-2)

**가장 위험한 항목이다.** DB가 꺼진 동안 로그인·검색·찜·맛집이 모두 실패한다. 사람이 없는 시간에, 한 번만 한다. `stop`은 PostgreSQL을 정상 종료시키므로 데이터는 남는다(`kill`을 쓰지 않는다).

1. 화면에서 두 분야 질문을 보낸다(R-3과 같은 질문).
2. 글자가 나오기 시작하면:

```bash
docker compose stop db
# 답이 끝나거나 오류가 뜨면 바로
docker compose start db
docker compose ps db               # healthy까지 기다린다
```

| # | 확인 | 기대 (지난 보고서 RC-2) | 결과 |
| --- | --- | --- | --- |
| 1 | 화면의 답 | 답은 끝까지 온다. 다만 AI 도구가 그 사이에 공간 API(DB 조회)를 부르면 "조회 실패"를 근거로 한 답이 될 수 있다 → 어느 쪽이었는지 적는다 | |
| 2 | backend 로그 | 대화 저장 실패가 로그에만 남고 backend는 죽지 않는다 | |
| 3 | DB를 다시 켠 뒤 `/map` 새로고침, 숙소 검색 | backend를 재시작하지 않아도 1분 안에 정상 (연결 풀이 다시 붙는다) | |
| 4 | "내 대화" | 그 답이 없거나 실패로 남아 있다. 값만 적는다 | |
| 5 | 재시작 횟수 | backend 0 | |

3번이 1분을 넘겨도 돌아오지 않으면 `docker compose restart backend`.

### R-5. 내부 토큰 불일치 (SEC-4)

AI 서버만 **틀린 토큰으로 다시 만든다.** 셸 환경변수가 `.env`보다 먼저 읽히는 것을 쓴다. `.env`는 고치지 않는다.

```bash
GEOAGENT_INTERNAL_TOKEN=qa-wrong-token docker compose up -d --no-deps ai-server
docker compose ps        # backend의 CREATED 시각이 그대로여야 한다 (ai-server만 새로 만들어짐)
```

| # | 확인 | 기대 (8일 차 로컬 결과와 같아야 한다) | 결과 |
| --- | --- | --- | --- |
| 1 | 화면에서 AI 질문 1개 | 1초 안에 "AI 분석 서버 설정 오류입니다. 관리자에게 알려 주세요." | |
| 2 | backend 로그 | `ERROR … AgentChatController` | |
| 3 | ai-server 로그 | `POST /chat/stream 401` | |
| 4 | OpenAI 호출 | 없음 (ai-server 로그에 LLM 호출이 없다) | |
| 5 | "내 대화" | 이 질문의 대화가 남지 않는다 (7일 차 설계) | |
| 6 | 지도·검색 | 정상 | |

원래대로 (같은 셸, `IMAGE_TAG` 고정 상태):

```bash
docker compose up -d --no-deps ai-server       # .env의 토큰으로 다시 만든다
docker compose exec -T backend   printenv GEOAGENT_INTERNAL_TOKEN | sha256sum
docker compose exec -T ai-server printenv GEOAGENT_INTERNAL_TOKEN | sha256sum
```

| # | 원래대로 돌린 뒤 | 기대 | 결과 |
| --- | --- | --- | --- |
| 7 | 두 토큰 해시 | 같음 | |
| 8 | AI 질문 1개 | 답이 온다 | |

### R-6. AI 서버 재시작 뒤 이어 묻기 (S-6)

1. 질문: "가장 안전한 자치구 3곳은 어디야?" → 답을 받는다.
2. 같은 대화에 "그중 첫 번째 자치구의 숙소 3개 보여줘" → 답을 받는다.
3. `docker compose restart ai-server` → healthy까지 기다린다.
4. 같은 대화에 "두 번째 자치구는?" 을 묻는다.

| # | 확인 | 기대 | 결과 |
| --- | --- | --- | --- |
| 1 | 2번의 답 | 1번 답의 첫 자치구 숙소 | |
| 2 | 4번의 답 (재시작 뒤) | 1번 답의 **두 번째** 자치구로 답한다. AI 서버의 기억은 사라졌지만 Spring이 최근 기록 10개를 `history`로 보낸다 | |
| 3 | "어느 자치구를 말씀하시나요?" 같은 되묻기 | 없어야 한다 (있으면 history가 안 간 것) | |

### R-7. 롤백 (C-20, RC-4)

이전 커밋 이미지로 되돌렸다가 원래대로 올린다.

```bash
git log --oneline -5 main                                         # 이전 커밋을 고른다
docker images --format '{{.Repository}}:{{.Tag}}' | grep all4land  # VM에 남아 있는 태그 (없으면 GHCR에서 받는다)
NOW_TAG=$IMAGE_TAG                                                 # 0-2에서 고정한 지금 태그
PREV_TAG=<이전 커밋 SHA 전체>
```

고르는 기준: `backend`와 `ai-server` 이미지가 **둘 다 있는** 커밋(같은 Deploy 실행에서 만들어진 것). 10일 차(`agent_messages.usage` 열 추가) 뒤의 커밋을 고르면 DB 구조 차이를 걱정하지 않아도 된다. 더 예전 커밋도 새 열이 비어도 되는 열이라 돌아갈 것으로 보이지만 확인된 적은 없다.

```bash
IMAGE_TAG=$PREV_TAG docker compose up -d
docker compose ps
docker inspect -f '{{.Config.Image}}' $(docker compose ps -q backend ai-server)
```

| # | 되돌린 상태에서 | 기대 | 결과 |
| --- | --- | --- | --- |
| 1 | 두 이미지 태그 | 둘 다 `PREV_TAG` | |
| 2 | db 컨테이너 | 다시 만들어지지 않음 (CREATED 시각 그대로) | |
| 3 | 정상까지 걸린 시간 | 1~3분 | |
| 4 | `/map`, 숙소 검색, 로그인 | 정상 | |
| 5 | AI 질문 1개 | 답이 온다 (두 이미지가 서로 맞는다) | |
| 6 | backend 시작 로그 | 스키마 오류 없음 | |

원래대로:

```bash
IMAGE_TAG=$NOW_TAG docker compose up -d
docker inspect -f '{{.Config.Image}}' $(docker compose ps -q backend ai-server)
```

| # | 원래대로 올린 뒤 | 기대 | 결과 |
| --- | --- | --- | --- |
| 7 | 두 이미지 태그 | 둘 다 `NOW_TAG` | |
| 8 | 화면·AI 질문 | 정상 | |
| 9 | R-2의 행 수 비교 (선택) | 같음 | |

주의: VM의 코드(`git`)는 main 그대로라 **compose 파일은 최신, 이미지만 예전**이 된다. 두 커밋 사이에 compose의 환경변수가 바뀌었다면 예전 이미지가 모르는 값이 들어갈 수 있다(무시되므로 대개 문제없다). 롤백한 채로 두면 다음 main 머지 때 자동 배포가 최신으로 덮는다.

### R-8. 숨긴 대화 정리 (RC-3)

운영에서는 **설정을 바꾸지 않는다.** 정리 주기·기간을 바꾸려면 compose에 환경변수를 넣어 backend를 다시 만들어야 하고, 실제 사용자의 숨긴 대화가 지워질 수 있다. 동작은 8일 차에 로컬에서 확인됐다(체크리스트 10번: 3일 전에 숨긴 대화만 메시지와 함께 삭제). 운영에서는 매일 04:30(KST)에 도는지만 본다.

```bash
docker compose logs --since 48h backend 2>&1 | grep -E 'AgentConversationPurger|대화 .*개를 지웠습니다' | tail -5
docker compose exec -T db psql -U all4land -d all4land -At -c "SELECT count(*) FILTER (WHERE deleted_at IS NOT NULL), min(deleted_at) FROM agent_conversations;"
```

| 확인 | 기대 | 결과 |
| --- | --- | --- |
| 정리 로그 | 30일 넘게 숨긴 대화가 있었다면 "숨긴 지 30일이 지난 대화 N개를 지웠습니다". 없었다면 줄이 없을 수 있다(오류는 아님) | |
| 가장 오래 숨긴 대화 | 30일보다 오래된 것이 없다 | |
| 오류 로그 | `Purger` 관련 ERROR 없음 | |

---

## 끝낸 뒤

```bash
docker compose ps
docker inspect -f '{{.Name}} {{.Config.Image}} restarts={{.RestartCount}}' $(docker compose ps -q)
free -h
```

| 확인 | 기대 | 결과 |
| --- | --- | --- |
| 세 컨테이너 | db healthy, backend running, ai-server healthy | |
| 이미지 태그 | 0-2에서 적은 것과 같음 | |
| 화면 | `/map`, 로그인, AI 질문 1개 정상 | |
| QA로 만든 것 정리 | QA 계정의 대화·맛집·찜 삭제 | |

결과는 `docs/testing/qa-report-<MMDD>.md`에 항목 번호·기대·실제 결과로 옮겨 적고, `docs/remaining-work.md` ①의 C-14~C-20 체크를 갱신한다(오너 확인 뒤).
