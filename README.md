# Freefall Android

An Android client project for the upstream [Freefall](https://github.com/walidboulanouar/freefall) brain.

## Current status

The Android app now loads the gateway's server-enabled provider/model allowlist from `GET /api/providers`, lets the user select one, and sends the selected spec as a query parameter on the authenticated WebSocket connection. It then sends the upstream protocol v1 `session.create` event in `dry-run` mode and reads `session.created` metadata. The gateway access token is entered at runtime, kept in memory only, and sent as an HTTP Bearer authorization header.

This is **not yet a complete automation client**. A compatible authenticated WebSocket gateway is required. The upstream Freefall server itself does not authenticate remote WebSocket clients, so do not expose its `--allow-remote` listener directly to the internet. The gateway must validate the Bearer token and proxy the WebSocket to a private/loopback-only Freefall brain.

Screen capture, accessibility, command execution, remote provider switching, and a backend gateway implementation remain future work. The app currently does not send screen frames or task commands.

## Architecture

- Android client: Kotlin, Jetpack Compose, Android 8.0+ (API 26+).
- Wire protocol: upstream Freefall protocol v1, one WebSocket session at `/v1/session`.
- Remote transport: authenticated `wss://` gateway only.
- Provider credentials: backend environment/configuration only. Never embed provider API keys in the APK or commit them to this repository.
- Initial operating mode: `dry-run`. No computer-control commands are sent by this client.

## Build

Pushes to `main` trigger the Android APK workflow. The debug APK is uploaded as the `freefall-android-debug` workflow artifact.

## Android permissions planned

- MediaProjection: Android's system consent flow for screen capture.
- AccessibilityService: separately enabled by the device owner for accessibility interaction.
- The app must visibly explain when capture or accessibility is active and provide an immediate stop control.

## Upstream

Freefall is maintained at https://github.com/walidboulanouar/freefall. Its protocol documentation and license must be kept alongside any redistributed upstream source.
