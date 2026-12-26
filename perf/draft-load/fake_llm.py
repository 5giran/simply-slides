#!/usr/bin/env python3
"""측정용 가짜 LLM. OpenAI Chat Completions 모양으로 답하고, 받은 호출 수와 동시에 처리한 수의 최댓값을 센다.

실제 LLM을 쓰지 않는 이유: 부를 때마다 돈이 들고, 외부 응답 시간을 고정해야 우리 쪽 상한만 보인다.
요청마다 정해진 시간(기본 3초)을 기다렸다가 답한다. 답은 규칙에 맞는 것(valid)이거나 규칙을 어긴 것(invalid)이다.
메모 초안과 글 다듬기를 함께 받는다. 요청이 바라는 출력 형식(JSON 스키마)에 texts가 있으면 글 다듬기다.
호출 수와 동시에 처리한 수는 두 기능을 합쳐 센다(두 기능이 동시 실행 자리를 함께 쓰는지 보는 값이다).

  POST /v1/chat/completions    초안이나 다듬기 응답(지연 뒤)
  GET  /stats                  {"calls": 받은 호출 수, "in_flight": 지금 처리 중, "max_in_flight": 최댓값}
  POST /reset                  수를 0으로
  POST /config                 {"delay_ms": 3000, "output": "valid" | "invalid", "polish": "shorten" | "split"} 지연과 답을 바꾼다
파이썬 표준 라이브러리만 쓴다.
"""
import json
import os
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

config = {"delay_ms": int(os.environ.get("FAKE_LLM_DELAY_MS", "3000")), "output": "valid", "polish": "shorten"}
stats = {"calls": 0, "in_flight": 0, "max_in_flight": 0}
lock = threading.Lock()


def nothing(**fields):
    content = {"text": None, "number": None, "description": None, "items": None}
    content.update(fields)
    return content


OUTPUTS = {
    # 목차, 큰 숫자, 한 문장 한 장씩.
    "valid": {"title": "3분기 성과", "slides": [
        {"layout": "AGENDA", "content": nothing(items=["매출", "고객", "다음 분기"])},
        {"layout": "BIG_NUMBER", "content": nothing(number="42%", description="작년 같은 분기보다 늘어난 매출")},
        {"layout": "STATEMENT", "content": nothing(text="다음 분기에는 재구매에 집중한다")},
    ]},
    # 한 문장 레이아웃인데 문장이 없다(필수 칸 누락).
    "invalid": {"title": "3분기 성과", "slides": [{"layout": "STATEMENT", "content": nothing()}]},
}


def is_polish(request):
    """글 다듬기 요청인가. 앱은 바라는 출력 형식을 response_format에 JSON 스키마로 보낸다."""
    schema = request.get("response_format", {}).get("json_schema", {}).get("schema", {})
    return "texts" in schema.get("properties", {})


def polish_output(request):
    """받은 글(마지막 user 메시지)로 다듬기 답을 만든다. 새 말을 지어내지 않고 받은 글을 자르기만 한다.

    shorten: 첫 문장만 남긴다. split: 첫 문장과 나머지로 나눈다. 문장이 하나뿐이면 낱말 수의 절반에서 자른다.
    낱말을 쪼개지 않으므로 숫자가 달라지지 않는다. invalid: 글을 더 길게 만든다(원문보다 짧아야 한다는 규칙을 어긴다).
    """
    text = next((message["content"] for message in reversed(request.get("messages", []))
                 if message.get("role") == "user" and isinstance(message.get("content"), str)), "")
    if config["output"] == "invalid":
        return {"texts": [text + " 그리고 덧붙인 말"]}
    parts = [part for part in re.split(r"(?<=[.!?])\s+|\n+", text.strip()) if part]
    if len(parts) < 2:
        words = text.split()
        parts = [" ".join(words[:max(1, len(words) // 2)]), " ".join(words[max(1, len(words) // 2):])]
    first, rest = parts[0], " ".join(parts[1:])
    return {"texts": [first, rest] if config["polish"] == "split" and rest else [first]}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        if self.path == "/stats":
            return self.reply(200, stats)
        self.reply(404, {})

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if self.path == "/reset":
            with lock:
                stats.update(calls=0, in_flight=0, max_in_flight=0)
            return self.reply(200, stats)
        if self.path == "/config":
            config.update(json.loads(body or b"{}"))
            return self.reply(200, config)
        if self.path != "/v1/chat/completions":
            return self.reply(404, {})
        with lock:
            stats["calls"] += 1
            stats["in_flight"] += 1
            stats["max_in_flight"] = max(stats["max_in_flight"], stats["in_flight"])
        try:
            request = json.loads(body or b"{}")
            output = polish_output(request) if is_polish(request) else OUTPUTS[config["output"]]
            time.sleep(config["delay_ms"] / 1000)
            self.reply(200, {
                "id": "chatcmpl-perf", "object": "chat.completion", "created": int(time.time()), "model": "fake-model",
                "choices": [{"index": 0, "finish_reason": "stop", "message": {
                    "role": "assistant", "refusal": None,
                    "content": json.dumps(output, ensure_ascii=False)}}],
                "usage": {"prompt_tokens": 1200, "completion_tokens": 300, "total_tokens": 1500},
            })
        except OSError:
            pass  # 앱이 시간 상한에 걸려 먼저 끊었다.
        finally:
            with lock:
                stats["in_flight"] = max(0, stats["in_flight"] - 1)

    def reply(self, status, payload):
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    ThreadingHTTPServer.request_queue_size = 1024
    ThreadingHTTPServer(("0.0.0.0", 8000), Handler).serve_forever()
