#!/usr/bin/env node
/**
 * Builds the Worker bundle that the deployer uploads: `cloud/deployer/bundle/worker.mjs` (one ES module, no imports)
 * and `cloud/deployer/bundle/bundle.json` (the facts the deployer needs, taken from `cloud/worker/wrangler.jsonc` so
 * there is one source of truth). Only these two files are committed.
 *
 * The web app (the stripped Compose Web PWA, ~20 MB of wasm/js) is a build output, never committed: it is added into
 * a separate output folder with `--web-dist`, next to a copy of worker.mjs, and `bundle.json` there gains `assets`.
 * The Android build does this through feature/settings-android `assembleCloudWorkerBundle` (after
 * `:web:app:wasmJsBrowserDistribution`) and packages the result into the APK.
 *
 *   node cloud/deployer/tools/bundle.mjs                      rebuild the committed worker.mjs + bundle.json (no web)
 *   node cloud/deployer/tools/bundle.mjs --check              fail (exit 1) when the committed bundle is stale; needs no esbuild
 *   node cloud/deployer/tools/bundle.mjs --check --full       also rebuild into a temp folder and compare byte for byte
 *   node cloud/deployer/tools/bundle.mjs --out DIR            build into DIR instead (used by the fresh-build test)
 *   node cloud/deployer/tools/bundle.mjs --out DIR --web-dist WEB
 *                                                             full build into DIR plus the web assets from WEB
 *   node cloud/deployer/tools/bundle.mjs --assets-only --out DIR --web-dist WEB
 *                                                             no esbuild: copy the committed worker into DIR, add WEB
 *
 * esbuild is found, in order, from: $ESBUILD, `cloud/node_modules/.bin/esbuild` (the version pinned by
 * cloud/package-lock.json through wrangler; use this one so the output is reproducible), other local
 * `node_modules/.bin/esbuild`, the PATH, and the copy that comes with a cached npx wrangler. Nothing is downloaded.
 *
 * worker.mjs + bundle.json are committed so the deployer CLI and the apps can ship them; re-run this script whenever
 * `cloud/worker` changes. `bundle.json` deliberately carries no name and no secrets: the account's own
 * worker name and the one-time SETUP_CODE are chosen by whoever deploys.
 *
 * Staleness guard: `bundle.json` records every source file esbuild read (`sources`), their SHA-256 (`sourceHash`),
 * the output's SHA-256 (`moduleSha256`), and (in a build with `--web-dist`) every web asset's path, size, Cloudflare
 * 32-hex hash, and SHA-256. `--check`, the Android build (feature/settings-android task `verifyCloudWorkerBundle`, run
 * before every assemble/test/lint) and the cloud vitest suite recompute these and fail when a worker source changed
 * without a rebuild. `build` (first 12 hex of the combined worker + asset fingerprint) is uploaded as the CLOUD_BUILD
 * var, reported by GET /api/health, and is how the app spots an older self-hosted cloud even when the version string
 * did not change.
 */
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import {
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { dirname, extname, join, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const deployerRoot = resolve(here, "..");
const repoRoot = resolve(deployerRoot, "../..");
const workerRoot = join(repoRoot, "cloud/worker");
// Named `bundle/`, not `dist/`: this output is committed and shipped as an app asset (cloud/.gitignore ignores dist/).
const committedDir = join(deployerRoot, "bundle");
const args = process.argv.slice(2);
const checkOnly = args.includes("--check");
const assetsOnly = args.includes("--assets-only");
const outIndex = args.indexOf("--out");
const outDir = outIndex >= 0 ? resolve(args[outIndex + 1]) : committedDir;
const webDistIndex = args.indexOf("--web-dist");
const webDistArg = webDistIndex >= 0 ? resolve(args[webDistIndex + 1]) : process.env.WEB_DIST ? resolve(process.env.WEB_DIST) : null;

const workerEntry = join(workerRoot, "src/index.ts");
const wranglerFile = join(workerRoot, "wrangler.jsonc");
const indexSource = readFileSync(workerEntry, "utf8");

/** Cloudflare Workers Static Assets per-file limit (free and paid plans). */
const MAX_STATIC_ASSET_BYTES = 25 * 1024 * 1024;
const ASSETS_SUBDIR = "web";

const MIME_BY_EXT = {
  html: "text/html; charset=utf-8",
  htm: "text/html; charset=utf-8",
  wasm: "application/wasm",
  js: "application/javascript; charset=utf-8",
  mjs: "application/javascript; charset=utf-8",
  css: "text/css; charset=utf-8",
  json: "application/json; charset=utf-8",
  webmanifest: "application/manifest+json; charset=utf-8",
  png: "image/png",
  jpg: "image/jpeg",
  jpeg: "image/jpeg",
  svg: "image/svg+xml",
  ico: "image/x-icon",
  webp: "image/webp",
  woff2: "font/woff2",
  woff: "font/woff",
  ttf: "font/ttf",
  ssnote: "application/zip",
  txt: "text/plain; charset=utf-8",
};

function mimeForFile(relPath) {
  const ext = extname(relPath).replace(/^\./, "").toLowerCase();
  return MIME_BY_EXT[ext] ?? "application/octet-stream";
}

function shouldStripWebAsset(relPath) {
  return relPath.endsWith(".map") || relPath.endsWith(".LICENSE.txt");
}

/**
 * Cloudflare Workers Static Assets Direct Upload manifest hash:
 * first 32 hex chars of SHA-256(base64(fileBytes) + extWithoutDot).
 */
function cloudflareAssetHash(bytes, relPath) {
  const ext = extname(relPath).replace(/^\./, "");
  return createHash("sha256")
    .update(bytes.toString("base64") + ext)
    .digest("hex")
    .slice(0, 32);
}

function walkFilesSorted(rootDir) {
  const out = [];
  function walk(dir, prefix) {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const full = join(dir, entry.name);
      const rel = prefix ? `${prefix}/${entry.name}` : entry.name;
      if (entry.isDirectory()) {
        walk(full, rel);
      } else if (entry.isFile()) {
        out.push(rel);
      }
    }
  }
  if (existsSync(rootDir)) walk(rootDir, "");
  return out.sort();
}

function copyFilteredWebAssets(srcDir, dstDir) {
  if (!existsSync(srcDir)) throw new Error(`web dist directory does not exist: ${srcDir}`);
  rmSync(dstDir, { recursive: true, force: true });
  mkdirSync(dstDir, { recursive: true });
  let count = 0;
  for (const rel of walkFilesSorted(srcDir)) {
    if (shouldStripWebAsset(rel)) continue;
    const src = join(srcDir, rel);
    const dst = join(dstDir, rel);
    mkdirSync(dirname(dst), { recursive: true });
    copyFileSync(src, dst);
    count++;
  }
  if (count === 0) throw new Error(`no web assets found in ${srcDir}`);
}

function indexWebAssets(assetsDir) {
  if (!existsSync(assetsDir)) return null;
  const relPaths = walkFilesSorted(assetsDir);
  if (relPaths.length === 0) return null;
  const files = [];
  const h = createHash("sha256");
  for (const rel of relPaths) {
    if (shouldStripWebAsset(rel)) {
      throw new Error(`stripped file must not be in ${assetsDir}: ${rel}`);
    }
    const full = join(assetsDir, rel);
    const bytes = readFileSync(full);
    if (bytes.length > MAX_STATIC_ASSET_BYTES) {
      throw new Error(
        `web asset ${rel} is ${bytes.length} bytes, exceeding Cloudflare's ${MAX_STATIC_ASSET_BYTES}-byte per-file limit`,
      );
    }
    const sha256 = createHash("sha256").update(bytes).digest("hex");
    const hash = cloudflareAssetHash(bytes, rel);
    const urlPath = `/${rel}`;
    files.push({
      path: urlPath,
      hash,
      size: bytes.length,
      sha256,
      contentType: mimeForFile(rel),
    });
    h.update(urlPath, "utf8");
    h.update("\0");
    h.update(sha256, "utf8");
    h.update("\0");
  }
  return {
    directory: ASSETS_SUBDIR,
    assetsHash: h.digest("hex"),
    files,
  };
}

// ---------------------------------------------------------------- esbuild

function findEsbuild() {
  if (process.env.ESBUILD) return process.env.ESBUILD;
  const local = [
    join(repoRoot, "cloud/node_modules/.bin/esbuild"),
    join(deployerRoot, "tools/node_modules/.bin/esbuild"),
    join(deployerRoot, "node_modules/.bin/esbuild"),
    join(repoRoot, "node_modules/.bin/esbuild"),
  ];
  for (const candidate of local) if (existsSync(candidate)) return candidate;

  try {
    return execFileSync("sh", ["-c", "command -v esbuild"], { encoding: "utf8" }).trim();
  } catch {
    // Not on the PATH.
  }

  // The npx cache entry that has wrangler also has esbuild (wrangler bundles it). Use it rather than downloading.
  const npx = join(process.env.HOME ?? "", ".npm/_npx");
  if (existsSync(npx)) {
    for (const entry of readdirSync(npx)) {
      const candidate = join(npx, entry, "node_modules/.bin/esbuild");
      if (existsSync(candidate)) return candidate;
    }
  }
  throw new Error(
    "esbuild not found. Install it (npm i -D esbuild in cloud/worker), or set ESBUILD=/path/to/esbuild.",
  );
}

// ---------------------------------------------------------------- wrangler.jsonc

/** JSON with `//` and slash-star comments removed; this file has no trailing commas and no comment markers in strings. */
function readJsonc(file) {
  const text = readFileSync(file, "utf8");
  let out = "";
  let inString = false;
  let inLine = false;
  let inBlock = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    const next = text[i + 1];
    if (inLine) {
      if (c === "\n") {
        inLine = false;
        out += c;
      }
      continue;
    }
    if (inBlock) {
      if (c === "*" && next === "/") {
        inBlock = false;
        i++;
      }
      continue;
    }
    if (inString) {
      out += c;
      if (c === "\\") {
        out += next ?? "";
        i++;
      } else if (c === '"') {
        inString = false;
      }
      continue;
    }
    if (c === '"') {
      inString = true;
      out += c;
      continue;
    }
    if (c === "/" && next === "/") {
      inLine = true;
      i++;
      continue;
    }
    if (c === "/" && next === "*") {
      inBlock = true;
      i++;
      continue;
    }
    out += c;
  }
  return JSON.parse(out);
}

