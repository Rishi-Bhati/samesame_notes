import type { Env } from "./env.js";
import { versionHeaders } from "./http.js";

/**
 * Content-Security-Policy for the served Compose Web (Wasm) PWA:
 * - 'wasm-unsafe-eval' allows WebAssembly compilation (Skiko, Kotlin/Wasm, Loro).
 * - 'unsafe-inline' allows the bootstrap inline script and style in index.html.
 * - blob: in script-src / worker-src allows the pdf.js worker and file downloads.
 * - connect-src allows same-origin API/WS and user-entered sync servers.
 */
export const WEB_APP_CSP = [
  "default-src 'self'",
  "script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval' blob:",
  "style-src 'self' 'unsafe-inline'",
  "img-src 'self' data: blob:",
  "font-src 'self' data: blob:",
  "connect-src 'self' https: wss: ws: data: blob:",
  "worker-src 'self' blob:",
  "object-src 'none'",
  "base-uri 'self'",
  "frame-ancestors 'none'",
].join("; ");

const MIME_BY_EXT: Record<string, string> = {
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

const CONTENT_HASHED_ASSET = /\/[0-9a-f]{16,}(?:\.[^/]+)?\.(?:wasm|js|mjs|css|png|svg|woff2?)$/i;

export function contentTypeForPath(pathname: string): string | null {
  if (pathname === "/" || pathname.endsWith("/")) return MIME_BY_EXT.html;
  const lastSegment = pathname.slice(pathname.lastIndexOf("/") + 1);
  const dot = lastSegment.lastIndexOf(".");
  if (dot <= 0 || dot === lastSegment.length - 1) return null;
  const ext = lastSegment.slice(dot + 1).toLowerCase();
  return MIME_BY_EXT[ext] ?? null;
}

export function cacheControlForPath(pathname: string): string {
  if (
    pathname === "/" ||
    pathname === "/index.html" ||
    pathname === "/sw.js" ||
    pathname === "/precache.json" ||
    pathname === "/manifest.webmanifest"
  ) {
    return "no-cache";
  }
  if (CONTENT_HASHED_ASSET.test(pathname)) {
    return "public, max-age=31536000, immutable";
  }
  if (pathname.startsWith("/icons/")) {
    return "public, max-age=86400";
  }
  return "no-cache";
}

export function hasFileExtension(pathname: string): boolean {
  const lastSegment = pathname.slice(pathname.lastIndexOf("/") + 1);
  const dot = lastSegment.lastIndexOf(".");
  return dot > 0 && dot < lastSegment.length - 1;
}

function decorateAssetResponse(
  res: Response,
  effectivePath: string,
  method: string,
  serverVersion: string,
  minClientVersion: string,
): Response {
  const headers = new Headers(res.headers);
  const mime = contentTypeForPath(effectivePath);
  if (mime) {
    headers.set("Content-Type", mime);
  }
  headers.set("Cache-Control", cacheControlForPath(effectivePath));
  headers.set("X-Content-Type-Options", "nosniff");
  headers.set("Referrer-Policy", "no-referrer");

  if (effectivePath === "/sw.js") {
    headers.set("Service-Worker-Allowed", "/");
  }

  const isHtml =
    effectivePath === "/" ||
    effectivePath === "/index.html" ||
    effectivePath.endsWith(".html") ||
    effectivePath.endsWith(".htm");
  if (isHtml) {
    headers.set("Content-Security-Policy", WEB_APP_CSP);
    for (const [k, v] of Object.entries(versionHeaders(serverVersion, minClientVersion))) {
      headers.set(k, v);
    }
  }

  return new Response(method === "HEAD" ? null : res.body, {
    status: res.status,
    statusText: res.statusText,
    headers,
  });
}

/**
 * Serves the bundled Compose Web PWA from Cloudflare Workers Static Assets (`env.ASSETS`).
 * Returns `null` when `env.ASSETS` is not bound or the path is reserved for API/WebSocket routes.
 */
export async function serveStaticAsset(
  request: Request,
  env: Env,
  serverVersion: string,
  minClientVersion: string,
): Promise<Response | null> {
  if (!env.ASSETS) return null;
  const method = request.method;
  if (method !== "GET" && method !== "HEAD") return null;

  const url = new URL(request.url);
  const path = url.pathname;
  if (path === "/api" || path.startsWith("/api/") || path === "/ws" || path.startsWith("/ws/")) {
    return null;
  }

  const assetUrl = path === "/" ? new URL("/index.html", url.origin) : url;
  const assetReq = new Request(assetUrl.toString(), { method, headers: request.headers });
  const res = await env.ASSETS.fetch(assetReq);

  if (res.status !== 404) {
    const effectivePath = path === "/" ? "/index.html" : path;
    return decorateAssetResponse(res, effectivePath, method, serverVersion, minClientVersion);
  }

  // SPA fallback: extensionless navigation paths serve index.html with 200 OK.
  if (!hasFileExtension(path)) {
    const indexReq = new Request(new URL("/index.html", url.origin).toString(), {
      method,
      headers: request.headers,
    });
    const indexRes = await env.ASSETS.fetch(indexReq);
    if (indexRes.status !== 404) {
      return decorateAssetResponse(indexRes, "/index.html", method, serverVersion, minClientVersion);
    }
  }

  return null;
}
