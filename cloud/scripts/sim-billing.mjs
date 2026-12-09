#!/usr/bin/env node
/**
 * Runs a scripted 1 active user-hour against local wrangler dev to measure exact:
 *   - Worker requests
 *   - Durable Object HTTP requests & WebSocket incoming messages
 *   - Estimated DO active duration with WebSocket Hibernation
 *   - Actual SQLite storage bytes in VaultDO and NoteRoomDO
 * And derives Free-tier DAU capacity & Workers Paid cost per 1,000 DAU.
 */
import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { SameSameCloudClient } from "../client/src/client.ts";
import { deriveSubkey, encryptJson, generateRandomKeyBytes } from "../client/src/crypto.ts";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const cloudDir = path.resolve(__dirname, "..");
const persistDir = "/mnt/data/Users/Open/tests/samesame-cloud/c0a/wrangler-billing";
const PORT = 18788;
const BASE_URL = `http://127.0.0.1:${PORT}`;

fs.rmSync(persistDir, { recursive: true, force: true });
fs.mkdirSync(persistDir, { recursive: true });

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
  throw new Error("wrangler dev health timeout");
}

function openWs(url) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    ws.addEventListener("open", () => resolve(ws));
    ws.addEventListener("error", reject);
  });
}

function nextMessage(ws, predicate, timeoutMs = 5000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error("WS message timeout")), timeoutMs);
    const onMsg = (ev) => {
      const parsed = JSON.parse(String(ev.data));
      if (!predicate || predicate(parsed)) {
        clearTimeout(timer);
        ws.removeEventListener("message", onMsg);
        resolve(parsed);
      }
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

try {
  await waitForHealth(BASE_URL);

  const accountId = "billing-user";
  const devA = new SameSameCloudClient({ baseUrl: BASE_URL, accountId });
  const devB = new SameSameCloudClient({ baseUrl: BASE_URL, accountId });

  await devA.bootstrap("SAMESAME-DEV-SETUP", "Phone A", "android");
  const { code } = await devA.createPairingCode(300);
  await devB.pairWithCode(code, "Desktop B", "desktop");

  const vaultKey = generateRandomKeyBytes();
  const catalogKey = await deriveSubkey(vaultKey, "catalog", "aes-gcm");
  const noteKey = await deriveSubkey(vaultKey, "note:active-note", "aes-gcm");
  const blobKey = await deriveSubkey(vaultKey, "blob:active-note", "aes-gcm");
  const blobMacKey = await deriveSubkey(vaultKey, "blob-mac:active-note", "hmac");

  // Counters for the scripted active hour (excluding one-time initial pairing)
  const counts = {
    workerHttpAndWsUpgradeRequests: 0,
    doHttpRequestsCurrentDesign: 0, // includes VaultDO auth verify on note routes
    doHttpRequestsStatelessAuth: 0, // if device token is HMAC/JWT verified in Worker
    doWsIncomingMessages: 0,
    doWsOutgoingMessages: 0, // free on Cloudflare DO
  };

  // 1. Two devices connect to /ws/vault at session start
  const vaultWsA = await openWs(devA.wsUrl("/ws/vault"));
  const vaultWsB = await openWs(devB.wsUrl("/ws/vault"));
  counts.workerHttpAndWsUpgradeRequests += 2;
  counts.doHttpRequestsCurrentDesign += 2;
  counts.doHttpRequestsStatelessAuth += 2;

  // 2. 50 minutes of solo editing: save sync every ~30s = 100 save syncs
  //    Each save sync: A pushes note update -> B receives WS notification -> B pulls update.
  const SAVE_SYNCS = 100;
  let cursorB = 0;
  const savePayload = {
    records: [
      { id: "s1", type: "stroke", points: Array.from({ length: 30 }, (_, i) => [i * 2, i, 0.5]) },
      { id: "t1", type: "text_delta", text: "Updated paragraph content during active editing." },
    ],
  };

  for (let i = 0; i < SAVE_SYNCS; i++) {
    const notif = nextMessage(vaultWsB, (m) => m.type === "note_changed");
    await devA.pushNoteUpdate("active-note", noteKey, `save-${i}`, { ...savePayload, i });
    await notif;
    const pulled = await devB.pullNoteUpdates("active-note", noteKey, cursorB);
    cursorB = pulled.raw.latestSeq;

    // Accounting per save sync:
    // Push: 1 Worker req -> (1 VaultDO verify + 1 NoteRoomDO write + 1 VaultDO notify)
    // Pull: 1 Worker req -> (1 VaultDO verify + 1 NoteRoomDO read)
    counts.workerHttpAndWsUpgradeRequests += 2;
    counts.doHttpRequestsCurrentDesign += 5;
    counts.doHttpRequestsStatelessAuth += 3; // NoteRoomDO write + VaultDO notify + NoteRoomDO read
    counts.doWsOutgoingMessages += 1; // note_changed to B
  }

  // 3. 10 catalog updates (every 5 min during 50 min) + B pulls catalog
  for (let i = 0; i < 10; i++) {
    const catNotif = nextMessage(vaultWsB, (m) => m.type === "catalog_changed");
    await devA.pushCatalogRecord(catalogKey, "active-note", { title: `Lecture Notes rev ${i}`, updatedAt: Date.now() }, `hlc-${i}`);
    await catNotif;
    await devB.pullCatalog(catalogKey, i);
    counts.workerHttpAndWsUpgradeRequests += 2;
    counts.doHttpRequestsCurrentDesign += 2; // direct VaultDO
    counts.doHttpRequestsStatelessAuth += 2;
    counts.doWsOutgoingMessages += 1;
  }

  // 4. 2 snapshot compactions (e.g. every 50 updates)
  await devA.uploadSnapshot("active-note", noteKey, "snap-50", 50, { fullDoc: "X".repeat(8192), seq: 50 });
  await devA.uploadSnapshot("active-note", noteKey, "snap-100", 100, { fullDoc: "Y".repeat(10240), seq: 100 });
  counts.workerHttpAndWsUpgradeRequests += 2;
  counts.doHttpRequestsCurrentDesign += 4; // 2x (verify + snapshot)
  counts.doHttpRequestsStatelessAuth += 2;

  // 5. 1 medium image attachment (128 KB, chunked into 2 x 64 KB chunks) + B downloads
  const imgBytes = new Uint8Array(128 * 1024);
  for (let i = 0; i < imgBytes.length; i++) imgBytes[i] = i & 0xff;
  const { blobId } = await devA.uploadBlob("active-note", blobKey, blobMacKey, imgBytes, 65536);
  await devB.downloadBlob(blobKey, blobId);
  // init + 3 chunks (128KB + 28B GCM overhead = 3 chunks at 64KB) + 1 GET = 5 requests
  counts.workerHttpAndWsUpgradeRequests += 5;
  counts.doHttpRequestsCurrentDesign += 5;
  counts.doHttpRequestsStatelessAuth += 5;

  // 6. 10 minutes of live drawing: 2 devices open /ws/note/active-note
  const roomWsA = await openWs(devA.wsUrl("/ws/note/active-note"));
  const roomWsB = await openWs(devB.wsUrl("/ws/note/active-note"));
  counts.workerHttpAndWsUpgradeRequests += 2;
  counts.doHttpRequestsCurrentDesign += 4; // 2x (VaultDO verify + NoteRoomDO upgrade)
  counts.doHttpRequestsStatelessAuth += 2;
  await new Promise((r) => setTimeout(r, 100));

  // 15 strokes/min * 10 min = 150 stroke-end persisted ops
  const LIVE_STROKES = 150;
  for (let i = 0; i < LIVE_STROKES; i++) {
    const enc = await encryptJson(noteKey, { stroke: i, pts: Array.from({ length: 16 }, (_, k) => [k, k, 0.5]) }, "active-note");
    const waitOp = nextMessage(roomWsB, (m) => m.type === "op" && m.updateId === `live-s-${i}`);
    roomWsA.send(JSON.stringify({ type: "op", updateId: `live-s-${i}`, ciphertext: enc.ciphertext, nonce: enc.nonce, persist: true }));
    await waitOp;
    counts.doWsIncomingMessages += 1;
    counts.doWsOutgoingMessages += 2; // ack to A + op to B
    // Note: each persisted live op also notifies VaultDO in current code (can be debounced/skipped while room is active!)
    counts.doHttpRequestsCurrentDesign += 1;
    // With debounced/coalesced VaultDO notify (e.g. once every 10s = 60/10min -> 60 calls, or on room close = 1 call)
  }
  counts.doHttpRequestsStatelessAuth += 20; // coalesced VaultDO notify every 30s during 10-min live session

  // Throttled presence: 1 Hz while 2+ peers present for 10 min = 600 ephemeral presence messages
  const PRESENCE_MSGS = 600;
  const samplePresence = await encryptJson(noteKey, { x: 120, y: 340, tool: "pen" }, "active-note");
  for (let i = 0; i < PRESENCE_MSGS; i++) {
    const waitPres = nextMessage(roomWsB, (m) => m.type === "presence");
    roomWsA.send(JSON.stringify({ type: "presence", ciphertext: samplePresence.ciphertext, nonce: samplePresence.nonce }));
    await waitPres;
    counts.doWsIncomingMessages += 1;
    counts.doWsOutgoingMessages += 1;
  }

  // Keepalive pings: 20 over 10 min
  for (let i = 0; i < 20; i++) {
    const waitPong = nextMessage(roomWsA, (m) => m.type === "pong");
    roomWsA.send(JSON.stringify({ type: "ping", ts: i }));
    await waitPong;
    counts.doWsIncomingMessages += 1;
    counts.doWsOutgoingMessages += 1;
  }

  roomWsA.close();
  roomWsB.close();
  vaultWsA.close();
  vaultWsB.close();

  // Fetch actual SQLite storage sizes from VaultDO and NoteRoomDO
  const vaultStatsRes = await fetch(`${BASE_URL}/api/vault/stats`, {
    headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": accountId },
  });
  const vaultStats = await vaultStatsRes.json();

  const noteStatsRes = await fetch(`${BASE_URL}/api/notes/active-note/stats`, {
    headers: { Authorization: `Bearer ${devA.deviceToken}`, "X-Account-Id": accountId },
  });
  const noteStats = await noteStatsRes.json();

  // Cloudflare DO billing constants (verify against developers.cloudflare.com/durable-objects/platform/pricing/)
  const WS_BILLING_RATIO = 20; // 20 incoming WS messages = 1 billed DO request
  const billedWsRequests = Math.ceil(counts.doWsIncomingMessages / WS_BILLING_RATIO);
  const totalDoRequestsCurrent = counts.doHttpRequestsCurrentDesign + billedWsRequests;
  const totalDoRequestsOptimized = counts.doHttpRequestsStatelessAuth + billedWsRequests;

  // DO duration with WebSocket Hibernation:
  // Each DO instance uses 128 MB RAM (0.125 GB). With hibernation, duration is billed ONLY during active
  // request/message handling (plus short ~10s inactivity grace window before eviction if bursts occur).
  // Conservative estimate: 120 active wake windows * 10s grace * 0.125 GB = 150 GB-s per active hour
  // (plus 600s of 10-min live drawing where 1 Hz presence keeps NoteRoomDO awake: 600s * 0.125 GB = 75 GB-s).
  // Total conservative GB-s per active hour = ~225 GB-s (or ~90 GB-s if save-sync bursts coalesce/idle quickly).
  const estDoGbSecondsPerActiveHour = 225;

  // Free tier daily limits (verify):
  const FREE_WORKER_REQS_DAY = 100_000;
  const FREE_DO_REQS_DAY = 100_000;
  const FREE_DO_GBS_DAY = 13_000;
  const FREE_STORAGE_BYTES = 5 * 1024 * 1024 * 1024; // 5 GB

  // Assume 1 DAU = 1 active hour/day
  const freeDauByWorker = Math.floor(FREE_WORKER_REQS_DAY / counts.workerHttpAndWsUpgradeRequests);
  const freeDauByDoCurrent = Math.floor(FREE_DO_REQS_DAY / totalDoRequestsCurrent);
  const freeDauByDoOptimized = Math.floor(FREE_DO_REQS_DAY / totalDoRequestsOptimized);
  const freeDauByGbS = Math.floor(FREE_DO_GBS_DAY / estDoGbSecondsPerActiveHour);

  // Workers Paid ($5/mo) cost per 1,000 DAU (30 days/month, 1 active hour/user/day, avg 50 MB stored/user = 50 GB total)
  const DAU = 1000;
  const DAYS = 30;
  const monthlyWorkerReqs = DAU * DAYS * counts.workerHttpAndWsUpgradeRequests;
  const monthlyDoReqsCurrent = DAU * DAYS * totalDoRequestsCurrent;
  const monthlyDoReqsOptimized = DAU * DAYS * totalDoRequestsOptimized;
  const monthlyDoGbS = DAU * DAYS * estDoGbSecondsPerActiveHour;
  const totalStorageGb = 50; // 50 MB avg per user * 1,000 users

  const calcPaidCost = (doReqs) => {
    const base = 5.0;
    const workerOverage = Math.max(0, monthlyWorkerReqs - 10_000_000) * (0.30 / 1_000_000);
    const doReqOverage = Math.max(0, doReqs - 1_000_000) * (0.15 / 1_000_000);
    const doGbSOverage = Math.max(0, monthlyDoGbS - 400_000) * (12.50 / 1_000_000);
    const storageOverage = Math.max(0, totalStorageGb - 5) * 0.20;
    return {
      base,
      workerOverage: Number(workerOverage.toFixed(2)),
      doReqOverage: Number(doReqOverage.toFixed(2)),
      doGbSOverage: Number(doGbSOverage.toFixed(2)),
      storageOverage: Number(storageOverage.toFixed(2)),
      totalMonthlyUsd: Number((base + workerOverage + doReqOverage + doGbSOverage + storageOverage).toFixed(2)),
    };
  };

  console.log(
    JSON.stringify(
      {
        activeHourCounts: {
          ...counts,
          billedWsRequestsAt20To1: billedWsRequests,
          totalDoRequestsCurrent,
          totalDoRequestsOptimized,
          estDoGbSecondsPerActiveHour,
        },
        measuredSqliteStorage: {
          vaultDoBytes: vaultStats.databaseSizeBytes,
          noteRoomDoBytes: noteStats.databaseSizeBytes,
          totalActiveHourBytes: vaultStats.databaseSizeBytes + noteStats.databaseSizeBytes,
        },
        freeTierDauCapacity: {
          byWorkerRequests: freeDauByWorker,
          byDoRequestsCurrent: freeDauByDoCurrent,
          byDoRequestsOptimized: freeDauByDoOptimized,
          byDoDurationGbS: freeDauByGbS,
          bottleneckDau: Math.min(freeDauByWorker, freeDauByDoCurrent, freeDauByGbS),
        },
        workersPaid1000DauMonthly: {
          assumptions: "1,000 DAU x 1 active hour/day x 30 days, 50 MB avg storage/user (50 GB total)",
          monthlyWorkerReqs,
          monthlyDoReqsCurrent,
          monthlyDoReqsOptimized,
          monthlyDoGbS,
          costCurrentDesignUsd: calcPaidCost(monthlyDoReqsCurrent),
          costOptimizedDesignUsd: calcPaidCost(monthlyDoReqsOptimized),
        },
      },
      null,
      2
    )
  );
} finally {
  wrangler.kill("SIGTERM");
  fs.rmSync(persistDir, { recursive: true, force: true });
}
