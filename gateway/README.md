# Authenticated Freefall gateway

This service is the public HTTPS/WSS edge. The upstream Freefall brain is started per connected client and listens only on 127.0.0.1. The gateway checks a Bearer token before opening a brain process and proxies the WebSocket.

## Required environment

- `FREEFALL_GATEWAY_TOKEN`: a private random token with at least 32 characters.
- `FREEFALL_ALLOWED_PROVIDERS`: comma-separated exact Freefall provider specs enabled by the server, for example `fake:demo`. Only these choices are returned by the provider API and accepted by the WebSocket route.
- Provider credentials: add the relevant provider environment variables to the hosting service. They stay in the server environment and are inherited by the private brain process.
- `FREEFALL_DECIDER`: optional safety decider spec; defaults to `local`.

Do not commit tokens, provider keys, or a real `freefall.toml` containing secrets.

## Routes

- `GET /healthz`: health check.
- `GET /api/providers`: requires `Authorization: Bearer <FREEFALL_GATEWAY_TOKEN>`; returns the server allowlist.
- `WSS /v1/session?provider=<exact-allowed-spec>`: requires the same Bearer token. The gateway launches a private Freefall brain for the selected provider and proxies protocol v1. The Android client starts in `dry-run`.

## Security boundaries

- The brain binds to loopback only. Never enable its unauthenticated `--allow-remote` listener.
- The gateway validates the token with constant-time comparison.
- Provider selection is an allowlist, not arbitrary command-line input.
- Provider API keys are never returned by an API and never sent to the Android app.
- One brain process is started per connected session and terminated when that socket closes.
- This is an initial gateway implementation. Before public production use, add rate limits, connection quotas, structured redacted logs, deployment health checks, and integration tests. Keep the host's network ingress restricted to HTTPS/WSS.

## Local development

Install the requirements, set the environment variables, and run:

```sh
uvicorn gateway.main:app --host 127.0.0.1 --port 8080
```

The Android app should connect to the public TLS URL, not directly to the private brain port.
