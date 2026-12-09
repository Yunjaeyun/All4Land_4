# 부하 테스트 (k6)

지도 페이지·주제도 GeoJSON·숙소 검색을 동시 사용자 5~10명으로 짧게 눌러 본다. **2026-12-09에 작성만 했고 실행하지 않았다**(`node --check` 문법 확인만 통과).

```
 사용자 1명의 한 번 방문 (browse)                              반복 사이 쉬는 시간 1~3초
 ───────────────────────────────────────────────────────────────────────────────────────
 GET /map ──▶ GET /data/london-lsoa-themes.json (사용자당 처음 한 번, 5.4MB·gzip)
          ──▶ GET /api/accommodations/boroughs + /borough-counts + /api/restaurants?scope=all (동시에)
          ──▶ GET /api/accommodations/search?keyword=<자치구>&size=30
          ──▶ GET /api/accommodations/search?…정렬·가격·인원 또는 safestTop
          ──▶ (5번에 1번) GET /api/agent/boroughs, /api/agent/lsoas

 AI 질문 (chat, CHAT=1일 때만): 로그인 → POST /api/agent/chat/stream → done까지 기다림 → 7초 쉼
```

## 설치

k6는 npm 패키지가 아니다. 부하를 **보내는 PC**에 설치한다(운영 VM 안에 설치하지 않는다 — 부하 도구가 같은 1GB를 나눠 쓰면 결과가 틀어진다).

```bash
winget install k6 --source winget      # Windows
brew install k6                        # macOS
docker run --rm -i -e BASE_URL=http://<VM 외부 IP> grafana/k6 run - < map-load.js   # 설치 없이 Docker로
```

## 실행 순서

```bash
cd qa/load
node --check map-load.js                                             # 0. 문법 확인
k6 run -e BASE_URL=http://<VM 외부 IP> -e PROFILE=baseline map-load.js   # 1. 1명·1분: 기준값을 잰다
k6 run -e BASE_URL=http://<VM 외부 IP> -e PROFILE=light map-load.js      # 2. 최대 5명·약 3분
k6 run -e BASE_URL=http://<VM 외부 IP> map-load.js                       # 3. 최대 10명·약 4분 30초
```

각 단계 사이에 VM에서 `docker stats --no-stream`과 `docker compose ps`를 보고(재시작 횟수, 메모리), 이상이 있으면 다음 단계로 가지 않는다. 결과 요약은 화면과 `k6-summary.json`에 남는다.

| 프로필 | 동시 사용자 | 시간 | 대략 요청 수 | 쓰임 |
| --- | --- | --- | --- | --- |
| `baseline` | 1 | 1분 | 약 60 | 기준값. 한국에서 보내면 왕복 약 150ms가 기본으로 붙는다 |
| `light` | 0→3→5 | 약 3분 | 약 600 | P-2의 가벼운 판 |
| `standard` | 0→5→10 | 약 4분 30초 | 약 1,500 | 계획의 "동시 사용자 5~10명". 10명 구간은 1분만 |

요청 수는 반복 한 번이 6~8개 요청·약 7초라는 가정으로 어림한 값이다.

### AI 질문 포함 (선택, 비용 발생)

기본은 **꺼져 있다.** 켜면 QA 계정으로 로그인해 실제 질문을 보낸다.

```bash
# P-2: 5명이 동시에 한 번씩 (질문 5개)
k6 run -e BASE_URL=... -e PROFILE=baseline -e CHAT=1 -e CHAT_VUS=5 -e CHAT_COUNT=5 -e QA_LOGIN_ID=... -e QA_PASSWORD=... map-load.js
# P-3: 한 명이 이어서 20개 (VM에서 docker stats를 함께 본다)
k6 run -e BASE_URL=... -e PROFILE=baseline -e CHAT=1 -e CHAT_VUS=1 -e CHAT_COUNT=20 -e QA_LOGIN_ID=... -e QA_PASSWORD=... map-load.js
```

- 비용 어림: 10일 차에 잰 답변 한 건이 약 6천 토큰·약 $0.0017(빠른 경로)였다. 두 분야 질문은 LLM 호출이 더 많아 몇 배 든다. 질문 20개면 넉넉히 잡아 **$0.2 이하**로 본다(실측 한 건에서 어림한 값이라 실행 뒤 화면의 사용량 띠나 OpenAI 대시보드로 확인한다).
- 한도: 사용자당 분당 10번, 하루 100번. 같은 계정으로 5명이 동시에 보내면 분당 한도에 같이 걸린다. 429가 오면 스크립트가 `Retry-After`만큼 쉰다.
- k6는 SSE를 조각으로 읽지 못한다. 첫 글자까지의 시간(P-1)은 `qa/ai-eval/collect.mjs`가 이벤트마다 시각을 남기므로 그쪽 결과를 쓴다. 여기서는 끝까지 걸린 시간과 실패율만 본다.
- `PROFILE=baseline`과 함께 쓰면 지도 요청은 1명만 돌아 AI 쪽 영향만 볼 수 있다.

