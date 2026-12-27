# Authenticated Freefall gateway

This is a persistent Docker backend for the Android client. It authenticates
clients, serves an explicit provider allowlist, starts one private Freefall
brain per active Android session, and proxies protocol v1. Every brain binds
to 127.0.0.1 and is stopped when its client disconnects.

## Required environment

- `FREEFALL_GATEWAY_TOKEN`: private random owner key, at least 32 characters. Keep it only in Railway variables.
- Android uses this key once at `POST /api/pair` to exchange it for a signed, device-scoped credential. The owner key is not stored by the Android app.
- `FREEFALL_ALLOWED_PROVIDERS`: comma-separated exact `vendor:model` specs.
- Provider key(s), for example `OPENROUTER_API_KEY`, `OPENAI_API_KEY`,
  `ANTHROPIC_API_KEY`, or `GEMINI_API_KEY`, as required by the chosen specs.
- `FREEFALL_GATEWAY_DATA=/data`: persistent writable volume.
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
- `POST /api/pair`: owner-key-authenticated pairing. Accepts a device UUID and display name; returns a signed device token with a 90-day expiry.
- `GET /api/providers`: Bearer-authenticated allowlist. Accepts the owner key or a valid signed device token.
- `WSS /v1/session?provider=vendor:model`: authenticated Freefall protocol v1
  proxy. Accepts the owner key or a valid signed device token. Provider must exactly match the server allowlist.

Device tokens are HMAC-SHA256 signed with the owner key and expire after 90 days. Rotating `FREEFALL_GATEWAY_TOKEN` invalidates every previously issued device token. Unpairing in the Android app removes the credential from that phone; it does not remotely revoke a copied token. Per-device remote revocation needs a durable device registry, which is not configured on this Railway service yet.

## Limitations

This gateway enables authenticated protocol sessions only. It does not add
Android screen capture, AccessibilityService, or computer-input execution.
The Android client currently starts in dry-run mode. Before broad public use,
add hosting-level rate limits, monitoring, integration tests, and a reviewed
secret-rotation process. Use a persistent host that supports long-lived
WebSockets and child processes, not a short-lived serverless function.
