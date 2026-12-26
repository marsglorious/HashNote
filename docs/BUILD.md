# Build and publish — BlackNote

See [`HANDOVER.md`](HANDOVER.md) for the full operations notes.

## Toolchain

| Tool | Path |
|---|---|
| JDK 17 | `/nix/store/q6zvjlnhypm88y989l8fq0hjqrz9agda-openjdk-17.0.20+2/lib/openjdk` |
| Android SDK | `/home/mars/.cache/blacknote-android-sdk` (`app/local.properties`) |
| Gradle | `app/gradlew` (wrapper) |

There is no Rust toolchain step. The app is Kotlin and Jetpack Compose.

## Commands

```bash
export JAVA_HOME=/nix/store/q6zvjlnhypm88y989l8fq0hjqrz9agda-openjdk-17.0.20+2/lib/openjdk
export PATH="$JAVA_HOME/bin:$PATH"
cd /home/mars/BlackNote/app
./gradlew testDebugUnitTest verifyPaparazziDebug assembleRelease
```

Release output: `app/app/build/outputs/apk/release/app-release.apk`.

The release build is minified, resource-shrunk, and signed with `app/keystore.properties`. It fails if the keystore file is missing.

## Publish

```bash
/home/mars/BlackNote/scripts/final_export
```

That copies the APK to `/var/www/d/` and writes `latest.json` with a URL under `https://georealms.net/d/`.
