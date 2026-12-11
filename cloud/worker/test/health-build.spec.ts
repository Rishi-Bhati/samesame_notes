import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import type { Env } from "../src/env.js";
import worker from "../src/index.js";

const ctx = { waitUntil() {}, passThroughOnException() {}, props: {} } as unknown as ExecutionContext;

async function health(extra: Partial<Env>): Promise<Record<string, unknown>> {
  const res = await worker.fetch(new Request("https://samesame.test/api/health"), { ...(env as unknown as Env), ...extra }, ctx);
  expect(res.status).toBe(200);
  return (await res.json()) as Record<string, unknown>;
}

describe("/api/health build fingerprint (self-host update check)", () => {
  it("reports CLOUD_BUILD as build, with mode and serverVersion", async () => {
    const body = await health({ CLOUD_BUILD: "0123456789ab" });
    expect(body.build).toBe("0123456789ab");
    expect(body.mode).toBe("selfhost");
    expect(typeof body.serverVersion).toBe("string");
  });

  it("leaves build out when CLOUD_BUILD is not set (wrangler deploys)", async () => {
    const body = await health({ CLOUD_BUILD: undefined });
    expect("build" in body).toBe(false);
  });
});
