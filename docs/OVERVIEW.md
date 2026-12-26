# HashNote — design overview

Dark-themed Android Markdown notes. Jetpack Compose, one activity, Kotlin only. Files stay in a folder the user chooses. No account, no sync, no Rust.

Current version is `versionName` in `app/app/build.gradle.kts`. Operations: [`HANDOVER.md`](HANDOVER.md). The original Rust/UniFFI plan in [`PLAN.md`](PLAN.md) was not what shipped. That native core was removed.

## Layout

```
HashNote/
├── app/                         Gradle project. Build from here.
│   └── app/                     Android module
│       └── src/main/java/com/marsglorious/hashnote/
│           ├── MainActivity.kt          screen router
│           ├── App.kt                   Application, opens SearchIndex
│           ├── CrashReporter.kt         private crash log
│           ├── OrderDebugLogger.kt      private sort-order log, no titles or paths
│           ├── update/UpdateUrls.kt     updater allowlist for georealms.net/d/
│           ├── data/
│           │   ├── FileStore.kt         java.io.File access and DataStore prefs
│           │   ├── NoteRepository.kt    tree walk, writes (single mutex), trash
│           │   ├── SearchIndex.kt       SQLite cache and LIKE search
│           │   ├── NoteMetadata.kt      front matter, tags, preview
│           │   ├── MarkdownFormat.kt    bold/italic/list toggle
│           │   └── LengthTags.kt        reserved shape tags
│           ├── viewmodel/AppViewModel.kt
│           └── ui/                      list, editor, render, settings, trash
├── docs/
├── scripts/final_export         publish signed APK to /var/www/d/
└── deploy.sh                    version bump + build + publish
```

## Data flow

Prefs and the notes-folder path live in DataStore. The corpus is `.md` / `.txt` under that folder, with `Trash/` and `attachments/`. `filesDir/hashnote.db` is a startup cache and body search index. It is not FTS. The list title is the filename. Search stores that same title.

Launch loads the cache, walks the directory, then enriches previews in batches. The first launch on a folder stops there and writes no note. On later launches, quote-tag and shape-tag passes rewrite a file only when the text would actually change, under the repository write lock, and they skip the note that is open. The editor autosaves the body 500 ms after a change, on that same lock.

## Updater

`checkForUpdate` GETs `https://georealms.net/d/hashnote-latest.json` with timeouts and without following redirects. The APK URL must pass `UpdateUrls.isAllowedApkUrl`. Release builds are signed with the HashNote upload key, not the Android debug key.

## What was removed

The Rust crate, UniFFI bindings, JNA, and the duplicate instrumented UI suites are gone. `SelfTest` is not in the release source set. UI regression is Paparazzi on the JVM.

Agent Deck is a separate app. This project does not share intents, tokens, or storage with it.
