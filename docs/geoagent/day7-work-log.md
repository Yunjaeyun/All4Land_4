# GeoAgent 7일 차 작업 내역

- 날짜: 2026-12-04
- 위치: `C:/Users/admin/Desktop/All4Land_4` (브랜치 `jaewon3640/geoagent-day1`). 배포 파일(Dockerfile·compose·CI), Spring, `ai-server/`, 화면 JS·CSS, 문서 변경
- 커밋: **하지 않음** (오너가 직접 커밋). push·PR 없음
- 테스트 (모두 오프라인, 마지막에 전체 한 번):
  - Spring `./gradlew test`: **89개 실행, 0개 실패, 3개 건너뜀**(DB가 있을 때만 도는 테스트) — 6일 차 82개 + 새 7개
  - ai-server `pytest`: **103개 모두 통과** — 6일 차 98개 + 새 5개
  - JS `node --test src/test/js/*.test.cjs`: **56개 모두 통과** — 6일 차 49개 + 새 7개
- **서버·Docker 실행 확인은 오너 결정으로 마지막 일차에 한다.** 이번에는 `docker build`/`docker compose up`, DB, `bootRun`, uvicorn, 실제 OpenAI 호출을 하지 않았다. Dockerfile·compose·CI는 작성만 하고 내용을 읽어서 검토했다(compose는 YAML 파싱만 확인). 마지막 일차 체크리스트는 맨 아래에 따로 정리했다

## 목표

1~6일 차 기록의 "남은 점" 중 서버를 띄우지 않고 할 수 있는 일을 모두 끝낸다.

1. **AI 서버 컨테이너화**: `ai-server/Dockerfile`, compose `ai-server` 서비스(외부 포트 없음, 메모리 제한, 헬스체크), e2-micro 메모리 계획.
2. **CI**: 테스트 3종이 통과해야 이미지 빌드, AI 서버 이미지도 GHCR에 올리고 VM에서 함께 pull.
3. **Spring ↔ AI 서버 내부 토큰** (`X-Internal-Token`).
4. **스트림 전체 시간 제한** (기본 120초).
5. **6일 차 이벤트 중계 테스트** (`agent_start`/`agent_end`, `tool_calls`의 `agent` 저장).
6. **숨긴 대화 정리** (숨긴 지 30일 지나면 실제 삭제).
7. **작은 개선**: "내 대화" 목록의 에이전트 표시, 답변 마크다운(목록·표) 안전 렌더링.

결과: **7개 모두 완료.** 넘긴 항목 없음.

## 구조도 — 운영 배포 구성

```
                                 GCP VM e2-micro (RAM 1GB + 스왑 2GB) · docker compose (docker-compose.yml + docker-compose.prod.yml)
                                ┌───────────────────────────────────────────────────────────────────────────────────────────────┐
브라우저 (지도 + AI 분석 패널) ──80──▶ backend  Spring Boot :8080   mem_limit 448m (힙 ≈ 336m)                                  │
  POST /api/agent/chat/stream   │   로그인(401)·CSRF(403)·분당/하루 한도(429)                                                     │
  (세션 쿠키 + CSRF)            │   대화 소유 확인·history (5일 차)                                                               │
                                │   AgentChatClient ──POST /chat/stream + X-Internal-Token──▶ ai-server  FastAPI+LangGraph :8000 │
                                │   SSE 중계(바이트 그대로) + 질문·답변 저장                    ports 없음(외부·호스트 비공개)    │
                                │   스트림 전체 시간 감시 120초 → 넘으면 error                   mem_limit 256m, uvicorn 워커 1    │
                                │                                                                토큰 검사(/health 제외)          │
                                │   /api/agent/** (공간 API, 읽기 전용, 공개) ◀──도구 GET────── SPATIAL_API_BASE_URL=http://backend:8080
                                │   AgentConversationPurger 매일 04:30 (숨긴 지 30일 → 삭제)          │                           │
                                │        │ JDBC                                                       │ HTTPS                     │
                                │        ▼                                                            ▼                           │
                                │   db  PostGIS :5432  mem_limit 256m  (127.0.0.1:DB_PORT만)     OpenAI API (밖)                  │
                                │       pgdata 볼륨: users · 숙소 · 치안구역 · agent_conversations · agent_messages               │
                                └───────────────────────────────────────────────────────────────────────────────────────────────┘
VM .env (git 제외): POSTGRES_* · GOOGLE_MAPS_API_KEY · COMPOSE_FILE · OPENAI_API_KEY · GEOAGENT_INTERNAL_TOKEN(필수)

[CI/CD]  .github/workflows/deploy.yml
push(main) / 수동 실행
   ├─ test-spring     setup-java 21 + gradle ─ ./gradlew test             ┐
   ├─ test-ai-server  setup-python 3.14 ─ pip install -e ".[dev]" ─ pytest ├─ 동시에. 셋 다 통과해야 ↓
   └─ test-js         setup-node 22 ─ node --test src/test/js/*.test.cjs  ┘
        ▼
   image   repo = ghcr.io/${github.repository 소문자}
           backend   (context .)          → repo:latest, repo:<sha>           (gha 캐시 scope=backend)
           ai-server (context ai-server)  → repo-ai-server:latest, :<sha>     (gha 캐시 scope=ai-server)
        ▼
   deploy  SSH(VM_HOST/VM_USER/VM_SSH_KEY) → git pull → export IMAGE_REPO, IMAGE_TAG=<sha>
           → docker compose pull backend ai-server → docker compose up -d → image prune
```

