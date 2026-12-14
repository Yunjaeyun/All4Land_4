"""실제 OpenAI + 실제 Spring으로 질문 하나를 보내 보는 확인용 스크립트.

    python scripts/smoke_chat.py "안전하고 공원 많은 동네 3곳 추천해줘"
    python scripts/smoke_chat.py --stream "캠든에서 조용한 동네"     # SSE와 같은 이벤트를 차례로 출력
    python scripts/smoke_chat.py --agent geo-agent "..."

- OPENAI_API_KEY가 없으면 아무것도 호출하지 않고 건너뛴다(종료 코드 0).
- Spring(`SPATIAL_API_BASE_URL`)이 응답하지 않으면 건너뛴다(종료 코드 0).
- 키 값은 출력하지 않는다.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys

import httpx

from geoagent.config import get_settings
from geoagent.graph import new_turn_input
from geoagent.runtime import build_default_runtime, run_config
from geoagent.streaming import chat_events

DEFAULT_QUESTION = "치안이 좋은 편이고 공원이 많은 런던 동네 3곳을 추천하고, 그중 한 곳의 숙소를 2개 보여줘."


async def main() -> int:
    # Windows 콘솔(cp949)에서 한국어가 깨지지 않게 한다.
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser()
    parser.add_argument("question", nargs="*")
    parser.add_argument("--agent", default=None)
    parser.add_argument("--stream", action="store_true")
    opts = parser.parse_args()
    question = " ".join(opts.question) or DEFAULT_QUESTION
    settings = get_settings()

    if not settings.has_openai_key:
        print("[skip] OPENAI_API_KEY가 없어 실제 호출을 건너뜁니다.")
        return 0

    try:
        httpx.get(f"{settings.spatial_api_base_url.rstrip('/')}/api/agent/indicators", timeout=5).raise_for_status()
    except httpx.HTTPError as exc:
        print(f"[skip] Spring 공간 API({settings.spatial_api_base_url})에 접근할 수 없습니다: {type(exc).__name__}")
        return 0

    runtime = build_default_runtime(settings)
    spec = runtime.resolve(opts.agent)
    graph = runtime.graph(spec)
    print(f"agent={spec.name} model={spec.model or settings.openai_model} spatial={settings.spatial_api_base_url}")
    print(f"Q: {question}\n")

    if opts.stream:
        async for event, data in chat_events(graph, spec.name, "smoke", question):
            if event == "token":
                print(data["text"], end="", flush=True)
            else:
                print(f"\n[{event}] {json.dumps(data, ensure_ascii=False)}")
        return 0

    result = await graph.ainvoke(new_turn_input(question), run_config(spec.name, "smoke"))
    print("tool_calls:")
    for call in result.get("tool_calls", []):
        print(f"  - {call['name']} {json.dumps(call['args'], ensure_ascii=False)}")
    print(f"lsoa_codes: {result.get('lsoa_codes')}")
    print(f"boroughs:   {result.get('boroughs')}\n")
    print("A:", result["messages"][-1].content)
    return 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
