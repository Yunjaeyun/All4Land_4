"""LLM 호출을 일시적 오류에 한해 한 번 다시 시도한다 (QA 2차 결함 N-1).

배경: 운영에서 한동안 쉬다가 받은 첫 질문이 `OpenAIAPIError`(= OpenAI HTTP 5xx)로 끝났다. `runtime.py`의
ChatOpenAI에는 이미 `max_retries=2`가 있지만, 그 재시도는 OpenAI SDK가 **요청을 보내는 단계**에서만 하고
간격이 0.5초·1초로 짧다. 그래서 (1) 몇 초 이어지는 장애와 (2) HTTP 200으로 스트림이 열린 뒤 중간에 끊기는
오류는 그대로 올라온다. 여기서는 그 위에서 **잠깐 쉬고 한 번만** 다시 부른다.

    ainvoke ──성공──▶ 응답
       │실패
       ▼
    일시적 오류인가? ──아니오(인증·잘못된 요청·코드 버그 등)──▶ 그대로 던짐
       │예
       ▼
    이미 답 글자를 내보냈는가? ──예──▶ 그대로 던짐 (다시 부르면 같은 답이 두 번 보인다)
       │아니오
       ▼
    첫 시도가 30초를 넘겼는가? ──예──▶ 그대로 던짐 (사용자가 이미 오래 기다렸다)
       │아니오
       ▼
    2초 쉼 → ainvoke 한 번 더 ──성공──▶ 응답 / 실패 ──▶ 그대로 던짐

- 일시적 오류: langchain-core `ModelError` 중 `is_retryable`인 것(rate limit, 서버 5xx, 연결 오류, 타임아웃)과
  파이썬·httpx의 연결·타임아웃 예외. `insufficient_quota`(한도 소진)는 rate limit으로 오지만 다시 해도 같으므로 뺀다.
- 사용량: 실패한 시도는 `on_llm_end`가 아니라 `on_llm_error`로 끝나므로 `UsageCollector`에 더해지지 않는다.
  성공한 시도 하나만 `llm_calls`·토큰에 잡힌다(두 번 세지 않는다).
"""

from __future__ import annotations

import asyncio
import logging
import time
from typing import Any

import httpx
from langchain_core.callbacks import BaseCallbackHandler
from langchain_core.exceptions import ModelError
from langchain_core.runnables import RunnableConfig
from langchain_core.runnables.config import merge_configs

logger = logging.getLogger(__name__)

RETRY_DELAY_SECONDS = 2.0  # 다시 부르기 전에 쉬는 시간
MAX_FIRST_ATTEMPT_SECONDS = 30.0  # 첫 시도가 이보다 오래 걸려 실패했으면 다시 부르지 않는다(Spring 스트림 한도 300초)
PERMANENT_CODES = frozenset({"insufficient_quota"})


def is_transient(exc: BaseException) -> bool:
    """잠깐 뒤 같은 요청을 다시 보내면 성공할 수 있는 오류인가."""
    if isinstance(exc, ModelError):
        if getattr(exc, "code", None) in PERMANENT_CODES:
            return False
        return bool(exc.is_retryable)
    return isinstance(exc, (TimeoutError, ConnectionError, httpx.TransportError))


class _AnswerTextWatch(BaseCallbackHandler):
    """이번 시도에서 LLM이 답 글자를 하나라도 냈는지 본다(도구 호출 조각은 글자가 비어 있다)."""

    run_inline = True  # 예외가 올라오기 전에 값이 반영되도록 같은 루프에서 바로 실행

    def __init__(self) -> None:
        super().__init__()
        self.seen = False

    def on_llm_new_token(self, token: str, **kwargs: Any) -> None:
        if token:
            self.seen = True


async def ainvoke_with_retry(runnable: Any, messages: list[Any], config: RunnableConfig | None, agent: str) -> Any:
    """`runnable.ainvoke(messages)`. 일시적 오류면 `RETRY_DELAY_SECONDS` 뒤 한 번만 다시 부른다.

    config: 그래프 노드가 받은 실행 config(스트림·사용량 콜백이 들어 있다). 여기에 글자 감시 콜백만 더한다.
    """
    watch = _AnswerTextWatch()
    started = time.perf_counter()
    try:
        return await runnable.ainvoke(messages, merge_configs(config, {"callbacks": [watch]}))
    except Exception as exc:  # noqa: BLE001 - 일시적 오류만 고르고 나머지는 그대로 던진다
        elapsed = time.perf_counter() - started
        if not is_transient(exc) or watch.seen or elapsed > MAX_FIRST_ATTEMPT_SECONDS:
            raise
        logger.warning(
            "llm retry agent=%s error=%s after %.1fs: %s — %.1fs 뒤 한 번 다시 시도합니다",
            agent, type(exc).__name__, elapsed, str(exc)[:200], RETRY_DELAY_SECONDS,
        )
    await asyncio.sleep(RETRY_DELAY_SECONDS)
    return await runnable.ainvoke(messages, config)
