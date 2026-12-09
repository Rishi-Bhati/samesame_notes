import { cloudflareTest } from "@cloudflare/vitest-pool-workers";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [
    cloudflareTest({
      wrangler: { configPath: "./worker/wrangler.jsonc" },
      miniflare: {
        bindings: {
          SETUP_CODE: "SAMESAME-DEV-SETUP",
          TOKEN_SECRET: "samesame-test-hmac-secret-32-bytes-minimum",
          NOTIFY_COALESCE_MS: "200",
        },
      },
    }),
  ],
  test: {
    include: ["worker/test/**/*.spec.ts"],
  },
});
