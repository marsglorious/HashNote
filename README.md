# HashNote

A dark-themed Android Markdown note-taking app (Kotlin, Jetpack Compose). Notes live as plain `.md` files in a folder you choose; a SQLite index makes search fast and is rebuilt from the files.

**Current version:** see `versionName` in `app/app/build.gradle.kts`.

> **Build entry point:** `cd app && ./gradlew assembleRelease`

## Documentation

| Doc | Purpose |
|---|---|
| [`docs/PLAN.md`](docs/PLAN.md) | **How the app works**: who owns the text, the one save path, the one search, file names, tags, classes |
| [`docs/HANDOVER.md`](docs/HANDOVER.md) | Toolchain, build, publish, rules that are easy to break |
| [`docs/TESTING.md`](docs/TESTING.md) | The test layers and the phone test app |

## Layout

```
app/          Android Gradle project (Kotlin + Jetpack Compose)
  app/        Gradle module root (canonical build: cd app && ./gradlew)
docs/         PLAN, HANDOVER, TESTING
scripts/      final_export (publish APK to /var/www/d/)
```

## Quick build

```bash
export JAVA_HOME=$(ls -d /nix/store/*openjdk-headless-21*/lib/openjdk | head -1)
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

## Automatic checks

Every push to `main` and every pull request runs [`.github/workflows/android.yml`](.github/workflows/android.yml) on GitHub Actions. You can also start it by hand with **Run workflow** on the repo's Actions tab. It:

1. runs all unit tests (including Robolectric) and checks every Paparazzi screenshot against `app/app/src/test/snapshots/`,
2. builds a **debug** APK and attaches it to the run as `hashnote-debug-TEST-BUILD-not-for-release`,
3. attaches the test reports and screenshot differences if anything fails.

The results are on the [Actions page](https://github.com/marsglorious/HashNote/actions). A green tick next to a commit means everything passed.

GitHub never sees the release key. The CI APK is a test build signed with a throwaway debug key, so it installs as a separate app from HashNote. Signed releases are still built on the server, using `app/keystore.properties`. Debug builds and tests need neither that file nor `local.properties`.
