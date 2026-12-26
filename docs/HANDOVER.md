# HANDOVER — HashNote

Operations manual for the next session. Architecture is in [`OVERVIEW.md`](OVERVIEW.md).

## 1. What this is

Android Markdown notes app. One Jetpack Compose activity, Kotlin only. Notes are plain `.md` files in a folder the user picks. There is no Rust core, no UniFFI, and no cloud sync.

- **Repo:** this checkout (`git@github.com:marsglorious/HashNote.git`). Commands below run from the repo root.
- **Package:** `com.marsglorious.hashnote`
- **Version:** `versionName` / `versionCode` in `app/app/build.gradle.kts` (1.16.0 / 103)
- **Canonical build:** `cd app && ./gradlew`

The repo-root Gradle project exists so an IDE can open the folder. Do not use it as the build entry point. Plugin versions in the root `build.gradle.kts` must match `app/build.gradle.kts`.

## 2. Toolchain

```bash
export JAVA_HOME=/nix/store/m7b7n4qvzy5f9fdy1jlrdi1jghz1psw5-openjdk-headless-21.0.12+2/lib/openjdk
export PATH="$JAVA_HOME/bin:$PATH"
```

`app/local.properties` (gitignored) points `sdk.dir` at `/home/mars/android-sdk`.

Release signing uses `/home/mars/keys/hashnote-release.jks`. Credentials live in gitignored `app/keystore.properties`. A release build fails if that file is missing. It does not fall back to the debug key.

## 3. Build and test

```bash
cd app
./gradlew testDebugUnitTest
./gradlew verifyPaparazziDebug
./gradlew assembleRelease
```

The release APK is `app/app/build/outputs/apk/release/app-release.apk`.

JVM unit tests are the gate. See [`TESTING.md`](TESTING.md) for the Robolectric real-stack tests, the `@KnownBug` marker, Paparazzi, and the on-phone **HashNote Test** app (`./gradlew assembleSelftest`). Paparazzi snapshots cover the main screens and do not need an emulator. There is no `/dev/kvm` on this machine. Instrumented emulator suites were removed.

`recordPaparazziDebug` rewrites goldens under `app/app/src/test/snapshots/`.

## 4. Publish

`scripts/final_export` copies the signed APK to `/var/www/d/hashnote-<version>-<sha>.apk` and `/var/www/d/hashnote.apk`, and writes `/var/www/d/hashnote-latest.json`. It never touches `latest.json`, which is not HashNote's.

Public files are served at `https://georealms.net/d/`. The old `/downloads/` location 301s to the `/d/` index and must not be used in `hashnote-latest.json`. The in-app updater fetches `https://georealms.net/d/hashnote-latest.json`, refuses redirects, and only installs an APK whose URL is `https://georealms.net/d/hashnote-<anything>.apk` (no subfolders).

`deploy.sh` bumps `versionCode`, builds, and publishes. It also creates a git commit. Do not run it unless a version bump and commit are intended.

## 5. Gotchas that are still true

1. Capture `index` into a local before using it inside `runCatching`. Smart-cast does not survive the lambda.
2. Compose BOM stays at 2024.10.01 or newer. Do not downgrade.
3. Do not use Material `Scaffold`. Use `Box` + `windowInsetsPadding(WindowInsets.systemBars)`.
4. `setQuery` updates state synchronously, then launches the search. Wrapping the field update in `launch` scrambles the IME.
5. `openNote` reads the file, then opens the editor. Do not flip to the editor before the read finishes.
6. Trash folder is `Trash/`, not `.Trash/`. Samsung hides dot-directories. Both names are still recognized.
7. The list title is the filename without `.md`. The editor title field renames the file. The body is saved as typed. `mergeWalkNote` must not replace the filename title with a heading from the file.
8. Tags in SQLite are space-joined. A tag cannot contain a space.
9. `repo.write` returns false on failure. Callers report that through `CrashReporter`. Do not ignore it.
10. `AppViewModel` is created the first time a composable reads it.
11. Note file writes go through `NoteRepository`'s mutex (`write`, `rewriteIfChanged`, `setRating`, `renameToMatchTitle`). Do not write note files from a new coroutine that bypasses it.
12. Reader swipe must not autosave while `readerBodyPending` is set. The preview text is not the note.
13. App-private storage holds only rebuildable or disposable data: the settings DataStore (`hashnote_prefs`: notes folder path, pins, sort/list mode, expanded folders, display toggles), the search index `hashnote.db` (rebuilt from the files), and crash/order logs. Everything that belongs to a note (text, tags, rating, trash in `Trash/`, images in `attachments/`) lives in the notes folder. Keep it that way.
14. The first launch on a notes folder only reads and indexes it. The background passes that rewrite notes (quote tags, shape tags) are skipped until the folder has been indexed once (`PREF_INDEXED_FOLDER`). Opening and closing a note without edits never writes it.
15. Crash and order logs stay in app-private storage. They must not include note titles or file paths, and `android:allowBackup` stays false.
16. Markdown images are resolved under the note's parent directory. Absolute paths and `..` escapes are rejected.

## 6. Adding a screen

1. Add a value to `Screen` in `AppViewModel.kt`.
2. Add open and close methods on `AppViewModel`.
3. Put the composable in `ui/list/` or `ui/editor/`. Prefer a presentational function that takes state and lambdas so Paparazzi can snapshot it.
4. Route it from `MainActivity`.

## 7. If the build breaks

- `keystore.properties` missing: release signing is supposed to fail. Debug builds do not need it.
- Gradle daemon stuck: `cd app && ./gradlew --stop`, then retry.
- Nix JDK path gone after garbage collection: find the current JDK with `ls -d /nix/store/*openjdk-headless-21*/lib/openjdk` and update `JAVA_HOME` in `deploy.sh` and this file.
- Installer refuses the APK: `versionCode` was not bumped. Android rejects a same-code update.
