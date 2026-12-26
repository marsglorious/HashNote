# HashNote

A dark-themed Android Markdown note-taking app. Compose UI with a Kotlin core for parsing, format toggling, and SQLite search. Notes live as plain `.md` files in a user-chosen folder.

**Current version:** see `versionName` in `app/app/build.gradle.kts`.

> **Build entry point:** `cd app && ./gradlew assembleRelease`

## Documentation

| Doc | Purpose |
|---|---|
| [`docs/HANDOVER.md`](docs/HANDOVER.md) | **Start here** if you're a new maintainer or AI session — toolchain paths, build matrix, gotchas, recipes |
| [`docs/OVERVIEW.md`](docs/OVERVIEW.md) | Full architecture, data flow, decisions log, release history |
| [`docs/BUILD.md`](docs/BUILD.md) | Build and publish steps |

## Layout

```
app/          Android Gradle project (Kotlin + Jetpack Compose)
  app/        Gradle module root (canonical build: cd app && ./gradlew)
docs/         HANDOVER, OVERVIEW, BUILD
scripts/      final_export (publish APK to /var/www/d/)
deploy.sh     Bump version + build + publish in one step
```

## Quick build

```bash
export JAVA_HOME=/nix/store/m7b7n4qvzy5f9fdy1jlrdi1jghz1psw5-openjdk-headless-21.0.12+2/lib/openjdk
cd app
./gradlew testDebugUnitTest verifyPaparazziDebug assembleRelease
```

The release APK will be at `app/app/build/outputs/apk/release/app-release.apk`.  
To publish: `./scripts/final_export` (copies to `/var/www/d/`, URL `https://georealms.net/d/`).

## Tests

```bash
cd app
./gradlew testDebugUnitTest          # JVM unit tests
./gradlew verifyPaparazziDebug       # Paparazzi snapshot tests
./gradlew recordPaparazziDebug       # Update snapshots
```
