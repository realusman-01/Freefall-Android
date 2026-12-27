# Freefall Android

An Android client project for the upstream [Freefall](https://github.com/walidboulanouar/freefall) brain.

## Current status

This repository contains the initial Android/Jetpack Compose scaffold and a GitHub Actions debug-APK build. It is **not yet a working automation client**. WebSocket session handling, provider discovery, screen capture, accessibility integration, and command safety enforcement remain to be implemented and tested.

## Architecture

- Android client: Kotlin, Jetpack Compose, Android 8.0+ (API 26+).
- Brain: upstream Freefall Python brain, hosted separately.
- Wire protocol: upstream Freefall protocol v1, one WebSocket session at /v1/session.
- Remote connection: secure wss:// only.
- Model providers: configured by the Freefall brain. Provider credentials must remain on the brain/backend and must never be embedded in the APK.
- Initial operating mode: dry-run. Guide mode must never act. Drive/automation features require explicit user consent and local safety enforcement.

## Build

Pushes to main trigger the Android APK workflow. The debug APK is uploaded as the freefall-android-debug workflow artifact.

## Android permissions planned

- MediaProjection: Android's system consent flow for screen capture.
- AccessibilityService: separately enabled by the device owner for accessibility interaction.
- The app must visibly explain when capture or accessibility is active and provide an immediate stop control.

## Upstream

Freefall is maintained at https://github.com/walidboulanouar/freefall. Its protocol documentation and license must be kept alongside any redistributed upstream source.
