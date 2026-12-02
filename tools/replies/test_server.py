"""Offline transport checks and synthetic device fixture for the reply service."""
import http.client
import json
import os
import sys
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch
from urllib.request import Request, build_opener

import server


class ModelFixture(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if (self.path != "/v1/responses" or self.headers.get("Authorization") != "Bearer synthetic-upstream"
                or body.get("store") is not False or body["text"]["format"]["name"] != "reply_drafts"):
            self.send_error(400)
            return
        if body["input"] == "upstream-error":
            self.send_error(503)
            return
        if body["input"] == "慢请求":
            time.sleep(2)
        drafts = {"replies": ["明天上午可以。", "我确认时间后回复你。"]}
        if body["input"] == "修改后的片段":
            drafts["replies"] = ["按修改后的内容回复。"]
        if body["input"].startswith("滚动验证"):
            drafts["replies"] = [prefix + "这是一条用于验证换行的回复。" * 12
                                 for prefix in ("建议一。", "建议二。", "建议三。")]
        msg = {"type": "message", "content": [{"type": "output_text", "text": json.dumps(drafts)}]}
        data = json.dumps({"status": "completed", "output": [msg]}).encode()
        if body["input"] == "upstream-malformed":
            data = b'{"status":"completed","output":[null]}'
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


class LocalModelTransport:
    def __init__(self, port):
        self.port = port

    def open(self, request, timeout):
        assert request.full_url == "https://api.openai.com/v1/responses"
        if json.loads(request.data)["input"] == "upstream-timeout":
            raise TimeoutError()
        local = Request(f"http://127.0.0.1:{self.port}/v1/responses", data=request.data, headers=request.headers)
        return build_opener().open(local, timeout=timeout)


def start(port):
    model = ThreadingHTTPServer(("127.0.0.1", 0), ModelFixture)
    service = ThreadingHTTPServer(("127.0.0.1", port), server.Replies)
    service.token = "device-test"
    service.generate = server.generate
    for listener in (model, service):
        threading.Thread(target=listener.serve_forever, daemon=True).start()
    return model, service


class ReplyTest(unittest.TestCase):
    def test_service_and_model_contract(self):
        model, service = start(0)
        try:
            with patch.dict(os.environ, OPENAI_MODEL="synthetic", OPENAI_API_KEY="synthetic-upstream"), \
                    patch.object(server, "build_opener", return_value=LocalModelTransport(model.server_port)):
                for text, token, expected in [("明天有空吗？", "device-test", 200), ("", "device-test", 400),
                                               ("消息", "invalid", 401), ("upstream-error", "device-test", 502),
                                               ("upstream-timeout", "device-test", 504),
                                               ("upstream-malformed", "device-test", 502)]:
                    with self.subTest(status=expected):
                        conn = http.client.HTTPConnection("127.0.0.1", service.server_port)
                        conn.request("POST", "/replies", json.dumps({"text": text}),
                                     {"Authorization": "Bearer " + token, "Content-Type": "application/json"})
                        res = conn.getresponse()
                        self.assertEqual(res.status, expected)
                        data = json.loads(res.read())
                        if expected == 200:
                            self.assertEqual(len(data["replies"]), 2)
                        conn.close()
        finally:
            for listener in (service, model):
                listener.shutdown()
                listener.server_close()


if __name__ == "__main__":
    if sys.argv[1:] == ["--device-fixture"]:
        model, service = start(8765)
        with patch.dict(os.environ, OPENAI_MODEL="synthetic", OPENAI_API_KEY="synthetic-upstream"), \
                patch.object(server, "build_opener", return_value=LocalModelTransport(model.server_port)):
            threading.Event().wait()
    else:
        unittest.main()
