# C0-c findings: can the Compose for Web (Wasm) build be THE computer app?

Spike branch `spike/cloud-c0c-web` (from `rel/0.5.0` 2f3a01c0). Measured 2026-12-09 on the owner's laptop (Ryzen with
Radeon 780M iGPU + RTX 4060, Arch Linux, Chromium 158, Electron 45.6.2), Compose Multiplatform 1.12.2, Kotlin 2.4.21.
Raw numbers, screenshots and PNG pairs are in `/mnt/data/Users/Open/tests/samesame-cloud/c0c/`.

## Verdict

**(b) is the recommendation: one Compose-for-Web (Wasm) build that ships as the installable PWA *and*, wrapped in
Electron, as the desktop download. Stop investing in a separate Compose Desktop UI after 0.5.0.**

Every gate passed:

| Gate | Result | Pass |
|---|---|---|
| First load < 4 s on this machine | cold 0.40-0.49 s from localhost (brotli); 1.0 s at 50 Mbps, 2.2 s at 20 Mbps, 4.5 s at 9 Mbps (first visit only); warm/installed 0.18-0.22 s; offline 0.13 s | yes |
| Typing incl. IME works | typing, Japanese composition (inline underline) + commit, Hindi, grapheme-aware selection, Ctrl+A/C/V, Ctrl+Z all work | yes (see caveats) |
| Pen pressure works | pen pointer events: Compose `PointerInputChange.pressure` = DOM pressure (0.9 = 0.9); tilt from the DOM PointerEvent | yes (pen reported as Touch) |
| Drawing smooth at 2,000 strokes | with a stroke bitmap cache: frame interval p50/p95/max 16.7/16.7/16.8 ms, 0 frames over 20 ms, pen-up 0.5 ms | yes (needs the cache) |
| Offline works after install | Chrome: installable (no installability errors), SW precaches 11 files, offline reload starts; Electron: runs with all http(s) blocked | yes |

Why (b) over (a) and (c):
- **(a) PWA only** works, but leaves out what a desktop app is still expected to do: file associations that open
  `.ssnote` from the file manager on every OS, a global quick-note hotkey, OS menus/tray, storage that the browser can
  never evict, and a download for people who don't "install websites". The PWA should still ship (it *is* the web app
  of cloud-and-web.md section 6); it just shouldn't be the only door.
- **(b) Electron** adds exactly those with a few hundred lines of JS (main + preload), runs the same bits offline, and
  costs only package size (~128 MB zip vs the 70-100 MB target in desktop-app.md section 2).
- **(c) keep Compose Desktop + web** means two hosts for the same Compose UI: two input stacks (AWT vs DOM), libink
  natives to build for 4 more OS/arch pairs (desktop-app.md section 4), per-OS pen shims in Rust (R3), our own AWT
  IME bridge (`desktop:text-input`, 2.8 k lines), jpackage per OS. The browser already gives pen pressure/tilt on
  Windows, macOS and Linux, IME through the OS, GPU Skia, and runs on every arch. Maintaining both doubles platform
  work for no user-visible gain.

The decision's main risk is the Wasm porting of the shared modules (table below): about 6-10 weeks of one builder,
most of it mechanical (java.io/nio -> kotlinx-io/okio, javax.inject -> nothing, java.text -> our formatters).

## What was built (`spikes/web-wasm/`, separate Gradle build using the repo's version catalog)

