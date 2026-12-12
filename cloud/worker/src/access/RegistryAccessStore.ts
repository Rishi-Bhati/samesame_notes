import type { AccessStatus } from "./AccessPolicy.js";
import type { AccessRecord, AccessRequestOutcome, AccessStore, VaultAccessRequest } from "./AccessStore.js";

const BASE = "https://registry.internal";

/** [AccessStore] kept in the HostedRegistryDO (its binding ships in every deploy bundle, both modes). */
export class RegistryAccessStore implements AccessStore {
  constructor(private readonly registry: DurableObjectStub) {}

  async requestVaultAccess(request: VaultAccessRequest): Promise<AccessRequestOutcome> {
    const res = await this.registry.fetch(`${BASE}/internal/access/request-vault`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(request),
    });
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
    return (await res.json()) as AccessRequestOutcome;
  }

  async recordApproved(record: { accountId: string; kind: "google" | "selfhost"; deviceName: string | null }) {
    const res = await this.registry.fetch(`${BASE}/internal/access/record-approved`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(record),
    });
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
  }

  async list(status?: AccessStatus): Promise<AccessRecord[]> {
    const qs = status ? `?status=${encodeURIComponent(status)}` : "";
    const res = await this.registry.fetch(`${BASE}/internal/access/list${qs}`, { method: "GET" });
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
    return ((await res.json()) as { accounts: AccessRecord[] }).accounts;
  }

  async get(accountId: string): Promise<AccessRecord | null> {
    const res = await this.registry.fetch(`${BASE}/internal/access/accounts/${encodeURIComponent(accountId)}`, {
      method: "GET",
    });
    if (res.status === 404) return null;
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
    return (await res.json()) as AccessRecord;
  }

  async setStatus(accountId: string, status: AccessStatus): Promise<AccessRecord | null> {
    const res = await this.registry.fetch(
      `${BASE}/internal/access/accounts/${encodeURIComponent(accountId)}/status`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ status }),
      }
    );
    if (res.status === 404) return null;
    if (!res.ok) throw new Error(`access registry returned HTTP ${res.status}`);
    return (await res.json()) as AccessRecord;
  }

  async remove(accountId: string): Promise<boolean> {
    const res = await this.registry.fetch(`${BASE}/internal/accounts/${encodeURIComponent(accountId)}`, {
      method: "DELETE",
    });
    if (!res.ok) return false;
    return Boolean(((await res.json()) as { deleted?: boolean }).deleted);
  }
}
