# C0-d: text CRDT for note bodies — findings

Branch `spike/cloud-c0d-crdt`. Everything below was measured in this folder (`rust-bench/`, `node/`, `jni-shim/`, `jvm/`; raw
numbers in `results/`). Workload: 200,000-char body (ASCII words, newline every 40-140 chars) with 2,001 marks (rotating bold,
italic, underline, strike, colour, highlight, size, link); typing = 1,000 batches x 10 chars at one cursor; merge = two replicas,
500 edits + 20 marks each inside the same ~2 KB window, then exchange updates. Host: Linux x86_64, release builds. Versions: loro
1.20.0, yrs 0.28.2, automerge 0.12.0 (Rust); loro-crdt 1.20.0, ywasm 0.28.2, yjs 13.6.33, @automerge/automerge 3.5.0 (JS).

## Recommendation

**Loro.** It is the only one of the three that is fast on every axis we care about (live typing, remote apply, merge, load) *and*
gets rich text right (Peritext-style marks with a per-key expand rule, clean last-writer-wins for overlapping marks of the same
key, UTF-16 indices). Costs: the biggest native binary (3.8 MB per ABI stripped, 1.5 MB gzip Wasm), no ready-made Kotlin binding
(we write a thin one, plan below), and a snapshot that is 2-3x Automerge's (mitigated by deflating before encryption).

**Runner-up: Yrs.** Smallest and fastest to apply, smallest native binary (0.76 MB), Yjs-wire-compatible so the web can use plain
JS (`yjs`, no Wasm) — verified. It loses on rich text: no per-key expand rules (typing at the end of a link extends the link unless
we insert with explicit null attributes every time) and overlapping concurrent marks of the same key lose formatting on the tail
(see "Rich text" below). Pick Yrs only if binary size or Yjs ecosystem compatibility outweighs mark fidelity.

**Automerge: not recommended.** Smallest snapshot, but applying a remote update is O(document): 29-35 ms per 10-char update on a
200k-char body (3.4 ms at 20k chars), and 25 MB RSS (67 MB peak) after load. Fine for batch sync, wrong for live co-editing and
for loading long notes on phones.

## Comparison

| | Loro | Yrs | Automerge |
|---|---|---|---|
| Licence (core) | MIT | MIT (GitHub shows NOASSERTION) | MIT |
| Rust crate / last release | loro 1.20.0, 2026-12-04 | yrs 0.28.2, 2026-11-19 | automerge 0.12.0, 2026-09-16 |
| Kotlin/JVM/Android binding | none; `loro-ffi` 1.19.1 (uniffi 0.31, MIT) can generate Kotlin; Loro itself ships Swift/Python/RN only | none maintained: `ykt` (2023, archived), `yffi` C ABI, `y-uniffi` is Swift-only WIP | `automerge-java` 0.0.9 (2026-04-22, JNI, Android AAR, 48 stars, **no licence file**) |
| Wasm / JS | `loro-crdt` npm (wasm) | `ywasm` npm (wasm) **or pure-JS `yjs`** (same wire format) | `@automerge/automerge` npm (wasm) |
| Wasm size raw / gzip | 4.58 MB / 1.54 MB | 1.00 MB / 0.35 MB (yjs: pure JS) | 3.64 MB / 1.14 MB |
| Native .so, x86_64, LTO + strip, one engine (gzip) | 3.85 MB (1.87) | 0.76 MB (0.37) | 2.23 MB (1.05) |
| Build 200k body + 2,001 marks (Rust) | 8 ms | 30 ms | 169 ms |
| Snapshot bytes (after deflate) | 220,034 (165,774); shallow 114,692; all-updates 218,871 (54,083) | 300,285 (76,046); v2 233,285 (52,379) | 74,058 (73,953) |
| Load snapshot (Rust / Node-Wasm / JVM-JNI) | 0.8 / 5.9 / 0 ms | 1.1 / 10 (ywasm), 11.6 (yjs) / 1 ms | 66 / 126 / 46 ms |
| RSS after load (Rust) | 9.6 MB | 6.6 MB | 24.9 MB (peak 67 MB) |
| Typing local p50 (Rust / JVM incl. export) | 3 us / 3 us | 30 us / 72 us | 90 us / 90 us |
| Typing update bytes per 10-char batch | 96 | 46 | 134 |
| Remote apply p50 per batch (Rust / Node) | 4 us / 45 us | 1 us / 2 us (yjs 6) | **35,209 us / 51,826 us** |
| Merge 2 replicas x (500 edits + 20 marks) | 1.5-2.8 ms, 5.6 KB update | 0.4 ms, 18 KB | 39 ms, 9 KB |
| Converges (text + runs) | yes | yes | yes |
| Per-key mark expand rule | yes (`config_text_style`) | **no** | yes (per `mark` call) |
| Overlapping concurrent same-key marks | per-char LWW, clean | **loses format on the tail** | per-char LWW, clean |
| UTF-16 indices (Kotlin `String`) | yes (`*_utf16` calls) | yes (`OffsetKind::Utf16`) | yes (`TextEncoding::Utf16CodeUnit`) |
| Compaction | shallow snapshot (drops history) | GC on by default, v2 encoding | save() (compacts, keeps history) |

