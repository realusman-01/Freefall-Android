# Authenticated Freefall gateway

This is a persistent Docker backend for the Android client. It authenticates
clients, serves an explicit provider allowlist, starts one private Freefall
brain per active Android session, and proxies protocol v1. Every brain binds
to 127.0.0.1 and is stopped when its client disconnects.

## Required environment

- `FREEFALL_GATEWAY_TOKEN`: private random owner key, at least 32 characters. Keep it only in Railway variables.
- The owner key stays in Railway variables and is used only by the HTTPS owner portal at `/owner`. The Android app never requests, receives, or stores it.
- Open `/owner`, enter the owner key once, and generate a five-minute, single-use pairing link. Tapping the link opens the Android app and pairs it automatically.
- `FREEFALL_ALLOWED_PROVIDERS`: comma-separated exact `vendor:model` specs.
- Provider key(s), for example `OPENROUTER_API_KEY`, `OPENAI_API_KEY`,
  `ANTHROPIC_API_KEY`, or `GEMINI_API_KEY`, as required by the chosen specs.
- `FREEFALL_D1_URL`: HTTPS endpoint for the authenticated Cloudflare D1 bridge (`https://<worker>.workers.dev/v1/sql`).
- `FREEFALL_D1_TOKEN`: private shared secret used only between Railway Gateway and the Cloudflare Worker. Keep it in Railway variables and Cloudflare Worker secrets. Never put it in the APK or source control.
- Local development and CI may omit both D1 variables and use SQLite under `FREEFALL_GATEWAY_DATA` (default `/data`). Production Railway must set both D1 variables; it then uses Cloudflare D1 instead of a Railway volume.
- Optional: `FREEFALL_MAX_SESSIONS=3`, `FREEFALL_DECIDER=local`.

Only provider API key and base URL variables for supported vendors are passed
to a brain. The gateway token and unrelated environment secrets are not
inherited. Never commit real credentials or put them in the APK.

## Build and run

From the repository root:

```sh
docker build -f gateway/Dockerfile -t freefall-gateway .
docker run --rm -p 8000:8000 -v freefall-data:/data \
  -e FREEFALL_GATEWAY_TOKEN='your-long-random-secret' \
  -e FREEFALL_ALLOWED_PROVIDERS='openrouter:anthropic/claude-haiku-5-5' \
  -e OPENROUTER_API_KEY='your-provider-key' \
  freefall-gateway
```

Deploy as a persistent Docker web service behind the host's HTTPS/WSS proxy.
Do not expose the upstream brain port. Configure the Android app with the public WSS endpoint at build time. The owner key is used only once during pairing; subsequent provider and WebSocket requests use the signed device credential.

## Routes

- `GET /healthz`: unauthenticated liveness check.
- `GET /owner`: HTTPS owner portal. It uses the owner key transiently to create a one-time pairing link.
- `POST /api/pairing-codes`: owner-key-authenticated creation of a single-use pairing code that expires in five minutes.
- `POST /api/pair`: consumes a one-time pairing code and returns a signed device token with a 90-day expiry.
- `GET /api/devices`: owner-authenticated device registry.
- `POST /api/devices/{device_id}/revoke`: owner-authenticated per-device revocation. Revoked tokens fail API and WebSocket authentication.
- `GET /api/providers`: Bearer-authenticated allowlist. Accepts a valid signed device token or the owner key for owner diagnostics.
- `WSS /v1/session?provider=vendor:model`: authenticated Freefall protocol v1
  proxy. Accepts the owner key or a valid signed device token. Provider must exactly match the server allowlist.

Device tokens are HMAC-SHA256 signed with the owner key and expire after 90 days. The Cloudflare D1 registry records each device and its revocation state. In production, the authenticated Worker bridge forwards parameterized SQL to D1, so the Railway container needs no persistent volume. Local development and CI use SQLite when the D1 variables are absent. Rotating `FREEFALL_GATEWAY_TOKEN` invalidates every previously issued device token. Unpairing locally removes the credential from that phone; use the owner portal/API to remotely revoke copied credentials.

## Limitations

This gateway enables authenticated protocol sessions only. It does not add
Android screen capture, AccessibilityService, or computer-input execution.
The Android client currently starts in dry-run mode. Before broad public use,
add hosting-level rate limits, monitoring, integration tests, and a reviewed
secret-rotation process. Use a persistent host that supports long-lived
WebSockets and child processes, not a short-lived serverless function.
