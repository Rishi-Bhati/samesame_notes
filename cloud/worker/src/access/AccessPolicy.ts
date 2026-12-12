/**
 * ACCESS-GATE: decides whether a NEW account (hosted Google sign-in) or a NEW vault (self-host bootstrap after the
 * owner's) may start using this server. Existing approved accounts never pass through a policy again.
 *
 * Swappable: the policy is an interface; `createAccessPolicy` in `access/compose.ts` is the one place that picks it.
 */

/** Stored state of an account on this server. */
export type AccessStatus = "approved" | "pending" | "blocked";

/** What a policy says about someone who is not known yet. */
export type AccessDecision = "approved" | "pending" | "denied";

export type AccessPolicyName = "open" | "approval" | "allowlist";

export interface AccessCandidate {
  /** Verified email (hosted Google sign-in); null for self-host vault requests. */
  email: string | null;
}

export interface AccessPolicy {
  readonly name: AccessPolicyName;
  decideNewAccount(candidate: AccessCandidate): AccessDecision;
}

function normaliseEmail(email: string): string {
  return email.trim().toLowerCase();
}

function isListed(approvedEmails: ReadonlySet<string>, email: string | null): boolean {
  return email !== null && approvedEmails.has(normaliseEmail(email));
}

/** Anyone may create an account (the behaviour before ACCESS-GATE). Only for servers the owner opens on purpose. */
export class OpenAccessPolicy implements AccessPolicy {
  readonly name = "open" as const;
  decideNewAccount(): AccessDecision {
    return "approved";
  }
}

/** Default: listed emails are approved at once, everyone else waits for the owner (pending). */
export class ApprovalAccessPolicy implements AccessPolicy {
  readonly name = "approval" as const;
  private readonly approvedEmails: ReadonlySet<string>;
  constructor(approvedEmails: Iterable<string>) {
    this.approvedEmails = new Set(Array.from(approvedEmails, normaliseEmail));
  }
  decideNewAccount(candidate: AccessCandidate): AccessDecision {
    return isListed(this.approvedEmails, candidate.email) ? "approved" : "pending";
  }
}

/** Only listed emails get in; nobody else is even queued. */
export class AllowlistAccessPolicy implements AccessPolicy {
  readonly name = "allowlist" as const;
  private readonly approvedEmails: ReadonlySet<string>;
  constructor(approvedEmails: Iterable<string>) {
    this.approvedEmails = new Set(Array.from(approvedEmails, normaliseEmail));
  }
  decideNewAccount(candidate: AccessCandidate): AccessDecision {
    return isListed(this.approvedEmails, candidate.email) ? "approved" : "denied";
  }
}
