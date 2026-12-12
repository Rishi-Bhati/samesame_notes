import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import worker from "../src/index.js";
import type { Env } from "../src/env.js";

function makeFakeAssets(files: Record<string, { body: string | Uint8Array; contentType?: string }>): Fetcher {
  return {
    async fetch(input: RequestInfo | URL): Promise<Response> {
      const req = input instanceof Request ? input : new Request(input);
      const url = new URL(req.url);
      const entry = files[url.pathname];
      if (!entry) {
        return new Response("Not Found", { status: 404 });
      }
      const headers = new Headers();
      if (entry.contentType) headers.set("Content-Type", entry.contentType);
      return new Response(entry.body, { status: 200, headers });
    },
  } as unknown as Fetcher;
}

const SAMPLE_ASSETS = {
  "/index.html": { body: "<!doctype html><html><body>SameSame Web App</body></html>" },
  "/samesame.js": { body: "console.log('samesame');" },
  "/658820f72b4617efb380.wasm": { body: new Uint8Array([0x00, 0x61, 0x73, 0x6d]), contentType: "application/octet-stream" },
  "/sw.js": { body: "self.addEventListener('fetch', () => {});" },
  "/precache.json": { body: '["index.html","samesame.js"]' },
  "/manifest.webmanifest": { body: '{"name":"SameSame notes"}' },
  "/icons/icon-192.png": { body: new Uint8Array([0x89, 0x50, 0x4e, 0x47]) },
  "/api/health": { body: "<html>should never win over API</html>" },
};

// `null` = no ASSETS binding (an explicit `undefined` would pick up the default parameter).
async function callWithAssets(path: string, method = "GET", assets: Fetcher | null = makeFakeAssets(SAMPLE_ASSETS)): Promise<Response> {
  const testEnv: Env = { ...(env as unknown as Env), ASSETS: assets ?? undefined };
  const ctx = createExecutionContext();
  const res = await worker.fetch(new Request(`https://samesame-cloud.example.workers.dev${path}`, { method }), testEnv, ctx);
  await waitOnExecutionContext(ctx);
  return res;
}

describe("Worker static web app serving", () => {
  it("serves index.html at / with CSP, version headers, and no-cache", async () => {
    const res = await callWithAssets("/");
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toBe("text/html; charset=utf-8");
    expect(res.headers.get("Cache-Control")).toBe("no-cache");
    expect(res.headers.get("X-Content-Type-Options")).toBe("nosniff");
    expect(res.headers.get("X-Server-Version")).toBeTruthy();
    expect(res.headers.get("X-Min-Client-Version")).toBeTruthy();
    const csp = res.headers.get("Content-Security-Policy") ?? "";
    expect(csp).toContain("'wasm-unsafe-eval'");
    expect(csp).toContain("worker-src 'self' blob:");
    expect(await res.text()).toContain("SameSame Web App");
  });

  it("forces application/wasm and immutable cache on content-hashed wasm assets", async () => {
    const res = await callWithAssets("/658820f72b4617efb380.wasm");
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toBe("application/wasm");
    expect(res.headers.get("Cache-Control")).toBe("public, max-age=31536000, immutable");
    expect(new Uint8Array(await res.arrayBuffer())).toEqual(new Uint8Array([0x00, 0x61, 0x73, 0x6d]));
  });

  it("serves sw.js with Service-Worker-Allowed: / and no-cache", async () => {
    const res = await callWithAssets("/sw.js");
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toBe("application/javascript; charset=utf-8");
    expect(res.headers.get("Service-Worker-Allowed")).toBe("/");
    expect(res.headers.get("Cache-Control")).toBe("no-cache");
  });

  it("serves manifest.webmanifest and icons with proper MIME types and cache headers", async () => {
    const manifest = await callWithAssets("/manifest.webmanifest");
    expect(manifest.status).toBe(200);
    expect(manifest.headers.get("Content-Type")).toBe("application/manifest+json; charset=utf-8");
    expect(manifest.headers.get("Cache-Control")).toBe("no-cache");

    const icon = await callWithAssets("/icons/icon-192.png");
    expect(icon.status).toBe(200);
    expect(icon.headers.get("Content-Type")).toBe("image/png");
    expect(icon.headers.get("Cache-Control")).toBe("public, max-age=86400");
  });

  it("falls back to index.html for extensionless SPA routes", async () => {
    const res = await callWithAssets("/notes/abc-123");
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toBe("text/html; charset=utf-8");
    expect(res.headers.get("Content-Security-Policy")).toContain("'wasm-unsafe-eval'");
    expect(res.headers.get("X-Server-Version")).toBeTruthy();
    expect(await res.text()).toContain("SameSame Web App");
  });

  it("returns 404 JSON for missing files with extensions instead of SPA fallback", async () => {
    const res = await callWithAssets("/does-not-exist.wasm");
    expect(res.status).toBe(404);
    expect(res.headers.get("Content-Type")).toContain("application/json");
    const body = (await res.json()) as { code: string };
    expect(body.code).toBe("NOT_FOUND");
  });

  it("keeps /api/* precedence over static assets and never SPA-falls-back unknown /api/* routes", async () => {
    const health = await callWithAssets("/api/health");
    expect(health.status).toBe(200);
    expect(health.headers.get("Content-Type")).toContain("application/json");
    const healthJson = (await health.json()) as { ok: boolean; service: string };
    expect(healthJson.ok).toBe(true);
    expect(healthJson.service).toBe("samesame-cloud");

    const unknownApi = await callWithAssets("/api/not-a-real-endpoint");
    expect(unknownApi.status).toBe(404);
    expect(unknownApi.headers.get("Content-Type")).toContain("application/json");
    const errJson = (await unknownApi.json()) as { code: string };
    expect(errJson.code).toBe("NOT_FOUND");
  });

  it("supports HEAD requests on static assets", async () => {
    const res = await callWithAssets("/", "HEAD");
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toBe("text/html; charset=utf-8");
    expect(await res.text()).toBe("");
  });

  it("falls back to placeholder landing page when ASSETS binding is absent", async () => {
    const res = await callWithAssets("/", "GET", null);
    expect(res.status).toBe(200);
    expect(await res.text()).toContain("SameSame Cloud");
  });
});