// ---------------------------------------------------------------- source fingerprint

/** Repo-relative, forward slashes: the same string on every OS (the Gradle check reads these paths). */
function repoPath(file) {
  return relative(repoRoot, file).split(sep).join("/");
}

/**
 * SHA-256 over every source, in the listed (sorted) order: path, NUL, content with CRLF turned into LF, NUL.
 * Keep in step with `verifyCloudWorkerBundle` in feature/settings-android/build.gradle.kts.
 */
function sourceHashOf(paths) {
  const h = createHash("sha256");
  for (const p of paths) {
    const text = readFileSync(join(repoRoot, p), "utf8").replace(/\r\n/g, "\n");
    h.update(p, "utf8");
    h.update("\0");
    h.update(text, "utf8");
    h.update("\0");
  }
  return h.digest("hex");
}

function sha256File(file) {
  return createHash("sha256").update(readFileSync(file)).digest("hex");
}

if (checkOnly) {
  const fail = (why) => {
    console.error(`cloud/deployer/bundle is stale: ${why}\nRebuild it: node cloud/deployer/tools/bundle.mjs (then commit cloud/deployer/bundle/).`);
    process.exit(1);
  };
  const manifestFile = join(committedDir, "bundle.json");
  if (!existsSync(manifestFile)) fail("bundle.json is missing");
  const manifest = JSON.parse(readFileSync(manifestFile, "utf8"));
  if (!Array.isArray(manifest.sources) || !manifest.sourceHash || !manifest.moduleSha256) {
    fail("bundle.json has no sources/sourceHash/moduleSha256 (built by an older bundle.mjs)");
  }
  const missing = manifest.sources.filter((p) => !existsSync(join(repoRoot, p)));
  if (missing.length > 0) fail(`sources no longer exist: ${missing.join(", ")}`);
  const now = sourceHashOf(manifest.sources);
  if (now !== manifest.sourceHash) fail(`worker sources changed (sourceHash ${manifest.sourceHash.slice(0, 12)} -> ${now.slice(0, 12)})`);
  const moduleFile = join(committedDir, manifest.moduleName ?? "worker.mjs");
  if (!existsSync(moduleFile) || sha256File(moduleFile) !== manifest.moduleSha256) {
    fail(`${manifest.moduleName} does not match moduleSha256 in bundle.json`);
  }
  if (manifest.assets) {
    fail("bundle.json lists web assets; the web app is a build output and must not be committed (rebuild without --web-dist)");
  }
  if (args.includes("--full")) {
    const tmp = mkdtempSync(join(tmpdir(), "samesame-bundle-"));
    try {
      execFileSync(process.execPath, [fileURLToPath(import.meta.url), "--out", tmp], { stdio: ["ignore", "ignore", "inherit"] });
      const fresh = JSON.parse(readFileSync(join(tmp, "bundle.json"), "utf8"));
      if (fresh.esbuildVersion !== manifest.esbuildVersion) {
        fail(`built with esbuild ${manifest.esbuildVersion}, this machine has ${fresh.esbuildVersion} (use cloud/node_modules after npm ci)`);
      }
      for (const name of ["bundle.json", manifest.moduleName ?? "worker.mjs"]) {
        if (!readFileSync(join(tmp, name)).equals(readFileSync(join(committedDir, name)))) {
          fail(`a fresh build gives a different ${name}`);
        }
      }
    } finally {
      rmSync(tmp, { recursive: true, force: true });
    }
  }
  console.log(`cloud/deployer/bundle is up to date (build ${manifest.build}, ${manifest.sources.length} sources)`);
  process.exit(0);
}

