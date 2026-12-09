"""pytest 끝에 정보성 수치 표를 출력한다. --dq-out=<파일>을 주면 마크다운으로도 남긴다."""

from pathlib import Path

import dq_common


def pytest_addoption(parser):
    parser.addoption("--dq-out", default=None, help="정보성 수치 표를 쓸 마크다운 파일 경로")


def pytest_terminal_summary(terminalreporter, config):
    text = dq_common.render_tables()
    if not text:
        return
    terminalreporter.section("데이터 품질 수치")
    terminalreporter.write_line(text)
    target = config.getoption("--dq-out")
    if target:
        Path(target).write_text(text, encoding="utf-8")