JVM numbers come through our JNI shim over the same Rust code, so they mostly show that JNI crossing costs nothing measurable
(String/byte[] copies are in the noise next to the library work). 500 edits with 10-char batches are ~50-130 bytes per update for
all three: end-to-end encryption overhead per update (nonce + tag) will dominate.

Android: no NDK or Android Rust targets installed, so **no Android .so was built**. The x86_64 sizes above are the estimate;
arm64-v8a release builds are typically within about +-15%. With three ABIs (arm64-v8a, armeabi-v7a, x86_64 for emulator) Loro adds
roughly 3-4 MB per ABI to the APK; a per-ABI split or App Bundle makes it ~2 MB over the wire per device.

## Cross-platform proof

An update produced by one platform applies on the other with identical text and identical run count (2,009 runs after typing
and marks); fixtures are in `rust-bench` (`fixture`/`verify`), `node/crosscheck.mjs`, `jvm/spike/JvmBench.java verify`.

- Rust -> Wasm/JS and Wasm/JS -> Rust: Loro<->loro-crdt, Yrs<->ywasm, Yrs<->yjs (pure JS), Automerge<->@automerge: all pass.
- Rust -> JVM (JNI shim, JDK 21): all three pass.
- Not done: Android device run (no NDK) and a separate Wasm->JVM leg (it is the same Rust core as the Rust->JVM leg).

## Rich text (our span model onto marks)

Source model: `core/model/.../richtext/RichText.kt` on rel/0.5.0: `text`, `runs: List<TextRun(length, CharStyle)>`,
`paragraphs: List<ParagraphStyle>` (one per `\n`, so count('\n') + 1), inline objects as U+FFFC with `CharStyle.objectId`.

| Model field | CRDT mapping | Notes |
|---|---|---|
| bold, italic, underline, strikethrough | boolean mark `bold`, `italic`, `underline`, `strike`; expand After (typing at the end continues the style) | unmark to turn off |
| color, highlight | string mark `color`, `highlight` (`#RRGGBB`, or ARGB as i64) | overlapping concurrent colours: LWW per character (Loro, Automerge) |
| fontSize | number mark `size` | |
| link | string mark `link`, expand **None** (matches `RichTextOps.typingStyle`: typing at a link end does not extend it) | Yrs cannot do per-key expand |
| objectId (inline object) | mark `obj` = id on the single U+FFFC char, expand None | |
| paragraph align/indent/list/checkbox/checked | scalar marks `p.align`, `p.indent`, `p.list`, `p.checkbox`, `p.checked` on the **`\n` character that ends the paragraph** (expand None) | verified in all three (probe `newline_para_marks`) |

Probe results (`results/richtext-*.json`):
- Typing at the start of a bold run does not extend it; at the end it does; an unmark in the middle splits correctly: identical in all three.
- Typing at the end of a link: Loro and Automerge keep the link out; **Yrs extends the link** (no per-key expand; workaround is
  writing every insert with explicit null attributes for `link`/`obj`/`p.*`).
- Concurrent colour red [0,5) vs blue [3,8): Loro `[hel red][lo wo blue][rld]`; Automerge `[hello red][ wo blue]`; **Yrs
  `[hel red][lo blue][" wo" unformatted]`** because the red end marker cancels the later blue on the tail.
- A bold range concurrent with typing inside it: all converge to a fully bold text including the new characters.
- UTF-16: emoji (surrogate pair) marked with indices 1..3 works in all three when the UTF-16 mode is enabled.

Does not fit cleanly (all three):
1. **The last paragraph has no `\n`**, so it has nowhere to carry its style. Keep a permanent trailing `\n` in the CRDT text
   (Quill-style) and drop it when mapping to `RichText`.