/** Build fingerprint: worker-only builds use the source hash; with web assets both hashes are folded together. */
function buildOf(sourceHash, assets) {
  return assets
    ? createHash("sha256").update(`${sourceHash}:${assets.assetsHash}`, "utf8").digest("hex").slice(0, 12)
    : sourceHash.slice(0, 12);
}

function printAssets(assets) {
  const totalAssetBytes = assets.files.reduce((acc, f) => acc + f.size, 0);
  console.log(`web assets  ${assets.files.length} files (${(totalAssetBytes / (1024 * 1024)).toFixed(2)} MB)`);
}

if (webDistArg && outDir === committedDir) {
  console.error("--web-dist needs --out DIR: the web app is a build output and is never written into cloud/deployer/bundle/.");
  process.exit(2);
}

if (assetsOnly) {
  // Used by the Android build: needs node only (no esbuild, no npm ci). The worker part is the committed, verified one.
  if (outIndex < 0 || !webDistArg) {
    console.error("--assets-only needs --out DIR and --web-dist DIR");
    process.exit(2);
  }
  const committed = JSON.parse(readFileSync(join(committedDir, "bundle.json"), "utf8"));
  if (committed.assets) {
    console.error("cloud/deployer/bundle/bundle.json must not list web assets; rebuild it without --web-dist");
    process.exit(1);
  }
  const moduleName = committed.moduleName ?? "worker.mjs";
  if (sha256File(join(committedDir, moduleName)) !== committed.moduleSha256) {
    console.error(`cloud/deployer/bundle/${moduleName} does not match moduleSha256; rebuild: node cloud/deployer/tools/bundle.mjs`);
    process.exit(1);
  }
  mkdirSync(outDir, { recursive: true });
  copyFileSync(join(committedDir, moduleName), join(outDir, moduleName));
  const outAssets = join(outDir, ASSETS_SUBDIR);
  copyFilteredWebAssets(webDistArg, outAssets);
  const assets = indexWebAssets(outAssets);
  const bundle = { ...committed, build: buildOf(committed.sourceHash, assets), assets };
  writeFileSync(join(outDir, "bundle.json"), JSON.stringify(bundle, null, 2) + "\n");
  printAssets(assets);
  console.log(`bundle.json build ${bundle.build} (worker ${committed.build})`);
  console.log(`wrote ${outDir}`);
  process.exit(0);
}

