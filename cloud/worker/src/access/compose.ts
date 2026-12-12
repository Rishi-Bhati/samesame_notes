/**
 * ACCESS-GATE composition root: the one place that picks the access policy, the access store and the vault
 * control implementation from the Worker environment.
 */
import {
  DEFAULT_MAX_PENDING_ACCOUNTS,
  DEFAULT_MAX_WAITLIST,
  DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL,
  DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_IP,
  type Env,
  parseCsvList,
  parseNonNegativeInt,
  parsePositiveInt,
} from "../env.js";
import {
  type AccessPolicy,
  AllowlistAccessPolicy,
  ApprovalAccessPolicy,
  OpenAccessPolicy,
} from "./AccessPolicy.js";
import type { AccessLimits, AccessStore } from "./AccessStore.js";
import { RegistryAccessStore } from "./RegistryAccessStore.js";
import { DurableVaultAccessControl, type VaultAccessControl } from "./VaultAccessControl.js";

/** Unknown or empty ACCESS_POLICY values fail closed to "approval". */
export function createAccessPolicy(env: Env): AccessPolicy {
  const approved = parseCsvList(env.APPROVED_EMAILS);
  switch ((env.ACCESS_POLICY ?? "").trim().toLowerCase()) {
    case "open":
      return new OpenAccessPolicy();
    case "allowlist":
      return new AllowlistAccessPolicy(approved);
    default:
      return new ApprovalAccessPolicy(approved);
  }
}

export function accessLimits(env: Env): AccessLimits {
  return {
    maxPending: parseNonNegativeInt(env.MAX_PENDING_ACCOUNTS, DEFAULT_MAX_PENDING_ACCOUNTS),
    maxRequestsPerIp: parsePositiveInt(env.RATE_LIMIT_MAX_ACCESS_REQUESTS_IP, DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_IP),
    maxRequestsPerEmail: parsePositiveInt(
      env.RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL,
      DEFAULT_RATE_LIMIT_MAX_ACCESS_REQUESTS_EMAIL
    ),
    maxWaitlist: parsePositiveInt(env.MAX_WAITLIST, DEFAULT_MAX_WAITLIST),
  };
}

export function accessRegistryStub(env: Env): DurableObjectStub | null {
  if (!env.HOSTED_REGISTRY_DO) return null;
  const name = env.HOSTED_REGISTRY_NAME?.trim() || "global";
  return env.HOSTED_REGISTRY_DO.get(env.HOSTED_REGISTRY_DO.idFromName(name));
}

/** Null when the registry binding is missing (very old deploys); callers then fail closed. */
export function createAccessStore(env: Env): AccessStore | null {
  const stub = accessRegistryStub(env);
  return stub ? new RegistryAccessStore(stub) : null;
}

export function createVaultAccessControl(env: Env): VaultAccessControl {
  return new DurableVaultAccessControl(env.VAULT_DO);
}