로컬 개발은 그대로다: `docker compose up -d`(db만, `docker-compose.yml`) + `./gradlew bootRun` + `cd ai-server && uvicorn geoagent.api:app --port 8000 --reload`. 루트 `.env`를 Spring과 AI 서버가 둘 다 읽으므로 `GEOAGENT_INTERNAL_TOKEN`을 넣으면 양쪽이 같은 값을 쓰고, 비워 두면 검사가 꺼진다(경고 로그).

## 새로 만든 / 바뀐 파일

| 구분 | 파일 | 내용 |
| --- | --- | --- |
| 새 파일 | `ai-server/Dockerfile` | python:3.14-slim 2단계, 의존성 레이어 캐시, 비루트, 헬스체크, uvicorn 워커 1 |
| 새 파일 | `ai-server/.dockerignore` | `.venv`·테스트·스크립트·`.env` 제외 |
| 새 파일 | `ai-server/tests/test_internal_token.py` | 내부 토큰 테스트 5개 |
| 새 파일 | `src/main/java/.../agent/conversation/AgentConversationPurger.java` | 숨긴 대화 정리 스케줄 작업 |
| 새 파일 | `src/main/java/.../agent/conversation/AgentConversationRetentionProperties.java` | `geoagent.conversations.purge-*` 설정 (최소 2일) |
| 새 파일 | `src/main/resources/static/js/agent-chat/markdown.js` | 허용 태그만 쓰는 마크다운 렌더러 |
| 새 파일 | `src/test/java/.../agent/conversation/AgentConversationPurgerTests.java` | 정리 작업 테스트 3개 |
| 새 파일 | `src/test/js/agent-chat-markdown.test.cjs` | 마크다운·에이전트 표시 JS 테스트 7개 |
| 새 파일 | `docs/geoagent/day7-work-log.md` | 이 기록 |
| 바뀜 | `docker-compose.prod.yml` | `ai-server` 서비스, backend 환경변수(`GEOAGENT_AI_SERVER_URL`·토큰), 메모리 제한 재배분, 로그 크기 제한, `IMAGE_REPO` |
| 바뀜 | `.github/workflows/deploy.yml` | 테스트 job 3개, 이미지 2개, 저장소 기준 이미지 이름, 배포 스크립트에서 두 이미지 pull |
| 바뀜 | `.dockerignore` (루트) | `ai-server` 제외 (backend 이미지 컨텍스트에서 뺌) |
| 바뀜 | `.env.example` | `GEOAGENT_INTERNAL_TOKEN` |
| 바뀜 | `ai-server/geoagent/config.py` | `geoagent_internal_token`(SecretStr), `internal_token` |
| 바뀜 | `ai-server/geoagent/api.py` | `InternalTokenMiddleware`(순수 ASGI), 비어 있으면 경고 |
| 바뀜 | `.../agent/chat/AgentChatProperties.java` | `streamTimeout`(120s), `internalToken`, toString에서 토큰 가림 |
| 바뀜 | `.../agent/chat/AgentChatClient.java` | `X-Internal-Token` 헤더, 비어 있으면 시작 때 경고 |
| 바뀜 | `.../agent/chat/AgentChatController.java` | 스트림 전체 시간 감시(감시 스레드가 본문을 닫음), AI 서버 401/403 → 502 |
| 바뀜 | `.../agent/conversation/AgentConversationStore.java` | `purgeDeletedBefore(cutoff)` |
| 바뀜 | `.../agent/conversation/JdbcAgentConversationStore.java`, `MemoryAgentConversationStore.java` | 위 메서드 구현 (메모리는 `deleted` → `deletedAt`) |
| 바뀜 | `src/main/resources/db/agent-conversations.sql` | 부분 인덱스 `ix_agent_conversations_deleted` |
| 바뀜 | `src/main/resources/application.yml` | `stream-timeout`, `internal-token`, `geoagent.conversations.*` |
| 바뀜 | `.../global/config/SecurityConfig.java` | 1일 차 `X-Agent-Token` TODO를 결정 주석으로 교체 (코드 동작 변화 없음) |
| 바뀜 | `src/main/resources/static/js/agent-chat/chat.js` | 답변을 `markdown.js`로, "내 대화" 에이전트 표시 |
| 바뀜 | `src/main/resources/static/css/agent-chat/panel.css` | 목록·표·코드 스타일, 에이전트 표시 |
| 바뀜 | `src/main/resources/templates/map.html` | `markdown.js` 스크립트 |
| 바뀜 | `src/test/java/.../AgentChatRelayIntegrationTests.java` | 가짜 AI 서버가 토큰 검사, 새 테스트 3개(6일 차 이벤트·토큰 거부·시간 초과) |
| 바뀜 | `src/test/java/.../agent/chat/AgentChatControllerTests.java` | 설정 검증·토큰 가림 테스트 1개 |
| 바뀜 | `src/test/java/.../agent/conversation/AgentConversationStoreContract.java` | 정리 규칙 (메모리·JDBC 공통) |
| 바뀜 | `src/test/java/.../MapPageIntegrationTests.java` | `markdown.js`가 페이지에 있고 200인지 |
| 바뀜 | `docs/deploy.md` | AI 서버 구성도, VM `.env` 값, 메모리 계획·스왑·e2-small 주의, CI 흐름, GHCR 패키지 공개 |
| 바뀜 | `docs/geoagent/agent-stream-api.md` | 401(내부 토큰), Spring 502 변환, 스트림 전체 시간 |
| 바뀜 | `docs/architecture/system-architecture.md` | GeoAgent가 들어간 구조 **추가** (기존 그림 유지) |
| 바뀜 | `ai-server/README.md` | 환경변수, Docker, 테스트 표, 구조 |

