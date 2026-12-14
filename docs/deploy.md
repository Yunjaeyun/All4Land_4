# GCP 배포 가이드

GCP **Always Free** 범위의 e2-micro VM 한 대에 docker compose로 `db`(PostGIS)와 `backend`(Spring Boot)를 올립니다. 로컬에서 쓰는 compose 구성에 `docker-compose.prod.yml`만 덧붙이는 방식입니다.

```
브라우저 ──80──▶ VM ┬─ backend (Spring Boot :8080)
                    └─ db (PostGIS :5432, 외부 비공개) ── pgdata 볼륨
```

GeoAgent(7일 차)부터는 AI 서버 컨테이너가 하나 더 붙습니다. AI 서버는 외부 포트를 열지 않고 backend만 내부 네트워크로 부릅니다.

```
브라우저 ──80──▶ VM ┬─ backend (Spring Boot :8080, mem 448m) ──X-Internal-Token──▶ ai-server (FastAPI :8000, 외부 비공개, mem 256m) ──▶ OpenAI API
                    │        ▲                                                         │
                    │        └──────────── 도구 호출 GET /api/agent/** ─────────────────┘
                    └─ db (PostGIS :5432, 외부 비공개, mem 256m) ── pgdata 볼륨
```

> 7일 차에는 compose·Dockerfile·CI를 **작성만** 했습니다. 서버·Docker를 실제로 띄워 보는 확인은 오너 결정으로 마지막 일차에 합니다 (`docs/geoagent/day7-work-log.md` "마지막 일차 서버 확인 체크리스트").

## 무료 조건 (하나라도 어기면 과금)

| 항목 | 값 |
|---|---|
| 리전 | `us-central1`, `us-west1`, `us-east1` 중 하나 (서울 ❌) |
| 머신 | `e2-micro` 1대 (결제 계정 전체에서 1대) |
| 디스크 | **표준 영구 디스크**(`pd-standard`) 30GB 이하. 콘솔 기본값인 "균형 있는 영구 디스크"는 유료 |
| 외부 IP | 임시 IP 사용. 고정 IP 예약은 하지 않음 (VM을 중지했다 켜면 IP가 바뀜) |

외부 IP·네트워크 사용량으로 소액이 나올 수 있으니 **예산 알림**(6단계)은 꼭 만듭니다.

## 0. 준비

- 아래 `gcloud` 명령은 콘솔 오른쪽 위의 **Cloud Shell**(`>_` 아이콘)에서 실행합니다. 로컬에 gcloud를 설치하지 않아도 됩니다.

```bash
gcloud config set project allforland-sideproject
gcloud services enable compute.googleapis.com
```

## 1. 방화벽

```bash
gcloud compute firewall-rules create allow-http \
  --allow=tcp:80 --target-tags=http-server
```

DB 포트(5432/5433)는 열지 않습니다.

## 2. VM 생성

```bash
gcloud compute instances create all4land \
  --zone=us-central1-a \
  --machine-type=e2-micro \
  --image-family=ubuntu-2404-lts-amd64 --image-project=ubuntu-os-cloud \
  --boot-disk-size=30GB --boot-disk-type=pd-standard \
  --tags=http-server

gcloud compute instances describe all4land --zone=us-central1-a \
  --format='value(networkInterfaces[0].accessConfigs[0].natIP)'   # 외부 IP
```

## 3. VM 접속, 스왑, Docker 설치

```bash
gcloud compute ssh all4land --zone=us-central1-a
```

여기부터는 VM 안에서 실행합니다. RAM이 1GB라 스왑 없이는 이미지 빌드 중 메모리가 부족하므로 **먼저** 스왑 2GB를 추가합니다.

```bash
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile
sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER
exit   # 그룹 적용을 위해 한 번 나갔다가 다시 ssh 접속
```

## 4. 코드 받기와 .env 작성

```bash
git clone https://github.com/Yunjaeyun/All4Land_4.git
cd All4Land_4
cp .env.example .env
nano .env
```

`.env`는 아래처럼 채웁니다. 비밀번호는 로컬과 다른 값을 쓰세요.

