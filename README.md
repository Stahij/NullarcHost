# NullarcHost

Offline-first Android PaaS and local VPS manager.

## Current implementation

- Milestone 1: Kotlin, Jetpack Compose Material 3, Room persistence, foreground hosting service, device CPU/RAM overview, and debug APK CI.
- Milestone 2: public GitHub ZIP archive download, local manifest inspection, stack/command/port detection, .env.example parsing, editable deployment configuration, JSON sharing/import through Android Sharesheet, and optional JNI bridge for llama.cpp.
- Milestone 3 initial runtime: ARM64 PRoot bootstrap, checksum-verified Alpine minirootfs, project process execution, and per-project logs.

## Runtime boundaries

The runtime installer targets ARM64 Android devices. It downloads a portable PRoot executable and Alpine 3.25.0 minirootfs; the Alpine archive is checked against its published SHA-256 checksum. Project commands execute inside Alpine through PRoot, not Docker or a kernel container. Port forwarding and public ingress are not implemented yet.

## Build

GitHub Actions runs :app:assembleDebug on pushes to main and uploads app-debug.apk as an artifact.

## Runtime boundaries

Repository inspection currently supports public GitHub repositories and performs archive extraction locally. The JNI bridge is an integration seam: without the native llama.cpp library and a GGUF model, the deterministic offline analyzer is used. Dockerfile detection is informational; Docker execution is not provided by PRoot.


## Доступ из локальной сети

NullarcHost передаёт процессам проекта `HOST=0.0.0.0`, `BIND_ADDRESS=0.0.0.0`, `PORT`, `FLASK_RUN_HOST` и `FLASK_RUN_PORT`. На экране серверов отображается IPv4-адрес Android-устройства и URL проекта для других устройств в той же Wi-Fi/LAN сети. Устройство-хост и клиент должны находиться в одной сети; роутер должен разрешать обмен между клиентами. Команда запуска или конфигурация конкретного фреймворка может переопределять эти переменные: если приложение явно привязывается к `127.0.0.1`, его команду запуска нужно изменить на bind `0.0.0.0`. Это не открывает порт в интернете и не создаёт внешний туннель.
