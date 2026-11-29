# Mersal «مِرسال» v1.0.0 — BUILD REPORT (local build, 2026-11-29)

**Result: BUILD SUCCESSFUL — tests 34/34 — final signed APK delivered at `~/workspace/mersal-app/Mersal-v1.0.0.apk`.**
No GitHub upload was attempted (per instructions — the repo does not exist yet; that step comes later with Ahmed present).

## Identity — verified FROM THE APK ITSELF (aapt + apksigner, checklist §و)

| Item | Value |
|---|---|
| applicationId | `com.ahmed.mersal` |
| versionName / versionCode | `1.0.0` / `1` |
| minSdk / targetSdk / compileSdk | 26 / 35 / 35 |
| Final APK | `Mersal-v1.0.0.apk` — **1,836,748 bytes** |
| Final APK file SHA-256 | `2691898fdf28a856b1aaabdd149ff687e379e66a62cd6a778599ca35c00242ed` |
| Signing cert SHA-256 | `7C:EE:E5:89:6C:E8:96:F1:A4:AC:98:23:25:62:D8:D6:69:31:EF:19:29:1B:78:7F:7D:B1:B6:07:90:9E:E1:95` (matches the fixed keystore exactly) |
| Signature schemes | v2 = true, v3 = true, v1 = false — judged by the checklist's reference-profile rule (minSdk ≥ 24 manual apksigner output; identical profile to the accepted Shaghal/Miftah files). **Not** chased to "v1: true". |
| zipalign | pre-sign `-c -p 4096` OK; final `-c 4` OK (checklist rule) |
| ZIP integrity | `unzip -t` clean; **0 native libs** (nothing to strip) |
| Permissions in APK | INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE, NEARBY_WIFI_DEVICES, ACCESS_FINE_LOCATION (maxSdkVersion 32), FOREGROUND_SERVICE, POST_NOTIFICATIONS, QUERY_ALL_PACKAGES (+ androidx.core's DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION). **No storage permission, no MANAGE_EXTERNAL_STORAGE** — file access is SAF-only. No ads, no analytics. |

## Tool versions (pinned, checklist §ب)

Gradle 9.0.0 · AGP 8.9.3 · Kotlin 2.1.21 · JDK 17 (local) · build-tools 35.0.0 (zipalign/apksigner/aapt) · junit 4.13.2 (test only) · androidx.core 1.16.0 (the ONLY AndroidX dep — FileProvider only; verified present in a local Gradle cache before adoption, then downloaded fresh into the project Gradle home during this build).
Build mode per checklist: `--no-daemon`, `org.gradle.daemon=false`, kotlin in-process, `-Xmx1536m`, `--max-workers=2`. Final clean build: **8m 18s, tests + assembleRelease green**.

## Tests — 34/34 passing

MiniJson 4 · HashUtil 2 (known SHA-256 vectors + prefix hashing) · Sanitize 5 (traversal/drive/absolute rejection, resolve-under-root) · Resume 1 (offset rules incl. corrupt-.part restart) · TransferState 2 · Protocol 5 (frame encode/decode, FileHeader round-trip + traversal rejection, raw framing with resume skip) · LocalSend DTO/session 5 (device/file DTO round-trips, prepare-request parse, token validity, cancel) · Multipart 2 · HistoryStore 2 (persistence, corrupt-file tolerance) · DiscoveryCodec 3 · **EngineLoopback 3 — a real TransferServer↔TransferClient session over localhost TCP: full transfer verifies, a transfer resumed from a 60,000-byte pre-seeded .part verifies byte-for-byte, and a wrong 6-digit code is rejected with nothing received.**

## Features — what v1 actually does (no dead buttons)

1. **Mersal protocol (core)** — TCP 53315, line-JSON control + raw file bytes on one connection; UDP broadcast discovery (53316) + discovered-peer list + manual IP + 6-digit code handshake; send queue of files/folders (SAF tree walk preserving relative paths) with per-file + overall progress, cancel, **resume from .part offsets**, **SHA-256 verify** before the receiver publishes; receiver asks the user (accept/reject dialog) for every incoming session.
2. **LocalSend v2 subset** — see exact scope below.
3. **Web layer** — HTTP 53318: PIN-gated page (cookie or ?pin=), browser upload (multipart, parsed by hand, unit-tested) published like any received file, download list = files the user explicitly copies into the web share folder from the History screen; all names sanitized, downloads resolve strictly inside the share folder.
4. **Sharesheet bridge** — Mersal is a share target for ACTION_SEND / SEND_MULTIPLE `*/*` (files from SHAREit/Xender/gallery land in the Send screen's staged list); every staged file has a ↗ button that pushes it out through the system sharesheet (FileProvider content URI for plain files/APKs) into SHAREit/Xender/Quick Share/Bluetooth.
5. **Installed-apps sharing** — user-installed apps list; the APK is staged and sent through the same engine (or shared out).
6. **History** — JSON-file store (no Room): direction, peer, file, size, date, status, protocol, saved path; received files publish to the user's SAF folder if chosen, else MediaStore `Download/Mersal` (API 29+), else the app-private received folder (API 26–28 fallback).
7. **UI** — Arabic + English string sets, both complete. 4 screens (Send / Receive / Transfers / History+Settings) — see design note.
8. **Foreground service** — owns all receive engines; notification shows live progress; transfers continue with the screen off. Receiving can be toggled off on the Receive screen.

## DESIGN (Ahmed's explicit lock, 2026-11-29 ~21:57) — structural glass, Shaghal language

Not a token restyle: **(1)** glow-orb background layer on every screen (`bg_glow.xml` / `bg_glow_light.xml` — layered radial glow blobs in Shaghal's glass colors #0A84FF / #5E5CE6 / #BF5AF2 / #64D2FF over a deep #070B16 base, light variant included); **(2)** frosted-glass drawables for every card and capsule — translucent fill, 1dp bright edge stroke, 24dp card radii, pill capsules; **(3)** FLOATING glass bottom bar (16dp side / 12dp bottom margins, 28dp radius, near-opaque frosted fill) — not edge-to-edge; **(4)** iOS large-title headers (30sp bold) + capsule buttons + generous spacing. Dialogs are system AlertDialogs (they inherit the app theme but are not themselves glass — noted honestly). Frosting is simulated surfaces, as with Shaghal/VidLoader: true blur-behind is not guaranteed across OEMs; the on-device visual verdict is Ahmed's.

## LocalSend layer — EXACT tested scope (never more than this)

Implemented: DTOs matching the public LocalSend v2 API shapes; server endpoints on TCP 53317 — `GET /api/localsend/v2/info`, `POST register`, `POST prepare-upload` (session + per-file tokens, user approval, 204/403 semantics), `POST upload` (token-checked, streamed to staging, published, history), `POST cancel`; client register → prepare-upload → per-file upload → cancel-on-cancel; UDP multicast announcements on 224.0.0.167:53317 (send + receive, peers appear in the Send list). **Unit-tested**: DTO round-trips, prepare-request parsing, session/token logic.
**Limits, honestly**: this is the **HTTP** mode only. LocalSend's default is HTTPS with a self-signed certificate whose fingerprint travels in announcements; full HTTPS interop needs certificate generation + fingerprint pinning and is **not** in v1. A real LocalSend app can reach Mersal when it targets the HTTP endpoint Mersal announces (`protocol="http"`); two-device interop against a real LocalSend install was **not** testable on this VM and remains Ahmed's on-device verification step. The Mersal↔Mersal path (layer 1) is fully loopback-tested end to end.

## APK-ERROR-CHECKLIST — signed item by item

### (أ) Packages & code-time rules
- [x] No jcenter anywhere (grep over all build files: 0 hits). No Flutter plugins (pure Kotlin project — plugin audit N/A). Dependencies recorded: androidx.core 1.16.0 (FileProvider only, cache-verified first), junit 4.13.2 test-only, Kotlin stdlib 2.1.21.
- [x] SDK/API calls verified by compilation: the full app compiles against the real android-35 platform + androidx.core 1.16.0 AAR in this build (no remembered-API failures; first clean-config compile passed).
- [x] Bottom navigation: **4 tabs** (custom glass bar; hard cap respected — Miftah rule).
- [x] Theme attributes checked against the framework Material theme actually used; **no dotted style names** (styles are `AppTheme`/`AppThemeLight`, both with explicit parents) — MawScan rule N/A by construction.
### (ب) Local project integrity
- [x] Complete change set assembled locally first (23 Kotlin files + 41 source files total), every referenced function/string/resource present — proven by the green build + green resource linking.
- [x] Gradle scripts reviewed (Kotlin DSL only, no legacy Groovy plugin blocks); `repositoriesMode = PREFER_SETTINGS`; no `afterEvaluate` anywhere; scaffold versions pinned (above); workflow YAML parsed/verified locally (python yaml load — see §د).
- [x] Manifest reviewed line by line: permissions minimal & honest (list above); foreground service declared; share intent filters `*/*`; FileProvider configured.
- [x] VM build settings: `--no-daemon` + daemon=false + in-process Kotlin + Xmx1536m + max-workers=2 (MangaReader rule).
### (ج) Signing & secrets
- [x] Fixed keystore created ONCE for Mersal: `signing/mersal.keystore`, CN=Mersal, RSA 2048, validity 2026-11-29 → 2056-11-21. Cert SHA-256 above.
- [x] Passwords proven, not assumed: a Java `getKey` test loaded the keystore and retrieved the key with the recorded key password (result: OK, RSA). Key password == store password for this PKCS12 store — recorded in `signing/notes.txt`.
- [x] Keystore + passwords live ONLY in `signing/` and root `keystore.properties` — both excluded by `.gitignore` (`signing/`, `*.keystore`, `keystore.properties`). CI secret values prepared in `signing/ci-secrets-for-github.txt` (local only).
- [x] Reminder for Ahmed (also in signing notes): keep a copy of the keystore + passwords OUTSIDE this machine.
### (د) Upload & workflow
- [x] NO upload attempted (task scope: local only; repo does not exist yet). Ready-to-paste workflow written to `workflow-ready/build-apk.yml` (NOT under `.github/`), mirroring the Huroof workflow with Mersal identity + the four secret names; trigger paths cover `app/**` + root Gradle files; YAML verified by local parse.
### (هـ) Build & error-log reading — incidents this build
- [x] Attempt 1 failed at `:app:checkDebugAarMetadata`: PKIX on dl.google.com for two **uncached** androidx transitive POMs. First diagnosis followed the checklist: the reused vidloader GRADLE_USER_HOME carries its own `gradle.properties` pinning a **stale custom truststore + rotated proxy credentials** (the VidLoader incident verbatim) — that home was abandoned, not patched.
- [x] Attempt 2 (same stale home + current CA imported into JDK17 cacerts under new alias `hatch-egress-cur`, fingerprint 64:8B:F3… matched on disk): still PKIX — confirming the stale truststore pinning inside that gradle home, not the JDK, was decisive.
- [x] Attempt 3: clean project-local GRADLE_USER_HOME + JAVA_TOOL_OPTIONS (preferIPv4Stack + proxy props extracted from $https_proxy at runtime, never written to a file) + current egress CA in JDK cacerts → **all dependencies downloaded, BUILD SUCCESSFUL 8m18s**. Fix applied to `run-local-build.sh` permanently with the reasoning in comments.
- [x] No lint failures; no daemon deaths this build.
### (و) Post-build identity verification
- [x] aapt badging FROM the final APK: `com.ahmed.mersal`, 1.0.0/1, minSdk 26, targetSdk 35 (table above). No upstream applicationId exists (greenfield app). Cert fingerprint matches the fixed keystore. `unzip -t` clean. Post-build work done inside `~/workspace` (`build-verify/`), never /tmp. zipalign judged by the reference-profile rule (pre-sign 4096 OK; final `-c 4` OK; v1=false expected at minSdk 26 with manual apksigner, same profile as accepted Shaghal/Miftah files).
### (ز) Post-install
- [x] First delivery = fresh install (no previous version), single universal APK (no native libs → no split/ABI risk on XOS), signed with the fixed key via the manual zipalign→apksigner v1+v2+v3 recipe. On-device install + glass verdict + LocalSend interop test are Ahmed's steps.

## Known limits / honest cuts in v1

- LocalSend: HTTP subset only (see scope section). No HTTPS/pinning.
- Mersal discovery is UDP broadcast on the local subnet; across some hotspot/client-isolation setups discovery may not see the peer — manual IP + code always works and is in the UI.
- Web layer holds upload bodies in memory (cap 512 MB per request) — everyday files fine; giant files should use the Mersal protocol.
- Received-file publish on API 26–28 without a SAF folder falls back to the app-private folder (shown in History), because v1 deliberately requests no storage permission.
- AlertDialogs are system-styled, not glass (all four main screens are fully glass-structured).

## Files

Source: `~/workspace/mersal-app/` (app/, build.gradle.kts, settings.gradle.kts, gradle.properties, run-local-build.sh, workflow-ready/build-apk.yml, README.md) · APK: `~/workspace/mersal-app/Mersal-v1.0.0.apk` · Signing (git-excluded): `~/workspace/mersal-app/signing/` · Next step (with Ahmed present): create the empty GitHub repo via web UI, add the 4 secrets from `signing/ci-secrets-for-github.txt`, paste the workflow, upload source in grouped batches, publish Release v1.0.0 with this APK.

---

# v1.0.1 — launch-crash fix (2026-11-29)

**Result: BUILD SUCCESSFUL — tests 36/36 — final signed APK at `~/workspace/mersal-app/Mersal-v1.0.1.apk`.** Local work only; GitHub upload/release is the parent step with Ahmed present.

## The crash (evidence)

Ahmed's screen recording (Infinix, Android 14): tap the Mersal icon → system splash (icon on black) for ~1s → straight back to the launcher, on **every** launch. No UI ever renders, no crash dialog. The installed file was the exact GitHub-release APK (1,836,748 bytes, identity-verified), so packaging/install corruption was excluded first — this was a code-path death at startup.

## Root cause (confirmed in source before fixing)

`TransferService` was declared in the manifest with **no `android:foregroundServiceType`**, no `FOREGROUND_SERVICE_DATA_SYNC` permission existed, and `TransferService.onCreate` called the 2-arg `startForeground(NOTIF_ID, notification)`. With targetSdk 35 on Android 14+, `startForeground` without a declared+passed type throws **`MissingForegroundServiceTypeException`**, killing the whole process. The trigger is on the launch path itself: `MainActivity.onCreate` ends with `AppCore.startService()` because receiving is ON by default (`receiving_enabled` defaults to true). Same class of bug as the Miftah bottom-nav crash: a platform hard rule that unit tests cannot execute — v1.0.0 shipped with 34/34 tests green and still died in the first second.

## Launch-path audit (whole path re-checked for the same class — API 34/35 runtime killers)

- **FGS rules** — the missing type was the ONLY violation: `startForegroundService` is called only from foreground contexts (MainActivity.onCreate, the receive toggle, UI send actions); the service calls `startForeground` immediately in its own `onCreate` (inside the ~5s window); notification channel is created first; small icon exists; this is the app's only service.
- **Runtime permissions** — `POST_NOTIFICATIONS` is requested only on API 33+, wrapped in try/catch; no other runtime permission is requested on the launch path (file access is SAF-only, discovery permissions are install-time declarations).
- **Exported components (API 31+ rule)** — MainActivity `exported=true` (launcher), ShareReceiverActivity `exported=true` (SEND/SEND_MULTIPLE filters), TransferService `exported=false`, FileProvider `exported=false` — all explicit, all compliant.
- **Receivers** — the app registers no BroadcastReceiver at all → no `RECEIVER_EXPORTED` exposure.
- **PendingIntent** — already uses `FLAG_IMMUTABLE`. **Typed `getParcelableExtra` overloads** in ShareReceiverActivity are API-33-guarded with deprecated fallbacks (and are not on the launch path anyway).
- Nothing else was changed: the audit found no second killer, and no speculative fixes were applied.

## The fix (3 changes + 1 guard)

1. `AndroidManifest.xml` — `<service .TransferService>` gained `android:foregroundServiceType="dataSync"`; added `<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />`.
2. `TransferService.onCreate` — on API 29+ calls `startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)`; the 2-arg call is kept below 29.
3. `app/build.gradle.kts` — versionCode 1 → **2**, versionName "1.0.0" → **"1.0.1"**.
4. **Regression guard** — new `ManifestGuardTest` (2 tests) statically reads `src/main/AndroidManifest.xml` and asserts the service declares `foregroundServiceType="dataSync"` and the manifest declares the DATA_SYNC permission. If either is ever removed, the test suite fails before an APK ships.

## Build & verification

- `bash run-local-build.sh` (project path, proxy/CA workarounds baked in): first run failed only on a Kotlin compile error inside the new test itself (elvis/`fail()` typing) — rewritten plainly, second run **BUILD SUCCESSFUL in 1m 41s**.
- **Tests: 36/36 passing** (34 v1.0.0 tests + 2 ManifestGuard), 0 failures/errors/skipped, per the JUnit XML reports.
- Repackaged with the exact v1.0.0 XOS recipe: AGP `app-release.apk` → `zipalign -p 4096` (pre-sign check OK) → manual `apksigner sign` with the SAME fixed keystore (`signing/mersal.keystore`, CN=Mersal), v1+v2+v3 enabled.
- Verified FROM THE FINAL APK: applicationId `com.ahmed.mersal`, **versionName 1.0.1 / versionCode 2**, minSdk 26 / targetSdk 35; signer cert SHA-256 `7C:EE:E5:89:6C:E8:96:F1:A4:AC:98:23:25:62:D8:D6:69:31:EF:19:29:1B:78:7F:7D:B1:B6:07:90:9E:E1:95` — **identical to v1.0.0**, so it installs over v1.0.0; signature profile v2=true, v3=true, v1=false (same reference profile as v1.0.0, per checklist rule — not chased); `aapt dump xmltree` on the final APK shows `android:foregroundServiceType=(0x1)` (= dataSync) on TransferService and the APK's permission list includes `FOREGROUND_SERVICE_DATA_SYNC`; `zipalign -c 4` OK; `unzip -t` clean.
- **Final APK: `Mersal-v1.0.1.apk` — 1,836,748 bytes** (same byte count as v1.0.0 by packaging coincidence — the SHA differs, badging verified), **file SHA-256 `a3b0fa10320936d0cf487b719d7f23088cbdbe7d5fe99c30725663f0b7fc5f03`**.

## Checklist update

The incident was appended to `~/workspace/custom-skills/github_android_apk_builds/APK-ERROR-CHECKLIST.md` §(ز) as a rule + incident + date (Mersal v1.0.0, 2026-11-29), per the checklist's own living-document rule.

**On-device verdict is Ahmed's step**: install v1.0.1 over v1.0.0 and confirm the app opens to the Send screen and the receiving notification appears.
