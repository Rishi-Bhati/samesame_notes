<p align="center">
  <img src="branding/promo/banner.jpg" alt="SameSame notes. Same same. But open source." width="100%">
</p>

[![Report issues](https://img.shields.io/badge/Report%20issues-click%20here-d73a4a?style=for-the-badge)](https://reportary.onrender.com/p/KpEraP6diT5xj5xzvnJzZ23Zob2lSvfm8LKBM1RhEyJkCIplAZx_Dqc3uCeuJw9V/)
![Status: Alpha](https://img.shields.io/badge/status-alpha-f0ad4e?style=for-the-badge)

# SameSame notes

**Same same. But open source.**

> **Alpha.** SameSame notes 0.5.0-alpha is an early release for testing. Expect bugs and rough edges, and expect
> file formats and behaviour to change before a stable release.
> Please [report issues](https://reportary.onrender.com/p/KpEraP6diT5xj5xzvnJzZ23Zob2lSvfm8LKBM1RhEyJkCIplAZx_Dqc3uCeuJw9V/) when you find them.

## Overview

SameSame notes is an open-source notes app for Android with handwriting, plus a read-only web app for your computer.
It aims for familiar screens, toolbar layout, menus and gestures, so people who already use a stylus notes app should
find their way around quickly. It is more open in one respect: each note is a single ZIP file made of JSON and binary
ink layers, and every format is documented in this repository.

Notes stay on your device unless you turn on sync. Optional SameSame Cloud sync is end-to-end encrypted and can run on
a cloud the project hosts, or on your own Cloudflare account for free. The web app can also view notes without any
account. The app has no ads, no analytics and no tracking.

Notes can be exported to PDF, images, plain text, Markdown, HTML, Word and PowerPoint. PDFs can be read, searched and
annotated. Samsung Notes `.sdocx` files can be imported and exported.

SameSame notes is not affiliated with, endorsed by or sponsored by Samsung Electronics. See
[Acknowledgements and legal](#acknowledgements-and-legal).

## Status at a glance

| Item | Status |
|---|---|
| Version | 0.5.0-alpha |
| Stage | Alpha. Expect bugs. Formats and behaviour may change. |
| Platform | Android 8.0 (API 26) and newer; a read-only web app (installable PWA) for desktop and mobile browsers. |
| Language | English only |
| Data | Notes stay on the device unless you turn on sync. Folder backups and Android backup are optional. |
| Note format | `.ssnote`, versioned. Older notes are migrated when opened. |
| Samsung Notes files | `.sdocx` import and export |
| Cloud sync | Optional, end-to-end encrypted, with the hosted SameSame Cloud or your own Cloudflare deployment. Off until you set it up. |
| Web app | Read-only viewer: import `.ssnote`/PDF files locally, or pair with your phone to view synced notes |
| Licence | MIT OR Apache-2.0, at your option |
| Downloads | Released alpha builds are on the [GitHub Releases](https://github.com/Rishi-Bhati/samesame_notes/releases) page. |

## Preview

[![A 45-second tour of SameSame notes (click to watch the full video)](branding/promo/demo.gif)](branding/promo/SameSame-notes-promo.mp4)

<p align="center"><sub>Click the preview to watch the full 45-second video.</sub></p>

<p align="center">
  <img src="branding/promo/screenshots/home.jpg" width="200" alt="The notes home screen in the light theme">
  <img src="branding/promo/screenshots/handwriting.jpg" width="200" alt="A handwritten note">
  <img src="branding/promo/screenshots/typing.jpg" width="200" alt="A note with a checklist and bullet list typed with Markdown shortcuts">
  <img src="branding/promo/screenshots/dark.jpg" width="200" alt="The notes home screen in the dark theme">
</p>

## Features

Features are grouped by area. Anything not listed here is not built yet.

### Handwriting and drawing

- Pens with colour and size settings, a highlighter, and an eraser with stroke and area modes.
- Favourite pens (up to 45), recently used colours, a colour palette and an eyedropper for picking colours.
- Lasso selection to move and transform strokes and objects.
- Straighten a stroke that was meant to be a straight line.
- An easy writing pad for neatly aligned handwriting.
- Low-latency stroke rendering with AndroidX Ink, for stylus and finger input.
- Pinch to zoom the page, and pinch and twist to scale and rotate a selected object.
- Ink adapts to dark pages.

### Text

- Rich text body with bold, italic, strikethrough, headings, font sizes and colours.
- Bulleted, numbered and checklist items, with indentation. Checked items are struck through.
- Typing shortcuts: `- ` or `* ` starts a bullet list, `1. ` a numbered list, `[] ` a checklist, and `*bold*`,
  `_italic_` and `~strike~` format text as you type.
- Web addresses, e-mail addresses, phone numbers and dates or times are detected and shown as links.
- Calculate as you type: type an expression and `=` to see the result faded inline. Accept it by swiping right on the
  keyboard spacebar, double space, swiping over the ghost, tapping it or Tab. Units, conversions and percentages work,
  and `sum`, `total` and `avg` add up the lines above. A setting turns it off.
- Undo and redo (up to 200 steps), and autosave while you write.

### Markdown

- Markdown notes: New Markdown note in the home menu (⋮). They are listed, searched, locked and trashed like other
  notes. A locked Markdown note opens read-only.
- Live formatting as you type: headings, bold, italic, `~~strikethrough~~`, code, quotes, lists, task boxes, links and
  rules. The marks hide on the line you are not editing. `# hello` is a heading, and `#hello` stays text.
- Tap a task box to tick it. Tap a link to open or edit it.
- Live, Source and Preview views. Each document remembers its view, and Settings > Advanced > Markdown editing sets the
  default.
- Preview draws tables, and opens only web and e-mail links.
- Markdown files from other apps open in the text editor, and can be saved as Markdown notes.

### Objects and images

- Text boxes, images and drawings can be placed on the page. Move them, resize and rotate them with handles, or
  use pinch and twist.
- Images can be cropped with a rectangle or a lasso, opened in another app for editing, shared, or saved.
- Layering: bring to front, send to back, and move forward or backward.
- Take a photo with the in-app camera and insert it on the page.
- Anchor an image or drawing to the text, so it moves with the text.

### Pages and reading

- Page templates and page settings. Each page can have its own size, and PDF imports keep each page's size.
- A page sorter for reordering pages. Pull up past the last page to add a new one.
- Reading mode for reviewing a note without editing it. Tap text to start editing at that point.
- Search inside a note, with results you can step through.

### PDF

- Tiled, sharp PDF rendering while you zoom into a page, including rotated pages.
- Select words on a PDF page with drag handles and a magnifier, then copy them or highlight, underline or strike
  them through. Tap an existing markup to select and remove it.
- Tap links inside a PDF page to open web links or jump to the target page in the note.
- Search inside a note and from the notes list finds text inside PDF pages (locked notes stay out of the index).
- `⋮` > Outline opens Pages, Bookmarks and the PDF's table of contents.
- Rotate, delete, insert and extract PDF pages in the page sorter and editor tools.
- Export a note as PDF with its original PDF text, vectors and markups; native note text stays selectable.
- Password-protected PDFs ask for their password on import, open, share and bulk import.
- Open a PDF from another app read-only, then choose `Annotate as note` to make an editable copy and save back when
  the file allows it.

### Cloud sync (optional)

- End-to-end encrypted sync: notes, folders, attachments and locked notes are encrypted on the device before they
  are uploaded. The server stores ciphertext and cannot read your notes.
- Live sync: changes arrive on the other devices while the app is open, and an open note updates in place without
  interrupting typing.
- A sync status indicator in the notes toolbar, `Sync now`, and a device list where you can remove any device.
- Save a 24-word recovery kit when you create the vault. It unlocks a new device; the hosted cloud restores with the
  same Google account, and your own cloud also needs a pairing code from a connected device.
- Pair a phone by QR code or pairing code, and a browser by scanning its QR code (or pasting its link on the phone).
- Hosted SameSame Cloud with Google sign-in (new hosted accounts need the owner's approval), or your own cloud through
  a 3-step wizard that deploys the open-source server to your Cloudflare account for free.
- Turn sync off without touching local notes, and delete the cloud account after confirming with the recovery words.

### Web app

- A read-only viewer that runs in a browser and installs as an app (PWA), with offline caching of the app and the
  notes already in the browser.
- Import `.ssnote` files or drag them in, open the sample note, or pair with your phone to view synced notes. No
  account is needed to view local files.
- Handwriting, typed text, Markdown, images, PDF pages, attachments, folders, search, sort, grid or list, light and
  dark mode, and PDF text search.
- Locked notes open in the browser with the note's lock password.
- `Save as file` from a note: PDF, PNG, Markdown or `.ssnote`.
- About and licences in the sidebar explains what the browser stores and lists the components in the web build.

### Voice recordings

- Record voice recordings inside a note and play them back from a recording bar.
- A recordings list to rename, share and delete recordings.

### Files

- A Files library opened from the side panel: import any file type as a local copy (nothing is uploaded), organise
  files in folders, grid or list view, sort, search, rename, move, share, and a Recycle bin for deleted files.
- Built-in viewers for images, PDFs (read-only), text files and audio, and a Storage page showing what the files use.
- Text and Markdown files from other apps open in a text editor, with find and replace, undo and redo, line wrap and
  monospace. Save writes back when the other app allows it. HTML files can be shown rendered, and their links never
  open other apps.
- SameSame notes appears in Share for every file type, and in Open with for the files it can open (PDF, notes, text,
  pictures and audio). Files that can't go into a note are saved to Files.
- Your own drag order, favourites, and a short description and tags per file, with filter chips and tag search.
- Upload a whole folder with its subfolders. Zip export of a folder, and of a note as Markdown or HTML with its linked
  files.
- Copy a file's link and paste it into a note: pictures can be shown in the note or kept as a link, other files paste
  as a link. Tapping a link opens the file, and a file's Info lists the notes that use it. Insert > From Files adds
  links from the editor.
- Exports keep file links, and a `.ssnote` file can include the files its notes link to.

### Folders, search and trash

- Nested folders (up to 50 levels deep), grid or list view, sorting, favourites and multi-select.
- Full-text search over note titles and text.
- Fast scrolling for long lists.
- Deleted notes stay in the trash for 30 days before they are removed.

### Locking

- Lock individual notes with a password of at least 6 characters, with optional biometric unlock.
- After five wrong passwords, unlocking waits 30 seconds, and the wait doubles after each further failure.
- Locked notes relock shortly after the app goes to the background.
- Screenshots and screen recordings are blocked while a locked note is open.
- Locked notes are never included in bulk export.
- Locked notes can be hidden from All notes in Settings > Note unlock methods. They stay in the Locked notes list and in their folders.

### History and backup

- Automatic version history: view and restore earlier versions of a note. A note's versions are deleted when it is
  locked.
- Folder backup: choose a folder, then back up daily or weekly, or tap Back up now. You can limit automatic backups to
  times when the phone is charging, and choose to keep 1 to 10 backups.
- Encrypted backups (Backup > Encrypt backups): the whole backup, titles included, is encrypted with a random key
  that is locked with a backup password (10+ characters, Argon2id) in a small `key.json` next to the backups. You can
  reuse your locked-notes password if it is strong enough, and save a 24-word recovery code. A forgotten password
  with no recovery code means the backups cannot be opened.
- Restore from a backup adds its notes and Files. Existing notes are never overwritten or deleted. An encrypted
  backup asks for its password or recovery code first (not needed on the phone that made it).
- Locked notes stay encrypted in backups and history.

### Import and export

- In the text editor, Save offers save changes, save as a note, save to Files, save a copy, and export as PDF, HTML or
  Word.
- Save as file in these formats: `.ssnote`, `.sdocx`, PDF, PNG or JPEG images (one file per page, or one tall
  image), plain text, Markdown, HTML, Word (`.docx`) and PowerPoint (`.pptx`).
- Open or share `.ssnote`, `.sdocx` and PDF files from other apps. Each file is imported as a note, and each PDF
  page becomes a note page with its own size.
- Several files shared at once are each imported as their own note.
- Share and Open with: files that aren't text, such as pictures and audio, open in the Save to SameSame sheet. It offers
  Files, New note, Save a copy, and Save as PDF for pictures and text. Shared Markdown files become Markdown notes.
  Shared text or links from other apps become a new note.
- Samsung Notes `.sdocx` files import with their handwriting, text and styles, voice recordings and pictures, and
  export back with edits to strokes and text. Export is new and experimental: see the limitations below.
- Bulk import and export (Settings, General): import several files at once, or export selected notes in one
  format to a folder.

### Widgets

- A note creator widget that starts a note with the keypad, pen, brush, a picture or a voice recording, plus a shortcut
  to the app.
- A note widget showing the top of one note, and a Notes widget with List, Pages or Automatic display.
- A Quick capture widget that opens a small capture sheet over the home screen. It saves when you tap Save, go back
  or tap outside.
- Widget background in White, Black or Match dark mode, with opacity. A locked note never shows its content on a widget.

### Appearance

- Light, dark and system themes.

### Updates and privacy

- Check for updates in Settings, About. It checks only when you tap it, with one HTTPS request to the GitHub releases
  API. Nothing about your notes is sent.
- No ads, no analytics and no tracking. Without sync, the only network requests are ones you start: the update check,
  Google sign-in when you choose it, and the self-host wizard's calls to Cloudflare.
- The in-app notice under Settings > About > Privacy explains local-only use, sync and the self-host wizard. The
  hosted cloud's Privacy Policy and Terms are at `https://notes.rishibhati.in/privacy` and `/terms`.

### Performance

- Work to keep the editor and home screen smooth on low-end devices: editor page text is cached, unchanged
  content is not redrawn on every frame, and fewer note previews are rendered on devices with few CPU cores.

## Known limitations (alpha)

- Expect bugs and rough edges, particularly in recently added features.
- File formats may change. Notes are versioned: older notes are migrated when opened, and a note written by a
  newer version is refused by an older app.
- `.sdocx` export is experimental. Pages added or removed in an imported note, and objects placed on its pages, are
  not written back; in notes made here, floating pictures lose their position, floating text boxes become paragraphs,
  and templates, PDF backgrounds, pressure and tilt are not written. Legacy `.sdoc` files are not supported.
- Word (`.docx`) and PowerPoint (`.pptx`) exports are new and may not look right in every viewer.
- PDF text selection on rotated pages and very large PDFs are still being validated. Dark-mode PDF notes are partial.
  PDF export keeps original PDF pages as vectors, but the text layout of native notes can differ slightly from the
  editor.
- Ink is not searchable. There is no handwriting recognition yet. Home search matches whole words and word starts
  in titles and in typed body text; text-box content and default titles are not searchable yet.
- Cloud sync is new. The hosted cloud needs Google sign-in configured before anyone can use it, and new hosted
  accounts need the owner's approval. The web app is read-only: edits, folder moves and deletes do not travel back to
  your phone, and web notes that are not synced live only in that browser. A note deleted in the web app is gone
  after its Undo window (the web app has no Trash yet).
- The 24 recovery words need a way back into the vault: on the hosted cloud, sign in with the same Google account;
  on your own cloud, a pairing code from a device that is still connected. If every device is lost and you use your
  own cloud, the words alone cannot restore the synced notes.
- Unencrypted folder backups hold unlocked notes and Files in clear, in the folder you choose. Locked notes restored
  from an Android backup cannot be opened, because their keys are not backed up.
- Folder backups keep unlocked copies of a note made before the note was locked, until those backups are deleted.
- Live view shows Markdown tables as plain text with pipes. Preview draws them as a table.
- Markdown PDF export loses table and code styling.
- The bigger arrows show only in the editor. PDF and image exports and note previews use the normal size.
- Voice recording and playback are still being validated on more devices.
- Layouts are designed phone first. Tablet and large-screen layouts are not polished.
- English only. Accessibility has not been reviewed.
- Performance on low-end devices is still being measured.
- Alpha builds are not signed for a store and there is no store listing yet.

## Roadmap and future plans

Everything in this section is planned, not built. The items are in rough order.

- Web editor and note sharing in the browser (planned for 0.6.0). The web app is a read-only viewer today.
- Backup to Google Drive, in addition to the folder backup. (Planned, not built.)
- Handwriting recognition: convert ink to text, and make ink searchable. (Planned, not built.)
- Voice playback that replays ink in sync with the recording. (Planned, not built.)
- Complete `.sdocx` export: page changes, floating objects, templates, pressure and tilt. (Planned, not built.)
- Finish device validation of voice recording and playback. (Planned, not built.)
- Tablet and large-screen layout polish. (Planned, not built.)
- Localisation into other languages. (Planned, not built.)
- Accessibility review and fixes. (Planned, not built.)
- Release signing and distribution beyond GitHub, such as an F-Droid style catalogue. (Planned, not built.)

## Download and install

Alpha builds are published on the
[GitHub Releases](https://github.com/Rishi-Bhati/samesame_notes/releases) page. 0.1.0-alpha to 0.4.2-alpha and the
0.5.0 alpha are available there. Only install alpha builds from this repository's Releases page. Android asks you to
allow installing from an unknown source the first time.

Installing a new build over an old one keeps your notes and settings. The web app is served by your SameSame Cloud
address (or the project's hosted address) and installs from the browser's install button. To build the app from
source, see below.

## Getting started

### Requirements

- JDK 21. Newer JDKs are not supported by the Android Gradle Plugin used here.
- Android SDK with platform 37.
- An Android device or emulator running Android 8.0 (API 26) or newer.
- For the web build: Node.js 22 (the Gradle tasks use the system `node`/`npm`); for the cloud server: Node.js 22
  and npm for `cd cloud && npm ci`.

### Build and run

```bash
git clone https://github.com/Rishi-Bhati/samesame_notes.git
cd samesame_notes

# Point the build at your SDK (Android Studio writes this file for you; or set ANDROID_HOME)
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

./gradlew assembleDebug      # build the debug APK
./gradlew installDebug       # install on a connected device or emulator
```

Gradle must run on JDK 21. Set `org.gradle.java.home` in `~/.gradle/gradle.properties`, or set `JAVA_HOME`.

The debug build installs as `org.samesame.notes.debug`, so it can sit beside a release build.
In Android Studio, open the project folder; the wrapper and `local.properties` are picked up automatically.

### Tests

```bash
./gradlew testDebugUnitTest :core:model:testAndroidHostTest assembleDebug lint   # what CI runs
./gradlew assembleRelease                                                        # what CI runs (R8, unsigned)
./gradlew connectedDebugAndroidTest                                              # instrumented tests (needs a device or emulator)
```

Ink strokes and brushes use a native library. `core:ink`, `core:document`, `core:database`, `core:export-api` and
`core:data` are Kotlin Multiplatform modules (Android + desktop JVM). Their tests run on the desktop JVM, where
androidx.ink bundles the library for Linux x86-64 and Apple silicon macOS, and the database tests use the bundled
SQLite driver (`./gradlew :core:ink:desktopTest :core:document:desktopTest :core:database:desktopTest
:core:data:desktopTest`; `testDebugUnitTest` includes them, plus the Robolectric database and repository tests). Tests that need Android itself stay instrumented.

### Web app and cloud server

```bash
./gradlew :web:app:wasmJsBrowserDistribution        # production PWA in web/app/build/dist/wasmJs/productionExecutable
./gradlew :web:app:wasmJsBrowserDevelopmentWebpack  # faster development build
```

The output directory is a static site: serve it from any web server, or deploy it with the cloud worker
(see `cloud/README.md`). The `precacheList` task writes `precache.json` and stamps `sw.js`, so an offline reload works
from the served production build.

The sync server lives in `cloud/`. Its checks run on Node.js:

```bash
cd cloud && npm ci && npm run typecheck && npm test
```

`cloud/README.md` documents self-hosting, the `MODE=hosted` setup, Google sign-in, and the access gate.

`core:designsystem` is Compose Multiplatform too (theme, tokens, type, components; `./gradlew
:core:designsystem:desktopTest` renders components headlessly). The One UI icons it uses are listed in
`core/designsystem/oui-icons.txt`: Android loads them from the icon library as before, and the build converts the
same vector drawables to Compose `ImageVector` code for the web (and paused desktop) builds. To use another library
icon, add its drawable name to that file and use `OuiIcon.<Name>`.

### Desktop (paused)

The Compose Desktop app is paused (owner decision, 2026-12-09). Its modules still compile and their tests still run,
but desktop packaging and desktop-only features are not developed, and the web app is the computer app. Do not start
new work there.

Native (Rust) pieces live in the Cargo workspace `native/` (toolchain pinned in `native/rust-toolchain.toml`, needs
`cargo` and a C compiler). `native/ss_text_crdt` builds the Loro-based text CRDT that sync uses on Android; its Kotlin
interface is in `sync/text-crdt-api` with a pure-Kotlin fallback. `cargo test` in `native/` runs the Rust tests.

### Dependencies

Dependency verification is strict: Gradle checks every downloaded artifact against
`gradle/verification-metadata.xml`. After you add or change a dependency, regenerate the metadata for the tasks
you run, for example `./gradlew --write-verification-metadata sha256 testDebugUnitTest`, and commit the updated
file.

## Tech stack

| Area | Choice |
|---|---|
| Language and UI | Kotlin 2.4.21, Jetpack Compose with Material 3, Navigation 3 |
| Ink | AndroidX Ink 1.1.0-alpha09: front-buffered strokes, motion prediction, custom brushes |
| Storage | Room 2.8.5 on bundled SQLite (catalog and FTS4 search index); one `.ssnote` file per note |
| Camera | CameraX 1.6.2 for the in-app camera and QR pairing |
| Locking | PBKDF2-HMAC-SHA256 key wrapping and AES-GCM, with optional biometrics backed by an Android Keystore key; Argon2id for encrypted backup passwords |
| Sync | End-to-end encryption with per-vault keys, Loro CRDT for text merge, Ktor HTTP/WebSocket; the server is TypeScript on Cloudflare Workers and Durable Objects |
| Web app | Compose Multiplatform 1.12.2 on WebAssembly (wasmJs), installable PWA, pdf.js for PDF pages |
| Dependency injection | Hilt (KSP) |
| Build | Gradle 9.8.1 wrapper, Android Gradle Plugin 9.4.1 with built-in Kotlin, convention plugins in `build-logic/` |
| Desktop | Paused; the shared Kotlin Multiplatform modules and their tests still build |
| Platform | minSdk 26 (Android 8.0), compile and target SDK 37 |

## Project structure

```
app                  Application, activities, navigation graph
core/model           Domain types and product limits (pure Kotlin, JVM tests)
core/designsystem    Theme, colours, icons and shared components (Android + web); About/licence catalogue
core/commands        Commands, contexts, per-OS default keymap and chord labels (menus, palette, tooltips read it)
core/database        Room catalog: notes, nested folders, tags, FTS search index
core/document        Note bundle format (.ssnote) and the atomic file store; locked-note container
core/ink             Pen catalog, brushes, stroke codec, erasers, lasso and transforms
core/richtext        Rich text editor on Android: spans, text drawing, selection, IME (re-exports core/richtext-common)
core/richtext-common Rich text logic shared with the web app: page geometry, pagination, Markdown, math, link detection
core/export          Export to PDF, images, text, Markdown, HTML, DOCX and PPTX
core/export-api      Export formats, options and the engine/preview interfaces (shared)
core/render-api      Ink renderer interface, page style, raster diff and the contract every renderer passes
core/render-skia     Desktop ink renderer (Skia) with golden-image tests
core/render-android  Android ink renderer adapter (androidx.ink canvas renderer)
core/sdocx           Samsung Notes .sdocx reader, writer and mapper
core/security        Lock vault and cryptography
core/backup-crypto   Backup key wrapping and 24-word recovery codes (Argon2id in core/backup-crypto-bc)
core/data            Repositories, import and export services, preferences (shared; Android-only parts in androidMain)
core/data-android    Android composition root of the data layer: Hilt modules and entry points
core/files           Files library logic shared with the web app
feature/notes, feature/notes-android  Home screens: notes list and grid, drawer, folders, trash, search
feature/composer, feature/composer-android  Note editor: shared session/pages/tools/undo/zoom/find, Android canvas and PDF UI
feature/settings, feature/settings-android  Settings: sync, backup, self-host wizard, About, import/export
feature/files, feature/files-android  Files library screens and viewers
feature/lock, feature/lock-android  Lock and unlock screens and biometric flows
feature/share, feature/share-android  Share sheet, save-as-file dialog and transfer progress
feature/textdoc, feature/textdoc-android  Text and Markdown editor for files from other apps
feature/camera       In-app camera sheet for inserting photos
feature/widgets      Home screen widgets: note creator, note, notes, and quick capture
feature/onboarding   First-run screens
platform/api         Platform service interfaces (app dirs, file access, FileRef, KeyVault, DeviceClock, ReduceMotionSource)
platform/android     Android implementations of platform/api (Keystore, content Uris, app dirs)
platform/desktop     Desktop implementations of platform/api (paused with the desktop app)
sync/api             Sync controller and model interfaces shared by app and web
sync/core            Vault setup, pairing, key chain, live sync engine, crypto
sync/records         Sync record types and hybrid logical clock
sync/cloud           Ktor client for the SameSame Cloud protocol
sync/android         Android sync wiring and the note-store bridge
sync/text-crdt-api   Text CRDT interface (Loro via JNI on Android; fallback merge)
sync/text-crdt-loro  Loro-backed text CRDT binding
web/app              Compose Web (Wasm) app: composition root, PWA, service worker precache list
web/viewer           Notes list, folders, search, viewer, PDF rendering, About/licences dialog
web/library          Browser note library, importers, exporters and sync storage
web/pdf-unlock       Password-protected PDF handling for the browser
web/storage-api, web/storage-opfs  Browser blob storage (OPFS with an in-memory fallback)
cloud/worker         TypeScript sync server (Cloudflare Worker + Durable Objects), privacy/terms pages
cloud/protocol       Wire protocol and generated types
cloud/deployer       In-app deployer that builds and deploys a self-hosted worker
cloud/client         Small protocol client used by the deployer checks
native/ss_text_crdt  Rust text CRDT (Loro) built into the Android library
native/probe-api, native/probe-rust  ContentHasher interface and Rust implementation (+ Kotlin fallback)
desktop/app, desktop/gallery  Paused desktop app and gallery; still compile, no new work
```

## Architecture notes

- Feature modules reach storage through repositories in `core:data`. They do not use the Room DAOs or the note
  file store directly.
- Room is the catalog and search index. Note content lives in one `.ssnote` file per note. The editor works on a
  working copy and packs it back into the `.ssnote` file on save, writing pages before `document.json`.
- A change to the note document or the stroke codec needs a format version bump and a reader for older versions.
  A Room schema change needs a migration, and the exported schema JSON is committed under `core/database/schemas/`.
- Product limits (trash retention, folder depth, toolbar size and others) are defined in `core/model/Limits.kt`.
- Pen families are stored on disk by the key in `BrushFamily.developerComment`. Keep that key when retuning a brush.
- Sync is end-to-end encrypted: `sync/core` owns the key chain and the live-sync engine, `sync/records` the record
  format, and `sync:android` / `sync:cloud` the transport. Platform-neutral interfaces live in `*-api` modules and are
  wired only in the app's composition root and the web app's `Main.kt`.
- The web app shares `core`, `sync` and `web/library` with Android; browser-only pieces live in `web/*` behind
  interfaces (`BlobStore`, `KeyStore`, `PdfPageRenderer`).

## File formats

- **`.ssnote`** (native): a ZIP container with `manifest.json`, `document.json` (text, pages, objects and
  recordings), `ink/` (one binary stroke layer per page) and `media/` (images and recordings). A Markdown note keeps
  its source text exactly as written.
- **`.sdocx`** (Samsung Notes): read and written by `core:sdocx`. Imported notes keep their original archive, so
  an unedited note exports back unchanged, and edited notes are written with the same structure as the original app's files.
- **Legacy `.sdoc`**: not supported.

## Reporting issues

Use the **Report issues** button at the top of this page. Helpful reports include:

- your device model and Android version;
- the app version (Settings, About);
- what you did, what you expected, and what happened.

Please do not attach personal notes. If a note is needed to reproduce a problem, make a dummy note with the same
structure.

## Contributing

Contributions are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md) for the module rules, code style and tests.

- Read the architecture notes above, and keep features behind repositories in `core:data`.
- Run `./gradlew testDebugUnitTest :core:model:testAndroidHostTest assembleDebug lint` and `./gradlew assembleRelease` (the CI commands) before opening a pull request.
- Do not submit code, resources, strings or artwork copied from Samsung's apps. Describe observed behaviour instead.

## Security

Please report vulnerabilities privately: open the repository's **Security** tab and choose
**Report a vulnerability**. Do not open a public issue for a security problem. The security model and supported
versions are described in [SECURITY.md](SECURITY.md).

## License

SameSame notes is dual-licensed under either of

- the MIT License ([LICENSE-MIT](LICENSE-MIT)), or
- the Apache License, Version 2.0 ([LICENSE-APACHE](LICENSE-APACHE)),

at your option. Unless you state otherwise, any contribution you submit for inclusion in this project is
dual-licensed as above, without any additional terms or conditions. See also [NOTICE](NOTICE) and
[ATTRIBUTION.md](ATTRIBUTION.md), which explains where the UI icons come from.

## Acknowledgements and legal

SameSame notes is an independent project. It is not affiliated with, endorsed by or sponsored by Samsung
Electronics. "Samsung" and "Samsung Notes" are trademarks of their owner and are used here only to describe
compatibility.

The app's code and artwork are written for this project, and the project does not include Samsung source code.
Its UI icons come from the [OneUI icon library](https://github.com/OneUIProject/oneui-icons), whose icons were
taken from Samsung's apps. Open-source components, with their licences, are listed in the app under
Settings > About > Open source licences and in the web app under About and licences.

Built with AndroidX (including AndroidX Ink), Jetpack Compose, Room, Hilt, Loro and Compose Multiplatform.
