# NullarcHost

Offline-first Android PaaS and local VPS manager.

## Current implementation

- Milestone 1: Kotlin, Jetpack Compose Material 3, Room persistence, foreground hosting service, device CPU/RAM overview, and debug APK CI.
- Milestone 2: public GitHub ZIP archive download, local manifest inspection, stack/command/port detection, .env.example parsing, editable deployment configuration, JSON sharing/import through Android Sharesheet, and optional JNI bridge for llama.cpp.
- Milestone 3: PRoot Linux runtime and real project process management.

## Build

GitHub Actions runs :app:assembleDebug on pushes to main and uploads app-debug.apk as an artifact.

## Runtime boundaries

Repository inspection currently supports public GitHub repositories and performs archive extraction locally. The JNI bridge is an integration seam: without the native llama.cpp library and a GGUF model, the deterministic offline analyzer is used. Dockerfile detection is informational; Docker execution is not provided by PRoot.
