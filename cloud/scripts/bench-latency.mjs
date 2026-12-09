#!/usr/bin/env node
/**
 * Measures local wrangler dev latency:
 *   1. Save-sync push on Device A -> VaultDO notification -> pull & decrypt on Device B (200 runs)
 *   2. Live relay message on Device A -> NoteRoomDO broadcast & decrypt on Device B (200 runs)
 *   3. Ephemeral live presence/preview relay A -> B (200 runs)
 */
import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { SameSameCloudClient } from "../client/src/client.ts";
import { decryptJson, deriveSubkey, encryptJson, generateRandomKeyBytes } from "../client/src/crypto.ts";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const cloudDir = path.resolve(__dirname, "..");
const persistDir = "/mnt/data/Users/Open/tests/samesame-cloud/c0a/wrangler-bench";
const PORT = 18787;
const BASE_URL = `http://127.0.0.1:${PORT}`;
const RUNS = 200;

fs.rmSync(persistDir, { recursive: true, force: true });
fs.mkdirSync(persistDir, { recursive: true });

function percentile(sorted, p) {
  const idx = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return sorted[Math.max(0, idx)];
}

function summarize(samples) {
  const sorted = [...samples].sort((a, b) => a - b);
  const mean = sorted.reduce((acc, v) => acc + v, 0) / sorted.length;
  return {
    n: sorted.length,
    minMs: Number(sorted[0].toFixed(2)),
    p50Ms: Number(percentile(sorted, 50).toFixed(2)),
    p95Ms: Number(percentile(sorted, 95).toFixed(2)),
    p99Ms: Number(percentile(sorted, 99).toFixed(2)),
    maxMs: Number(sorted[sorted.length - 1].toFixed(2)),
    meanMs: Number(mean.toFixed(2)),
  };
}

async function waitForHealth(url, timeoutMs = 20000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    try {
      const res = await fetch(`${url}/api/health`);
      if (res.ok) return;
    } catch {
      // retry
    }
    await new Promise((r) => setTimeout(r, 200));
  }
  throw new Error(`wrangler dev did not become healthy within ${timeoutMs}ms`);
}

function openWs(url) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    const timer = setTimeout(() => reject(new Error(`WS connect timeout: ${url}`)), 5000);
    ws.addEventListener("open", () => {
      clearTimeout(timer);
      resolve(ws);
    });
    ws.addEventListener("error", (err) => {
      clearTimeout(timer);
      reject(err);
    });
  });
}

function nextMessage(ws, predicate, timeoutMs = 5000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error("WS message timeout"));
    }, timeoutMs);
    const onMsg = (ev) => {
      const parsed = JSON.parse(String(ev.data));
      if (!predicate || predicate(parsed)) {
        cleanup();
        resolve(parsed);
      }
    };
    const cleanup = () => {
      clearTimeout(timer);
      ws.removeEventListener("message", onMsg);
    };
    ws.addEventListener("message", onMsg);
  });
}

const wrangler = spawn(
  path.join(cloudDir, "node_modules", ".bin", "wrangler"),
  [
    "dev",
    "--config",
    "worker/wrangler.jsonc",
    "--local",
    "--ip",
    "127.0.0.1",
    "--port",
    String(PORT),
    "--inspector-port",
    "0",
    "--persist-to",
    persistDir,
  ],
  { cwd: cloudDir, stdio: ["ignore", "pipe", "pipe"] }
);

let wranglerLogs = "";
wrangler.stdout.on("data", (d) => (wranglerLogs += d.toString()));
wrangler.stderr.on("data", (d) => (wranglerLogs += d.toString()));