## 코드 상세 설명

### 1. AI 서버 이미지 — `ai-server/Dockerfile`, `ai-server/.dockerignore`

```dockerfile
FROM python:3.14-slim AS build
RUN python -m venv /opt/venv
COPY pyproject.toml .
RUN python -c "import tomllib; ...['project']['dependencies']..." > requirements.txt && pip install -r requirements.txt

FROM python:3.14-slim
RUN groupadd --system app && useradd --system --gid app --no-create-home app
COPY --from=build /opt/venv /opt/venv
COPY geoagent geoagent
COPY agents agents
USER app
HEALTHCHECK ... python -c "urllib.request.urlopen('http://127.0.0.1:8000/health')"
CMD ["uvicorn", "geoagent.api:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1"]
```

| 결정 | 이유 |
| --- | --- |
| `python:3.14-slim` | 로컬에서 고정 버전 조합을 테스트한 Python이 3.14.7이다. 다른 버전이면 휠·동작이 달라질 수 있다. slim은 full 이미지보다 수백 MB 작다 |
| 의존성 레이어 캐시 | `pyproject.toml`만 먼저 복사해 `[project].dependencies`를 `tomllib`으로 뽑아 설치한다. 코드만 바뀌면 이 레이어는 캐시에서 쓴다(CI의 gha 캐시와 함께). `pip install .`은 코드가 있어야 해서 캐시가 매번 깨진다 |
| 2단계 + 가상환경 복사 | 빌드 단계의 pip 캐시·requirements 파일이 실행 이미지에 남지 않는다. dev 의존성(pytest·respx)도 넣지 않는다 |
| 패키지 설치 없이 `/app`에서 import | `config.py`가 `geoagent/`의 상위 폴더에서 `agents/`를 찾으므로(`AI_SERVER_DIR`) `/app/geoagent` + `/app/agents`면 그대로 동작한다. `REPO_ROOT/.env`는 `/.env`라 없고, 설정은 환경변수로만 들어온다 |
| 비루트 `app` | 컨테이너가 뚫려도 root가 아니다. 쓰기 권한이 필요한 곳이 없다(`PYTHONDONTWRITEBYTECODE=1`) |
| 워커 1 | 대화 기억(`InMemorySaver`)이 프로세스 메모리에 있어 워커가 여럿이면 같은 대화가 다른 워커로 가면 기억을 못 한다. RAM도 아낀다 |
| 헬스체크를 Python으로 | slim에는 curl·wget이 없다. 설치하면 이미지가 커진다 |
| `.dockerignore` | `.venv`(수백 MB)·`tests/`·`scripts/`·`.env`를 컨텍스트에서 뺀다. 비밀값이 이미지에 들어가지 않는다 |

루트 `.dockerignore`에도 `ai-server`를 넣어 backend 이미지 빌드 컨텍스트에서 뺐다(Dockerfile이 `src`만 복사하므로 결과는 같고 컨텍스트 업로드만 줄어든다).

### 2. compose — `docker-compose.prod.yml`

```yaml
x-logging: &logging { driver: json-file, options: { max-size: "10m", max-file: "3" } }
services:
  db:        { mem_limit: 256m, logging: *logging }
  backend:
    image: ${IMAGE_REPO:-ghcr.io/yunjaeyun/all4land_4}:${IMAGE_TAG:-latest}
    environment:
      GEOAGENT_AI_SERVER_URL: http://ai-server:8000
      GEOAGENT_INTERNAL_TOKEN: ${GEOAGENT_INTERNAL_TOKEN:?...}
    mem_limit: 448m
  ai-server:
    image: ${IMAGE_REPO:-ghcr.io/yunjaeyun/all4land_4}-ai-server:${IMAGE_TAG:-latest}
    build: ./ai-server
    environment:
      OPENAI_API_KEY: ${OPENAI_API_KEY:-}
      SPATIAL_API_BASE_URL: http://backend:8080
      GEOAGENT_INTERNAL_TOKEN: ${GEOAGENT_INTERNAL_TOKEN:?...}
    expose: ["8000"]          # ports 없음
    mem_limit: 256m
    healthcheck: { test: [python ... /health], interval: 30s, start_period: 30s }
```

- **외부 포트를 열지 않는다**: `ports`가 없어 인터넷·VM 호스트에서 8000으로 접근할 수 없다. 같은 compose 네트워크의 backend만 서비스 이름(`ai-server`)으로 부른다. `expose`는 문서 용도.
- **`SPATIAL_API_BASE_URL=http://backend:8080`**: 도구가 부르는 Spring 공간 API. 호스트의 80이 아니라 컨테이너 내부 포트 8080.
- **`GEOAGENT_INTERNAL_TOKEN`은 `:?`(필수)**: 값이 없으면 `docker compose`가 바로 실패한다. 운영에서 토큰 검사가 꺼진 채로 뜨는 실수를 막는다. 배포 스크립트의 `pull` 단계에서 실패하므로 기존 컨테이너는 그대로 남는다.
- **`OPENAI_API_KEY`는 선택**(`:-`): 없으면 채팅만 503이고 지도 등 나머지는 동작한다. 키 하나 때문에 사이트 전체 배포가 막히지 않게 했다. 빈 문자열은 AI 서버 설정의 `env_ignore_empty`로 "없음"이 된다(`OPENAI_MODEL`, `DEFAULT_AGENT`도 같은 방식으로 기본값).
- **depends_on을 두지 않았다**: backend는 시작할 때 AI 서버가 필요 없고(질문이 올 때만 부름), AI 서버도 도구를 부를 때만 backend가 필요하다. 서로 기다리게 하면 순환처럼 보이고 재시작만 늦어진다.
- **메모리 재배분**: backend 512m → 448m, db 제한 없음 → 256m, ai-server 256m (합 960m, 근거는 `docs/deploy.md` "메모리 계획"). RAM보다 합이 크므로 스왑 2GB가 전제다.
- **로그 크기 제한**: 기본 json-file 로그는 끝없이 커진다. 서비스마다 10MB × 3개.
- **`IMAGE_REPO`**: CI가 저장소 이름으로 넣는다(fork 대응). VM에서 손으로 실행할 때는 기본값(이 저장소).
- `docker-compose.yml`(로컬, db만)은 바꾸지 않았다. 로컬은 지금처럼 bootRun + uvicorn을 따로 띄우는 것이 편하고(코드 수정 즉시 반영), 운영 전용 서비스는 prod 파일에만 두는 기존 규칙(backend도 prod에만 있음)을 따랐다.

