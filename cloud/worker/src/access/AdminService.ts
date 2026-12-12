import type { AccessStatus } from "./AccessPolicy.js";
import type { AccessRecord, AccessStore } from "./AccessStore.js";
import type { VaultAccessControl } from "./VaultAccessControl.js";

export interface AdminAccountView extends AccessRecord {
  usedBytes: number;
  deviceCount: number;
  deviceNames: string[];
  /** Self-host: the vault made with the setup code (the cloud's owner). */
  owner: boolean;
}

export interface AdminListing {
  accounts: AdminAccountView[];
  counts: Record<AccessStatus, number>;
}

export type AdminActionResult =
  | { ok: true; account: AccessRecord | null; deletedBytes?: number }
  | { ok: false; status: number; code: string; message: string };

/** Most vaults whose usage is looked up for one listing (each is one Durable Object call). */
const MAX_USAGE_LOOKUPS = 200;

/** What the owner can do on /admin and /api/admin/*: list, approve, block, delete. */
export class AdminService {
  constructor(
    private readonly store: AccessStore | null,
    private readonly vaults: VaultAccessControl,
    /** Self-host owner vault id from the bootstrap guard (null in hosted mode or before setup). */
    private readonly ownerAccountId: () => Promise<string | null>
  ) {}

  private async ownerRecord(owner: string): Promise<AccessRecord> {
    return {
      accountId: owner,
      kind: "selfhost",
      email: null,
      displayName: null,
      status: "approved",
      deviceName: null,
      requestedAt: 0,
      lastSeenAt: 0,
      decidedAt: null,
    };
  }

  async list(): Promise<AdminListing> {
    const records = this.store ? await this.store.list() : [];
    const owner = await this.ownerAccountId();
    if (owner && !records.some((r) => r.accountId === owner)) {
      records.unshift(await this.ownerRecord(owner));
    }
    let lookups = 0;
    const accounts = await Promise.all(
      records.map(async (r): Promise<AdminAccountView> => {
        const view: AdminAccountView = { ...r, usedBytes: 0, deviceCount: 0, deviceNames: [], owner: r.accountId === owner };
        if (r.status === "pending" || lookups >= MAX_USAGE_LOOKUPS) return view;
        lookups++;
        try {
          const s = await this.vaults.summary(r.accountId);
          view.usedBytes = s.usedBytes;
          view.deviceCount = s.deviceCount;
          view.deviceNames = s.deviceNames;
          if (s.blocked && view.status === "approved") view.status = "blocked";
        } catch {
          // Usage is informational; the listing still works.
        }
        return view;
      })
    );
    const counts: Record<AccessStatus, number> = { approved: 0, pending: 0, blocked: 0 };
    for (const a of accounts) counts[a.status]++;
    return { accounts, counts };
  }

  /** Makes sure a record exists for the self-host owner vault (made before ACCESS-GATE), so it can be blocked. */
  private async current(accountId: string): Promise<AccessRecord | null> {
    if (!this.store) return null;
    const existing = await this.store.get(accountId);
    if (existing) return existing;
    if (accountId === (await this.ownerAccountId())) {
      await this.store.recordApproved({ accountId, kind: "selfhost", deviceName: null });
      return this.store.get(accountId);
    }
    return null;
  }

  private noStore(): AdminActionResult {
    return { ok: false, status: 503, code: "ACCESS_REGISTRY_MISSING", message: "Access registry is not configured" };
  }

  private notFound(): AdminActionResult {
    return { ok: false, status: 404, code: "ACCOUNT_NOT_FOUND", message: "No such account or request" };
  }

  async approve(accountId: string): Promise<AdminActionResult> {
    if (!this.store) return this.noStore();
    const before = await this.current(accountId);
    if (!before) return this.notFound();
    const after = await this.store.setStatus(accountId, "approved");
    if (before.status === "blocked") await this.vaults.setBlocked(accountId, false);
    return { ok: true, account: after };
  }

  async block(accountId: string): Promise<AdminActionResult> {
    if (!this.store) return this.noStore();
    const before = await this.current(accountId);
    if (!before) return this.notFound();
    const after = await this.store.setStatus(accountId, "blocked");
    // A pending request has no vault yet; don't create one just to mark it.
    if (before.status !== "pending") await this.vaults.setBlocked(accountId, true);
    return { ok: true, account: after };
  }

  async delete(accountId: string): Promise<AdminActionResult> {
    if (!this.store) return this.noStore();
    const before = await this.current(accountId);
    if (!before) return this.notFound();
    let deletedBytes = 0;
    if (before.status !== "pending") {
      deletedBytes = (await this.vaults.deleteAccount(accountId)).deletedBytes;
    }
    await this.store.remove(accountId);
    return { ok: true, account: null, deletedBytes };
  }
}
