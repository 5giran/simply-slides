#!/usr/bin/env python3
"""성능 측정 계획 10번: LLM이 늦게 답할 때 글 다듬기 요청이 끝나는 시간 (docs/perf-plan.md, Issue #71).

가짜 LLM의 지연과 답을 바꿔 가며 다듬기 요청 하나를 보내고, 응답과 걸린 시간, 가짜 LLM이 받은 호출 수를 적는다.
시간 상한은 메모 초안과 같다(요청 전체 20초, 첫 호출 12초). 어느 경우에도 20초 근처에서 끝나야 한다.
파이썬 표준 라이브러리만 쓴다.

  python3 perf/draft-load/polish_timeout.py [--base ...] [--fake ...]
"""
import argparse
import sys
import time

sys.dont_write_bytecode = True
from burst import call  # noqa: E402
from polish_burst import make_slide, polish  # noqa: E402

CASES = [
    ("3초 뒤에 규칙에 맞는 답", {"delay_ms": 3000, "output": "valid"}),
    ("25초 뒤에 답(첫 호출이 상한 12초를 넘김)", {"delay_ms": 25000, "output": "valid"}),
    ("9초 뒤에 규칙을 어긴 답(다시 요청도 9초)", {"delay_ms": 9000, "output": "invalid"}),
    ("11초 뒤에 규칙을 어긴 답(다시 요청이 남은 9초를 넘김)", {"delay_ms": 11000, "output": "invalid"}),
]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--fake", default="http://localhost:8090")
    args = parser.parse_args()

    token, _, slide_id = make_slide(args.base)
    try:
        for name, config in CASES:
            call("POST", args.fake + "/config", config)
            call("POST", args.fake + "/reset", {})
            begin = time.monotonic()
            status, body = polish(args.base, token, slide_id, timeout=120)
            took = time.monotonic() - begin
            calls = call("GET", args.fake + "/stats")[1]["calls"]
            print(f"{name}: {status} {body.get('code', '')} {took:.1f}초, LLM 호출 {calls}번")
            # 앱이 먼저 끊은 요청을 가짜 LLM이 마저 끝낼 때까지 기다린다. 다음 경우의 수에 섞이지 않게 한다.
            time.sleep(max(0, config["delay_ms"] / 1000 * 2 - took) + 1)
    finally:
        call("POST", args.fake + "/config", {"delay_ms": 3000, "output": "valid", "polish": "shorten"})


if __name__ == "__main__":
    main()
