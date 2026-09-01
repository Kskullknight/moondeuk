#!/usr/bin/env python3
"""Notion import e2e tester.

Serves index.html on / and same-origin-proxies every /auth/* and /api/*
request to the moondeuk API (http://localhost:8080) so the browser page
avoids CORS entirely. Port 8765 is already registered as an authorized
JavaScript origin in GCP, which the Google Sign-In button requires.
"""
import http.server
import json
import urllib.error
import urllib.request
from pathlib import Path

PORT = 8765
API_BASE = "http://localhost:8080"
HERE = Path(__file__).parent


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/":
            body = (HERE / "index.html").read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif path.startswith(("/auth/", "/api/")):
            self.proxy()
        else:
            self.send_error(404)

    def do_POST(self):
        if self.path.split("?")[0].startswith(("/auth/", "/api/")):
            self.proxy()
        else:
            self.send_error(404)

    def proxy(self):
        length = int(self.headers.get("Content-Length") or 0)
        payload = self.rfile.read(length) if length else None
        headers = {
            h: self.headers[h]
            for h in ("Content-Type", "Authorization")
            if self.headers.get(h)
        }
        req = urllib.request.Request(
            API_BASE + self.path, data=payload, headers=headers, method=self.command
        )
        resp_headers = {}
        try:
            # /api/reviews calls Notion + the LLM; allow a long read.
            # stacked-generate-preview(DEV-415)는 청크 수에 비례해 순차 요약이 돌아
            # 대형 문서에서 10분을 훌쩍 넘길 수 있다 — 30분까지 허용.
            with urllib.request.urlopen(req, timeout=1800) as resp:
                status, body, resp_headers = resp.status, resp.read(), resp.headers
        except urllib.error.HTTPError as e:
            status, body, resp_headers = e.code, e.read(), e.headers
        except Exception as e:
            status, body = 502, json.dumps({"proxyError": str(e)}).encode()
        print(f"[proxy] {self.command} {self.path} -> {status} ({len(body)}B)", flush=True)
        self.send_response(status)
        self.send_header(
            "Content-Type", resp_headers.get("Content-Type") or "application/json"
        )
        if resp_headers.get("Location"):
            self.send_header("Location", resp_headers["Location"])
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if body:
            self.wfile.write(body)

    def log_message(self, fmt, *args):
        print(f"[http] {fmt % args}", flush=True)


if __name__ == "__main__":
    print(f"Serving on http://localhost:{PORT} -> proxy {API_BASE}", flush=True)
    http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