### 3. CI — `.github/workflows/deploy.yml`

- **테스트 job 3개를 동시에**, `image`는 `needs: [test-spring, test-ai-server, test-js]`. 하나라도 실패하면 이미지도 배포도 없다.
  - `test-spring`: `setup-java`(temurin 21) + `gradle/actions/setup-gradle`(캐시) + `./gradlew test`. DB 전용 테스트는 환경변수가 없으면 건너뛴다.
  - `test-ai-server`: `setup-python` 3.14(이미지와 같은 버전, pip 캐시 키 = `ai-server/pyproject.toml`) + `pip install -e ".[dev]"` + `python -m pytest`. 가짜 LLM이라 `OPENAI_API_KEY`를 넣지 않는다.
  - `test-js`: `setup-node` 22 + `node --test src/test/js/*.test.cjs` (쉘이 glob을 펼침).
- **이미지 이름**: `echo "repo=ghcr.io/${GITHUB_REPOSITORY,,}"` — `github.repository`(`Yunjaeyun/All4Land_4`)를 bash `,,`로 소문자로 바꾼다(GHCR은 대문자 불가). 하드코딩을 없애 fork에서도 그 fork의 GHCR로 올라간다. job output `repo`로 deploy에 넘긴다.
- **이미지 2개**: backend(`repo`), ai-server(`repo-ai-server`, context `ai-server`). 각각 `latest`와 커밋 SHA 태그. gha 캐시는 `scope`를 나눠 서로 덮어쓰지 않게 했다.
- **배포 스크립트**: `export IMAGE_REPO=…; export IMAGE_TAG=<sha>; docker compose pull backend ai-server; docker compose up -d`. 롤백도 `IMAGE_TAG` 하나로 두 이미지가 같은 커밋으로 돌아간다.
- **비밀값 위치**: `OPENAI_API_KEY`·`GEOAGENT_INTERNAL_TOKEN`은 GitHub Secrets가 아니라 **VM `.env`**. CI는 키 없이 이미지만 만들고, 키는 VM에서 컨테이너를 띄울 때만 들어간다. GitHub Secrets는 기존 3개(`VM_HOST`, `VM_USER`, `VM_SSH_KEY`) 그대로.
- 첫 배포 뒤 GHCR의 `all4land_4-ai-server` 패키지도 Public으로 바꿔야 VM이 pull할 수 있다(`docs/deploy.md` 4번).
- 검토 방법: YAML 문법·job 의존 관계·변수 이름을 읽어서 확인했다. 실제 Actions 실행은 main에 머지돼야 일어나므로 마지막 일차 체크리스트에 넣었다.

### 4. 내부 토큰 — AI 서버 `geoagent/config.py`, `geoagent/api.py`

```python
class Settings(BaseSettings):
    geoagent_internal_token: SecretStr | None = None      # 환경변수 GEOAGENT_INTERNAL_TOKEN
    @property
    def internal_token(self) -> str | None: ...            # 공백만 있으면 None

INTERNAL_TOKEN_HEADER = "X-Internal-Token"
PUBLIC_PATHS = frozenset({"/health"})

class InternalTokenMiddleware:                              # 순수 ASGI
    async def __call__(self, scope, receive, send):
        if scope["type"] == "http" and scope["path"] not in PUBLIC_PATHS:
            if not secrets.compare_digest(given, self.expected):
                await JSONResponse(401, {"detail": "내부 토큰이 없거나 올바르지 않습니다."})(scope, receive, send); return
        await self.app(scope, receive, send)
```

- `create_app`이 `install_internal_token_check(app, s.internal_token)`을 부른다. 토큰이 없으면 미들웨어를 붙이지 않고 `logger.warning("GEOAGENT_INTERNAL_TOKEN이 비어 있어 …")`.
- **`/health` 제외**: compose 헬스체크가 토큰 없이 부른다. `/health`는 키·토큰 값을 내보내지 않는다(기존 규칙).
- **순수 ASGI로 쓴 이유**: `@app.middleware("http")`(BaseHTTPMiddleware)는 응답을 한 겹 더 감싸서 SSE 스트림의 연결 끊김 전달·취소가 덜 직접적이다. 통과한 요청은 손대지 않고 그대로 넘긴다. 테스트로 SSE 본문이 그대로인지 확인했다.
- `secrets.compare_digest`: 비교 시간이 값에 따라 달라지지 않게. 헤더 이름은 대소문자 무시.
- `SecretStr`이라 `repr(settings)`에 값이 찍히지 않는다(테스트).

### 5. 내부 토큰 — Spring `AgentChatProperties`, `AgentChatClient`, `AgentChatController`

