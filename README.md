# NullarcHost

Offline-first Android PaaS and local VPS manager.

## Current implementation

- Kotlin, Jetpack Compose Material 3, Room persistence, foreground hosting service, device CPU/RAM overview, and debug APK CI.
- Public GitHub ZIP archive download, local manifest inspection, stack/command/port detection, .env.example parsing, editable deployment configuration, JSON sharing/import through Android Sharesheet, and optional JNI bridge for llama.cpp.
- ARM64 PRoot bootstrap, checksum-verified Alpine minirootfs, project process execution, and per-project logs.
- LAN binding and local IPv4 discovery.
- Optional Cloudflare Tunnel integration (legacy/optional ingress).
- Optional self-hosted Relay Gateway agent: the Android phone maintains an authenticated outbound WSS connection and forwards public HTTP requests to a selected local project port.

## Hosting model

Website source, runtime processes, application data, and databases stay on the Android device. A remote relay is an ingress-only component: it accepts public HTTP requests and forwards them through an outbound authenticated connection to the phone. The relay does not build, execute, or store website projects.

## Self-hosted Relay Gateway

The Node.js gateway is in `relay-gateway/`. It provides a health endpoint, authenticated WebSocket agent connections, and HTTP request forwarding. The Android app contains the agent and stores the Gateway URL, Site ID, token, and local project port in encrypted Android preferences.

1. Deploy `relay-gateway/` on a public server with Node.js 20+.
2. Configure `RELAY_AGENT_TOKEN` with a strong secret and terminate HTTPS/WSS at a trusted reverse proxy.
3. In NullarcHost, enter the Gateway HTTPS URL, matching Site ID and token, and the port of an already-running local project.
4. Save settings and connect the Relay agent.
5. Open the public route `https://gateway.example.com/s/<site-id>/<path>`.

The Gateway prototype buffers request/response bodies (5 MiB default) and has a 30-second request timeout. Streaming, WebSocket site proxying, large uploads, multi-project routing per site ID, and production-grade rate limiting are not implemented. Use application-level authentication and a firewall; never expose the agent token.

## Runtime boundaries

The Android runtime targets ARM64 devices. It downloads PRoot and Alpine 3.25.0 minirootfs; project commands execute inside Alpine through PRoot, not Docker or a kernel container. Dockerfile detection is informational; Docker execution is not provided by PRoot.

## Build

GitHub Actions runs Relay Gateway tests, builds :app:assembleDebug, and publishes the APK as a public prerelease asset on the latest successful main build.
