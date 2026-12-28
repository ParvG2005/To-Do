# Daylight assistant API server (v1, closed beta)

A small Python server that sits between the Daylight apps and the assistant models. The apps call
one base URL. The server checks the beta key and the install tokens, applies rate limits, and
forwards requests to a local `llama-server` for each model:

| id      | label | model      | window | request limit | reply tokens | llama-server    |
|---------|-------|------------|--------|---------------|--------------|-----------------|
| `flash` | Flash | Qwen3 1.7B | 1024   | 300 chars     | 192          | 127.0.0.1:18794 |
| `think` | Think | Qwen3 4B   | 4096   | 1000 chars    | 768          | 127.0.0.1:18795 |

A model whose `llama` is `null`, or whose llama-server fails `/health`, is reported
`available: false`. The apps then show it as "Coming soon". Think stays that way until its GGUF
ships and `THINK_GGUF` is set.

It needs only the Python 3 standard library (3.10+); nothing to install. No model, key or user data
lives in this folder. `config.json`, `*.key` and logs are gitignored, and by default they live
outside the repo in `~/.daylight-server/`.

## Endpoints

- `POST /v1/install`: `Authorization: Bearer <beta key>`, body
  `{"installId": "<uuid v4>", "platform": "ios"|"android"|"jvm", "appVersion": "..."}`.
  Returns `{"token", "expiresAt"}`. The token lasts 7 days. Limit: 10 per hour per client address.
- `GET /v1/models`: install token. Returns the table above, with `available`.
- `POST /v1/count`: install token, `{"model", "prompt"}`. Returns `{"count"}`, counted by llama-server
  `/tokenize`. Limit: 120 per minute per install.
- `POST /v1/generate`: install token, `{"model", "prompt", "grammar"?}`. Returns `application/x-ndjson`:
  `{"delta": "..."}` lines, then exactly one of `{"done": true}`, `{"error": "limit"}` or `{"error": "failed"}`.
  Limit: 20 per minute per install. Only one generation runs per model at a time; others wait up
  to 30 s, then get 503.
- Errors: 400 bad body, 401 bad/expired token, 413 body > 512 KiB, 429 with `Retry-After`,
  503 model unavailable or busy.

Install tokens are stateless: HMAC-SHA256 over `installId|expiry` with the token secret. The server
keeps no user database. The access log is `method path status ms` only. It never contains
prompts, grammars, replies, headers, tokens or keys.

## Run it on the Mac

```sh
FLASH_GGUF=/Users/parvg/Daylight-Training/ckpt1/1.7b-m15/f16-m15-1000.gguf \
THINK_GGUF=/Users/parvg/Daylight-Training/ckpt1/4b-m14/think-f16-m14-811.gguf \
  server/run-mac.sh
```

(Those paths are the current 16-bit builds: 1.7B merge 15 for Flash, 4B merge 14 for Think. Leave `THINK_GGUF` out to serve Flash alone.)

On first run the script:

1. creates `~/.daylight-server/config.json` from `config.example.json`,
2. starts `llama-server` for Flash on 127.0.0.1:18794 (`-c 1024 -np 1 -ngl 99 --no-webui --no-slots`)
   and waits for `/health`,
3. starts the API server on 127.0.0.1:18793. That first start creates `beta.key` and
   `token-secret.key` (mode 600) in `~/.daylight-server/`.

Copy the contents of `~/.daylight-server/beta.key` into the apps' local (uncommitted) build config.
Ctrl-C stops everything the script started.

Optional environment:

- `THINK_GGUF=/path/to/4b.gguf` also starts a second llama-server on 127.0.0.1:18795 with
  `-c 4096`. Think turns `available` automatically.
- `LLAMA_SERVER=/path/to/llama-server` sets the binary. Default:
  `/Users/parvg/Daylight-Training/ckpt1/0.6b/gguf/bin/llama-server`.
- `STATE_DIR=/somewhere` holds the config, keys and logs (default `~/.daylight-server`).
- `PYTHON=/opt/anaconda3/bin/python3` sets the interpreter (default `python3`).

To run only the API server (llama-servers already running):

```sh
python3 server/daylight_server.py --config ~/.daylight-server/config.json
```

Tests (fake llama-server, no model needed):

```sh
python3 -m unittest discover -s server/tests -v
```

## Point the apps at it

| where the app runs          | base URL                                   |
|-----------------------------|--------------------------------------------|
| iOS Simulator on this Mac   | `http://127.0.0.1:18793`                   |
| Android Emulator on this Mac| `http://10.0.2.2:18793`                    |
| a real phone, anywhere      | the HTTPS URL from Tailscale or Cloudflare (below) |

The server binds to 127.0.0.1, so nothing else on your Wi-Fi can reach it directly. Real phones
should come in through one of the tunnels below. Then they do not need to be on the same Wi-Fi
as the Mac: any network works while the Mac is awake and running the script.

## Reaching it off your network

**Tailscale** (private: only devices signed in to your tailnet):

```sh
tailscale serve --bg 18793
```

This gives `https://<mac-name>.<tailnet>.ts.net` with a real HTTPS certificate. Install Tailscale on the
test phones and use that URL as the base URL. To let beta testers without Tailscale in, use
`tailscale funnel --bg 18793` instead. That makes the URL public, still protected by the beta key
and the tokens.

**Cloudflare Tunnel** (public HTTPS URL, no Tailscale on the phones):

```sh
cloudflared tunnel --url http://127.0.0.1:18793          # quick test: random trycloudflare.com URL
# or a named tunnel on your own domain: cloudflared tunnel create / route dns / run
```

Behind either tunnel, every request arrives from 127.0.0.1. Set `"trust_forwarded_for": true` in
`config.json` so the per-address install limit uses the real client address from
`X-Forwarded-For`; the server uses the right-most entry, the one the tunnel added. Turn it on
**only** when the server is reachable solely through the tunnel. Keep `"host": "127.0.0.1"`,
otherwise clients can forge the header.

## Moving to Oracle (or any Linux host) later

1. Copy `server/` and the GGUF(s) to the VM. Build or download `llama-server` for that machine.
2. Run each llama-server bound to 127.0.0.1 with the same flags (`-c 1024` / `-c 4096`, `-np 1`,
   `--no-webui --no-slots`; drop `-ngl` on CPU-only shapes). Run
   `python3 daylight_server.py --config /etc/daylight/config.json` under systemd.
3. Put HTTPS in front: Caddy or nginx with a certificate, or `cloudflared`. Set
   `trust_forwarded_for: true` and keep the API bound to 127.0.0.1.
4. Copy `beta.key` and `token-secret.key` from the Mac if you want existing installs to keep their
   tokens. Otherwise they re-install once.
5. Change the base URL in the apps' build config. Nothing else in the apps changes.

## Rotating secrets

- **Beta key** (leaked, or closing the beta to a group): put a new value in `beta.key`, or delete it
  and a new one is generated. Then restart and ship the new key in the apps' build config. Tokens
  already issued keep working until they expire (at most 7 days). Rotate the token secret too to
  cut them off now.
- **Token secret**: delete `token-secret.key` and restart. A new one is generated, every install
  token becomes invalid at once, and each app gets 401 and re-installs once with its beta key.
