import type { AccessDecision, AccessStatus } from "./AccessPolicy.js";

/** One account (hosted) or vault (self-host) as the owner sees it on /admin. */
export interface AccessRecord {
  accountId: string;
  kind: "google" | "selfhost";
  email: string | null;
  displayName: string | null;
  status: AccessStatus;
  deviceName: string | null;
  requestedAt: number;
  lastSeenAt: number;
  decidedAt: number | null;
}

export type AccessRequestOutcome =
  | { kind: "approved"; isNew: boolean }
  | { kind: "pending"; isNew: boolean }
  | { kind: "blocked" }
  | { kind: "denied" }
  | { kind: "pending_full" }
  | { kind: "rate_limited"; retryAfterSeconds: number };

export interface AccessLimits {
  maxPending: number;
  maxRequestsPerIp: number;
  maxRequestsPerEmail: number;
  maxWaitlist: number;
}

export interface VaultAccessRequest {
  accountId: string;
  deviceName: string;
  decision: AccessDecision;
  clientIp: string;
  limits: AccessLimits;
}

/** Where access records live. One implementation today (HostedRegistryDO); swappable behind this interface. */
export interface AccessStore {
  /** Self-host: asks to create a vault for `accountId` after the owner's. Idempotent per account id. */
  requestVaultAccess(request: VaultAccessRequest): Promise<AccessRequestOutcome>;
  /** Records an account that is approved without asking (self-host owner, open policy). */
  recordApproved(record: { accountId: string; kind: "google" | "selfhost"; deviceName: string | null }): Promise<void>;
  list(status?: AccessStatus): Promise<AccessRecord[]>;
  get(accountId: string): Promise<AccessRecord | null>;
  /** Returns the updated record, or null if no record exists. */
  setStatus(accountId: string, status: AccessStatus): Promise<AccessRecord | null>;
  remove(accountId: string): Promise<boolean>;
}
