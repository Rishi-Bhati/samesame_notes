/** Summary of one vault for the owner's admin page (no note content, no keys). */
export interface VaultSummary {
  exists: boolean;
  blocked: boolean;
  usedBytes: number;
  deviceCount: number;
  deviceNames: string[];
}

/** What the admin service needs from a vault. Implemented over VaultDO internal routes (not reachable by clients). */
export interface VaultAccessControl {
  summary(accountId: string): Promise<VaultSummary>;
  setBlocked(accountId: string, blocked: boolean): Promise<void>;
  /** Deletes all data of the vault through the same path as the user's own "delete account". */
  deleteAccount(accountId: string): Promise<{ deleted: boolean; deletedBytes: number }>;
}

const BASE = "https://vault.internal";

export class DurableVaultAccessControl implements VaultAccessControl {
  constructor(private readonly vaults: DurableObjectNamespace) {}

  private stub(accountId: string): DurableObjectStub {
    return this.vaults.get(this.vaults.idFromName(accountId));
  }

  async summary(accountId: string): Promise<VaultSummary> {
    const res = await this.stub(accountId).fetch(`${BASE}/internal/admin/summary`, {
      method: "GET",
      headers: { "X-Account-Id": accountId },
    });
    if (!res.ok) throw new Error(`vault summary returned HTTP ${res.status}`);
    return (await res.json()) as VaultSummary;
  }

  async setBlocked(accountId: string, blocked: boolean): Promise<void> {
    const res = await this.stub(accountId).fetch(`${BASE}/internal/admin/block`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Account-Id": accountId },
      body: JSON.stringify({ blocked }),
    });
    if (!res.ok) throw new Error(`vault block returned HTTP ${res.status}`);
  }

  async deleteAccount(accountId: string): Promise<{ deleted: boolean; deletedBytes: number }> {
    const res = await this.stub(accountId).fetch(`${BASE}/internal/admin/delete-account`, {
      method: "POST",
      headers: { "X-Account-Id": accountId },
    });
    if (!res.ok) throw new Error(`vault delete returned HTTP ${res.status}`);
    return (await res.json()) as { deleted: boolean; deletedBytes: number };
  }
}
