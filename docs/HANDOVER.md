# HANDOVER — HashNote

Operations manual. How the app works (who owns the text, the one save path, the one search,
file naming, tags, which class does what) is in [`PLAN.md`](PLAN.md). Tests: [`TESTING.md`](TESTING.md).

## 1. What this is

Android Markdown notes app. One Jetpack Compose activity, Kotlin only. Notes are plain `.md` files in a
folder the user picks; the app reads and writes them directly (all-files access). No cloud, no account.

- **Repo:** `git@github.com:marsglorious/HashNote.git`
- **Package:** `com.marsglorious.hashnote`
- **Version:** `versionName` / `versionCode` in `app/app/build.gradle.kts`
- **Build:** the Gradle project is `app/` (`cd app && ./gradlew …`). There is no root Gradle project.

## 2. Toolchain

```bash
export JAVA_HOME=$(ls -d /nix/store/*openjdk-headless-21*/lib/openjdk | head -1)
```

`app/local.properties` (gitignored) points `sdk.dir` at the Android SDK. Release signing uses
`/home/mars/keys/hashnote-release.jks` with credentials in gitignored `app/keystore.properties`.
A release or selftest build fails without that file; it never falls back to the debug key.

## 3. Build and test

```bash
cd app
./gradlew testDebugUnitTest verifyPaparazziDebug   # the gate (also run by GitHub Actions)
./gradlew assembleRelease                          # app/app/build/outputs/apk/release/app-release.apk
./gradlew assembleSelftest                         # the phone test app, see TESTING.md
```

`recordPaparazziDebug` rewrites the screenshots in `app/app/src/test/snapshots/`; look at them first.

## 4. Publish

`scripts/final_export` copies the signed release APK to `/var/www/d/hashnote-<version>-<sha>.apk` and
`/var/www/d/hashnote.apk`, and writes `/var/www/d/hashnote-latest.json` (which makes every phone offer the
update). Copy by hand instead when the update must not be offered yet. Never touch `latest.json`; it is not HashNote's.

Files are served at `https://georealms.net/d/`. The updater (`update/Updater.kt`) reads
`hashnote-latest.json` over HTTPS, refuses redirects, and only installs `https://georealms.net/d/hashnote.apk` or
`hashnote-*.apk` (one plain file name, no `%`-encoding). Bump `versionCode` for every release.

## 5. Rules that are easy to break

1. Every note-file change goes through `NoteRepository` (one lock, index kept in step). Never write a note elsewhere.
2. Nothing may overwrite a file: use `FileStore.moveNoClobber` / `copyNoClobber`.
3. The open note is saved only by `AppViewModel.persist` (PLAN §2). It compares with what is on disk.
4. The app never rewrites notes by itself. No start-up passes. Automatic tags touch only the last tag line, only on leaving an edited note.
5. One search rule (`NoteSearch`), one hashtag pattern (`Hashtags`), one preview rule (`previewOf`). Do not add another.
6. Ordinary problems go to `UiState.message`. `CrashReporter` is for real crashes; its log must not hold titles or paths.
7. `setQuery` updates the field synchronously, then searches. Launching the field update scrambles the IME.
8. `openNote` waits for any save of that note, reads the file, then opens the editor.
9. Trash is `Trash/` (Samsung hides dot folders); `.Trash/` is still recognised.
10. The list title is the file name without `.md`. Renaming the title renames the file (on autosave too).
11. App-private storage holds only rebuildable data: settings DataStore `hashnote_prefs` (folder, pins, sort,
    list mode, expanded folders, toggles), `hashnote.db` (index, rebuilt from the files) and the crash log.
    Keep the DataStore name and keys: pins and settings must survive upgrades.
12. Markdown images resolve under the note's folder; absolute paths and `..` are rejected. `allowBackup` stays false.
13. No Material `Scaffold`: use `Box` + `windowInsetsPadding(WindowInsets.systemBars)`. Compose BOM stays ≥ 2024.10.01.

## 6. If the build breaks

- `keystore.properties` missing: release signing is supposed to fail. Debug builds and tests do not need it.
- Gradle daemon stuck: `cd app && ./gradlew --stop`, then retry.
- JDK path gone after a Nix garbage collection: the `ls -d` above finds the current one.
- Installer refuses the APK: `versionCode` was not bumped.
- `git` cannot write objects: some `.git/objects` folders are owned by root. Fix with
  `chown -R mars:users .git` as root; meanwhile commits were made with a small wrapper that writes objects to a temp dir and packs them.