try {
  await waitForHealth(BASE_URL);

  const accountId = "bench-acct";
  const devA = new SameSameCloudClient({ baseUrl: BASE_URL, accountId });
  const devB = new SameSameCloudClient({ baseUrl: BASE_URL, accountId });

  await devA.bootstrap("SAMESAME-DEV-SETUP", "Phone A", "android");
  const { code } = await devA.createPairingCode(300);
  await devB.pairWithCode(code, "Desktop B", "desktop");

  const vaultKey = generateRandomKeyBytes();
  const noteKey = await deriveSubkey(vaultKey, "note:bench-note", "aes-gcm");

  // Sample realistic encrypted batch (~1.4 KB plaintext: 10 stroke points + text delta)
  const sampleSavePayload = {
    records: [
      { id: "stroke-1", type: "stroke", points: Array.from({ length: 40 }, (_, k) => [k * 2.5, k * 1.3, 0.7]) },
      { id: "text-1", type: "text_crdt_delta", bytes: "A".repeat(256) },
    ],
  };

  // --- Benchmark 1: Save-sync A -> B (200 runs) ---
  const vaultWsB = await openWs(devB.wsUrl("/ws/vault"));
  const saveLatencies = [];
  let cursorB = 0;

  // Warmup (5 runs)
  for (let i = 0; i < 5; i++) {
    const waitNotif = nextMessage(vaultWsB, (m) => m.type === "note_changed" && m.noteId === "bench-save");
    await devA.pushNoteUpdate("bench-save", noteKey, `warm-${i}`, sampleSavePayload);
    await waitNotif;
    const pulled = await devB.pullNoteUpdates("bench-save", noteKey, cursorB);
    cursorB = pulled.raw.latestSeq;
  }

  for (let i = 0; i < RUNS; i++) {
    const waitNotif = nextMessage(vaultWsB, (m) => m.type === "note_changed" && m.noteId === "bench-save");
    const t0 = performance.now();
    await devA.pushNoteUpdate("bench-save", noteKey, `save-${i}`, { ...sampleSavePayload, seqIdx: i });
    await waitNotif;
    const pulled = await devB.pullNoteUpdates("bench-save", noteKey, cursorB);
    const t1 = performance.now();
    if (pulled.updates.length !== 1 || pulled.updates[0].data.seqIdx !== i) {
      throw new Error(`Unexpected save-sync payload at run ${i}`);
    }
    cursorB = pulled.raw.latestSeq;
    saveLatencies.push(t1 - t0);
  }
  vaultWsB.close();

  // --- Benchmark 2: Live relay (persisted stroke-end op) A -> B (200 runs) ---
  const roomWsA = await openWs(devA.wsUrl("/ws/note/bench-live"));
  const roomWsB = await openWs(devB.wsUrl("/ws/note/bench-live"));
  await new Promise((r) => setTimeout(r, 100)); // drain initial room_state/peer_joined

  const strokePayload = {
    type: "stroke_end",
    strokeId: "s-live",
    points: Array.from({ length: 24 }, (_, k) => [k * 3, k * 2, 0.6]),
  };

  // Warmup (5 runs)
  for (let i = 0; i < 5; i++) {
    const enc = await encryptJson(noteKey, { ...strokePayload, i }, "bench-live");
    const waitOp = nextMessage(roomWsB, (m) => m.type === "op" && m.updateId === `lwarm-${i}`);
    roomWsA.send(JSON.stringify({ type: "op", updateId: `lwarm-${i}`, ciphertext: enc.ciphertext, nonce: enc.nonce, persist: true }));
    const op = await waitOp;
    await decryptJson(noteKey, op.ciphertext, op.nonce, "bench-live");
  }

  const livePersistedLatencies = [];
  for (let i = 0; i < RUNS; i++) {
    const updateId = `live-${i}`;
    const waitOp = nextMessage(roomWsB, (m) => m.type === "op" && m.updateId === updateId);
    const t0 = performance.now();
    const enc = await encryptJson(noteKey, { ...strokePayload, i }, "bench-live");
    roomWsA.send(JSON.stringify({ type: "op", updateId, ciphertext: enc.ciphertext, nonce: enc.nonce, persist: true }));
    const op = await waitOp;
    const dec = await decryptJson(noteKey, op.ciphertext, op.nonce, "bench-live");
    const t1 = performance.now();
    if (dec.i !== i) throw new Error(`Mismatch live op ${i}`);
    livePersistedLatencies.push(t1 - t0);
  }

  // --- Benchmark 3: Live presence / unpersisted relay A -> B (200 runs) ---
  const presenceLatencies = [];
  for (let i = 0; i < RUNS; i++) {
    const waitPres = nextMessage(roomWsB, (m) => m.type === "presence");
    const t0 = performance.now();
    const enc = await encryptJson(noteKey, { x: i, y: i * 2, tool: "pen" }, "bench-live");
    roomWsA.send(JSON.stringify({ type: "presence", ciphertext: enc.ciphertext, nonce: enc.nonce }));
    const msg = await waitPres;
    const dec = await decryptJson(noteKey, msg.ciphertext, msg.nonce, "bench-live");
    const t1 = performance.now();
    if (dec.x !== i) throw new Error(`Mismatch presence ${i}`);
    presenceLatencies.push(t1 - t0);
  }

  roomWsA.close();
  roomWsB.close();

  const report = {
    runs: RUNS,
    saveSyncAtoB: summarize(saveLatencies),
    liveRelayPersistedAtoB: summarize(livePersistedLatencies),
    livePresenceEphemeralAtoB: summarize(presenceLatencies),
  };
  console.log(JSON.stringify(report, null, 2));
} catch (err) {
  console.error("Benchmark failed:", err);
  console.error("wrangler logs:\n", wranglerLogs);
  process.exitCode = 1;
} finally {
  wrangler.kill("SIGTERM");
  fs.rmSync(persistDir, { recursive: true, force: true });
}