2. **Paragraph split/merge**: pressing Enter must write the new `\n` with the paragraph's `p.*` marks; deleting a `\n`
   merges two paragraphs and the surviving `\n` wins (the Samsung-style "merged paragraph takes the first style" is a policy
   we apply in the bridge, not something the CRDT gives).
3. Concurrent paragraph-style edits are per-key LWW (fine); a concurrent split + restyle can leave halves with different styles.
4. `CharStyle` has no "default" state in the CRDT: reading means "no mark = default"; marks equal to the default must be unmarked,
   not written.

## Kotlin binding plan (KMP: android + jvm + wasmJs)

1. **Interface first** (modular rule): `core:crdt-api` with one Kotlin interface `TextCrdt` (create/load snapshot, insert, delete,
   mark/unmark by `CharStyle` key, set/clear paragraph attrs, `exportDelta(sinceVersion)`, `exportSnapshot()` (shallow for
   compaction), `import(bytes)`, `version()`, `toRuns()` and a change listener delivering a delta). Bytes in/out only, so updates
   are opaque to the sync layer and E2E encryption sits above it. Engine in its own module `core:crdt-loro`; one composition root.
2. **Android + desktop JVM: our own thin Rust façade** (`crdt-core`, ~15 functions over `loro::LoroDoc`) built as a cdylib and
   loaded with JNI. The `jni-shim` in this spike is the proof (all three engines, `jni` 0.21, loads on JDK 21). Alternative:
   generate Kotlin with uniffi 0.31 from `loro-ffi`; this exposes the whole Loro API and ties us to Loro's release cadence.
   Prefer the thin façade: smaller .so (only text), stable API for our own tests, and the same façade crate compiles to Wasm.
   ABIs: arm64-v8a, armeabi-v7a, x86_64 (emulator); desktop: linux-x86_64, macos-arm64/x86_64, windows-x86_64 packaged as
   resources and extracted at start.
3. **wasmJs**: either call the `loro-crdt` npm package through Kotlin/Wasm JS externals (works today, 1.5 MB gzip) or build our own
   façade with wasm-bindgen + `wasm-opt -Oz` (expected well below the npm package, which bundles several targets; not measured here).
   Same update bytes either way (proven above for Rust<->npm).
4. **Build/CI**: cargo-ndk for Android, plain cargo for desktop, `wasm32-unknown-unknown` for the web; Gradle tasks wrap them. Needs
   the NDK and rustup targets that this machine lacks (Arch rustc cannot use the official wasm32 std; the spike used rustup in a
   scratch dir).

## RichText <-> CRDT bridging in the editor

- **Local edits**: the editor already emits edit events (`EditEvent`, `BodyText`/`RichTextOps`). Each event becomes CRDT ops
  using UTF-16 indices (same as `String`): replace -> `delete` + `insert` (then marks only where the typing style differs from
  what expand gives), style toggle -> `mark`/`unmark` over the selection, paragraph style change -> `p.*` marks on the paragraph's
  `\n`. One `commit` per input batch (the 100 ms batching in the brief) produces one update.
- **Remote updates**: after `import`, read the change delta (Loro text events: retain/insert/delete with attributes) and apply it to
  `BodyText` as a minimal splice; if a delta is awkward (large merge, undo), rebuild from `to_delta()` and diff against the current
  `RichText` (cheap: 2,000 runs convert in well under a millisecond-scale budget on desktop, measure on device).
- **Selection/cursor** must be remapped through remote edits with Loro cursors (stable positions) instead of integer offsets.
- **Undo** stays local (Loro `UndoManager`) so one device cannot undo another's edits.
- **Compaction**: snapshots happen on the client (the server only sees ciphertext): export shallow snapshot at the current
  frontier, deflate, encrypt, upload, then drop older updates. Deflating before encrypting saves ~25% on Loro (220 KB -> 166 KB)
  and is mandatory for Yrs v1.
- **Format bump**: `NoteDocument` stores the CRDT snapshot beside (or instead of) `RichText`; per the architecture rules this needs a
  format version bump and a reader for the old runs-based version (import = insert text + marks from runs).

## Caveats

- One workload, one machine, single runs per cell (typing p50 over 1,000 batches); differences of 2x or more are meaningful,
  smaller ones are not.
- Loro numbers use the built-in text type with marks; Loro's other containers (Tree, List) were not evaluated.
- Automerge's per-apply cost is the main negative; it may improve in later releases, and notes under ~20k characters apply in
  ~3 ms. Re-check if the choice is ever reopened.
- JVM benchmark is ASCII-only and JNI shim leaks mark key strings (spike code, not production).