- 설정 `geoagent.chat.internal-token: ${GEOAGENT_INTERNAL_TOKEN:}`. 앞뒤 공백은 지우고, 비어 있으면 헤더를 보내지 않는다. `AgentChatClient` 생성 때 비어 있으면 경고 로그.
- 레코드의 기본 `toString`은 모든 필드를 찍으므로 직접 구현해 `internalToken=****`로 가렸다(설정 바인딩 오류·디버그 로그에 새지 않게).
- **AI 서버가 401/403을 돌려주면 브라우저에 502** "AI 분석 서버 설정 오류입니다. 관리자에게 알려 주세요." + `log.error`(양쪽 토큰이 같은지 확인하라는 문구). 401을 그대로 넘기면 화면(`stream.js`의 `httpErrorMessage`)이 "로그인이 필요해요"로 보여 사용자가 오해한다. 스트림 전 실패라 기록·하루 한도에 남지 않는다(기존 규칙).

**1일 차 `/api/agent/**`의 `X-Agent-Token` TODO 판단 — 걸지 않기로 했다.**

1. `/api/agent/**`는 지도 화면이 이미 공개하는 지표(`/data/london-lsoa-themes.json`)와 같은 데이터의 **읽기 전용** 조회다. 막아서 지킬 비밀이 적다.
2. AI 서버 도구가 함께 부르는 `/api/accommodations/search`는 원래 공개 API라, `/api/agent/**`만 막아도 "AI 서버 전용"이 되지 않는다.
3. 비용이 드는 쪽은 반대 방향(Spring → AI 서버 → OpenAI)이고, 거기에 토큰을 걸었다. AI 서버는 외부 포트도 없다.
4. 걸면 AI 서버 → Spring 호출에도 토큰을 붙이고 map-only·테스트 경로까지 바꿔야 해서, 얻는 것에 비해 바뀌는 곳이 많다.

`SecurityConfig`의 TODO 주석을 위 결정과 이 문서를 가리키는 주석으로 바꿨다(동작 변화 없음). 나중에 공간 API에 비공개 데이터가 들어가면 같은 헤더 이름(`X-Internal-Token`)과 같은 환경변수로 필터를 붙이면 된다.

### 6. 스트림 전체 시간 제한 — `AgentChatController`

```java
private static final ScheduledExecutorService WATCHDOG = newSingleThreadScheduledExecutor(데몬 "geoagent-stream-watchdog");

private void relayStream(...) {
    ...헤더 쓰기·flush...
    AtomicBoolean timedOut = new AtomicBoolean();
    ScheduledFuture<?> deadline = WATCHDOG.schedule(() -> { timedOut.set(true); closeQuietly(body); },
            properties.streamTimeout().toMillis(), MILLISECONDS);
    try { copy(body, out, tap, turn, timedOut); } finally { deadline.cancel(false); }
}
// copy: read()가 예외/-1이고 timedOut이면 → turn.fail(STREAM_TIMEOUT) + "event: error" 쓰기
```

- 설정 `geoagent.chat.stream-timeout`(기본 **120s**, 환경변수 `GEOAGENT_CHAT_STREAM_TIMEOUT`). 0 이하면 시작 실패.
- **왜 감시 스레드가 본문을 닫는가**: 중계는 요청 스레드에서 `InputStream.read()`로 막혀 기다린다. 막힌 read는 루프 안에서 시간을 확인할 수 없으므로, 다른 스레드가 JDK HttpClient 응답 본문을 닫아 read를 깨운다(예외 또는 -1). 요청 스레드에 `interrupt`를 거는 방법은 Tomcat 스레드의 인터럽트 상태가 다음 요청에 남을 수 있어 쓰지 않았다. 통합 테스트(멈춘 가짜 AI 서버)로 JDK 21에서 약 2초에 풀리는 것을 확인했다.
- 감시 스레드는 하나를 모든 요청이 같이 쓴다. 할 일이 "시간이 되면 닫기"뿐이라 충분하고, 정상 종료 때는 `cancel`로 예약을 지운다.
- 넘으면: `turn.fail("답변이 너무 오래 걸려 중단했습니다. 질문을 나누어 다시 시도해 주세요.")` → 질문 + 실패 답변(`status=error`)으로 저장, 브라우저에는 `\n\nevent: error\ndata: {"message": …}` (앞의 빈 줄은 반쯤 받은 이벤트를 끝내기 위해). 그 사이 `done`이 이미 왔으면(`turn.finished()`) 아무것도 하지 않는다.
- 시간은 **스트림 본문이 시작된 뒤부터** 센다. 헤더까지는 기존 `response-timeout`(30초)이 맡는다.
- **120초로 정한 이유**: AI 서버 쪽 LLM 호출 제한이 60초이고, 오케스트레이터는 위임 결정 → 전문 에이전트(병렬) → 통합으로 LLM을 여러 번 부른다(6일 차: 6~8번). 보통은 수십 초 안이지만 여유를 둔다. 실제 응답 시간은 마지막 일차에 확인해 조정한다.
- AI 서버는 Spring이 연결을 닫으면 클라이언트 끊김으로 보고 스트림을 멈춘다(3·5일 차 동작). AI 서버 기억에 답의 일부가 남을 수 있는 점은 5일 차 "브라우저가 떠난 질문"과 같다.

### 7. 숨긴 대화 정리 — `AgentConversationPurger`, `AgentConversationRetentionProperties`, 저장소

