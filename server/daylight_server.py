"""Daylight assistant API server, v1 (closed beta).

Fronts one llama-server per model ("flash", "think") with the v1 contract:

  POST /v1/install   Authorization: Bearer <beta key>
                     {"installId": uuid4, "platform": "ios"|"android"|"jvm", "appVersion": str}
                     -> {"token": str, "expiresAt": unix seconds}
  GET  /v1/models    Authorization: Bearer <install token> -> {"models": [...]}
  POST /v1/count     install token, {"model", "prompt"} -> {"count": n}
  POST /v1/generate  install token, {"model", "prompt", "grammar"?}
                     -> application/x-ndjson: {"delta": s} ... then {"done": true} | {"error": "limit"|"failed"}

Standard library only (Python 3.10+). Install tokens are stateless: HMAC-SHA256 over "installId|exp".
The access log holds method, path, status and milliseconds only: never bodies, headers, prompts,
grammars, replies, tokens or keys.

Run: python3 daylight_server.py --config config.json
"""
import argparse
import base64
import collections
import hashlib
import hmac
import json
import math
import os
import secrets
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

VERSION = "1"
MAX_BODY = 512 * 1024
MAX_DRAIN = 4 * 1024 * 1024  # bodies above this are cut off without reading
TOKEN_LIFETIME = 7 * 24 * 3600
MAX_AUTH_HEADER = 1024
PLATFORMS = ("ios", "android", "jvm")
ROUTES = {"/v1/install": "POST", "/v1/models": "GET", "/v1/count": "POST", "/v1/generate": "POST"}
DEFAULT_LIMITS = {
    "generate_per_minute": 20,
    "count_per_minute": 120,
    "install_per_hour": 10,
    "gate_wait_seconds": 30,
    "health_cache_seconds": 5,
}


# ---------------------------------------------------------------- tokens