```
POSTGRES_DB=all4land
POSTGRES_USER=all4land
POSTGRES_PASSWORD=<운영용 비밀번호>
DB_PORT=5433

COMPOSE_FILE=docker-compose.yml:docker-compose.prod.yml
GOOGLE_MAPS_API_KEY=<Maps 키>

# GeoAgent (7일 차)
OPENAI_API_KEY=<OpenAI 키>
GEOAGENT_INTERNAL_TOKEN=<openssl rand -hex 32 로 만든 값>
```

`COMPOSE_FILE` 줄이 있으면 `docker compose` 명령이 운영 설정까지 자동으로 합칩니다.

- `OPENAI_API_KEY`: **GitHub Secrets가 아니라 VM의 `.env`에** 둡니다. CI는 이미지만 만들고, 키는 VM에서 컨테이너를 띄울 때 들어갑니다(이미지 안에 키가 없음). 비워 두면 채팅만 503("OPENAI_API_KEY가 설정되지 않았습니다")이고 나머지 기능은 동작합니다.
- `GEOAGENT_INTERNAL_TOKEN`: backend와 ai-server가 같은 값을 읽습니다. **없으면 `docker compose` 명령이 바로 실패**하도록 해 두었습니다(운영에서 토큰 검사가 꺼진 채로 뜨지 않게). 값은 `openssl rand -hex 32`로 만듭니다.
- 운영 `OPENAI_API_KEY`는 로컬에서 쓰던 키와 나누고, OpenAI 대시보드에서 월 사용 한도를 걸어 두는 것을 권장합니다.
- `OPENAI_MODEL`(선택): 비우거나 없으면 AI 서버 기본값 `gpt-5.4-mini`를 씁니다(`docker-compose.prod.yml`이 빈 값을 넘기고, 빈 값은 기본값으로 처리). AI 서버는 2026-12-14부터 OpenAI **Responses API**(`/v1/responses`)로 호출하므로 `gpt-5.4-mini` 같은 새 모델도 도구 + `reasoning_effort`를 함께 쓸 수 있습니다. 2026-12-14 장애 때 임시로 넣은 `OPENAI_MODEL=gpt-5.1`은 이 변경을 배포한 뒤 지우세요. `gpt-5-mini`는 폐기되어 404가 납니다.

## 메모리 계획 (e2-micro, RAM 1GB, 7일 차)

e2-micro의 실제 사용 가능 메모리는 약 970MB이고 OS·Docker가 150MB 안팎을 씁니다. 컨테이너별 제한(`docker-compose.prod.yml`의 `mem_limit`):

| 컨테이너 | 제한 | 근거 |
|---|---|---|
| `db` (PostGIS) | 256m | 기본 `shared_buffers` 128MB + 연결 몇 개. 데이터가 작아(숙소 1만 건·LSOA 5천 개) 충분 |
| `backend` (Spring Boot) | 448m (이전 512m) | JVM 힙은 75%(`MaxRAMPercentage=75`) ≈ 336MB. AI 서버에 자리를 내주려고 64MB 줄임 |
| `ai-server` (FastAPI + LangGraph) | 256m | Python + langchain/langgraph/openai 임포트 후 약 150~200MB 예상. 워커 1개 |
| 합계 | 960m | RAM보다 크므로 **스왑 2GB가 전제** |

제한은 "이 이상 쓰면 그 컨테이너만 OOM으로 재시작"이라는 상한입니다. 셋이 동시에 상한까지 쓰는 일은 드물고, 넘치는 부분은 스왑이 받습니다. 실제 사용량은 마지막 일차에 `docker stats --no-stream`으로 확인해 조정합니다.

**스왑 2GB** (3단계에서 이미 했다면 생략. `free -h`의 Swap 줄로 확인):

```bash
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile
sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
# 스왑을 너무 일찍 쓰지 않게 (기본 60)
echo 'vm.swappiness=10' | sudo tee /etc/sysctl.d/99-swappiness.conf && sudo sysctl --system
```

**그래도 부족하면 e2-small(2GB)로 잠시 올리기**: 응답이 스왑 때문에 매우 느리거나 `docker compose ps`에 재시작이 반복되면 머신 유형을 올립니다. 주의할 점:

1. **e2-small은 무료가 아닙니다** (us-central1 기준 월 약 $12~13). 확인이 끝나면 e2-micro로 되돌립니다.
2. 머신 유형을 바꾸려면 **VM을 중지**해야 하고, 임시 외부 IP는 **중지했다 켜면 바뀝니다**. 바뀐 IP로
   - GitHub Secrets의 **`VM_HOST`를 갱신**합니다 (안 하면 다음 자동 배포의 SSH가 실패).
   - Google Maps 키의 웹사이트 제한(`http://<외부 IP>/*`)도 새 IP로 바꿉니다.
3. 되돌릴 때(e2-micro)도 다시 중지 → IP가 또 바뀌므로 같은 갱신을 한 번 더 합니다.

```bash
gcloud compute instances stop all4land --zone=us-central1-a
gcloud compute instances set-machine-type all4land --zone=us-central1-a --machine-type=e2-small
gcloud compute instances start all4land --zone=us-central1-a
gcloud compute instances describe all4land --zone=us-central1-a \
  --format='value(networkInterfaces[0].accessConfigs[0].natIP)'   # 새 외부 IP → VM_HOST 갱신
```

## 5. 실행

```bash
docker compose up -d --build     # 첫 빌드는 e2-micro에서 5~10분 걸림
docker compose ps                # db: healthy, backend: running, ai-server: healthy
docker compose logs -f backend   # "Started AllForLandSideProjApplication"이 보이면 성공
```

브라우저에서 `http://<외부 IP>`로 접속합니다.

## 6. 마무리 설정

**Google Maps 키 제한**: 콘솔 → API 및 서비스 → 사용자 인증 정보 → 키 선택 → 애플리케이션 제한사항을 "웹사이트"로 두고 `http://<외부 IP>/*`를 추가합니다. 키는 브라우저에 노출되므로 꼭 제한합니다.

**예산 알림**: 콘솔 → 결제 → Budgets & caps에서 월 5,000원 예산을 만들고 50%, 90%, 100% 알림을 켭니다.

## 7. 자동 배포 (CI/CD)

main에 push(머지)되면 GitHub Actions의 `deploy.yml`이 **테스트 → 이미지 빌드 → 배포** 순서로 진행합니다 (7일 차에 테스트 단계 추가).

```
push(main) ─┬─ test-spring     ./gradlew test                       ┐
            ├─ test-ai-server  pip install -e ".[dev]" && pytest    ├─ 셋 다 통과해야
            └─ test-js         node --test src/test/js/*.test.cjs   ┘
                 ▼
            image   backend   → ghcr.io/<owner>/<repo>:{latest, sha}
                    ai-server → ghcr.io/<owner>/<repo>-ai-server:{latest, sha}
                 ▼
            deploy  SSH → git pull → IMAGE_REPO·IMAGE_TAG 지정 → docker compose pull backend ai-server → up -d
```

- 이미지 이름은 저장소 이름(`github.repository`, 소문자로 바꿈)에서 만듭니다. 이 저장소면 `ghcr.io/yunjaeyun/all4land_4`, `ghcr.io/yunjaeyun/all4land_4-ai-server`. fork에서 돌리면 그 fork의 GHCR로 올라갑니다.
- 테스트는 모두 오프라인입니다(DB 전용 테스트는 환경변수가 없으면 건너뜀, OpenAI는 가짜 모델). CI에 `OPENAI_API_KEY`는 필요 없습니다.

VM은 이미지를 받아서 실행만 하므로 빌드로 메모리가 부족해질 일이 없습니다. DB 컨테이너와 `pgdata` 볼륨은 건드리지 않습니다.

### 처음 한 번만 설정

**1) 배포용 SSH 키 만들기** (Cloud Shell에서)

```bash
ssh-keygen -t ed25519 -f ~/deploy_key -N "" -C github-actions
gcloud compute ssh all4land --zone=us-central1-a \
  --command 'cat >> ~/.ssh/authorized_keys' < ~/deploy_key.pub
cat ~/deploy_key   # 개인키 전체(BEGIN~END 줄 포함)를 복사
```

복사한 뒤에는 `rm ~/deploy_key ~/deploy_key.pub`로 지웁니다.