```java
@Configuration @EnableScheduling @EnableConfigurationProperties(AgentConversationRetentionProperties.class)
@ConditionalOnProperty(name = "geoagent.conversations.purge-enabled", havingValue = "true", matchIfMissing = true)
public class AgentConversationPurger {
    @Scheduled(cron = "${geoagent.conversations.purge-cron:0 30 4 * * *}", zone = "${geoagent.conversations.purge-zone:Asia/Seoul}")
    public void purgeScheduled() { try { purge(); } catch (RuntimeException e) { log.warn(...); } }
    public int purge() { return store.purgeDeletedBefore(clock.instant().minus(properties.purgeAfter())); }
}
```

```sql
-- JdbcAgentConversationStore.purgeDeletedBefore
DELETE FROM agent_conversations WHERE deleted_at IS NOT NULL AND deleted_at < ?   -- agent_messages는 ON DELETE CASCADE
-- agent-conversations.sql
CREATE INDEX IF NOT EXISTS ix_agent_conversations_deleted ON agent_conversations (deleted_at) WHERE deleted_at IS NOT NULL;
```

| 설정 | 기본값 | 설명 |
| --- | --- | --- |
| `geoagent.conversations.purge-enabled` | `true` | 끄면 5일 차처럼 숨긴 대화가 계속 남는다 |
| `geoagent.conversations.purge-after` | `30d` | 숨긴 뒤 이만큼 지나면 삭제. **2d 미만은 시작 실패** |
| `geoagent.conversations.purge-cron` | `0 30 4 * * *` | 매일 04:30 (사용이 적은 시간) |
| `geoagent.conversations.purge-zone` | `Asia/Seoul` | cron 시간대 |

**하루 한도가 깨지지 않는 이유 (30일이면 안전한가 → 안전하다)**

- 하루 한도는 `countQuestionsSince(오늘 0시, Asia/Seoul)` — 오늘 질문만 센다.
- 숨긴 대화는 이어 쓸 수 없다(`find`가 `deleted_at IS NULL`만 찾음 → 새 대화가 됨). 그래서 숨긴 대화의 질문 행은 모두 숨긴 시각 이전이거나, 숨기는 순간 진행 중이던 질문이 스트림 제한 시간(120초) 안에 저장된 것뿐이다.
- 30일 전에 숨긴 대화의 질문은 오늘 0시보다 한참 앞이므로 지워도 오늘 질문 수가 줄지 않는다. "지우고 다시 물어 한도 피하기"는 여전히 불가능하다(지운 직후에는 숨김일 뿐).
- 보장의 경계는 "보관 기간 > 하루 + 시간대 차이 + 스트림 제한 시간"이다. 설정 실수를 막으려고 **최소 2일**로 검증한다.
- 메모리 저장소(map-only)는 질문 시각을 따로 들고 있어(5일 차) 정리와 무관하게 같은 값이다. 숨김 표시를 `boolean deleted` → `Instant deletedAt`으로 바꿔 같은 규칙으로 지운다.
- 실패(DB 장애)는 로그만 남기고 다음 날 다시 돈다(지울 대상이 남아 있으므로). 서버가 여러 대면 각자 돌지만 같은 DELETE라 결과가 같다.

### 8. 6일 차 이벤트 중계 테스트 — `AgentChatRelayIntegrationTests`

- 가짜 AI 서버에 `multi-agent` 스트림을 추가했다: `session(agent=orchestrator)` → `agent_start`×2 → 섞인 `tool_start`/`tool_end`(각자 `agent`) → `agent_end`×2 → `token` → `done`(`tool_calls`에 `agent`).
- 확인: ① 브라우저가 받은 본문이 **한 글자도 다르지 않음**, ② 대화의 `agent`가 `orchestrator`, ③ 저장된 `tool_calls`가 `{"name","args","agent"}` 그대로 호출 순서대로, ④ 답·강조 저장. Spring 코드는 이 항목 때문에 바꾸지 않았다(6일 차 판단이 맞았음을 테스트로 확인).
- 가짜 AI 서버가 이제 실제처럼 **`X-Internal-Token`을 먼저 검사**한다. 그래서 기존 테스트 전부가 "Spring이 토큰을 보낸다"를 함께 확인한다.

### 9. 화면 — `markdown.js`, `chat.js`, `panel.css`, `map.html`

**답변 마크다운**:

```
parse(text) → [{type:'paragraph'|'heading', inline}, {type:'list', ordered, start, items}, {type:'table', header, rows}]
render(element, text, doc) → createElement(허용 태그만) + 텍스트 노드
```

- **안전 규칙**: `innerHTML`을 쓰지 않는다. 글자를 먼저 구조(AST)로 나누고 허용 태그(`p, h4, ul, ol, li, strong, code, table, thead, tbody, tr, th, td, div`)만 `createElement`로 만든다. 허용 목록 밖 태그를 만들려 하면 예외(`make`). 모든 글자는 텍스트 노드라 `<script>`, `<img onerror>`, `[링크](javascript:…)`가 글자 그대로 보인다(테스트).
- 지원 문법은 모델 답변에 자주 나오는 것만: `#`~`######` 제목(좁은 패널이라 모두 `h4`), `-`/`*`/`•` 목록, `1.`/`1)` 번호 목록(첫 번호 유지), `|`표(구분 줄 `|---|`이 있어야 표, 짧은 행은 빈 칸으로 채움, 열 12개까지), `**굵게**`, `` `코드` ``. 링크·이미지·중첩 목록은 지원하지 않는다(외부 링크로 이끄는 답을 막는 효과도 있다).
- 넓은 표는 `div.agent-answer-table`(가로 스크롤)로 감싼다. 패널의 `white-space: pre-wrap`은 문단·목록 항목 안 줄바꿈에만 적용되도록 CSS를 나눴다.
- `chat.js`의 `renderAnswer`는 `window.AgentChatMarkdown`이 있으면 그것으로, 없으면(스크립트를 못 불러온 경우) 5일 차처럼 `**굵게**`만. 스트리밍 중 `token`은 지금처럼 글자 그대로 보여 주고, `done`과 복원한 대화에서 마크다운으로 그린다(반쯤 온 표가 깜빡이지 않게).
- `map.html`에 `<script src="/js/agent-chat/markdown.js">`를 `chat.js` 앞에 넣었다.

