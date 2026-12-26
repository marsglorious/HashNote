# Build and publish — HashNote

See [`HANDOVER.md`](HANDOVER.md) for the full operations notes.

## Toolchain

| Tool | Path |
|---|---|
| JDK 21 | `/nix/store/m7b7n4qvzy5f9fdy1jlrdi1jghz1psw5-openjdk-headless-21.0.12+2/lib/openjdk` |
| Android SDK | `/home/mars/android-sdk` (`app/local.properties`) |
| Gradle | `app/gradlew` (wrapper) |

There is no Rust toolchain step. The app is Kotlin and Jetpack Compose.

## Commands

```bash
export JAVA_HOME=/nix/store/m7b7n4qvzy5f9fdy1jlrdi1jghz1psw5-openjdk-headless-21.0.12+2/lib/openjdk
export PATH="$JAVA_HOME/bin:$PATH"
cd app
./gradlew testDebugUnitTest verifyPaparazziDebug assembleRelease
```

Release output: `app/app/build/outputs/apk/release/app-release.apk`.

The release build is minified, resource-shrunk, and signed with `app/keystore.properties`. It fails if the keystore file is missing.

## Publish

```bash
scripts/final_export
```

That copies the APK to `/var/www/d/` and writes `hashnote-latest.json` with a URL under `https://georealms.net/d/`. It does not touch `latest.json`.