// ---------------------------------------------------------------- bundle

const wrangler = readJsonc(wranglerFile);
const compatibilityDate = wrangler.compatibility_date;
if (!compatibilityDate) throw new Error(`${wranglerFile} has no compatibility_date`);

const durableObjects = (wrangler.durable_objects?.bindings ?? []).map((b) => ({
  bindingName: b.name,
  className: b.class_name,
}));
const migrations = (wrangler.migrations ?? []).map((m) => ({
  tag: m.tag,
  newSqliteClasses: m.new_sqlite_classes ?? [],
  ...(m.new_classes ? { newClasses: m.new_classes } : {}),
  ...(m.renamed_classes ? { renamedClasses: m.renamed_classes } : {}),
  ...(m.deleted_classes ? { deletedClasses: m.deleted_classes } : {}),
  ...(m.transferred_classes ? { transferredClasses: m.transferred_classes } : {}),
}));
if (durableObjects.length === 0) throw new Error("wrangler.jsonc has no Durable Object bindings");
if (migrations.length === 0) throw new Error("wrangler.jsonc has no Durable Object migrations");

// The server reports its own version on GET /api/health; keep the bundle's copy in step with wrangler.jsonc / http.ts.
const httpFile = join(workerRoot, "src/http.ts");
const httpSource = existsSync(httpFile) ? readFileSync(httpFile, "utf8") : "";
const version =
  wrangler.vars?.SERVER_VERSION ??
  httpSource.match(/DEFAULT_SERVER_VERSION\s*=\s*"([0-9][^"]*)"/)?.[1] ??
  indexSource.match(/version:\s*"([0-9][^"]*)"/)?.[1];