## 합격 기준 (제안값)

실측한 기준값이 아직 없어서 **제안값**이다. `baseline`을 먼저 돌려 본 뒤 오너가 확정한다.

| 지표 | 기준 | 근거 |
| --- | --- | --- |
| 오류율 (`http_req_failed`, 지도 시나리오) | 1% 미만 | 정상 사용자 10명 규모에서 5xx·연결 끊김이 나오면 안 된다. 1%는 네트워크 순간 끊김 몫 |
| 검사 통과율 (`checks`) | 99% 초과 | 200 응답과 본문 모양까지 맞아야 한다 |
| 지도 HTML p95 | 1,500ms 미만 | Thymeleaf 한 장. 한국→미국 왕복 150ms와 e2-micro(공유 코어) 여유를 더한 값 |
| 숙소 검색 p95 / p99 | 2,000ms / 4,000ms 미만 | 버튼을 누르고 2초 안에 결과가 보여야 "느리다"는 느낌이 없다. PostGIS 조회 + JSON 30건 |
| 가벼운 API p95 (자치구·개수·맛집) | 1,000ms 미만 | 작은 조회 |
| 공간 API p95 (`/api/agent/**`) | 2,000ms 미만 | AI 도구가 부르는 조회. 느리면 AI 답변 시간이 같이 늘어난다 |
| GeoJSON p95 | 8,000ms 미만 | 5.4MB(압축 전). gzip으로 받는지도 검사한다(`server.compression`에 `application/json` 포함). 받는 쪽 회선 속도 영향이 크다 |
| AI 질문 끝까지 p95 (선택) | 180초 미만 | 8일 차 실측 최대 196초, 9일 차 개선 뒤 두 분야 질문 1분 안팎. Spring 제한은 300초 |
| AI 질문 실패율 (선택) | 10% 미만 | 질문 수가 적어(3~20개) 한두 개 실패로 크게 움직인다. 실패는 원인을 따로 적는다 |
| VM 상태 (사람이 확인) | 컨테이너 재시작 0회, OOM 로그 없음 | `docker compose ps`, `docker inspect -f '{{.RestartCount}}'`, `dmesg \| grep -i oom` |

기준을 넘으면 실패로 끝난다(k6 종료 코드 99). 넘은 항목과 그때의 `docker stats`를 보고서에 적는다.

## e2-micro (RAM 1GB) 주의 사항

| 주의 | 내용 |
| --- | --- |
| 세게 걸지 않는다 | 최대 10명·1분. 더 올리지 않는다. backend 힙이 약 336MB라 GeoJSON 5.4MB를 여러 명이 동시에 받으면 압축 버퍼만으로도 부담이 된다 |
| 공유 코어 | e2-micro는 vCPU를 잠깐씩만 100% 쓸 수 있다. 몇 분 넘게 CPU를 쓰면 느려지는 것이 정상이다. 그래서 전체 시간을 5분 안으로 잡았다 |
| 스왑 | 메모리 제한 합계(960MB)가 RAM보다 커서 스왑 2GB가 전제다. 스왑을 쓰기 시작하면 응답이 갑자기 느려진다. `free -h`의 Swap used를 실행 전·후로 적는다 |
| 전송량 | GCP 무료 범위의 나가는 전송량은 월 1GB다. GeoJSON을 매번 받게 하면(`GEOJSON_EVERY=1`) 수백 MB가 나간다. 기본은 사용자당 한 번(최대 10번)이다 |
| 시간대 | 사람이 적은 시간에 한다. 실행 중에는 실제 사용자도 느려진다 |
| OOM 재시작 | `restart: unless-stopped`라 컨테이너가 죽으면 다시 뜬다. 겉으로는 잠깐의 오류로만 보이므로 실행 뒤 재시작 횟수를 꼭 확인한다 |
| 멈추기 | Ctrl+C 한 번이면 k6가 정리하고 끝난다. VM이 이상하면 바로 멈춘다 |
| 보내는 PC | 회사 PC에서 보내도 되지만(받는 쪽이 아니라 부담이 작다), 회선이 느리면 GeoJSON 시간이 길게 나온다. 결과에 어디서 보냈는지 적는다 |

## 결과 적는 칸

| 항목 | baseline | light | standard |
| --- | --- | --- | --- |
| 실행 시각 (KST) / 보낸 곳 | | | |
| 요청 수 / 오류율 | | | |
| 지도 HTML p95 | | | |
| 숙소 검색 p95 / p99 | | | |
| GeoJSON p95 | | | |
| 받은 데이터 합계 (MB) | | | |
| 실행 전·후 `docker stats` (backend / db / ai-server 메모리) | | | |
| 실행 전·후 Swap used | | | |
| 컨테이너 재시작 횟수 | | | |
| 판정 | | | |
