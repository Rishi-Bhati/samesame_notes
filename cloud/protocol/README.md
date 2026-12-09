# SameSame Cloud Wire Protocol (`cloud/protocol/`)

## Format Choice: JSON Schema (Draft 2020-12) over Protobuf

We chose **JSON Schema** as the single source of truth for the wire protocol:

1. **Payload dominance**: 90–99% of bytes on the wire are opaque E2E ciphertext (base64url-encoded AES-256-GCM / XChaCha20-Poly1305) or raw binary blob chunks (`application/octet-stream`). Switching envelope metadata (`seq`, `noteId`, `nonce`, `serverTime`) to protobuf saves only ~30–60 bytes per message while blob transfers already use raw binary HTTP bodies.
2. **Zero native toolchain friction across 4 targets**: SameSame targets Cloudflare Workers (TS), Android (Kotlin), Compose Desktop (JVM), and Compose Web (Kotlin/Wasm). JSON Schema needs no `protoc` binary, no Wire/Protobuf Gradle plugins, and no generated binary parsers inside Wasm.
3. **Direct codegen**: `protocol/scripts/codegen.mjs` reads `schema/samesame-cloud.schema.json` and deterministically emits:
   - `generated/ts/protocol.ts` (TypeScript interfaces & discriminated unions)
   - `generated/kotlin/CloudProtocol.kt` (`@Serializable` `kotlinx.serialization` data classes & enums)
4. **Debuggability & forward compatibility**: Human-readable envelopes make local `wrangler dev` inspection trivial while keeping all note content strictly opaque ciphertext.

## Regenerating types

```bash
cd cloud
npm run codegen
```
