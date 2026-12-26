# HashNote — how the app works (plan for 1.17)

This is the design the code follows. If the code and this page disagree, one of them is a bug.

## 1. Who owns the note text

- **The `.md` / `.txt` files in the chosen folder are the truth.** Nothing else is.
- `hashnote.db` (SQLite, app-private) is only a cache and search index built from the files.
  It can be deleted at any time and is rebuilt. When its schema changes it is dropped and rebuilt.
- The open note's text lives in the editor. The view model also remembers **what is on disk
  for that note** (the text it last read or wrote). That is what every save compares against.
- The app never rewrites, renames, moves or deletes a note unless the user asked for it
  (typed in it, renamed it, moved it, trashed it, rated it, emptied the trash).
  There are no start-up passes over the notes, on any launch.

## 2. The one save routine

`AppViewModel.persist(leaving)` is the only code that writes the open note. It is used by:
autosave (0.5 s after the last change), close, reader swipe, wiki-link jump, and the app going to the background.

1. If the note is still loading (reader swipe preview), do nothing.
2. If `leaving` and the body differs from what the note was opened with, add automatic tags (section 6).
3. If `leaving`, the note was made with + in this session, and title and body are empty: delete the file. Done.
4. If the body differs from what is on disk: write it. Otherwise no write (cursor moves, open/close, type-then-undo).
5. If the title is not blank and differs from the file name: rename the file (section 4). This happens on
   autosave too, so a typed title survives the app being killed.
6. Update the list entry, the index, and pins (if the path changed).
7. If a write or rename fails: show a message, keep the text in the editor, and keep the note open.

Saves never run at the same time: a pending autosave is only cancelled while it is waiting, never mid-write,
and opening a note waits for the save before it reads the file.

## 3. The one search

`NoteSearch.match` is the only matching rule. Every search goes through `NoteRepository.search`, which applies it
to every note in the index (title, tags, full body). Without an index it applies the same rule to the in-memory list.

- The query is split into words. A note matches only if it contains **every** word.
- Words match anywhere (partial words), ignoring case (Kotlin `lowercase()`, so accented letters fold too).
- A word starting with `#` matches that tag exactly and nothing else. Tapping a tag chip searches `#tag`.
- Score per word: title 100, tag 60, body 20. Best score first, newer first on ties. No cap on results.
- Each result carries highlight positions. A body-only hit shows a snippet around the match as its preview.
- While a query is active, every list change (load, refresh, save, pin, sort, delete, move) keeps showing
  search results: the old results stay (minus removed notes) and the search is re-run.
- No matches: the list says "No notes match".

## 4. File names and collisions

- File name = title + `.md` (or the existing `.txt`). Characters files cannot hold are dropped.
- Names are cut to 240 **bytes** (UTF-8), never in the middle of a character.
- Nothing ever overwrites an existing file. Move, trash, restore, rename and copy all go through
  `FileStore.moveNoClobber` / `copyNoClobber`, which pick `Name (2).md`, `Name (3).md`, … and use
  `Files.move` without replace, so even a race cannot overwrite.
- A case-only rename (`shopping` → `Shopping`) goes through a temporary name, because phone storage ignores case.

## 5. When the index is refreshed

- On every write, rename, move, trash, restore and delete (inside the repository write lock).
- On every folder walk (launch, pull-to-refresh, after changes): any note whose file time differs from the
  index, or that is not in the index, is re-read. That picks up edits made outside the app.
- The walk only drops index rows for files that no longer exist on disk, so a rename during a walk cannot lose a note.
- A walk result is discarded and re-run if the app moved or renamed a note while it was walking.

## 6. Tags

- One hashtag pattern (`data/Hashtags.kt`) for the list, the index, the editor colouring, the picker and toggling:
  `#` + letters/digits in any script, `_`, `-`, `/`; not after a word character; not all digits; not in a `# Heading`.
- Ratings are the tags `#junk #low #medium #good`.
- Automatic tags (`data/AutoTags.kt`) only run when the user leaves a note they edited, and only touch the
  **last tag line** (a line made only of hashtags). Nothing else in the note changes: no whitespace trimming,
  no blank-line collapsing, code blocks untouched.
  - Shape tags (`#sentence/#line/#paragraph` + `#short/#long`): kept up to date on notes that already have them,
    and added to new notes made in the app. If the user deletes them, they are not added back. The setting turns them off for future edits.
  - Quote tags (`#quote #Author`): added only for a quote attribution the user typed in this edit.
- Tags the user typed are never removed by the app.

## 7. Which class does what

| Class | Job |
|---|---|
| `FileStore` | Raw file I/O and DataStore settings. No-clobber move/copy. |
| `NoteRepository` | Every note file operation under one lock, keeps the index in step, folder walk, search. |
| `SearchIndex` | SQLite table of notes (path, parent, title, body, preview, tags, label, file time, created). |
| `NoteMetadata.kt` | Title, tags, label, created date and the one preview rule, from a note's text. |
| `Hashtags.kt` | The one hashtag pattern. |
| `AutoTags.kt` | Shape and quote tags, tag-line only. |
| `NoteSearch.kt` | The one search rule: match, score, highlights, snippet. |
| `AppViewModel` | Screen state, list and search, the editor session and its one save routine. |
| `TagSuggestions.kt` | Ranking for the hashtag picker. |
| `Updater` | Update check and download, with the URL safety checks. |
| `CrashReporter` | Real crashes only. Ordinary problems are a short message (`UiState.message`). |

## 8. Settings and upgrades

- DataStore file `hashnote_prefs` and its keys are unchanged from 1.16.0, so pins, sort, folders and other
  settings carry over. Pins are stored by path and follow renames and moves.
- Upgrading rebuilds `hashnote.db`; no note file is touched.