**"내 대화" 에이전트 표시**: `conversationAgentLabel(agent)` — 기본 에이전트 `orchestrator`는 표시하지 않고(대부분의 대화라 목록이 길어지기만 함), 그 밖의 에이전트(6일 차 전의 `geo-agent` 대화 등)만 제목 옆에 작은 표시("GeoAgent")를 붙인다. 이름은 6일 차 `AGENT_NAMES` 표를 쓴다. 마우스를 올리면 `title`에 "제목 · 에이전트 이름".

## 테스트

### Spring (`./gradlew test`: 89개 실행, 실패 0, 건너뜀 3)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `AgentChatRelayIntegrationTests` (바뀜) | 14 (+3) | **6일 차 이벤트**: 오케스트레이터 스트림 본문 그대로, 대화 `agent`=orchestrator, `tool_calls`의 `agent`까지 저장 / **토큰 거부**: AI 서버 401 → 브라우저 502 "설정 오류"(토큰 값 미노출), 기록 없음 / **시간 초과**: session만 보내고 멈춘 AI 서버 → 약 2초(테스트 설정)에 `error` 이벤트로 끝, `done` 없음, 질문 + 실패 답변 저장. 그리고 가짜 AI 서버가 토큰을 검사하므로 기존 11개도 토큰 전송을 함께 확인 |
| `AgentChatControllerTests` (바뀜) | 4 (+1) | `stream-timeout` 0·음수 거부, 기본 120초, 토큰 공백 정리·공백만이면 없음, `toString`에 토큰 미노출 |
| `AgentConversationPurgerTests` (새) | 3 | 31일 전에 숨긴 대화만 삭제, 오늘 숨긴 대화·숨기지 않은 대화는 유지, **오늘 질문 수 그대로**, 다시 돌리면 0 / 보관 기간 2일 미만·null 거부 / 저장소 예외를 스케줄 작업이 삼킴 |
| `AgentConversationStoreContract` (바뀜, 테스트 수 변화 없음) | — | 정리 규칙: 기준 시각과 같으면 안 지움, 지난 것만 1개, 메시지도 함께, 숨기지 않은 대화·다른 사용자 대화 유지. 메모리 저장소 테스트로 돌고, `AgentConversationPostgresTests`(DB 있을 때만)로 실제 SQL도 같은 규칙을 지난다 |
| `MapPageIntegrationTests` (바뀜) | 기존 | `markdown.js`가 지도 페이지에 있고 200 |
| 기존 | 나머지 | 변경 없음, 모두 통과 |

### ai-server (`pytest`: 103개 모두 통과)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `tests/test_internal_token.py` (새) | 5 | 토큰 없음·틀림·접두만 같음 → `/agents`·`/chat`·`/chat/stream` 모두 401(토큰 미노출) / 맞으면 통과, SSE 본문 형식 그대로, 헤더 이름 대소문자 무시 / `/health`는 토큰 없이 열림 / 토큰이 None·""·공백이면 검사 끔 + 경고 로그 / 환경변수에서 읽고 앞뒤 공백 정리, `repr`에 값 없음 |
| 기존 | 98 | 변경 없음, 모두 통과 (토큰이 없을 때 동작이 같음을 기존 테스트가 확인) |

### JS (`node --test src/test/js/*.test.cjs`: 56개 모두 통과)

| 파일 | 수 | 검증 내용 |
| --- | --- | --- |
| `agent-chat-markdown.test.cjs` (새) | 7 | 문단·제목·굵게·코드 / 목록(첫 번호 유지, 이어지는 줄, `**굵게**` 줄은 목록 아님) / 표(구분 줄 필수, 짧은 행 채움, 스크롤 래퍼) / **HTML·이미지·링크는 글자 그대로, 허용 태그만 생성, innerHTML을 쓰면 실패하는 가짜 DOM** / 순수 데이터 `parse`, 빈 입력·Windows 줄바꿈 / 목록 에이전트 표시(오케스트레이터는 숨김) / `chat.js` + `markdown.js`를 vm으로 띄워 `done` 답변이 목록으로 그려짐 |
| 기존 | 49 | 변경 없음, 모두 통과 (markdown.js 없이 띄우는 기존 vm 테스트는 굵게만 쓰는 대체 경로를 지난다) |

## 남은 점 / 다음 일차에 알아야 할 것

