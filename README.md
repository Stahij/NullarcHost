# NullarcHost

Offline-first Android PaaS and local VPS manager.

## Current implementation

- Kotlin, Jetpack Compose Material 3, Room persistence, foreground hosting service, device CPU/RAM overview, and debug APK CI.
- Public GitHub ZIP archive download, local manifest inspection, stack/command/port detection, .env.example parsing, editable deployment configuration, JSON sharing/import through Android Sharesheet, and optional JNI bridge for llama.cpp.
- ARM64 PRoot bootstrap, checksum-verified Alpine minirootfs, project process execution, and per-project logs.
- LAN binding and local IPv4 discovery.
- Optional Cloudflare Tunnel integration (legacy/optional ingress).

## Hosting model

NullarcHost is designed to execute websites and APIs directly on the Android device. Project source, runtime processes, application data, and databases remain on the phone. A remote relay is an ingress-only component: it accepts public HTTP requests and forwards them through an outbound authenticated connection to the phone. The relay does not build, execute, or store website projects.

## Relay Gateway prototype

A self-hostable Node.js relay server is in `relay-gateway/`. It provides a health endpoint, authenticated WebSocket agent connections, and HTTP request forwarding to connected phone agents. This is the server-side protocol foundation; the Android relay agent is a separate implementation milestone and is not included yet.

See [relay-gateway/README.md](relay-gateway/README.md).

## Runtime boundaries

The Android runtime targets ARM64 devices. It downloads PRoot and Alpine 3.25.0 minirootfs; project commands execute inside Alpine through PRoot, not Docker or a kernel container. Dockerfile detection is informational; Docker execution is not provided by PRoot.

## Build

GitHub Actions builds :app:assembleDebug and publishes the APK as a public prerelease asset on the latest successful main build.