def _b64e(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64d(text):
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def is_uuid4(value):
    if not isinstance(value, str) or len(value) != 36:
        return False
    try:
        parsed = uuid.UUID(value)
    except ValueError:
        return False
    return parsed.version == 4 and str(parsed) == value.lower()


def mint_token(secret, install_id, exp):
    payload = ("%s|%d" % (install_id.lower(), exp)).encode("ascii")
    sig = hmac.new(secret, payload, hashlib.sha256).digest()
    return _b64e(payload) + "." + _b64e(sig)


def verify_token(secret, token, now):
    """Returns the install id for a valid, unexpired token, else None."""
    try:
        head, sig = token.split(".")
        payload = _b64d(head)
        given = _b64d(sig)
    except (ValueError, TypeError):
        return None
    expected = hmac.new(secret, payload, hashlib.sha256).digest()
    if not hmac.compare_digest(given, expected):
        return None
    try:
        install_id, exp = payload.decode("ascii").split("|")
        exp = int(exp)
    except (ValueError, UnicodeDecodeError):
        return None
    if exp <= now or not is_uuid4(install_id):
        return None
    return install_id


# ---------------------------------------------------------------- rate limits

class SlidingWindow:
    """At most `limit` hits per `window` seconds per key. hit() -> 0 when allowed, else seconds to wait."""

    def __init__(self, limit, window, clock=time.monotonic):
        self.limit, self.window, self.clock = limit, window, clock
        self.hits = {}
        self.lock = threading.Lock()
        self.calls = 0

    def hit(self, key):
        now = self.clock()
        with self.lock:
            self.calls += 1
            if self.calls % 1024 == 0:
                self._sweep(now)
            q = self.hits.setdefault(key, collections.deque())
            while q and q[0] <= now - self.window:
                q.popleft()
            if len(q) >= self.limit:
                return max(1, math.ceil(q[0] + self.window - now))
            q.append(now)
            return 0

    def _sweep(self, now):
        for key in [k for k, q in self.hits.items() if not q or q[-1] <= now - self.window]:
            del self.hits[key]


# ---------------------------------------------------------------- models

class Model:
    def __init__(self, model_id, spec, health_ttl):
        self.id = model_id
        self.label = spec.get("label") or model_id.capitalize()
        self.llama = spec.get("llama") or None
        self.window = int(spec["window"])
        self.reserve = int(spec["reserve"])
        self.request_limit = int(spec["requestLimit"])
        if not (0 < self.reserve < self.window and self.request_limit > 0):
            raise ValueError("model %s: need 0 < reserve < window and requestLimit > 0" % model_id)
        if self.llama is not None:
            self.llama = str(self.llama).rstrip("/")
        self.gate = threading.Lock()
        self.health_ttl = health_ttl
        self._health = (0.0, False)
        self._health_lock = threading.Lock()

    def available(self):
        if not self.llama:
            return False
        now = time.monotonic()
        with self._health_lock:
            checked, ok = self._health
            if now - checked < self.health_ttl:
                return ok
        try:
            with urllib.request.urlopen(self.llama + "/health", timeout=3) as resp:
                ok = resp.status == 200
        except Exception:
            ok = False
        with self._health_lock:
            self._health = (time.monotonic(), ok)
        return ok

    def describe(self):
        return {"id": self.id, "label": self.label, "window": self.window, "requestLimit": self.request_limit,
                "responseTokens": self.reserve, "available": self.available()}

    def post(self, path, body, timeout):
        req = urllib.request.Request(self.llama + path, json.dumps(body).encode("utf-8"),
                                     {"Content-Type": "application/json"})
        return urllib.request.urlopen(req, timeout=timeout)

    def count(self, prompt):
        with self.post("/tokenize", {"content": prompt, "add_special": False, "parse_special": True}, 30) as resp:
            tokens = json.loads(resp.read())["tokens"]
        if not isinstance(tokens, list):
            raise ValueError("bad tokenize reply")
        return len(tokens)


# ---------------------------------------------------------------- config

def load_secret(path, log):
    """Raw HMAC secret; created (32 random bytes, mode 600) on first run."""
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        pass
    else:
        with os.fdopen(fd, "wb") as f:
            f.write(secrets.token_bytes(32))
        os.chmod(path, 0o600)
        log("created token secret file %s" % path)
    with open(path, "rb") as f:
        secret = f.read()
    if len(secret) < 32:
        raise ValueError("token secret file %s holds fewer than 32 bytes" % path)
    return secret


def load_beta_key(path, log):
    """Beta key (text); created (random, mode 600) on first run. Its value is never logged."""
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        pass
    else:
        with os.fdopen(fd, "w") as f:
            f.write(secrets.token_urlsafe(32) + "\n")
        os.chmod(path, 0o600)
        log("created beta key file %s (put its contents in the apps' local build config)" % path)
    with open(path, "r", encoding="utf-8") as f:
        key = f.read().strip()
    if len(key) < 16:
        raise ValueError("beta key in %s is shorter than 16 characters" % path)
    return key


class Settings:
    def __init__(self, config, base_dir, log):
        def path(key, default):
            p = os.path.expanduser(config.get(key, default))
            return p if os.path.isabs(p) else os.path.join(base_dir, p)

        self.host = config.get("host", "127.0.0.1")
        self.port = int(config.get("port", 18793))
        self.trust_forwarded_for = bool(config.get("trust_forwarded_for", False))
        limits = dict(DEFAULT_LIMITS)
        limits.update(config.get("limits") or {})
        self.limits = limits
        self.beta_key = load_beta_key(path("beta_key_file", "beta.key"), log)
        self.secret = load_secret(path("token_secret_file", "token-secret.key"), log)
        models = config.get("models") or {}
        if not models:
            raise ValueError("config has no models")
        self.models = {mid: Model(mid, spec, float(limits["health_cache_seconds"])) for mid, spec in models.items()}


# ---------------------------------------------------------------- HTTP

class ClientGone(Exception):
    pass


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "Daylight/" + VERSION
    sys_version = ""
    timeout = 60  # seconds a client may stall while sending a request

    # BaseHTTPRequestHandler logs the request line and errors; drop all of it, the access log is ours.
    def log_message(self, fmt, *args):
        pass

    def handle_one_request(self):
        self._started = time.monotonic()
        self._status = None
        try:
            super().handle_one_request()
        finally:
            if self._status is not None:
                path = self.path.split("?", 1)[0] if self.path.split("?", 1)[0] in ROUTES else "-"
                ms = int((time.monotonic() - self._started) * 1000)
                self.server.log("%s %s %d %dms" % (self.command, path, self._status, ms))

    # ---- responses

    def send_response(self, code, message=None):
        self._status = code
        super().send_response(code, message)

    def reply(self, code, obj=None, headers=None, close=False):
        data = b"" if obj is None else (json.dumps(obj) + "\n").encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        if close:
            self.send_header("Connection", "close")
            self.close_connection = True
        self.end_headers()
        self.wfile.write(data)

    def fail(self, code, message, headers=None, close=None):
        # Errors before the body is read close the connection so no unread body poisons keep-alive.
        self.reply(code, {"error": message}, headers, close=not self._body_read if close is None else close)

    # ---- request helpers

    def client_address_key(self):
        if self.server.settings.trust_forwarded_for:
            forwarded = self.headers.get("X-Forwarded-For", "")
            hops = [h.strip() for h in forwarded.split(",") if h.strip()]
            if hops:
                return hops[-1]  # added by the nearest proxy (the tunnel); earlier hops are client-supplied
        return self.client_address[0]

    def bearer(self):
        auth = self.headers.get("Authorization", "")
        if len(auth) > MAX_AUTH_HEADER or not auth.startswith("Bearer "):
            return None
        return auth[7:].strip() or None

    def read_json(self):
        """Returns (obj, error_code). Reads at most MAX_BODY bytes."""
        if self.headers.get("Transfer-Encoding"):
            return None, 400
        raw_len = self.headers.get("Content-Length")
        try:
            n = int(raw_len)
        except (TypeError, ValueError):
            return None, 400
        if n > MAX_BODY:
            self.drain(n)
            return None, 413
        if n <= 0:
            return None, 400
        data = self.rfile.read(n)
        self._body_read = True
        if len(data) != n:
            self.close_connection = True
            return None, 400
        try:
            obj = json.loads(data.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return None, 400
        if not isinstance(obj, dict):
            return None, 400
        return obj, None

    def drain(self, n):
        """Discard an oversized body (up to MAX_DRAIN) so the client reads our 413 instead of a reset."""
        left = min(n, MAX_DRAIN)
        try:
            while left > 0:
                chunk = self.rfile.read(min(left, 65536))
                if not chunk:
                    break
                left -= len(chunk)
        except OSError:
            pass
        self.close_connection = True

    def limited(self, limiter, key):
        wait = limiter.hit(key)
        if wait:
            self.fail(429, "rate_limited", {"Retry-After": str(wait)})
            return True
        return False

    def install_id(self):
        token = self.bearer()
        if not token:
            return None
        return verify_token(self.server.settings.secret, token, time.time())

    # ---- routing

    def route(self, method):
        self._body_read = False
        path = self.path.split("?", 1)[0]
        if path not in ROUTES:
            return self.fail(404, "not_found")
        if ROUTES[path] != method:
            return self.fail(405, "method_not_allowed", {"Allow": ROUTES[path]})
        try:
            {"/v1/install": self.install, "/v1/models": self.models, "/v1/count": self.count,
             "/v1/generate": self.generate}[path]()
        except ClientGone:
            self.close_connection = True
        except Exception as exc:  # never echo details; type name only
            self.server.log("error %s on %s" % (type(exc).__name__, path))
            if self._status is None:
                self.fail(500, "internal", close=True)
            else:
                self.close_connection = True

    def do_GET(self):
        self.route("GET")

    def do_POST(self):
        self.route("POST")

    def do_PUT(self):
        self.route("PUT")

    def do_DELETE(self):
        self.route("DELETE")

    # ---- endpoints

    def install(self):
        s = self.server
        if self.limited(s.install_limiter, self.client_address_key()):
            return
        key = self.bearer()
        if not key or not hmac.compare_digest(key.encode("utf-8"), s.settings.beta_key.encode("utf-8")):
            return self.fail(401, "unauthorized")
        obj, err = self.read_json()
        if err:
            return self.fail(err, "too_large" if err == 413 else "bad_request")
        if set(obj) != {"installId", "platform", "appVersion"}:
            return self.fail(400, "bad_request")
        iid, platform, app_version = obj["installId"], obj["platform"], obj["appVersion"]
        if not is_uuid4(iid) or platform not in PLATFORMS:
            return self.fail(400, "bad_request")
        if not isinstance(app_version, str) or not 0 < len(app_version) <= 64:
            return self.fail(400, "bad_request")
        exp = int(time.time()) + TOKEN_LIFETIME
        self.reply(200, {"token": mint_token(s.settings.secret, iid, exp), "expiresAt": exp})

    def authed(self, limiter):
        iid = self.install_id()
        if iid is None:
            self.fail(401, "unauthorized")
            return None
        if limiter is not None and self.limited(limiter, iid):
            return None
        return iid

    def models(self):
        if self.authed(None) is None:
            return
        self.reply(200, {"models": [m.describe() for m in self.server.settings.models.values()]})

    def model_request(self, limiter, allow_grammar):
        """Auth, rate limit, body and model checks. Returns (model, prompt, grammar) or None."""
        if self.authed(limiter) is None:
            return None
        obj, err = self.read_json()
        if err:
            self.fail(err, "too_large" if err == 413 else "bad_request")
            return None
        allowed = {"model", "prompt", "grammar"} if allow_grammar else {"model", "prompt"}
        if not {"model", "prompt"} <= set(obj) <= allowed:
            self.fail(400, "bad_request")
            return None
        model = self.server.settings.models.get(obj["model"]) if isinstance(obj["model"], str) else None
        prompt, grammar = obj["prompt"], obj.get("grammar")
        if model is None or not isinstance(prompt, str) or not prompt:
            self.fail(400, "bad_request")
            return None
        if grammar is not None and not isinstance(grammar, str):
            self.fail(400, "bad_request")
            return None
        if not model.available():
            self.fail(503, "unavailable")
            return None
        return model, prompt, grammar or None

    def count(self):
        req = self.model_request(self.server.count_limiter, allow_grammar=False)
        if req is None:
            return
        model, prompt, _ = req
        try:
            n = model.count(prompt)
        except Exception:
            return self.fail(503, "unavailable")
        self.reply(200, {"count": n})

    def generate(self):
        req = self.model_request(self.server.generate_limiter, allow_grammar=True)
        if req is None:
            return
        model, prompt, grammar = req
        try:
            n = model.count(prompt)
        except Exception:
            return self.fail(503, "unavailable")
        if n > model.window - model.reserve:
            self.start_stream()
            self.emit({"error": "limit"})
            return self.end_stream()
        if not model.gate.acquire(timeout=float(self.server.settings.limits["gate_wait_seconds"])):
            return self.fail(503, "busy")
        try:
            self.start_stream()
            self.emit(self.stream_completion(model, prompt, grammar, model.window - n))
            self.end_stream()
        finally:
            model.gate.release()

    # ---- streaming

    def start_stream(self):
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson")
        self.send_header("Transfer-Encoding", "chunked")
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Accel-Buffering", "no")
        self.end_headers()

    def emit(self, event):
        line = (json.dumps(event, ensure_ascii=False) + "\n").encode("utf-8")
        try:
            self.wfile.write(b"%x\r\n%s\r\n" % (len(line), line))
            self.wfile.flush()
        except OSError:
            raise ClientGone()

    def end_stream(self):
        try:
            self.wfile.write(b"0\r\n\r\n")
            self.wfile.flush()
        except OSError:
            raise ClientGone()

    def stream_completion(self, model, prompt, grammar, n_predict):
        """Emits deltas; returns the closing event. Closing the upstream response stops llama-server."""
        body = {"prompt": prompt, "n_predict": n_predict, "temperature": 0, "top_k": 1,
                "cache_prompt": False, "stream": True}
        if grammar:
            body["grammar"] = grammar
        try:
            upstream = model.post("/completion", body, 300)
        except Exception:
            return {"error": "failed"}
        with upstream:
            try:
                for raw in upstream:
                    line = raw.decode("utf-8").strip()
                    if not line:
                        continue
                    if not line.startswith("data: "):
                        if line.startswith("error"):
                            return {"error": "failed"}
                        continue
                    event = json.loads(line[6:])
                    if not isinstance(event, dict) or "error" in event:
                        return {"error": "failed"}
                    content = event.get("content")
                    if isinstance(content, str) and content:
                        self.emit({"delta": content})
                    if event.get("stop"):
                        stop_type = event.get("stop_type")
                        if stop_type == "limit":
                            return {"error": "limit"}
                        if stop_type in ("eos", "word"):
                            return {"done": True}
                        return {"error": "failed"}
            except ClientGone:
                raise
            except Exception:
                return {"error": "failed"}
        return {"error": "failed"}  # stream ended without a stop event


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, settings, log=None):
        self.settings = settings
        self.log = log or default_log
        lim = settings.limits
        self.generate_limiter = SlidingWindow(int(lim["generate_per_minute"]), 60)
        self.count_limiter = SlidingWindow(int(lim["count_per_minute"]), 60)
        self.install_limiter = SlidingWindow(int(lim["install_per_hour"]), 3600)
        super().__init__((settings.host, settings.port), Handler)

    def handle_error(self, request, client_address):  # default prints a traceback with request data
        self.log("error %s" % (type(sys.exc_info()[1]).__name__,))


def default_log(line):
    sys.stderr.write("%s %s\n" % (time.strftime("%Y-%m-%dT%H:%M:%S"), line))
    sys.stderr.flush()


def build(config, base_dir, log=None):
    log = log or default_log
    return Server(Settings(config, base_dir, log), log)


def main(argv=None):
    parser = argparse.ArgumentParser(description="Daylight assistant API server (v1)")
    parser.add_argument("--config", required=True, help="path to config.json (see config.example.json)")
    args = parser.parse_args(argv)
    path = os.path.abspath(os.path.expanduser(args.config))
    with open(path, "r", encoding="utf-8") as f:
        config = json.load(f)
    server = build(config, os.path.dirname(path))
    s = server.settings
    for m in s.models.values():
        server.log("model %s: %s (window %d)" % (m.id, "llama configured" if m.llama else "not configured", m.window))
    server.log("listening on %s:%d%s" % (s.host, s.port, " (trusting X-Forwarded-For)" if s.trust_forwarded_for else ""))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