- **서버·Docker 실행 확인은 오너 결정으로 마지막 일차에 한다.** 아래 체크리스트 참고.
- **compose `mem_limit` 값은 추정이다.** 특히 ai-server 256m는 import 크기로 잡은 값이다. 실제로 OOM 재시작이 나면 ai-server를 320m로 올리고 backend를 줄이거나 e2-small로 잠시 올린다(`docs/deploy.md`).
- **CI는 main에 머지돼야 처음 돈다.** Python 3.14가 `setup-python`에 있고 고정 버전 휠이 Linux에서 모두 설치되는지는 첫 실행에서 확인된다. 실패하면 `python-version`과 Dockerfile을 3.13으로 함께 내리는 것이 가장 빠르다.
- **GHCR `all4land_4-ai-server` 패키지 공개**를 첫 배포 뒤 한 번 해야 한다. VM `.env`에 `OPENAI_API_KEY`·`GEOAGENT_INTERNAL_TOKEN`이 없으면 배포가 멈춘다(토큰).
- **스트림 제한 120초**는 감으로 정했다. 오케스트레이터 실제 응답 시간을 보고 `GEOAGENT_CHAT_STREAM_TIMEOUT`으로 조정.
- **공간 API(`/api/agent/**`)는 계속 공개**(위 5장 판단). 비공개 데이터가 생기면 같은 토큰으로 필터를 붙인다.
- **마크다운**: 링크·중첩 목록은 일부러 지원하지 않는다. 스트리밍 중에는 글자 그대로였다가 `done`에서 모양이 바뀐다(표가 반쯤 그려지며 깜빡이는 것보다 낫다고 봤다).
- 이전 일차에서 이어지는 것: 분당 제한은 메모리(서버 여러 대면 따로), 전문 에이전트는 대화 기억 없음, 비용(질문당 LLM 6~8번), OpenAI 키 교체 권장(2일 차).

### 마지막 일차 서버 확인 체크리스트

**A. 로컬 (성능 좋은 PC)**

1. [ ] `docker compose up -d` (db) → `./gradlew bootRun` → `cd ai-server && uvicorn geoagent.api:app --port 8000` (루트 `.env`에 `OPENAI_API_KEY`, 시험용 `GEOAGENT_INTERNAL_TOKEN`).
2. [ ] 시작 로그: 토큰을 비웠을 때 Spring·AI 서버 모두 경고가 한 번씩 나오는지, 채웠을 때 경고가 없는지.
3. [ ] 시작 시 `agent_conversations`/`agent_messages`와 새 인덱스 `ix_agent_conversations_deleted`가 생기는지 (`\di agent_*`). `AGENT_DB_TEST_URL=… ./gradlew test --tests "*AgentConversationPostgresTests"`로 실제 SQL(정리 포함) 확인.
4. [ ] `curl localhost:8000/health` 200 (토큰 없이), `curl localhost:8000/agents` 401, `-H "X-Internal-Token: …"`면 200.
5. [ ] `python scripts/smoke_chat.py --stream "Camden에서 치안 괜찮은 동네의 숙소 찾아줘"` (이 스크립트는 FastAPI를 거치지 않고 그래프를 직접 돌리므로 내부 토큰과 무관하다). 6일 차 체크 항목(병렬 위임, task 맥락, 응답 시간)도 함께.
6. [ ] 화면: 로그인 → AI 분석 → 질문. 단계 표시, 토큰, 지도 강조, **답변의 목록·표 렌더링**, 모바일 시트에서 표 가로 스크롤.
7. [ ] "내 대화": 오케스트레이터 대화는 표시 없음, 예전 `geo-agent` 대화에 "GeoAgent" 표시.
8. [ ] 토큰 불일치(Spring과 AI 서버 값 다르게) → 화면에 "AI 분석 서버 설정 오류", Spring 로그에 error.
9. [ ] 시간 초과: `GEOAGENT_CHAT_STREAM_TIMEOUT=5s`로 띄우고 오케스트레이터 질문 → 5초에 error 표시, 기록에 실패 답변. 실제 평균 응답 시간을 재서 기본값 120초가 적당한지 판단.
10. [ ] 정리 작업: `purge-cron`을 1분 뒤로, `purge-after: 2d`로 두고 DB에서 숨긴 대화의 `deleted_at`을 3일 전으로 바꾼 뒤 로그 "대화 N개를 지웠습니다"와 행 삭제(메시지 포함) 확인. 오늘 하루 한도 숫자가 그대로인지.

**B. Docker 이미지 (로컬)**

11. [ ] `docker build -t geoagent-ai ai-server` 성공, 이미지 크기 확인(목표 수백 MB). 코드만 바꿔 다시 빌드하면 의존성 레이어가 캐시되는지.
12. [ ] `docker run --rm geoagent-ai id` → 비루트(`app`). 컨테이너 헬스 상태가 healthy가 되는지.
13. [ ] `docker compose -f docker-compose.yml -f docker-compose.prod.yml config`로 합쳐진 설정 확인(토큰 없으면 오류 메시지가 나오는지 포함).

**C. 운영 VM**

14. [ ] 스왑 2GB·`swappiness=10` (`free -h`).
15. [ ] VM `.env`에 `OPENAI_API_KEY`, `GEOAGENT_INTERNAL_TOKEN`(`openssl rand -hex 32`).
16. [ ] main 머지 → Actions: 테스트 3개 통과 → 이미지 2개 → 배포. 처음이면 `all4land_4-ai-server` 패키지 Public 후 Re-run.
17. [ ] `docker compose ps`: db healthy, backend running, ai-server healthy. `docker stats --no-stream`으로 실제 메모리, OOM 재시작 여부(`docker inspect -f '{{.RestartCount}}'`).
18. [ ] 외부에서 `http://<외부 IP>:8000` 접속 불가(포트 미공개) 확인.
19. [ ] 운영 화면에서 질문 → 답·저장·복원. 응답이 너무 느리면(스왑) e2-small 임시 상향 — **IP가 바뀌므로 `VM_HOST` 시크릿과 Maps 키 제한 갱신**.
20. [ ] 롤백 연습: `IMAGE_TAG=<이전 sha> docker compose up -d`로 두 이미지가 함께 돌아가는지.