SSH(22번 포트) 방화벽 규칙이 있는지도 확인합니다. 기본 네트워크에는 `default-allow-ssh`가 있습니다.

```bash
gcloud compute firewall-rules list --filter="allowed[].ports:22"
```

**2) GitHub Secrets 등록**: 레포 → Settings → Secrets and variables → Actions → New repository secret. 레포 관리자 권한이 필요합니다.

| 이름 | 값 |
|---|---|
| `VM_HOST` | VM 외부 IP |
| `VM_USER` | VM 사용자 이름 (Cloud Shell 프롬프트의 `@` 앞부분) |
| `VM_SSH_KEY` | 1)에서 복사한 개인키 |

**3) VM을 main 브랜치로**: VM에서 다른 브랜치를 쓰고 있었다면 `cd ~/All4Land_4 && git checkout main && git pull`을 실행합니다. 배포 스크립트는 `~/All4Land_4`에서 main을 기준으로 동작합니다.

**4) GHCR 패키지 공개**: 첫 배포의 `image` 단계가 끝나면 GitHub 프로필 → Packages → `all4land_4` → Package settings → Change visibility → **Public**으로 바꿉니다. 비공개로 두면 VM이 이미지를 받지 못해 `deploy` 단계가 실패합니다. 바꾼 뒤 Actions 탭에서 실패한 실행을 **Re-run**합니다.
7일 차부터는 **`all4land_4-ai-server` 패키지도 같은 방법으로 Public**으로 바꿉니다 (처음 만들어질 때 한 번).

**5) VM `.env`에 GeoAgent 값 추가** (7일 차): 4단계의 `OPENAI_API_KEY`, `GEOAGENT_INTERNAL_TOKEN`. 토큰이 없으면 배포 스크립트의 `docker compose pull`이 실패하고 기존 컨테이너는 그대로 둡니다.

### 롤백

GHCR에는 커밋 SHA 태그도 함께 올라갑니다. VM에서 이전 커밋 이미지로 되돌리려면:

```bash
cd ~/All4Land_4
IMAGE_TAG=<이전 커밋 SHA 전체> docker compose up -d   # backend·ai-server 둘 다 그 커밋 이미지로
```

## 업데이트 배포

평소에는 PR을 main에 머지하면 자동으로 배포됩니다. Actions 탭에서 진행 상황을 볼 수 있고, Deploy 워크플로의 **Run workflow** 버튼으로 수동 실행도 됩니다.

GitHub Actions를 쓸 수 없을 때는 VM에서 직접 빌드합니다 (5~10분):

```bash
cd ~/All4Land_4
git pull
docker compose up -d --build
```

## 자주 쓰는 명령

| 하고 싶은 것 | 명령 |
|---|---|
| 로그 보기 | `docker compose logs -f backend` (AI 서버는 `ai-server`) |
| 메모리 사용량 | `docker stats --no-stream`, `free -h` |
| AI 서버 상태 | `docker compose ps ai-server` (healthy면 정상). 직접 보려면 `docker compose exec ai-server python -c "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8000/health').read().decode())"` |
| 재시작 | `docker compose restart backend` |
| DB 접속 | `docker compose exec db psql -U all4land -d all4land` |
| 전체 중지 (데이터 유지) | `docker compose down` |
| DB 초기화 (**데이터 삭제**) | `docker compose down -v` |

## 주의

- `ddl-auto: update`라서 엔티티를 바꾸고 배포하면 운영 테이블도 바뀝니다. 컬럼 삭제나 타입 변경은 자동으로 반영되지 않으니 필요하면 직접 SQL로 처리하고, ERD Cloud에도 반영합니다.
- 한국에서 미국 리전으로 접속하므로 응답이 조금 느립니다(왕복 약 150ms).
- 컨테이너 로그는 서비스마다 10MB × 3개로 제한합니다(`docker-compose.prod.yml`의 `x-logging`). 디스크 30GB를 로그가 채우지 않게 하기 위해서입니다.
- AI 서버의 대화 기억은 컨테이너 메모리에 있어 재배포·재시작하면 사라집니다. 대화 기록은 DB에 있고, 이어 묻는 질문에는 Spring이 최근 기록을 `history`로 보내 맥락을 되살립니다(5일 차).
