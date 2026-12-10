#!/usr/bin/env node
/**
 * Builds the Worker bundle that the deployer uploads: `cloud/deployer/bundle/worker.mjs` (one ES module, no imports)
 * and `cloud/deployer/bundle/bundle.json` (the facts the deployer needs, taken from `cloud/worker/wrangler.jsonc` so
 * there is one source of truth).
 *
 *   node cloud/deployer/tools/bundle.mjs
 *
 * esbuild is found, in order, from: $ESBUILD, a local `node_modules/.bin/esbuild`, the PATH, and the copy that comes
 * with a cached npx wrangler (this repo already uses wrangler for local dev). Nothing is downloaded.
 *
 * The output is committed so the deployer CLI and the apps can ship it as an asset; re-run this script whenever
 * `cloud/worker` changes. `bundle.json` deliberately carries no name and no secrets: the account's own worker name
 * and the one-time SETUP_CODE are chosen by whoever deploys.
 */
import { execFileSync } from "node:child_process";
import { existsSync, mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const deployerRoot = resolve(here, "..");
const repoRoot = resolve(deployerRoot, "../..");
const workerRoot = join(repoRoot, "cloud/worker");
// Named `bundle/`, not `dist/`: this output is committed and shipped as an app asset (cloud/.gitignore ignores dist/).
const outDir = join(deployerRoot, "bundle");

const workerEntry = join(workerRoot, "src/index.ts");
const wranglerFile = join(workerRoot, "wrangler.jsonc");
const indexSource = readFileSync(workerEntry, "utf8");

// ---------------------------------------------------------------- esbuild

function findEsbuild() {
  if (process.env.ESBUILD) return process.env.ESBUILD;
  const local = [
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
execFileSync(
  findEsbuild(),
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
    "--log-level=warning",
  ],
  { stdio: "inherit", cwd: workerRoot },
);

const bundle = {
  version,
  minClientVersion,
  compatibilityDate,
  moduleName: "worker.mjs",
  durableObjects,
  migrations,
};
writeFileSync(join(outDir, "bundle.json"), JSON.stringify(bundle, null, 2) + "\n");

const bytes = statSync(moduleFile).size;
console.log(`worker.mjs  ${(bytes / 1024).toFixed(1)} KB`);
console.log(`bundle.json ${JSON.stringify(bundle)}`);
console.log(`wrote ${outDir}`);
