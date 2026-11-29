# مِرسال · Mersal

Personal Android file-sharing app (like SHAREit) — send and receive files locally, **no internet, no ads, no accounts**.

## The 4 compatibility layers

1. **Mersal protocol** (TCP 53315) — own fast protocol: UDP discovery + manual IP + 6-digit code, multi-file/folder queues, **resume** via `.part` offsets, **SHA-256 verification** after every transfer.
2. **LocalSend v2 subset** (HTTP, port 53317) — register / prepare-upload / upload / cancel + multicast announcements, so LocalSend apps can exchange files with Mersal on the same network.
3. **No-app web layer** (HTTP, port 53318) — any browser on the same network can upload to the phone and download shared files, protected by a session PIN, with path-traversal sanitization.
4. **Android sharesheet bridge** — Mersal is a share target for any app (SHAREit, Xender, gallery…), and any staged file can be pushed out through the system share sheet into SHAREit / Xender / Quick Share / Bluetooth.

Plus: installed-app APK sharing, transfer history, foreground-service transfers with notification progress, Arabic + English UI in a Shaghal-style structural glass look (glow-orb background, frosted cards, floating glass bottom bar).

SHAREit/Xender/Zapya use closed proprietary protocols; Mersal does not claim in-protocol interop with them — layers 3 and 4 are the honest bridge.

## Build

Pure Kotlin + Android Views, AGP 8.9.3 / Kotlin 2.1.21 / Gradle 9.0.0, minSdk 26, targetSdk 35.
Local: `./run-local-build.sh` (tests + release). CI: see `workflow-ready/build-apk.yml` (paste into `.github/workflows/` via the web UI; signing secrets listed in the file header).

Identity: `com.ahmed.mersal`, version 1.0.0 (code 1). Fixed signing keystore CN=Mersal (kept outside git, in `signing/` locally).
