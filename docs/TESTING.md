# Testing HashNote

Three layers. None needs an emulator (this server has no KVM).

| Layer | Where | Runs | What |
|---|---|---|---|
| Robolectric | `app/app/src/test/.../real/` | `./gradlew testDebugUnitTest` | Real files in a temp folder, real SQLite `SearchIndex`, real `NoteRepository`, real `AppViewModel`. Saving, searching, features, settings, scaling. |
| Paparazzi | `app/app/src/test/.../ui/ScreenSnapshotTest.kt` | `./gradlew verifyPaparazziDebug` (`recordPaparazziDebug` to rewrite goldens) | Every screen, dialog, banner and toolbar in its states, plus large font, small phone and landscape. |
| On the phone | `app/app/src/selftest/` | Install **HashNote Test**, tap **Run tests** | Same app code on real phone storage and Android's SQLite, real screens driven with injected touches and keys, rotation, timings at 100/1000/5000 notes. |

Toolchain: JDK 21 (`ls -d /nix/store/*openjdk-headless-21*/lib/openjdk`).

## Known bugs

There are none in 1.17.0. Tests for real bugs keep the correct assertion and carry `@KnownBug("reason")`
(`real/KnownBug.kt`). They still run. While the bug exists they show as *skipped* with
`KNOWN BUG: …`. When someone fixes the bug, the test passes and the rule then **fails** it,
asking for the marker to be removed. Never use the marker to hide a wrong test.

List them: `grep -rn "@KnownBug" app/app/src/test`.

## The phone test app ("HashNote Test")

- Build type `selftest`: package `com.marsglorious.hashnote.selftest`, release key, not
  debuggable, R8 on. `./gradlew assembleSelftest` → `app/build/outputs/apk/selftest/app-selftest.apk`.
- Separate app, so its storage, DataStore and `hashnote.db` are not the real app's. It has no
  network, all-files or install permission, and the notes UI (`MainActivity`) is removed.
- Every run makes a fresh `hashnote-selftest-<time>-<id>` folder with a marker file under
  `Android/data/com.marsglorious.hashnote.selftest/files/`, with its own database, and deletes it at the end.
  `SelfTestGuard` refuses any target that is, contains, or is inside the real app's folders,
  the private folders of the app it replaced, or the real notes folder, or that is outside the test app's private storage
  (`real/SelfTestGuardTest.kt`).
- Reports are saved to `…selftest/files/reports/` and can be copied or shared.
- `real/SelfTestEngineTest.kt` runs the same suite on the JVM with 10/40 notes (no screens). A phone case still
  marked `known = …` that no longer fails makes that test fail, like `@KnownBug`.
- Not included: uploading reports to a server (possible follow-up: a small authenticated
  endpoint on georealms.net that the Share button could post to).

Publish only the test app: copy the APK to `/var/www/d/hashnote-selftest-<version>.apk` and
`/var/www/d/hashnote-selftest.apk`. Do not touch `hashnote.apk`, `hashnote-latest.json` or `latest.json`.

## Test seams in app code

Small, behaviour-neutral hooks added for testing:
`NoteRepository(io, cpu)` dispatchers; `AppViewModel(storagePermissionOverride, checkUpdatesOnStart)`;
`AppViewModel.searchDone`; `SearchIndex.close()`; `ConfirmDialogContent` split from its window;
`NoteRepository` methods are `open` so a test can add latency;
`HashNoteTheme` tolerates a non-Activity context.
