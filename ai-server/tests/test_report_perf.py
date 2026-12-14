"""[테스트 보고서] 간단한 성능 측정 — 서버 없이 순수 함수만 반복 실행해 처리 시간을 잰다.

부하·스트레스 테스트(동시 사용자, 응답 시간 분포)는 서버가 필요해 하지 않는다.
상한은 느린 PC에서도 넉넉하게 잡았다(회귀 감지용). 실제 숫자는 `pytest -s tests/test_report_perf.py`로 본다.
docs/testing/test-report.md
"""

from __future__ import annotations

import json
import time

from geoagent.streaming import format_sse
from geoagent.tool_results import collect_highlights, summarize_tool_result


def measure(label: str, fn, repeat: int) -> float:
    start = time.perf_counter()
    for _ in range(repeat):
        fn()
    per_call_ms = (time.perf_counter() - start) * 1000 / repeat
    print(f"[perf] {label}: {per_call_ms:.4f} ms/회 ({repeat}회)")
    return per_call_ms


def lsoa_result(n: int) -> str:
    return json.dumps({"ok": True, "data": {"total": n, "returned": n, "items": [
        {"lsoaCode": f"E01{i:06d}", "lsoaName": f"Area {i}", "borough": f"Borough {i % 33}", "crimeRate": 50.0 + i}
        for i in range(n)
    ]}}, ensure_ascii=False)


def test_highlight_collection_is_fast_for_the_largest_tool_result():
    content = lsoa_result(50)  # search_lsoas 최대 limit
    big = lsoa_result(5000)  # 비정상적으로 큰 결과(가정)

    def collect(c):
        codes, boroughs = [], []
        collect_highlights("search_lsoas", {}, c, codes, boroughs)

    assert measure("collect_highlights 50건", lambda: collect(content), 2000) < 5
    # 중복 확인이 리스트 `in`이라 O(n²)이다. 5,000건이면 눈에 띄게 느려진다(관찰용, 실제 도구는 최대 50건).
    assert measure("collect_highlights 5,000건", lambda: collect(big), 5) < 3000


def test_tool_summary_and_sse_frame_formatting():
    content = lsoa_result(50)
    assert measure("summarize_tool_result 50건", lambda: summarize_tool_result("search_lsoas", content), 2000) < 5
    answer = "런던 치안 분석 결과입니다. " * 400  # 약 6,000자 답변
    done = {"session_id": "s", "agent": "orchestrator", "answer": answer, "lsoa_codes": [f"E01{i:06d}" for i in range(50)],
            "boroughs": ["Camden"], "tool_calls": [{"name": "search_lsoas", "args": {"limit": 50}}] * 8}
    assert measure("format_sse done(약 6,000자)", lambda: format_sse("done", done), 2000) < 5
    assert measure("format_sse token(4자)", lambda: format_sse("token", {"text": "안전한 "}), 20000) < 1
