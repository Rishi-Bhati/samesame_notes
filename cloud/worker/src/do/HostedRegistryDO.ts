import { DurableObject } from "cloudflare:workers";
import type { Platform } from "../../../protocol/generated/ts/protocol.js";
import type { AccessDecision, AccessStatus } from "../access/AccessPolicy.js";
import type { AccessRecord, AccessRequestOutcome } from "../access/AccessStore.js";
import {
  ACCESS_REQUEST_WINDOW_MS,
  DEFAULT_MAX_ACCOUNTS,
  DEFAULT_MAX_PENDING_ACCOUNTS,
  DEFAULT_MAX_WAITLIST,
  DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL,
  DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_IP,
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
const ACCESS_STATUSES = new Set<AccessStatus>(["approved", "pending", "blocked"]);
/** Self-host vault rows share the accounts table; their sub_hash is this prefix + account id. */
const SELFHOST_SUB_PREFIX = "selfhost:";

/** Limits sent by the Worker with every new-account request (env-configurable there). */
interface AccessLimitsWire {
  maxPending?: number;
  maxRequestsPerIp?: number;
  maxRequestsPerEmail?: number;
  maxWaitlist?: number;
}

type AccountRow = {
  sub_hash: string;
  account_id: string;
  email: string;
  display_name: string | null;
  created_at: number;
  last_login_at: number;
  status: string;
  kind: string;
  device_name: string | null;
  decided_at: number | null;
};

function toAccessRecord(r: AccountRow): AccessRecord {
  return {
    accountId: r.account_id,
    kind: r.kind === "selfhost" ? "selfhost" : "google",
    email: r.email ? r.email : null,
    displayName: r.display_name,
    status: ACCESS_STATUSES.has(r.status as AccessStatus) ? (r.status as AccessStatus) : "pending",
    deviceName: r.device_name,
    requestedAt: r.created_at,
    lastSeenAt: r.last_login_at,
    decidedAt: r.decided_at,
  };
}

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
    // ACCESS-GATE: accounts made before the gate existed keep working (status defaults to approved).
    const columns = new Set(
      this.sql
        .exec<{ name: string }>("PRAGMA table_info(accounts)")
        .toArray()
        .map((c) => c.name)
    );
    if (!columns.has("status")) {
      this.sql.exec("ALTER TABLE accounts ADD COLUMN status TEXT NOT NULL DEFAULT 'approved'");
    }
    if (!columns.has("kind")) {
      this.sql.exec("ALTER TABLE accounts ADD COLUMN kind TEXT NOT NULL DEFAULT 'google'");
    }
    if (!columns.has("device_name")) {
      this.sql.exec("ALTER TABLE accounts ADD COLUMN device_name TEXT");
    }
    if (!columns.has("decided_at")) {
      this.sql.exec("ALTER TABLE accounts ADD COLUMN decided_at INTEGER");
    }
    this.sql.exec("CREATE INDEX IF NOT EXISTS idx_accounts_status ON accounts(status)");
  }

  private countByStatus(status: AccessStatus): number {
    return this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM accounts WHERE status = ?", status).toArray()[0].c;
  }

  /**
   * Counts one hit against a fixed-window bucket; returns seconds to wait when over the limit, else 0.
   * Call inside a transaction.
   */
  private consumeBucket(bucketKey: string, maxRequests: number, windowMs: number, now: number): number {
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
      return 0;
    }
    if (rows[0].count >= maxRequests) {
      return Math.ceil(Math.max(1000, windowMs - (now - rows[0].window_start)) / 1000);
    }
    this.sql.exec("UPDATE rate_limits SET count = count + 1 WHERE bucket_key = ?", bucketKey);
    return 0;
  }

  private limitsFrom(wire: AccessLimitsWire | undefined): {
    maxPending: number;
    maxRequestsPerIp: number;
    maxRequestsPerEmail: number;
    maxWaitlist: number;
  } {
    const pick = (v: number | undefined, fallback: number) =>
      typeof v === "number" && Number.isFinite(v) && v >= 0 ? Math.floor(v) : fallback;
    return {
      maxPending: pick(wire?.maxPending, DEFAULT_MAX_PENDING_ACCOUNTS),
      maxRequestsPerIp: Math.max(1, pick(wire?.maxRequestsPerIp, DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_IP)),
      maxRequestsPerEmail: Math.max(1, pick(wire?.maxRequestsPerEmail, DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL)),
      maxWaitlist: Math.max(1, pick(wire?.maxWaitlist, this.getMaxWaitlist())),
    };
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
    if (method === "GET" && path === "/internal/access/list") {
      return this.handleAccessList(url);
    }
    if (method === "POST" && path === "/internal/access/request-vault") {
      return this.handleAccessRequestVault(request);
    }
    if (method === "POST" && path === "/internal/access/record-approved") {
      return this.handleAccessRecordApproved(request);
    }
    const accessMatch = path.match(/^\/internal\/access\/accounts\/([^/]+)$/);
    if (accessMatch && method === "GET") {
      return this.handleAccessGet(decodeURIComponent(accessMatch[1]));
    }
    const accessStatusMatch = path.match(/^\/internal\/access\/accounts\/([^/]+)\/status$/);
    if (accessStatusMatch && method === "POST") {
      return this.handleAccessSetStatus(request, decodeURIComponent(accessStatusMatch[1]));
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
      /** ACCESS-GATE: the policy's answer for a NEW account (ignored for known ones). Missing = pending. */
      decision?: AccessDecision;
      deviceName?: string;
      clientIp?: string;
      limits?: AccessLimitsWire;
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
    if (!subHash || !accountId || !email || subHash.startsWith(SELFHOST_SUB_PREFIX)) {
      return errorResponse(400, "INVALID_REQUEST", "subHash, accountId, and email are required");
    }
    const decision: AccessDecision =
      body.decision === "approved" || body.decision === "denied" ? body.decision : "pending";
    const deviceName = body.deviceName?.trim().slice(0, 120) || null;
    const clientIp = body.clientIp?.trim() || "unknown";
    const limits = this.limitsFrom(body.limits);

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
        }
      | { kind: "pending"; isNew: boolean }
      | { kind: "blocked" }
      | { kind: "denied" }
      | { kind: "pending_full" }
      | { kind: "rate_limited"; retryAfterSeconds: number };

    const result: SignInTxResult = this.ctx.storage.transactionSync((): SignInTxResult => {
      const existing = this.sql
        .exec<{
          account_id: string;
          email: string;
          display_name: string | null;
          created_at: number;
          status: string;
        }>("SELECT account_id, email, display_name, created_at, status FROM accounts WHERE sub_hash = ?", subHash)
        .toArray();

      if (existing.length > 0) {
        const row = existing[0];
        if (row.status === "blocked") {
          return { kind: "blocked" };
        }
        if (row.status !== "approved") {
          // Still waiting. The owner may have listed the email (or opened the server) since; then approve now,
          // as long as the approved-account cap allows it.
          if (decision === "approved" && this.countByStatus("approved") < maxAccounts) {
            this.sql.exec(
              "UPDATE accounts SET status = 'approved', decided_at = ?, email = ?, display_name = ?, last_login_at = ? WHERE sub_hash = ?",
              now,
              email,
              displayName ?? row.display_name,
              now,
              subHash
            );
          } else {
            const retry = this.consumeBucket(
              `access_email:${emailLower}`,
              limits.maxRequestsPerEmail,
              ACCESS_REQUEST_WINDOW_MS,
              now
            );
            if (retry > 0) return { kind: "rate_limited", retryAfterSeconds: retry };
            this.sql.exec(
              "UPDATE accounts SET email = ?, display_name = ?, last_login_at = ?, device_name = COALESCE(?, device_name) WHERE sub_hash = ?",
              email,
              displayName ?? row.display_name,
              now,
              deviceName,
              subHash
            );
            return { kind: "pending", isNew: false };
          }
        } else {
          this.sql.exec(
            "UPDATE accounts SET email = ?, display_name = ?, last_login_at = ? WHERE sub_hash = ?",
            email,
            displayName ?? row.display_name,
            now,
            subHash
          );
        }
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

      if (decision === "denied") {
        return { kind: "denied" };
      }

      if (decision === "pending") {
        const ipRetry = this.consumeBucket(
          `access_ip:${clientIp}`,
          limits.maxRequestsPerIp,
          ACCESS_REQUEST_WINDOW_MS,
          now
        );
        if (ipRetry > 0) return { kind: "rate_limited", retryAfterSeconds: ipRetry };
        const emailRetry = this.consumeBucket(
          `access_email:${emailLower}`,
          limits.maxRequestsPerEmail,
          ACCESS_REQUEST_WINDOW_MS,
          now
        );
        if (emailRetry > 0) return { kind: "rate_limited", retryAfterSeconds: emailRetry };
        if (this.countByStatus("pending") >= limits.maxPending) {
          return { kind: "pending_full" };
        }
        this.sql.exec(
          `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name)
           VALUES (?, ?, ?, ?, ?, ?, 'pending', 'google', ?)`,
          subHash,
          accountId,
          email,
          displayName,
          now,
          now,
          deviceName
        );
        return { kind: "pending", isNew: true };
      }

      const activeCount = this.countByStatus("approved");
      if (activeCount >= maxAccounts) {
        const waitlistCount = this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM waitlist").toArray()[0].c;
        const onList =
          this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM waitlist WHERE email_lower = ?", emailLower).toArray()[0]
            .c > 0;
        if (!onList && waitlistCount >= limits.maxWaitlist) {
          return { kind: "pending_full" };
        }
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
        `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at)
         VALUES (?, ?, ?, ?, ?, ?, 'approved', 'google', ?, ?)`,
        subHash,
        accountId,
        email,
        displayName,
        now,
        now,
        deviceName,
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

    switch (result.kind) {
      case "cap_reached":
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
      case "pending":
        return jsonResponse(
          {
            code: "ACCOUNT_PENDING",
            status: "pending",
            email,
            isNewRequest: result.isNew,
            message: `Waiting for the owner to approve ${email}. You'll be able to sync once approved.`,
          },
          403
        );
      case "blocked":
        return jsonResponse(
          {
            code: "ACCOUNT_BLOCKED",
            status: "blocked",
            email,
            message: "The owner of this cloud has blocked this account.",
          },
          403
        );
      case "denied":
        return jsonResponse(
          {
            code: "ACCESS_DENIED",
            status: "denied",
            email,
            message: "This cloud is private. Ask its owner to add your email.",
          },
          403
        );
      case "pending_full":
        return errorResponse(503, "ACCESS_REQUESTS_FULL", "Too many people are waiting for approval; try again later");
      case "rate_limited":
        return errorResponse(
          429,
          "RATE_LIMITED",
          `Too many access requests; retry after ${result.retryAfterSeconds}s`,
          { retryAfterSeconds: result.retryAfterSeconds },
          { "Retry-After": String(result.retryAfterSeconds) }
        );
      default:
        return jsonResponse(
          {
            status: result.kind,
            isNewAccount: result.kind === "created",
            ...result.account,
          },
          result.kind === "created" ? 201 : 200
        );
    }
  }

  private getMaxWaitlist(): number {
    return parsePositiveInt(this.env.MAX_WAITLIST, DEFAULT_MAX_WAITLIST);
  }

  // ---- ACCESS-GATE: owner admin + self-host vault requests -------------------------------------------------------

  private selectAccountRow(accountId: string): AccountRow | null {
    const rows = this.sql
      .exec<AccountRow>(
        `SELECT sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at
         FROM accounts WHERE account_id = ?`,
        accountId
      )
      .toArray();
    return rows[0] ?? null;
  }

  private handleAccessList(url: URL): Response {
    const statusParam = url.searchParams.get("status")?.trim() as AccessStatus | undefined;
    const limit = Math.min(Math.max(1, Number(url.searchParams.get("limit") ?? "500") || 500), 1000);
    const cols =
      "sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at";
    const rows =
      statusParam && ACCESS_STATUSES.has(statusParam)
        ? this.sql
            .exec<AccountRow>(`SELECT ${cols} FROM accounts WHERE status = ? ORDER BY created_at DESC LIMIT ?`, statusParam, limit)
            .toArray()
        : this.sql.exec<AccountRow>(`SELECT ${cols} FROM accounts ORDER BY created_at DESC LIMIT ?`, limit).toArray();
    return jsonResponse({
      accounts: rows.map(toAccessRecord),
      counts: {
        approved: this.countByStatus("approved"),
        pending: this.countByStatus("pending"),
        blocked: this.countByStatus("blocked"),
      },
    });
  }

  private handleAccessGet(accountId: string): Response {
    const row = this.selectAccountRow(accountId);
    if (!row) return errorResponse(404, "ACCOUNT_NOT_FOUND", "Account not found");
    return jsonResponse(toAccessRecord(row));
  }

  private async handleAccessSetStatus(request: Request, accountId: string): Promise<Response> {
    let body: { status?: string };
    try {
      body = (await request.json()) as { status?: string };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const status = body.status as AccessStatus;
    if (!ACCESS_STATUSES.has(status)) {
      return errorResponse(400, "INVALID_REQUEST", "status must be approved, pending or blocked");
    }
    const now = Date.now();
    let updated = null as AccountRow | null;
    let previous = null as AccessStatus | null;
    this.ctx.storage.transactionSync(() => {
      const row = this.selectAccountRow(accountId);
      if (!row) return;
      previous = toAccessRecord(row).status;
      this.sql.exec("UPDATE accounts SET status = ?, decided_at = ? WHERE account_id = ?", status, now, accountId);
      if (status === "approved" && row.email) {
        this.sql.exec("DELETE FROM waitlist WHERE email_lower = ?", row.email.toLowerCase());
      }
      updated = this.selectAccountRow(accountId);
    });
    if (!updated) return errorResponse(404, "ACCOUNT_NOT_FOUND", "Account not found");
    return jsonResponse({ ...toAccessRecord(updated), previousStatus: previous });
  }

  private async handleAccessRecordApproved(request: Request): Promise<Response> {
    let body: { accountId?: string; kind?: string; deviceName?: string | null };
    try {
      body = (await request.json()) as typeof body;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const accountId = body.accountId?.trim();
    if (!accountId || body.kind !== "selfhost") {
      return errorResponse(400, "INVALID_REQUEST", "accountId and kind=selfhost are required");
    }
    const now = Date.now();
    const deviceName = body.deviceName?.trim().slice(0, 120) || null;
    this.ctx.storage.transactionSync(() => {
      const row = this.selectAccountRow(accountId);
      if (row) {
        // Never turns a blocked vault back on; the owner does that on /admin.
        if (row.status === "pending") {
          this.sql.exec("UPDATE accounts SET status = 'approved', decided_at = ? WHERE account_id = ?", now, accountId);
        }
        this.sql.exec(
          "UPDATE accounts SET last_login_at = ?, device_name = COALESCE(?, device_name) WHERE account_id = ?",
          now,
          deviceName,
          accountId
        );
        return;
      }
      this.sql.exec(
        `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at)
         VALUES (?, ?, '', NULL, ?, ?, 'approved', 'selfhost', ?, ?)`,
        SELFHOST_SUB_PREFIX + accountId,
        accountId,
        now,
        now,
        deviceName,
        now
      );
    });
    return jsonResponse({ ok: true });
  }

  private async handleAccessRequestVault(request: Request): Promise<Response> {
    let body: {
      accountId?: string;
      deviceName?: string;
      decision?: AccessDecision;
      clientIp?: string;
      limits?: AccessLimitsWire;
    };
    try {
      body = (await request.json()) as typeof body;
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const accountId = body.accountId?.trim();
    if (!accountId) return errorResponse(400, "INVALID_REQUEST", "accountId is required");
    const decision: AccessDecision =
      body.decision === "approved" || body.decision === "denied" ? body.decision : "pending";
    const deviceName = body.deviceName?.trim().slice(0, 120) || null;
    const clientIp = body.clientIp?.trim() || "unknown";
    const limits = this.limitsFrom(body.limits);
    const now = Date.now();

    const outcome: AccessRequestOutcome = this.ctx.storage.transactionSync((): AccessRequestOutcome => {
      const row = this.selectAccountRow(accountId);
      if (row) {
        const status = toAccessRecord(row).status;
        if (status === "blocked") return { kind: "blocked" };
        if (status === "approved") return { kind: "approved", isNew: false };
        if (decision === "approved") {
          this.sql.exec("UPDATE accounts SET status = 'approved', decided_at = ? WHERE account_id = ?", now, accountId);
          return { kind: "approved", isNew: false };
        }
        const retry = this.consumeBucket(`access_ip:${clientIp}`, limits.maxRequestsPerIp, ACCESS_REQUEST_WINDOW_MS, now);
        if (retry > 0) return { kind: "rate_limited", retryAfterSeconds: retry };
        this.sql.exec(
          "UPDATE accounts SET last_login_at = ?, device_name = COALESCE(?, device_name) WHERE account_id = ?",
          now,
          deviceName,
          accountId
        );
        return { kind: "pending", isNew: false };
      }
      if (decision === "denied") return { kind: "denied" };
      if (decision === "pending") {
        const retry = this.consumeBucket(`access_ip:${clientIp}`, limits.maxRequestsPerIp, ACCESS_REQUEST_WINDOW_MS, now);
        if (retry > 0) return { kind: "rate_limited", retryAfterSeconds: retry };
        if (this.countByStatus("pending") >= limits.maxPending) return { kind: "pending_full" };
      }
      this.sql.exec(
        `INSERT INTO accounts (sub_hash, account_id, email, display_name, created_at, last_login_at, status, kind, device_name, decided_at)
         VALUES (?, ?, '', NULL, ?, ?, ?, 'selfhost', ?, ?)`,
        SELFHOST_SUB_PREFIX + accountId,
        accountId,
        now,
        now,
        decision === "approved" ? "approved" : "pending",
        deviceName,
        decision === "approved" ? now : null
      );
      return decision === "approved" ? { kind: "approved", isNew: true } : { kind: "pending", isNew: true };
    });
    return jsonResponse(outcome);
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
    let body: { email?: string; maxWaitlist?: number };
    try {
      body = (await request.json()) as { email?: string; maxWaitlist?: number };
    } catch {
      return errorResponse(400, "BAD_JSON", "Invalid JSON body");
    }
    const maxWaitlist = this.limitsFrom({ maxWaitlist: body.maxWaitlist }).maxWaitlist;
    const email = typeof body.email === "string" ? body.email.trim() : "";
    if (!email || email.length > 254 || !EMAIL_RE.test(email)) {
      return errorResponse(400, "INVALID_EMAIL", "A valid email address is required");
    }

    const emailLower = email.toLowerCase();
    const now = Date.now();
    let alreadyWaitlisted = false;
    let full = false;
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
      // ACCESS-GATE: the waitlist can't grow without bound.
      if (this.sql.exec<{ c: number }>("SELECT COUNT(*) AS c FROM waitlist").toArray()[0].c >= maxWaitlist) {
        full = true;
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

    if (full) {
      return errorResponse(503, "WAITLIST_FULL", "The waitlist is full; try again later");
    }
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
    const activeAccounts = this.countByStatus("approved");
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
