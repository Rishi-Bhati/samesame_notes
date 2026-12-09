#!/usr/bin/env node
/**
 * Proves the same Worker runs standalone under `workerd` with local disk DO storage
 * (no Docker, no Cloudflare account), survives a full process kill + restart,
 * and preserves devices, catalog records, note updates, and chunked blobs.
 */
import { execFileSync, spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { SameSameCloudClient } from "../client/src/client.ts";
import { deriveSubkey, generateRandomKeyBytes } from "../client/src/crypto.ts";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const cloudDir = path.resolve(__dirname, "..");
const workerdBaseDir = "/mnt/data/Users/Open/tests/samesame-cloud/c2s/workerd-test";
const diskDir = path.join(workerdBaseDir, "do-storage");
const distWorkerPath = path.join(workerdBaseDir, "worker.mjs");
const capnpPath = path.join(workerdBaseDir, "config.capnp");
const PORT = 18789;
const BASE_URL = `http://127.0.0.1:${PORT}`;

fs.rmSync(workerdBaseDir, { recursive: true, force: true });
fs.mkdirSync(diskDir, { recursive: true });

// 1. Bundle worker/src/index.ts to ESM using esbuild (already in node_modules)
const esbuildBin = path.join(cloudDir, "node_modules", "@esbuild", "linux-x64", "bin", "esbuild");
execFileSync(
  esbuildBin,
  [
    path.join(cloudDir, "worker", "src", "index.ts"),
    "--bundle",
    "--format=esm",
    "--platform=neutral",
    "--conditions=workerd,worker,browser",
    "--external:cloudflare:workers",
    `--outfile=${distWorkerPath}`,
  ],
  { stdio: "inherit" }
);

// 2. Write workerd Cap'n Proto configuration with localDisk DO storage
const capnp = `using Workerd = import "/workerd/workerd.capnp";

const config :Workerd.Config = (
  services = [
    (name = "main", worker = .samesameWorker),
    (name = "do-disk", disk = (path = "${diskDir}", writable = true)),
  ],
  sockets = [
    (
      name = "http",
      address = "127.0.0.1:${PORT}",
      http = (),
      service = "main"
    )
  ]
);

const samesameWorker :Workerd.Worker = (
  modules = [
    (name = "worker.mjs", esModule = embed "worker.mjs")
  ],
  compatibilityDate = "2025-09-01",
  durableObjectNamespaces = [
    (
      className = "VaultDO",
      uniqueKey = "samesame-vault-do-v1",
      enableSql = true
    ),
    (
      className = "NoteRoomDO",
      uniqueKey = "samesame-note-room-do-v1",
      enableSql = true
    )
  ],
  durableObjectStorage = (localDisk = "do-disk"),
  bindings = [
    (name = "VAULT_DO", durableObjectNamespace = "VaultDO"),
    (name = "NOTE_ROOM_DO", durableObjectNamespace = "NoteRoomDO"),
    (name = "SETUP_CODE", text = "SAMESAME-WORKERD-SETUP"),
    (name = "TOKEN_SECRET", text = "samesame-workerd-hmac-secret-32-bytes"),
    (name = "DEFAULT_ACCOUNT_ID", text = "selfhost")
  ]
);
`;
fs.writeFileSync(capnpPath, capnp, "utf8");

function startWorkerd() {
  const workerdBin = path.join(cloudDir, "node_modules", "@cloudflare", "workerd-linux-64", "bin", "workerd");
  const proc = spawn(workerdBin, ["serve", "--experimental", capnpPath], {
    cwd: workerdBaseDir,
    stdio: ["ignore", "pipe", "pipe"],
  });
  let logs = "";
  proc.stdout.on("data", (d) => (logs += d.toString()));
  proc.stderr.on("data", (d) => (logs += d.toString()));
  return { proc, getLogs: () => logs };
}

async function waitForHealth(timeoutMs = 10000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    try {
      const res = await fetch(`${BASE_URL}/api/health`);
      if (res.ok) return;
    } catch {
      // retry
    }
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error("workerd health timeout");
}

async function stopWorkerd(proc) {
  return new Promise((resolve) => {
    proc.once("exit", () => resolve());
    proc.kill("SIGTERM");
    setTimeout(() => {
      try {
        proc.kill("SIGKILL");
      } catch {
        // ignore
      }
      resolve();
    }, 3000);
  });
}

// --- Phase 1: Start workerd, write encrypted vault data ---
const run1 = startWorkerd();
let savedToken = "";
let savedDeviceId = "";
let savedBlobId = "";
const vaultKey = generateRandomKeyBytes();
const catalogKey = await deriveSubkey(vaultKey, "catalog", "aes-gcm");
const noteKey = await deriveSubkey(vaultKey, "note:persist-note", "aes-gcm");
const blobKey = await deriveSubkey(vaultKey, "blob:persist-note", "aes-gcm");
const blobMacKey = await deriveSubkey(vaultKey, "blob-mac:persist-note", "hmac");
const blobPlaintext = new Uint8Array(70_000);
for (let i = 0; i < blobPlaintext.length; i++) blobPlaintext[i] = (i * 31) & 0xff;

try {
  await waitForHealth();
  const client = new SameSameCloudClient({ baseUrl: BASE_URL, accountId: "selfhost" });
  const boot = await client.bootstrap("SAMESAME-WORKERD-SETUP", "Home NAS Client", "desktop");
  savedToken = boot.deviceToken;
  savedDeviceId = boot.deviceId;

  await client.pushCatalogRecord(catalogKey, "persist-note", { title: "Survives Restart", folder: "Work" }, "hlc-1");
  await client.pushNoteUpdate("persist-note", noteKey, "upd-persist-1", { text: "Hello from before restart!" });
  const blobRes = await client.uploadBlob("persist-note", blobKey, blobMacKey, blobPlaintext, 32768);
  savedBlobId = blobRes.blobId;
} catch (err) {
  console.error("Phase 1 failed:", err, "\nworkerd logs:", run1.getLogs());
  await stopWorkerd(run1.proc);
  process.exit(1);
}

await stopWorkerd(run1.proc);

// Check files written on local disk
const diskEntries = fs.readdirSync(diskDir, { recursive: true });

// --- Phase 2: Restart workerd on same disk directory, verify all data survived ---
const run2 = startWorkerd();
try {
  await waitForHealth();
  const client2 = new SameSameCloudClient({
    baseUrl: BASE_URL,
    accountId: "selfhost",
    deviceToken: savedToken,
    deviceId: savedDeviceId,
  });

  const cat = await client2.pullCatalog(catalogKey, 0);
  if (cat.decrypted.length !== 1 || cat.decrypted[0].data.title !== "Survives Restart") {
    throw new Error(`Catalog mismatch after restart: ${JSON.stringify(cat)}`);
  }

  const note = await client2.pullNoteUpdates("persist-note", noteKey, 0);
  if (note.updates.length !== 1 || note.updates[0].data.text !== "Hello from before restart!") {
    throw new Error(`Note update mismatch after restart: ${JSON.stringify(note)}`);
  }

  const downloadedBlob = await client2.downloadBlob(blobKey, savedBlobId);
  if (downloadedBlob.byteLength !== blobPlaintext.byteLength) {
    throw new Error(`Blob length mismatch: ${downloadedBlob.byteLength} vs ${blobPlaintext.byteLength}`);
  }
  for (let i = 0; i < blobPlaintext.length; i++) {
    if (downloadedBlob[i] !== blobPlaintext[i]) {
      throw new Error(`Blob byte mismatch at index ${i}`);
    }
  }

  console.log(
    JSON.stringify(
      {
        status: "PASS",
        survivedRestart: true,
        verified: {
          deviceTokenValid: true,
          catalogTitle: cat.decrypted[0].data.title,
          noteUpdateText: note.updates[0].data.text,
          blobBytesVerified: downloadedBlob.byteLength,
        },
        diskStorageFilesCount: diskEntries.length,
      },
      null,
      2
    )
  );
} catch (err) {
  console.error("Phase 2 failed:", err, "\nworkerd logs:", run2.getLogs());
  process.exitCode = 1;
} finally {
  await stopWorkerd(run2.proc);
  fs.rmSync(workerdBaseDir, { recursive: true, force: true });
}
