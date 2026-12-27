# Freefall Android

An Android client project for the upstream [Freefall](https://github.com/walidboulanouar/freefall) brain.

## Current status

The Android client supports an authenticated gateway URL, runtime access token, server-enabled provider/model selection, and the upstream protocol v1 `session.create` handshake in `dry-run` mode. The token is held in memory only. The client does not capture screen frames or send computer-control commands.

An initial authenticated gateway implementation is included in `gateway/`. It checks a Bearer token, returns a server-side provider allowlist, starts one private Freefall brain per connected session, and proxies the WebSocket. Each brain binds to loopback only and is stopped when its client disconnects.

## Architecture and security

- Android: Kotlin, Jetpack Compose, Android 8.0+ (API 26+).
- Wire protocol: upstream Freefall protocol v1.
- Public transport: HTTPS/WSS gateway only.
- Upstream brain: private loopback listener. Never expose it or use `--allow-remote`.
- Provider credentials: backend environment variables only. Never embed them in the APK or commit them to Git.
- Default client mode: `dry-run`.

## Gateway deployment

See [gateway/README.md](gateway/README.md). Build from the repository root with:

```sh
docker build -f gateway/Dockerfile -t freefall-gateway .
```

Deploy the image on a persistent Docker host that supports long-lived WebSockets and child processes. Configure `FREEFALL_GATEWAY_TOKEN`, `FREEFALL_ALLOWED_PROVIDERS`, the provider API key, and a persistent `/data` volume in the host's secret/environment settings. Do not use a short-lived serverless function for the brain process.

## Build Android APK

Pushes to `main` trigger the Android APK workflow. The debug APK is uploaded as the `freefall-android-debug` workflow artifact.

## Remaining Android work

Screen capture requires Android's MediaProjection system consent flow. AccessibilityService must be separately enabled by the device owner. Both features need a clear active indicator and immediate stop control before any computer interaction is added.
