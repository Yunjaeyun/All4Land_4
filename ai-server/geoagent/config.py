"""환경변수 설정.

읽는 순서: 실제 환경변수 > 저장소 루트 `.env` > `ai-server/.env` > 기본값.
API 키는 `SecretStr`로 감싸서 로그·repr에 값이 찍히지 않게 한다.
"""

from functools import lru_cache
from pathlib import Path

from pydantic import SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict

AI_SERVER_DIR = Path(__file__).resolve().parent.parent
REPO_ROOT = AI_SERVER_DIR.parent
DEFAULT_AGENTS_DIR = AI_SERVER_DIR / "agents"
# 6일 차: 기본 에이전트를 오케스트레이터로 바꿨다. 단일 에이전트로 돌아가려면 DEFAULT_AGENT=geo-agent.
DEFAULT_AGENT = "orchestrator"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        # 뒤에 있는 파일이 앞의 값을 덮어쓴다.
        env_file=(REPO_ROOT / ".env", AI_SERVER_DIR / ".env"),
        env_file_encoding="utf-8",
        extra="ignore",  # 루트 .env의 POSTGRES_* 등 다른 키는 무시
        env_ignore_empty=True,  # .env.example을 복사해 둔 빈 값(OPENAI_MODEL=)은 기본값을 쓴다
    )

    openai_api_key: SecretStr | None = None
    # 저렴한 범용 모델. 바꾸려면 OPENAI_MODEL 환경변수를 지정한다.
    # 2026-12-14: gpt-5-mini가 폐기(404)되어 gpt-5.4-mini로 바꿨다. 호출은 Responses API(runtime.chat_model_options).
    openai_model: str = "gpt-5.4-mini"
    # 9일 차: 에이전트 정의(agent.yaml)에 reasoning_effort가 없을 때 쓰는 값. 비우면 모델 기본값.
    # Responses API에는 reasoning={"effort": 값}으로 보낸다.
    openai_reasoning_effort: str | None = None
    spatial_api_base_url: str = "http://localhost:8080"
    spatial_api_timeout_seconds: float = 10.0
    # 에이전트 정의 폴더들(agents/<name>/agent.yaml + SOUL.md)이 있는 곳과 /chat의 기본 에이전트
    agents_dir: Path = DEFAULT_AGENTS_DIR
    default_agent: str = DEFAULT_AGENT
    # 7일 차: Spring ↔ AI 서버 내부 토큰. Spring이 X-Internal-Token 헤더로 보내고 AI 서버가 검사한다(/health 제외).
    # 비어 있으면 검사하지 않는다(로컬 개발 편의). 시작할 때 경고 로그를 남긴다. 운영에서는 반드시 채운다.
    geoagent_internal_token: SecretStr | None = None
    # 9일 차: 한 분야만 묻는 질문은 오케스트레이터 LLM을 건너뛰고 전문 에이전트가 바로 답한다(agents/orchestrator/agent.yaml의
    # fast_routes). 끄려면 GEOAGENT_FAST_PATH=false — 모든 질문이 6일 차처럼 위임 결정 → 전문 에이전트 → 통합을 거친다.
    geoagent_fast_path: bool = True

    @property
    def internal_token(self) -> str | None:
        """공백만 있는 값도 '없음'으로 본다."""
        if self.geoagent_internal_token is None:
            return None
        value = self.geoagent_internal_token.get_secret_value().strip()
        return value or None

    @property
    def has_openai_key(self) -> bool:
        return bool(self.openai_api_key and self.openai_api_key.get_secret_value().strip())


@lru_cache
def get_settings() -> Settings:
    return Settings()
