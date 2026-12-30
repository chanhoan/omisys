"""부하테스트용 가짜 Toss 서버. 실제 결제 API 에 부하를 주지 않기 위해서만 쓴다."""

import json
import os
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LATENCY_SECONDS = float(os.environ.get("TOSS_MOCK_LATENCY_MS", "100")) / 1000
STATUSES = {}  # paymentKey -> 결제 상태


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        time.sleep(LATENCY_SECONDS)
        key = self.path.removeprefix("/v1/payments/")
        if key in STATUSES:
            self.reply(200, {"paymentKey": key, "status": STATUSES[key]})
        else:
            self.reply(404, {"code": "NOT_FOUND_PAYMENT"})

    def do_POST(self):
        body = json.loads(self.read_body() or b"{}")
        time.sleep(LATENCY_SECONDS)

        if self.path == "/v1/payments":
            key = "mock_" + uuid.uuid4().hex
            STATUSES[key] = "READY"
            # payment 는 checkout 을 문자열로 바꿔 "{url=...}" 만 벗겨 낸다. url 외의 필드를 넣으면 깨진다.
            url = "http://toss-mock/checkout?paymentKey=" + key
            self.reply(200, {"paymentKey": key, "checkout": {"url": url}})
        elif self.path == "/v1/payments/confirm":
            STATUSES[body.get("paymentKey")] = "DONE"
            self.reply(200, {"paymentKey": body.get("paymentKey"), "status": "DONE"})
        elif self.path.startswith("/v1/payments/") and self.path.endswith("/cancel"):
            key = self.path.split("/")[3]
            STATUSES[key] = "CANCELED"
            self.reply(200, {"paymentKey": key, "status": "CANCELED"})
        else:
            self.reply(404, {"code": "NOT_FOUND"})

    def read_body(self):
        # RestTemplate 은 본문을 chunked 로 보낸다. 다 읽지 않으면 같은 연결의 다음 요청이 깨진다.
        if self.headers.get("Transfer-Encoding", "").lower() != "chunked":
            return self.rfile.read(int(self.headers.get("Content-Length") or 0))
        body = b""
        while size := int(self.rfile.readline().split(b";")[0], 16):
            body += self.rfile.read(size)
            self.rfile.readline()
        self.rfile.readline()
        return body

    def reply(self, status, payload):
        data = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


class Server(ThreadingHTTPServer):
    request_queue_size = 1024


if __name__ == "__main__":
    Server(("0.0.0.0", 8080), Handler).serve_forever()