if (!version) throw new Error("could not determine server version from wrangler.jsonc, http.ts, or index.ts");

const minClientVersion =
  wrangler.vars?.MIN_CLIENT_VERSION ??
  httpSource.match(/DEFAULT_MIN_CLIENT_VERSION\s*=\s*"([0-9][^"]*)"/)?.[1] ??
  "0.5.0";

// The deployer reads the migration steps from bundle.json; unsupported step kinds would silently disappear, so stop.
for (const m of migrations) {
  const kinds = Object.keys(m).filter((k) => k !== "tag" && k !== "newSqliteClasses");
  if (kinds.length > 0) {
    throw new Error(
      `migration ${m.tag} uses ${kinds.join(", ")}, which the deployer does not model yet; extend CloudflareDeployer.migrationsFor first`,
    );
  }
}

mkdirSync(outDir, { recursive: true });
const moduleFile = join(outDir, "worker.mjs");
const metaFile = join(outDir, "meta.json");
const esbuild = findEsbuild();
const esbuildVersion = execFileSync(esbuild, ["--version"], { encoding: "utf8" }).trim();
execFileSync(
  esbuild,
  [
    workerEntry,
    "--bundle",
    "--format=esm",
    "--platform=neutral",
    "--target=es2022",
    "--main-fields=module,main",
    // Provided by the Workers runtime itself, never bundled (this is what wrangler does too).
    "--external:cloudflare:workers",
    "--outfile=" + moduleFile,
    "--metafile=" + metaFile,
    "--log-level=warning",
  ],
  { stdio: "inherit", cwd: workerRoot },
);

// Web PWA static assets: only into a separate --out folder, from --web-dist (never into the committed bundle).
const outAssetsDir = join(outDir, ASSETS_SUBDIR);
if (webDistArg) copyFilteredWebAssets(webDistArg, outAssetsDir);
const assets = webDistArg ? indexWebAssets(outAssetsDir) : null;

// Every file esbuild read (type-only imports are erased and never reach the output, so they are not listed),
// plus the two files that shape bundle.json: wrangler.jsonc and this script.
const meta = JSON.parse(readFileSync(metaFile, "utf8"));
rmSync(metaFile);
const sources = [
  ...new Set([
    ...Object.keys(meta.inputs).map((p) => repoPath(resolve(workerRoot, p))),
    repoPath(wranglerFile),
    repoPath(fileURLToPath(import.meta.url)),
  ]),
].sort();
const sourceHash = sourceHashOf(sources);
const build = buildOf(sourceHash, assets);

const bundle = {
  version,
  build,
  minClientVersion,
  compatibilityDate,
  moduleName: "worker.mjs",
  durableObjects,
  migrations,
  esbuildVersion,
  moduleSha256: sha256File(moduleFile),
  sourceHash,
  sources,
  ...(assets ? { assets } : {}),
};
writeFileSync(join(outDir, "bundle.json"), JSON.stringify(bundle, null, 2) + "\n");

const bytes = statSync(moduleFile).size;
console.log(`worker.mjs  ${(bytes / 1024).toFixed(1)} KB`);
if (assets) printAssets(assets);
console.log(`bundle.json ${JSON.stringify({ ...bundle, sources: `${sources.length} files`, ...(assets ? { assets: `${assets.files.length} files` } : {}) })}`);
console.log(`wrote ${outDir}`);
