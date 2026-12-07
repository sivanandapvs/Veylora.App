# Veylora Build Report (`.kts` + `local.properties` + Release Keystore)

Generated after all Phase 1–11 code integration, test fixes, and `local.properties` updates on branch `feature/ott-home-upstream-sync`.

## Build Configuration Summary

- **Primary Build Script**: [app/build.gradle.kts](file:///c:/Users/Pvs%20Sivananda/Documents/GitHub/Veylora.App/app/build.gradle.kts)
- **Application Identity**: `applicationId = "app.veylora.player"`, `namespace = "com.tmplayer"`
- **App Label**: `Veylora` (touch launcher & Android TV Leanback launcher on `com.tmplayer.MainActivity`)
- **Version**: `versionName = "1.28.1"`, `versionCode = 1280199`
- **SDK Levels**: `minSdk = 23`, `targetSdk = 35`, `compileSdk = 37`
- **Release Optimization**: `isMinifyEnabled = true`, `isShrinkResources = true` (R8 + binary resource shrinking + Baseline Profiles for API 28–30 and 31+)
- **Locale Filter**: `en` only (`androidResources.localeFilters += listOf("en")`)
- **Native ABIs Packaged (`releaseAbis`)**: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`

## Credential & `BuildConfig` Injection Status (`local.properties`)

Verified against generated `app/build/generated/source/buildConfig/release/com/tmplayer/BuildConfig.java` and `.../debug/com/tmplayer/BuildConfig.java` (values redacted):

| Field | Configured in Build (`Debug` & `Release`) | Source |
|---|---|---|
| `TG_API_ID` | **Yes** (non-zero integer) | `local.properties` |
| `TG_API_HASH` | **Yes** (32-char hex string present) | `local.properties` |
| `SENTRY_DSN` | Empty (`false`) | Not set in `local.properties` / env |
| `OPENSUBTITLES_API_KEY` | Empty (`false`) | Not set in `local.properties` / env |
| `MSONE_GATEWAY_KEY` | Empty (`false`) | Not set in `local.properties` / env |
| `TMDB_API_KEY` | Empty (`false`) | Not set in `local.properties` / env |
| `OMDB_API_KEY` | Empty (`false`) | Not set in `local.properties` / env |

## Gradle Build Commands & Notes

- **Tasks Executed**:
  - `:app:assembleDebug`
  - `:app:assembleRelease -x uploadSentryProguardMappingsRelease`
- **Sentry Task Note**: `autoUploadProguardMapping` is `false` (no `SENTRY_AUTH_TOKEN`), and `:app:packageRelease` / `:app:assembleRelease` succeed cleanly. When invoked without `-x uploadSentryProguardMappingsRelease`, Sentry's Gradle plugin fails attempting to shell-execute an unquoted path under `C:\Users\Pvs Sivananda\...`. Excluding that upload task allows clean Windows builds without modifying `app/build.gradle.kts`.
- **FFmpeg NextLib Note**: Built with Maven Central `nextlib-media3ext` (`build/media3ext/nextlib-media3ext-*.aar` is not prebuilt in this checkout).

## Verified APK Artifacts

| Artifact | Path | Size (Bytes) | SHA-256 |
|---|---|---|---|
| **Debug APK** | [app-debug.apk](file:///c:/Users/Pvs%20Sivananda/Documents/GitHub/Veylora.App/app/build/outputs/apk/debug/app-debug.apk) | `91,791,257` (~87.54 MiB) | `DEC1861773947BF16B39AC29B91BFF3A849189854C3CAD68CC0AE042A1B02125` |
| **Signed Release APK** | [app-release.apk](file:///c:/Users/Pvs%20Sivananda/Documents/GitHub/Veylora.App/app/build/outputs/apk/release/app-release.apk) | `61,423,400` (~58.58 MiB) | `1CF5BA679173DA2607AE2E01411F31EB1A3FE784E4298EB2DAA58922C830C4D0` |

## Cryptographic Signature & Manifest Verification (`apksigner` / `aapt2`)

- **Release APK Signature (`keystore.properties` / `veylora-release.jks`)**:
  - `apksigner verify`: **Verifies**
  - Scheme v1 (JAR): `true`
  - Scheme v2 (APK Signature v2): `true`
  - Signer #1 DN: `CN=Sivananda   Pvs, OU=None, O=None, L=N Vijayawada, ST=Vijayawada, C=IN`
  - Key Algorithm: `RSA`, 4096 bits
  - Certificate SHA-256 Digest: `47ec74c1e74f410b8a1cd01d9e5b76926291ef08e06351beb4ac03ae8a8c6eb0`
- **Debug APK Signature**:
  - `apksigner verify`: **Verifies** (v1 `true`, v2 `true`, `C=US, O=Android, CN=Android Debug`, RSA 2048 bits)
- **`aapt2 dump badging` (`app-release.apk`)**:
  - `package: name='app.veylora.player' versionCode='1280199' versionName='1.28.1'`
  - `application-label:'Veylora'`
  - `launchable-activity: name='com.tmplayer.MainActivity'`
  - `leanback-launchable-activity: name='com.tmplayer.MainActivity'`