| Module | What | Keep for the real app? |
|---|---|---|
| `ink-codec` (common, wasmJs + jvm) | pure Kotlin inflate (stored/fixed/dynamic), ZIP reader, `PageLayer` v1+v2 reader, androidx.ink `CodedStrokeInputBatch` proto decoder. jvmTest checks it against java.util.zip and androidx.ink's native decoder (4/4 pass incl. 20 random strokes encoded by androidx.ink) | **yes** - becomes the common reader in `core:ink`/`core:document`; needs the matching writer (proto + deflate or stored ZIP) |
| `ink-mesh` (common) | `StrokeMesher` interface + `HullStrokeMesher`: B-spline path smoothing, then tip stamp-and-hull per segment (round/rect tips, pressure size/opacity, tapers, nib rotation), `DarkInk` mapping. 3/3 tests | **yes, behind the interface**; replace the hull-per-segment output with one outline per stroke (see Drawing) or a Wasm build of the Ink C++ tessellator |
| `app` (wasmJs) | Compose viewer (ink + text + image), `#compare-*` pixel renders, live drawing with frame stats, text checks, OPFS `NoteStore`, open file (File System Access / `<input>` / Electron bridge), PWA manifest + service worker | the `NoteStore` interface, JS interop (`Js.kt`) and PWA files are reusable; screens are throwaway |
| `electron/` | `main.js` (app:// scheme, native open dialog via IPC, offline switch), `preload.js`, `check.mjs` | yes as the starting shell |
| `tools/` | `serve.mjs` (brotli + throttled link), `load.mjs`, `compare.mjs`, `interact.mjs`, `install.mjs` (Playwright-core on system Chromium), `make_assets.py`, `precache.py` | the measurement scripts become the web perf CI job |

Build: `npm_config_allow_git=all ./gradlew -p spikes/web-wasm :app:wasmJsBrowserDistribution` (npm 12 refuses
KGP's git-hosted karma fork without `allow_git`), then `python3 spikes/web-wasm/tools/precache.py <dist>`.

## 1. Inventory: what blocks a `wasmJs` target today (rel/0.5.0)

Nearly all shared code lives in `jvmSharedMain` (JVM + Android) and the `desktop:*` modules are JVM-only; `commonMain`
exists only in `core:ink` (24 lines) and `platform:api`. Lines = main source lines.

| Module | Lines | Blockers for wasmJs | Fix | Size |
|---|---|---|---|---|
| core:model | 3.0 k (JVM lib) | java.io (8), java.nio (8), java.text (2) | make KMP; kotlinx-io, own date/number formatting | S |
| core:commands | 1.1 k (JVM lib) | none (2 JVM-isms) | make KMP | XS |
| core:designsystem | 5.5 k | Compose only; icon library loading on non-Android | move to commonMain; check `oneui` icon resources load as Compose resources | S |
| core:ink | 1.4 k | androidx.ink brush/strokes/geometry/storage (native libink), java.io (15) | spike's `ink-codec` (decode) + writer, `StrokeMesher` instead of `Stroke.shape`; keep androidx.ink impl on Android/JVM behind an interface | L |
| core:document | 2.5 k | java.io (15), java.util.zip (12), java.nio (6), androidx.ink (4) | kotlinx-io; spike's ZIP reader + a writer (stored entries, or deflate via `CompressionStream` on web) | M |
| core:render-api | 0.3 k | androidx.ink Stroke types | take `StrokeInputs`/outlines instead of `Stroke` | S |
| core:render-skia | 0.2 k (desktop lib) | org.jetbrains.skia (ok on wasm via Skiko), androidx.ink | render meshed outlines; Skiko exists for wasm | S |
| core:richtext-common | 4.9 k | commonmark (Java library), java.math (6), java.text | JetBrains `markdown` (KMP, has wasm) or own parser for our subset | M |
| core:database | 1.3 k | Room (+ SQLite natives), javax.inject | web: catalog in memory + OPFS/IndexedDB behind the repository interfaces (cloud-and-web 6.1); check Room/androidx.sqlite web support at the time | M |
| core:data | 4.4 k | DataStore (24), java.io (24), java.util (18), javax.inject (15), javax.crypto/java.security | settings store interface with an OPFS/localStorage impl; WebCrypto (async) for crypto; drop javax.inject | L |
| core:files | 0.5 k | java.nio (8), java.io, java.security | OPFS / File System Access impl behind the existing interface | S |
| core:security | 0.6 k (JVM lib) | javax.crypto (7), java.security | WebCrypto impl (suspend API) | M |
| core:sdocx | 5.9 k (JVM lib) | java.util.zip, java.security, java.io | after the ZIP/crypto ports above | M |
| core:export-api | 0.2 k | java.io | kotlinx-io `Sink` | XS |
| feature:notes/settings/share/textdoc/lock/files/composer | 0.03-7.9 k | via core:data; composer: androidx.ink (13), java.util/io/text; files: java.time/nio | follow core ports; composer's ink paths onto the mesher interface | M |
| platform:api | 0.5 k | java.io (4) in jvmSharedMain | kotlinx-io | XS |
| desktop:screens-* , text-input, gallery, app | ~26 k (desktop libs) | AWT (23 imports), java.io (49), nio, Skia direct | become the web/Electron UI: move to common, replace AWT clipboard/IME/keymap with Compose Web's; `desktop:text-input`'s own IME bridge is not needed on web | L |
| native:* (Rust via JNI: search, hotkey, probe) | 0.3-0.5 k each | JNI | search: Kotlin impl exists (`native:search-kotlin`), or tantivy compiled to Wasm later; hotkey -> Electron `globalShortcut` | S |

S = days, M = 1-2 weeks, L = 2-4 weeks. Estimated total to a feature-parity web/Electron app: **6-10 builder-weeks** for
the ports, plus UI parity polish. Most of it is mechanical and also makes the shared code cleaner for Android.

## 2. Rendering a real note without libink

- `sample.ssnote` (desktop test fixture) + an added JPEG opens in **4-13 ms** (unzip, inflate, proto decode, mesh, image
  decode); title, body text, image and all pages render (`web-viewer-top.png`).
- Pixel comparison with the desktop Skia goldens (`core/render-skia/src/test/resources/goldens`, 540 px wide;
  `compare-diff.txt`, `pair-*.png`; differing = any channel off by > 48):

| Render | Desktop ink px | Web ink px | Differing px |
|---|---|---|---|
| page 0 full, light / dark | 103 / 102 | 113 / 113 | 1 / 0 |
| page 1 full, light / dark | 58 / 57 | 60 / 60 | 0 / 0 |
| page 0 ink close-up (fountain pen), light / dark | 14,359 / 14,356 | 15,165 / 15,165 | 9.9 % / 8.7 % of ink |
| page 1 ink close-up (highlighter), light / dark | 34,380 / 34,377 | 34,364 / 34,365 | 0.2 % / 0.0 % |

  Before smoothing, straight joins between sparse inputs looked angular (13-19 % off); a clamped cubic B-spline over the
  inputs (libink models a path that cuts corners) fixed the shapes. What remains is the fountain pen's width response
  (libink's speed/pressure modelling) and end caps. Not done: pencil texture/per-vertex opacity, speed thinning.
  Gate in desktop-app.md section 4 (< 1 % of pixels) is met on full pages, not yet on the fountain close-up.

## 3. Live drawing

Headless Chromium with `--enable-gpu` (real Radeon 780M through ANGLE/GL; plain headless falls back to SwiftShader).
Pen strokes sent as CDP pointer events (`pointerType: pen`, force 0.2 -> 0.9, tiltX 30, tiltY -15), 120 moves at
4 ms. Synthetic page: 2,000 squiggles of 40 inputs (3.27 M outline vertices), all five pen families.

| Page | Frame interval p50 / p95 / max | Frames > 20 ms | Pen-up frame |
|---|---|---|---|
| empty | 16.7 / 16.7 / 16.8 ms | 0 | 0.6 ms |
| 2,000 strokes, bitmap cache (incremental) | 16.7 / 16.7 / 16.8 ms | 0 | 0.5 ms |
| 2,000 strokes, full cache rebuild on pen-up (first version) | 16.7 ms while drawing | 0 | 365 ms hitch |
| 2,000 strokes, every stroke redrawn each frame | 33-50 / 50 / 67 ms | all | - |
| 4,000 strokes, redrawn each frame | 100 / 100 / 117-133 ms | all | - |

Software rendering (SwiftShader, no GPU): ~30 fps floor even on an empty page; see the addendum at the end.

- Smooth drawing needs what the desktop plan already says (desktop-app.md 4a): committed ink in a cached layer
  (bitmap/tiles), only the wet stroke redrawn. Redrawing 2,000 strokes per frame is too slow because the spike's mesher
  emits one convex hull per input segment (~1,600 vertices per stroke); one outline per stroke (or libink compiled to
  Wasm) would cut that by >10x. Zoom/pan needs tiles per zoom level, as on desktop.
- Pressure: Compose's `PointerInputChange.pressure` carries the DOM pressure (0.9 = 0.9; mouse = 1.0).
- Pen vs touch: **Compose Web reports a pen as `PointerType.Touch`**. Palm rejection ("draw with pen only") must read
  `PointerEvent.pointerType` from the DOM; the spike's capture-phase tracker (`installPenTracker` in `Js.kt`) does
  that, and also gives tilt, twist and coalesced-event counts (360 moves, 360 coalesced here). For full-rate pen
  input the capture should use `getCoalescedEvents()` (and `getPredictedEvents()` for prediction) directly.
- Not tested with a physical tablet (none attached); CDP pen events go through the same Blink PointerEvent path.

## 4. Text

On `BasicTextField(TextFieldState)` and a `TextFieldValue` field with live mark styling:
- Typing, Japanese IME composition (`imeSetComposition` にほんご shows inline with underline) and commit (日本語),
  Hindi (नमस्ते) with a bundled Noto Devanagari font, Shift+Arrow selection by grapheme (स्ते is one step), Ctrl+A,
  Ctrl+C (clipboard gets the text), Ctrl+V, Ctrl+Z / Redo: all work.
- Broken or different:
  - **Undo is per character**: typing " word" then one Ctrl+Z removes only "d" (Android/desktop group a word).
    Our own `RichText` history (feature:composer) would replace this anyway.
  - **No system font fallback**: Compose Web draws with its own fonts; Devanagari/CJK glyphs need bundled fonts
    (Noto Devanagari 244 KB, a JP subset 79 KB here; full CJK is 5-16 MB, so load per script on demand).
  - Typed text reaches the state on the next frame; a click in the same frame (only automation does that) sees the old
    value.
  - Real OS IMEs (ibus/fcitx, Windows IME, macOS) not tested here (no IME installed; CDP drives Blink's IME path). The
    candidate-window position must be checked by hand on each OS before shipping.
- Rich text: a `VisualTransformation` with identity offsets styles bold/italic/headings live. The real editor would
  port the desktop `RichText` surface (own layout over Compose `Paragraph`) without the AWT bridge.

## 5. PWA and storage

- `manifest.webmanifest` (standalone, icons, `file_handlers` for `.ssnote`) + `sw.js` (precache list from
  `precache.json`, cache-first). Chrome: `Page.getInstallabilityErrors` = none; after the first visit the SW controls
  the page, 11 files cached; reload with the network off starts in 0.13 s.
- OPFS `NoteStore`: save 28 ms, survives reload. `navigator.storage.persist()` = false in a fresh headless profile
  (Chrome grants it to installed or well-used sites; Firefox asks the user; quota here 10 GB).
- Browser limits to plan for (from the platforms' documentation, not tested here):
  - Wasm GC is required: Chrome/Edge 119+, Firefox 120+, Safari 18.2+. Compose's Kotlin/JS fallback covers older ones.
  - Firefox desktop: no full PWA install on Linux/macOS (only Windows "taskbar tabs"); runs fine as a tab.
  - Safari: "Add to Dock" on macOS 14+; script-written storage of a site not added to the Dock/Home Screen is deleted
    after 7 days without a visit (ITP); OPFS `createWritable` only in recent Safari.
  - Storage can be evicted under pressure unless persisted: the web app must treat local data as a cache of the cloud
    copy, or (in Electron) store notes as real files.

## 6. Size, speed, memory

| Part | Raw | gzip | brotli |
|---|---|---|---|
| Skiko wasm (Skia) | 8.65 MB | 3.33 MB | 2.62 MB |
| App wasm (Compose + spike) | 3.92 MB | 1.23 MB | 0.92 MB |
| samesame.js (loader) | 0.53 MB | 0.10 MB | 0.08 MB |
| Fonts (Devanagari + JP subset) | 0.32 MB | 0.17 MB | 0.14 MB |
| **Total** | **13.7 MB** | **~4.8 MB** | **~3.8 MB** |

- Load (headless Chromium, 3 fresh profiles, brotli from localhost): FCP 0.40-0.49 s, note on screen 0.18-0.49 s;
  warm (HTTP cache + SW) 0.18-0.22 s.
- Throttled first visit (server-side shared link, RTT per request): 50 Mbps/20 ms 1.0 s, 20 Mbps/40 ms 2.2 s,
  9 Mbps/60 ms 4.5 s. Later starts come from the SW cache.
- Memory: JS heap 12 MB; largest Chromium process ~263 MB RSS. Electron, all processes: ~706 MB working set (browser
  229, GPU 193, utility 96, renderer 237), vs the 400 MB target for 10 open notes in desktop-app.md 4a (Electron's
  baseline alone is most of that; the JVM desktop app was not measured in this spike).
- The real app will be larger: more screens, Material icons, markdown, PDF (pdf.js or PDFium-wasm, +2-4 MB).

## 7. Electron check

`spikes/web-wasm/electron`: Electron 45.6.2 loads the same `dist/` from an `app://` privileged scheme.
- With every http(s)/ws request cancelled (`SAMESAME_OFFLINE=1`): window -> note on screen in 1.75 s from process
  launch (page-side 0.44 s); a test fetch to the internet fails as expected.
- Open file: the web app's "Open file" calls `window.samesameNative.openFile()` (preload) -> IPC ->
  `dialog.showOpenDialog` -> bytes back; `sample.ssnote` opened and rendered (`electron-opened.png`; the automated run
  answers the dialog through `SAMESAME_TEST_OPEN`, the real dialog path is the same handler).
- OPFS works in Electron; service workers don't on `app://` (not needed: files are local).
- Size: Electron runtime zip 124 MB (275 MB unpacked) + app 13.7 MB raw -> **~128 MB download zip** before
  installer compression (electron-builder's NSIS/DMG/AppImage typically ~85-110 MB).

## 8. Options in detail

| | (a) PWA only | (b) Web build + Electron | (c) Compose Desktop + web |
|---|---|---|---|
| Works now | view, draw (pressure), type incl. IME, offline, install in Chrome/Edge | (a) + offline without SW, native open dialog, OPFS | desktop app on Linux (rel/0.5.0); web would be a second host |
| Missing | file associations outside Chromium, global hotkey, tray, storage eviction risk, Safari/Firefox install gaps | signing/notarizing, auto-update, packaging per OS (electron-builder) | libink for win-x64/arm64, mac-x64, linux-arm64; Rust pen shims per OS; jpackage per OS; and all of (a)'s web work anyway |
| Effort to desktop parity | ports (6-10 wk) + web storage/sync layer | ports + ~1-2 wk shell (menus, hotkey, file association, updater) | ongoing: two hosts, two input/IME stacks, natives per OS |
| Risks | Compose Web is **Beta**; pen = Touch in Compose; per-char undo; font fallback; eviction | Beta as (a); 128 MB / ~700 MB RAM; Chromium security updates to ship | duplicate work; libink builds may fail per platform (D0-a fallback = no drawing) |

Recommendation for the next phase: keep `ink-codec` (move into `core:ink` common code with a writer), keep the
`StrokeMesher` interface and improve its output (single outline per stroke; evaluate compiling the Ink C++ core to
Wasm with Emscripten for exact parity), port the shared modules to `commonMain` in the order core:model -> document ->
ink -> richtext -> data, keep `NoteStore`/OPFS + the PWA files, and keep the Electron shell + `tools/` measurement
scripts as the perf/regression job.

## Addendum: software rendering (no GPU)

Same drawing run with Chromium's software WebGL (SwiftShader), as on a machine whose GPU Chrome blocklists:

| Page | Frame interval p50 / p95 / max | Frames > 20 ms (of ~119) |
|---|---|---|
| empty | 33.3 / 50 / 50-67 ms | 77-79 |
| 2,000 strokes, bitmap cache | 33.3 / 50 / 67 ms | 76-78 |
| 2,000 strokes, redrawn each frame | 533 / 533-550 / 550-617 ms | all |
| 4,000 strokes, redrawn each frame | 1,067 / 1,083-1,117 / 1,133-1,183 ms | all |

With the cache, ink count doesn't matter; software compositing of a 1400x1000 Skia canvas is the ~30 fps floor. A
software-only machine gets usable but not smooth drawing; GPU acceleration (the normal case in Chrome/Edge/Electron)
is needed for the 60 Hz target. Text, OPFS and offline results were identical to the GPU run.
