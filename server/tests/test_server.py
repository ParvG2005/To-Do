"""Tests for daylight_server.py against a fake llama-server. Standard library only.

Run: python3 -m unittest discover -s server/tests -v
"""
import http.client
import json
import os
import sys
import tempfile
import threading
import time
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import daylight_server as ds  # noqa: E402

PROMPT = "<|im_start|>user\nsecret-prompt-marker buy milk<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
GRAMMAR = 'root ::= "grammar-marker"'
BETA_KEY = "beta-key-marker-0123456789abcdef"


class FakeLlama:
    """Fake llama-server: /health, /tokenize (one token per whitespace-separated word), /completion stream."""

    def __init__(self):
        self.mode = "done"          # done | limit | failed | drop | slow
        self.healthy = True
        self.last_completion = None
        self.release = threading.Event()
        self.entered = threading.Event()
        fake = self

        class H(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *a):
                pass

            def send_json(self, code, obj):
                data = json.dumps(obj).encode()
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                if self.path == "/health":
                    return self.send_json(200 if fake.healthy else 503, {"status": "ok"})
                self.send_json(404, {})

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                if self.path == "/tokenize":
                    assert body["add_special"] is False and body["parse_special"] is True
                    return self.send_json(200, {"tokens": list(range(len(body["content"].split())))})
                if self.path != "/completion":
                    return self.send_json(404, {})
                fake.last_completion = body
                if fake.mode == "failed":
                    return self.send_json(500, {"error": "boom"})
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("Connection", "close")
                self.end_headers()
                self.close_connection = True

                def event(obj):
                    self.wfile.write(b"data: " + json.dumps(obj).encode() + b"\n\n")
                    self.wfile.flush()

                if fake.mode == "slow":
                    fake.entered.set()
                    fake.release.wait(10)
                event({"content": "[{\"op\":", "stop": False})
                event({"content": "\"add\"}]", "stop": False})
                if fake.mode == "drop":
                    return
                event({"content": "", "stop": True, "stop_type": "limit" if fake.mode == "limit" else "eos"})

        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), H)
        self.httpd.daemon_threads = True
        self.url = "http://127.0.0.1:%d" % self.httpd.server_address[1]
        threading.Thread(target=self.httpd.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()

    def stop(self):
        self.httpd.shutdown()
        self.httpd.server_close()


class ServerTest(unittest.TestCase):
    limits = {}

    def setUp(self):
        self.llama = FakeLlama()
        self.dir = tempfile.TemporaryDirectory()
        with open(os.path.join(self.dir.name, "beta.key"), "w") as f:
            f.write(BETA_KEY + "\n")
        self.logs = []
        limits = {"gate_wait_seconds": 0.5, "health_cache_seconds": 0}
        limits.update(self.limits)
        config = {
            "host": "127.0.0.1", "port": 0, "limits": limits,
            "models": {
                "flash": {"label": "Flash", "llama": self.llama.url, "window": 64, "reserve": 16, "requestLimit": 300},
                "think": {"label": "Think", "llama": None, "window": 4096, "reserve": 768, "requestLimit": 1000},
            },
        }
        self.server = ds.build(config, self.dir.name, log=self.logs.append)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()

    def tearDown(self):
        self.llama.release.set()
        self.server.shutdown()
        self.server.server_close()
        self.llama.stop()
        self.dir.cleanup()

    # ---- helpers

    def request(self, method, path, body=None, auth=None, raw=None, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        h = dict(headers or {})
        if auth:
            h["Authorization"] = "Bearer " + auth
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        if data is not None:
            h["Content-Type"] = "application/json"
        conn.request(method, path, body=data, headers=h)
        resp = conn.getresponse()
        payload = resp.read()
        conn.close()
        return resp, payload

    def install(self, install_id=None, key=BETA_KEY, headers=None, **override):
        body = {"installId": install_id or str(uuid.uuid4()), "platform": "ios", "appVersion": "1.0"}
        body.update(override)
        return self.request("POST", "/v1/install", body, auth=key, headers=headers)

    def token(self):
        resp, payload = self.install()
        self.assertEqual(resp.status, 200)
        return json.loads(payload)["token"]

    def generate(self, token, **extra):
        body = {"model": "flash", "prompt": PROMPT}
        body.update(extra)
        resp, payload = self.request("POST", "/v1/generate", body, auth=token)
        lines = [json.loads(l) for l in payload.decode().splitlines() if l.strip()] if resp.status == 200 else []
        return resp, lines


class InstallTests(ServerTest):
    def test_good_key_returns_token_valid_seven_days(self):
        resp, payload = self.install()
        self.assertEqual(resp.status, 200)
        obj = json.loads(payload)
        self.assertIsInstance(obj["token"], str)
        self.assertAlmostEqual(obj["expiresAt"], time.time() + 7 * 24 * 3600, delta=5)

    def test_bad_key_401(self):
        self.assertEqual(self.install(key="wrong-key")[0].status, 401)
        self.assertEqual(self.request("POST", "/v1/install", {"installId": str(uuid.uuid4())})[0].status, 401)

    def test_bad_uuid_400(self):
        for bad in ("not-a-uuid", str(uuid.uuid1()), str(uuid.uuid4()).replace("-", ""), 42):
            self.assertEqual(self.install(install_id=bad)[0].status, 400, bad)

    def test_bad_body_400(self):
        self.assertEqual(self.install(platform="windows")[0].status, 400)
        self.assertEqual(self.install(appVersion="")[0].status, 400)
        self.assertEqual(self.install(extra=1)[0].status, 400)
        self.assertEqual(self.request("POST", "/v1/install", raw=b"{nope", auth=BETA_KEY)[0].status, 400)

    def test_token_secret_created_mode_600(self):
        path = os.path.join(self.dir.name, "token-secret.key")
        self.assertEqual(os.stat(path).st_mode & 0o777, 0o600)
        self.assertGreaterEqual(os.path.getsize(path), 32)


class ModelTests(ServerTest):
    def test_models_availability(self):
        resp, payload = self.request("GET", "/v1/models", auth=self.token())
        self.assertEqual(resp.status, 200)
        models = {m["id"]: m for m in json.loads(payload)["models"]}
        self.assertEqual(models["flash"], {"id": "flash", "label": "Flash", "window": 64, "requestLimit": 300,
                                           "responseTokens": 16, "available": True})
        self.assertEqual(models["think"]["label"], "Think")
        self.assertFalse(models["think"]["available"])  # llama null

    def test_unhealthy_llama_is_unavailable(self):
        token = self.token()
        self.llama.healthy = False
        models = {m["id"]: m for m in json.loads(self.request("GET", "/v1/models", auth=token)[1])["models"]}
        self.assertFalse(models["flash"]["available"])
        self.assertEqual(self.request("POST", "/v1/count", {"model": "flash", "prompt": "a"}, auth=token)[0].status, 503)

    def test_unavailable_model_503(self):
        resp, _ = self.request("POST", "/v1/generate", {"model": "think", "prompt": "hi"}, auth=self.token())
        self.assertEqual(resp.status, 503)

    def test_count(self):
        resp, payload = self.request("POST", "/v1/count", {"model": "flash", "prompt": "one two three"},
                                     auth=self.token())
        self.assertEqual(resp.status, 200)
        self.assertEqual(json.loads(payload), {"count": 3})

    def test_count_bad_body_400(self):
        token = self.token()
        for body in ({"model": "flash"}, {"model": "nope", "prompt": "a"}, {"model": "flash", "prompt": ""},
                     {"model": "flash", "prompt": "a", "grammar": "x"}, {"model": "flash", "prompt": 5}):
            self.assertEqual(self.request("POST", "/v1/count", body, auth=token)[0].status, 400, body)

    def test_unknown_route_and_method(self):
        token = self.token()
        self.assertEqual(self.request("GET", "/v1/nope", auth=token)[0].status, 404)
        self.assertEqual(self.request("GET", "/v1/generate", auth=token)[0].status, 405)


class GenerateTests(ServerTest):
    def test_stream_done(self):
        resp, lines = self.generate(self.token())
        self.assertEqual(resp.status, 200)
        self.assertEqual(resp.getheader("Content-Type"), "application/x-ndjson")
        self.assertEqual(resp.getheader("Transfer-Encoding"), "chunked")
        self.assertEqual(lines, [{"delta": "[{\"op\":"}, {"delta": "\"add\"}]"}, {"done": True}])
        sent = self.llama.last_completion
        n = len(PROMPT.split())
        self.assertEqual(sent["n_predict"], 64 - n)
        self.assertEqual((sent["temperature"], sent["top_k"], sent["cache_prompt"], sent["stream"]), (0, 1, False, True))
        self.assertNotIn("grammar", sent)

    def test_grammar_passthrough(self):
        resp, lines = self.generate(self.token(), grammar=GRAMMAR)
        self.assertEqual(lines[-1], {"done": True})
        self.assertEqual(self.llama.last_completion["grammar"], GRAMMAR)

    def test_stream_limit_from_llama(self):
        self.llama.mode = "limit"
        _, lines = self.generate(self.token())
        self.assertEqual(lines[-1], {"error": "limit"})

    def test_prompt_over_window_is_limit_without_completion(self):
        long_prompt = " ".join(["w"] * 49)  # 49 > 64 - 16
        resp, lines = self.generate(self.token(), prompt=long_prompt)
        self.assertEqual(resp.status, 200)
        self.assertEqual(lines, [{"error": "limit"}])
        self.assertIsNone(self.llama.last_completion)

    def test_stream_failed_on_upstream_error(self):
        self.llama.mode = "failed"
        _, lines = self.generate(self.token())
        self.assertEqual(lines, [{"error": "failed"}])

    def test_stream_failed_when_upstream_drops(self):
        self.llama.mode = "drop"
        _, lines = self.generate(self.token())
        self.assertEqual(lines[-1], {"error": "failed"})
        self.assertEqual(len(lines), 3)

    def test_busy_503(self):
        self.llama.mode = "slow"
        token = self.token()
        results = {}
        first = threading.Thread(target=lambda: results.setdefault("first", self.generate(token)))
        first.start()
        self.assertTrue(self.llama.entered.wait(5))
        resp, _ = self.generate(token)
        self.assertEqual(resp.status, 503)
        self.llama.release.set()
        first.join(10)
        self.assertEqual(results["first"][1][-1], {"done": True})

    def test_body_too_large_413(self):
        body = json.dumps({"model": "flash", "prompt": "x" * (512 * 1024)}).encode()
        resp, _ = self.request("POST", "/v1/generate", raw=body, auth=self.token())
        self.assertEqual(resp.status, 413)


class TokenTests(ServerTest):
    def test_missing_token_401(self):
        self.assertEqual(self.request("GET", "/v1/models")[0].status, 401)

    def test_expired_token_401(self):
        secret = self.server.settings.secret
        expired = ds.mint_token(secret, str(uuid.uuid4()), int(time.time()) - 1)
        self.assertEqual(self.request("GET", "/v1/models", auth=expired)[0].status, 401)
        fresh = ds.mint_token(secret, str(uuid.uuid4()), int(time.time()) + 60)
        self.assertEqual(self.request("GET", "/v1/models", auth=fresh)[0].status, 200)

    def test_tampered_token_401(self):
        token = self.token()
        head, sig = token.split(".")
        flipped = sig[:-2] + ("A" if sig[-2] != "A" else "B") + sig[-1]
        for bad in (head + "." + flipped, head[:-1] + "x." + sig, token + ".x", "garbage",
                    ds.mint_token(b"other-secret" * 4, str(uuid.uuid4()), int(time.time()) + 60)):
            self.assertEqual(self.request("GET", "/v1/models", auth=bad)[0].status, 401, bad)
        # A forged longer lifetime with the same signature fails too.
        iid = ds._b64d(head).decode().split("|")[0]
        forged = ds._b64e(("%s|%d" % (iid, int(time.time()) + 10 ** 8)).encode()) + "." + sig
        self.assertEqual(self.request("GET", "/v1/models", auth=forged)[0].status, 401)


class RateLimitTests(ServerTest):
    limits = {"generate_per_minute": 2, "count_per_minute": 3, "install_per_hour": 3}

    def test_generate_rate_limit_429(self):
        token = self.token()
        for _ in range(2):
            self.assertEqual(self.generate(token)[0].status, 200)
        resp, _ = self.generate(token)
        self.assertEqual(resp.status, 429)
        self.assertTrue(1 <= int(resp.getheader("Retry-After")) <= 60)
        self.assertEqual(self.generate(self.token())[0].status, 200)  # other installs unaffected

    def test_count_rate_limit_429(self):
        token = self.token()
        body = {"model": "flash", "prompt": "a"}
        for _ in range(3):
            self.assertEqual(self.request("POST", "/v1/count", body, auth=token)[0].status, 200)
        resp, _ = self.request("POST", "/v1/count", body, auth=token)
        self.assertEqual(resp.status, 429)
        self.assertIsNotNone(resp.getheader("Retry-After"))

    def test_install_rate_limit_per_address_429(self):
        self.assertEqual(self.install(key="wrong")[0].status, 401)  # failed attempts count too
        for _ in range(2):
            self.assertEqual(self.install()[0].status, 200)
        resp, _ = self.install()
        self.assertEqual(resp.status, 429)
        self.assertTrue(60 < int(resp.getheader("Retry-After")) <= 3600)

    def test_forwarded_for_ignored_by_default(self):
        for i in range(3):
            self.install(headers={"X-Forwarded-For": "10.0.0.%d" % i})
        self.assertEqual(self.install(headers={"X-Forwarded-For": "10.0.0.99"})[0].status, 429)

    def test_forwarded_for_trusted_when_enabled(self):
        self.server.settings.trust_forwarded_for = True
        for _ in range(3):
            self.install(headers={"X-Forwarded-For": "6.6.6.6, 10.0.0.1"})
        self.assertEqual(self.install(headers={"X-Forwarded-For": "6.6.6.6, 10.0.0.1"})[0].status, 429)
        # Spoofing the left-most hop does not reset the limit; the right-most (tunnel-added) hop is used.
        self.assertEqual(self.install(headers={"X-Forwarded-For": "1.2.3.4, 10.0.0.1"})[0].status, 429)
        self.assertEqual(self.install(headers={"X-Forwarded-For": "10.0.0.2"})[0].status, 200)


class LoggingTests(ServerTest):
    def test_nothing_sensitive_logged(self):
        resp, payload = self.install()
        token = json.loads(payload)["token"]
        self.request("GET", "/v1/models", auth=token)
        self.request("POST", "/v1/count", {"model": "flash", "prompt": PROMPT}, auth=token)
        self.generate(token, grammar=GRAMMAR)
        self.llama.mode = "failed"
        self.generate(token, grammar=GRAMMAR)
        self.request("GET", "/v1/models", auth="tampered" + token)
        self.request("GET", "/v1/models?token=" + token, auth=token)
        self.request("POST", "/v1/generate", raw=b"{broken secret-prompt-marker", auth=token)
        self.request("GET", "/secret-prompt-marker", auth=token)
        time.sleep(0.1)
        text = "\n".join(self.logs)
        for needle in (BETA_KEY, token, token.split(".")[1], "secret-prompt-marker", "grammar-marker",
                       "\"add\"", "Bearer", "Authorization", "127.0.0.1"):
            self.assertNotIn(needle, text)
        access = [l for l in self.logs if l.startswith(("GET", "POST"))]
        self.assertIn("POST /v1/install 200", access[0])
        self.assertTrue(all(len(l.split()) == 4 and l.split()[3].endswith("ms") for l in access), access)
        self.assertIn("GET - 404", text)


if __name__ == "__main__":
    unittest.main()
