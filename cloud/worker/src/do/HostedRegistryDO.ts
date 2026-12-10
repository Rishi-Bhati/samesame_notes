import { DurableObject } from "cloudflare:workers";
import type { Platform } from "../../../protocol/generated/ts/protocol.js";
import {
  DEFAULT_MAX_ACCOUNTS,
  DEFAULT_RATE_LIMIT_WINDOW_MS,
  type Env,
  parseNonNegativeInt,
  parsePositiveInt,
} from "../env.js";
import { errorResponse, jsonResponse } from "../http.js";

export interface OAuthStateRecord {
  state: string;
  nonce: string;
  codeVerifier: string;
  redirectUri: string;
  deviceName: string;
  platform: Platform;
  expiresAt: number;
}

export interface HostedAccountRecord {
  accountId: string;
  email: string;
  displayName: string | null;
  createdAt: number;
  lastLoginAt: number;
}

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export class HostedRegistryDO extends DurableObject<Env> {
  private sql: SqlStorage;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.ctx.blockConcurrencyWhile(async () => {
      this.initSchema();
    });
  }

  private initSchema(): void {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS accounts (
        sub_hash TEXT PRIMARY KEY,
        account_id TEXT NOT NULL UNIQUE,
        email TEXT NOT NULL,
        display_name TEXT,
        created_at INTEGER NOT NULL,
        last_login_at INTEGER NOT NULL
      );

      CREATE INDEX IF NOT EXISTS idx_accounts_account_id ON accounts(account_id);

      CREATE TABLE IF NOT EXISTS waitlist (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        email_lower TEXT NOT NULL UNIQUE,
        email TEXT NOT NULL,
        sub_hash TEXT,
        created_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS oauth_states (
        state TEXT PRIMARY KEY,
        nonce TEXT NOT NULL,
        code_verifier TEXT NOT NULL,
        redirect_uri TEXT NOT NULL,
        device_name TEXT NOT NULL,
        platform TEXT NOT NULL,
        expires_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS auth_exchanges (
        code_hash TEXT PRIMARY KEY,
        payload_json TEXT NOT NULL,
        expires_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS rate_limits (
        bucket_key TEXT PRIMARY KEY,
        window_start INTEGER NOT NULL,
        count INTEGER NOT NULL
      );
    `);
  }

  private getMaxAccounts(override?: number): number {
    if (override !== undefined && Number.isFinite(override) && override >= 0) {
      return Math.floor(override);
    }
    return parseNonNegativeInt(this.env.MAX_ACCOUNTS, DEFAULT_MAX_ACCOUNTS);
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method;

    if (method === "POST" && path === "/internal/rate-limit") {
      return this.handleRateLimit(request);
    }
    if (method === "POST" && path === "/internal/accounts/signin") {
      return this.handleAccountSignIn(request);
    }
    const accountMatch = path.match(/^\/internal\/accounts\/([^/]+)$/);
    if (accountMatch && method === "GET") {
      return this.handleGetAccount(decodeURIComponent(accountMatch[1]));
    }
    if (accountMatch && method === "DELETE") {
      return this.handleDeleteAccount(decodeURIComponent(accountMatch[1]));
    }
    if (method === "POST" && path === "/internal/waitlist") {
      return this.handleJoinWaitlist(request);
    }
    if (method === "POST" && path === "/internal/oauth/state") {
      return this.handleCreateOAuthState(request);
    }
    if (method === "POST" && path === "/internal/oauth/state/consume") {
      return this.handleConsumeOAuthState(request);
    }
    if (method === "POST" && path === "/internal/oauth/exchange/create") {
      return this.handleCreateAuthExchange(request);
    }
    if (method === "POST" && path === "/internal/oauth/exchange/consume") {
      return this.handleConsumeAuthExchange(request);
    }
    if (method === "GET" && path === "/internal/status") {
      return this.handleStatus();
    }

    return errorResponse(404, "NOT_FOUND", `Unknown HostedRegistryDO route: ${method} ${path}`);
  }

  private async handleRateLimit(request: Request): Promise<Response> {
    let body: { bucketKey?: string; maxRequests?: number };
    try {
      body = (await request.json()) as { bucketKey?: string; maxRequests?: number };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const bucketKey = body.bucketKey?.trim();
    const maxRequests = Math.max(1, Math.floor(Number(body.maxRequests ?? 20)));
    if (!bucketKey) {
      return errorResponse(400, "INVALID_REQUEST", "bucketKey is required");
    }

    const windowMs = parsePositiveInt(this.env.RATE_LIMIT_WINDOW_MS, DEFAULT_RATE_LIMIT_WINDOW_MS);
    const now = Date.now();
    let limitedRetrySeconds = 0;

    this.ctx.storage.transactionSync(() => {
      const rows = this.sql
        .exec<{ window_start: number; count: number }>(
          "SELECT window_start, count FROM rate_limits WHERE bucket_key = ?",
          bucketKey
        )
        .toArray();
      if (rows.length === 0 || now - rows[0].window_start >= windowMs) {
        this.sql.exec(
          `INSERT INTO rate_limits (bucket_key, window_start, count) VALUES (?, ?, 1)
           ON CONFLICT(bucket_key) DO UPDATE SET window_start = excluded.window_start, count = 1`,
          bucketKey,
          now
        );
        return;
      }
      if (rows[0].count >= maxRequests) {
        const remainingMs = Math.max(1000, windowMs - (now - rows[0].window_start));
        limitedRetrySeconds = Math.ceil(remainingMs / 1000);
        return;
      }
      this.sql.exec("UPDATE rate_limits SET count = count + 1 WHERE bucket_key = ?", bucketKey);
    });

    if (limitedRetrySeconds > 0) {
      return errorResponse(
        429,
        "RATE_LIMITED",
        `Too many requests; retry after ${limitedRetrySeconds}s`,
        { retryAfterSeconds: limitedRetrySeconds },
        { "Retry-After": String(limitedRetrySeconds) }
      );
    }
    return jsonResponse({ allowed: true });
  }

  private async handleAccountSignIn(request: Request): Promise<Response> {
    let body: {
      subHash?: string;
      accountId?: string;
      email?: string;
      displayName?: string | null;
      maxAccounts?: number;
    };
    try {
      body = (await request.json()) as typeof body;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }

    const subHash = body.subHash?.trim() ?? "";
    const accountId = body.accountId?.trim() ?? "";
    const email = body.email?.trim() ?? "";
    const displayName = body.displayName?.trim() || null;
    if (!subHash || !accountId || !email) {
      return errorResponse(400, "INVALID_REQUEST", "subHash, accountId, and email are required");
    }

    const maxAccounts = this.getMaxAccounts(body.maxAccounts);
    const now = Date.now();
    const emailLower = email.toLowerCase();

    type SignInTxResult =
      | {
          kind: "existing" | "created";
          account: HostedAccountRecord;
        }
      | {
          kind: "cap_reached";
          position: number;
          activeAccounts: number;
          maxAccounts: number;
        };

    const result: SignInTxResult = this.ctx.storage.transactionSync((): SignInTxResult => {
      const existing = this.sql
        .exec<{
          account_id: string;
          email: string;
          display_name: string | null;
          created_at: number;
        }>("SELECT account_id, email, display_name, created_at FROM accounts WHERE sub_hash = ?", subHash)
        .toArray();

      if (existing.length > 0) {
        const row = existing[0];
        this.sql.exec(
          "UPDATE accounts SET email = ?, display_name = ?, last_login_at = ? WHERE sub_hash = ?",
          email,
          displayName ?? row.display_name,
          now,
          subHash
        );
        return {
          kind: "existing",
          account: {
            accountId: row.account_id,
            email,
            displayName: displayName ?? row.display_name,
            createdAt: row.created_at,
            lastLoginAt: now,
          },
        };
      }

      const activeCount = this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM accounts").toArray()[0].c;
      if (activeCount >= maxAccounts) {
        this.sql.exec(
          `INSERT INTO waitlist (email_lower, email, sub_hash, created_at) VALUES (?, ?, ?, ?)
           ON CONFLICT(email_lower) DO UPDATE SET sub_hash = COALESCE(waitlist.sub_hash, excluded.sub_hash)`,
          emailLower,
          email,
          subHash,
          now
        );
        const wlRow = this.sql
          .exec<{ id: number }>("SELECT id FROM waitlist WHERE email_lower = ?", emailLower)
          .toArray()[0];
        const position = this.sql
          .exec<{ c: number }>("SELECT COUNT(*) AS c FROM waitlist WHERE id <= ?", wlRow.id)
          .toArray()[0].c;
        return {
          kind: "cap_reached",
          position,
          activeAccounts: activeCount,
          maxAccounts,
        };
      }

      this.sql.exec(
        `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at)
         VALUES (?, ?, ?, ?, ?, ?)`,
        subHash,
        accountId,
        email,
        displayName,
        now,
        now
      );
      this.sql.exec("DELETE FROM waitlist WHERE email_lower = ?", emailLower);
      return {
        kind: "created",
        account: {
          accountId,
          email,
          displayName,
          createdAt: now,
          lastLoginAt: now,
        },
      };
    });

    if (result.kind === "cap_reached") {
      return jsonResponse(
        {
          code: "SIGNUP_CAP_REACHED",
          message: "Hosted sign-up cap reached; you have been added to the waitlist",
          waitlisted: true,
          position: result.position,
          activeAccounts: result.activeAccounts,
          maxAccounts: result.maxAccounts,
        },
        403
      );
    }

    return jsonResponse(
      {
        status: result.kind,
        isNewAccount: result.kind === "created",
        ...result.account,
      },
      result.kind === "created" ? 201 : 200
    );
  }

  private handleGetAccount(accountId: string): Response {
    const rows = this.sql
      .exec<{
        account_id: string;
        email: string;
        display_name: string | null;
        created_at: number;
        last_login_at: number;
      }>("SELECT account_id, email, display_name, created_at, last_login_at FROM accounts WHERE account_id = ?", accountId)
      .toArray();
    if (rows.length === 0) {
      return errorResponse(404, "ACCOUNT_NOT_FOUND", "Account not found");
    }
    const r = rows[0];
    const resp: HostedAccountRecord = {
      accountId: r.account_id,
      email: r.email,
      displayName: r.display_name,
      createdAt: r.created_at,
      lastLoginAt: r.last_login_at,
    };
    return jsonResponse(resp);
  }

  private handleDeleteAccount(accountId: string): Response {
    let deleted = false;
    this.ctx.storage.transactionSync(() => {
      const existing = this.sql
        .exec<{ sub_hash: string }>("SELECT sub_hash FROM accounts WHERE account_id = ?", accountId)
        .toArray();
      if (existing.length > 0) {
        this.sql.exec("DELETE FROM accounts WHERE account_id = ?", accountId);
        this.sql.exec("DELETE FROM waitlist WHERE sub_hash = ?", existing[0].sub_hash);
        deleted = true;
      }
    });
    return jsonResponse({ deleted, accountId });
  }

  private async handleJoinWaitlist(request: Request): Promise<Response> {
    let body: { email?: string };
    try {
      body = (await request.json()) as { email?: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const email = body.email?.trim() ?? "";
    if (!email || email.length > 254 || !EMAIL_RE.test(email)) {
      return errorResponse(400, "INVALID_EMAIL", "A valid email address is required");
    }

    const emailLower = email.toLowerCase();
    const now = Date.now();
    let alreadyWaitlisted = false;
    let position = 1;

    this.ctx.storage.transactionSync(() => {
      const existing = this.sql
        .exec<{ id: number }>("SELECT id FROM waitlist WHERE email_lower = ?", emailLower)
        .toArray();
      if (existing.length > 0) {
        alreadyWaitlisted = true;
        position = this.sql
          .exec<{ c: number }>("SELECT COUNT(*) AS c FROM waitlist WHERE id <= ?", existing[0].id)
          .toArray()[0].c;
        return;
      }
      this.sql.exec(
        "INSERT INTO waitlist (email_lower, email, sub_hash, created_at) VALUES (?, ?, NULL, ?)",
        emailLower,
        email,
        now
      );
      const inserted = this.sql
        .exec<{ id: number }>("SELECT id FROM waitlist WHERE email_lower = ?", emailLower)
        .toArray()[0];
      position = this.sql
        .exec<{ c: number }>("SELECT COUNT(*) AS c FROM waitlist WHERE id <= ?", inserted.id)
        .toArray()[0].c;
    });

    return jsonResponse(
      {
        waitlisted: true,
        alreadyWaitlisted,
        position,
      },
      alreadyWaitlisted ? 200 : 201
    );
  }

  private async handleCreateOAuthState(request: Request): Promise<Response> {
    let body: OAuthStateRecord;
    try {
      body = (await request.json()) as OAuthStateRecord;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.state || !body.nonce || !body.codeVerifier || !body.redirectUri) {
      return errorResponse(400, "INVALID_REQUEST", "state, nonce, codeVerifier, and redirectUri are required");
    }
    const now = Date.now();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM oauth_states WHERE expires_at < ?", now);
      this.sql.exec(
        `INSERT INTO oauth_states (state, nonce, code_verifier, redirect_uri, device_name, platform, expires_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        body.state,
        body.nonce,
        body.codeVerifier,
        body.redirectUri,
        body.deviceName,
        body.platform,
        body.expiresAt
      );
    });
    return jsonResponse({ ok: true }, 201);
  }

  private async handleConsumeOAuthState(request: Request): Promise<Response> {
    let body: { state?: string };
    try {
      body = (await request.json()) as { state?: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const state = body.state?.trim();
    if (!state) {
      return errorResponse(400, "INVALID_OAUTH_STATE", "Missing OAuth state");
    }

    const now = Date.now();
    let found: OAuthStateRecord | null = null;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM oauth_states WHERE expires_at < ?", now);
      const rows = this.sql
        .exec<{
          state: string;
          nonce: string;
          code_verifier: string;
          redirect_uri: string;
          device_name: string;
          platform: Platform;
          expires_at: number;
        }>("SELECT * FROM oauth_states WHERE state = ?", state)
        .toArray();
      if (rows.length === 0) return;
      this.sql.exec("DELETE FROM oauth_states WHERE state = ?", state);
      const r = rows[0];
      if (r.expires_at >= now) {
        found = {
          state: r.state,
          nonce: r.nonce,
          codeVerifier: r.code_verifier,
          redirectUri: r.redirect_uri,
          deviceName: r.device_name,
          platform: r.platform,
          expiresAt: r.expires_at,
        };
      }
    });

    if (!found) {
      return errorResponse(400, "INVALID_OAUTH_STATE", "Invalid or expired OAuth state");
    }
    return jsonResponse(found);
  }

  private async handleCreateAuthExchange(request: Request): Promise<Response> {
    let body: { codeHash?: string; payload?: unknown; expiresAt?: number };
    try {
      body = (await request.json()) as typeof body;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.codeHash || body.payload === undefined || !body.expiresAt) {
      return errorResponse(400, "INVALID_REQUEST", "codeHash, payload, and expiresAt are required");
    }
    const now = Date.now();
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM auth_exchanges WHERE expires_at < ?", now);
      this.sql.exec(
        "INSERT INTO auth_exchanges (code_hash, payload_json, expires_at) VALUES (?, ?, ?)",
        body.codeHash,
        JSON.stringify(body.payload),
        body.expiresAt
      );
    });
    return jsonResponse({ ok: true }, 201);
  }

  private async handleConsumeAuthExchange(request: Request): Promise<Response> {
    let body: { codeHash?: string };
    try {
      body = (await request.json()) as { codeHash?: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    if (!body.codeHash) {
      return errorResponse(400, "INVALID_REQUEST", "codeHash is required");
    }

    const now = Date.now();
    let payloadJson: string | null = null;
    this.ctx.storage.transactionSync(() => {
      this.sql.exec("DELETE FROM auth_exchanges WHERE expires_at < ?", now);
      const rows = this.sql
        .exec<{ payload_json: string; expires_at: number }>(
          "SELECT payload_json, expires_at FROM auth_exchanges WHERE code_hash = ?",
          body.codeHash
        )
        .toArray();
      if (rows.length === 0) return;
      this.sql.exec("DELETE FROM auth_exchanges WHERE code_hash = ?", body.codeHash);
      if (rows[0].expires_at >= now) {
        payloadJson = rows[0].payload_json;
      }
    });

    if (!payloadJson) {
      return errorResponse(401, "INVALID_EXCHANGE_CODE", "Invalid or expired exchange code");
    }
    return jsonResponse(JSON.parse(payloadJson));
  }

  private handleStatus(): Response {
    const activeAccounts = this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM accounts").toArray()[0].c;
    const waitlistCount = this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM waitlist").toArray()[0].c;
    const maxAccounts = this.getMaxAccounts();
    return jsonResponse({
      activeAccounts,
      maxAccounts,
      signupsOpen: activeAccounts < maxAccounts,
      waitlistCount,
    });
  }
}
