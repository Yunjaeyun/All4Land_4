# GeoAgent AI 서버 이미지 (7일 차). 빌드 컨텍스트는 ai-server/ 폴더다:
#   docker build -t geoagent-ai ai-server
# 운영에서는 GitHub Actions가 빌드해 GHCR에 올리고, VM은 받아서 실행만 한다 (docs/deploy.md).

# ---- build: 의존성만 가상환경에 설치 ----
# 로컬에서 테스트한 조합(Python 3.14 + pyproject.toml 고정 버전)과 같은 Python을 쓴다.
FROM python:3.14-slim AS build
ENV PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1
RUN python -m venv /opt/venv
ENV PATH="/opt/venv/bin:$PATH"
WORKDIR /build

# 의존성 레이어 캐시: pyproject.toml만 먼저 복사해 의존성 목록을 뽑아 설치한다.
# 코드(geoagent/, agents/)만 바뀌면 이 레이어는 다시 만들지 않는다. dev 의존성(pytest 등)은 넣지 않는다.
COPY pyproject.toml .
RUN python -c "import tomllib; print('\n'.join(tomllib.load(open('pyproject.toml','rb'))['project']['dependencies']))" > requirements.txt \
    && pip install -r requirements.txt

# ---- run: 가상환경 + 코드만 ----
FROM python:3.14-slim
ENV PATH="/opt/venv/bin:$PATH" \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1
# 비루트 사용자로 실행한다 (컨테이너가 뚫려도 root 권한이 아니게)
RUN groupadd --system app && useradd --system --gid app --no-create-home app
COPY --from=build /opt/venv /opt/venv
WORKDIR /app
# 패키지를 설치하지 않고 /app에서 바로 import한다. config.py는 geoagent/의 상위 폴더(/app)에서 agents/를 찾는다.
COPY geoagent geoagent
COPY agents agents
USER app

EXPOSE 8000
# 헬스체크는 compose에도 있지만, 이미지만 단독으로 돌릴 때도 상태가 보이게 둔다. slim에는 curl이 없어 Python으로 부른다.
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD ["python", "-c", "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=4).status == 200 else 1)"]
# 워커 1개: 대화 기억(InMemorySaver)이 프로세스 메모리에 있어 워커를 늘리면 대화가 워커마다 나뉜다. RAM도 아낀다.
# --proxy-headers는 쓰지 않는다 (Spring만 내부 네트워크로 부른다).
CMD ["uvicorn", "geoagent.api:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1"]
