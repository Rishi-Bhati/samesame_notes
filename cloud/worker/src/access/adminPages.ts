/** Server-rendered owner admin pages (no framework, no scripts). Every value from users is escaped. */
import type { AdminAccountView, AdminListing } from "./AdminService.js";

export function escapeHtml(value: string): string {
  return value
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  const units = ["KB", "MB", "GB", "TB"];
  let v = bytes / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v.toFixed(v >= 10 ? 0 : 1)} ${units[i]}`;
}

function formatTime(ms: number): string {
  if (!ms) return "—";
  return new Date(ms).toISOString().replace("T", " ").slice(0, 16) + " UTC";
}

const STYLE = `
  :root { color-scheme: light dark; --bg:#f8f9fc; --fg:#1b1b1f; --muted:#5d606a; --card:#fff; --line:#dfe2ea;
    --accent:#2f5bd3; --danger:#b3261e; --ok:#1e7b34; }
  @media (prefers-color-scheme: dark) { :root { --bg:#121316; --fg:#e4e5ea; --muted:#a3a6b0; --card:#1c1d21;
    --line:#2e3038; --accent:#8fb0ff; --danger:#ffb4ab; --ok:#7fd99a; } }
  * { box-sizing: border-box; }
  body { font-family: system-ui, sans-serif; margin: 0; background: var(--bg); color: var(--fg); }
  main { max-width: 960px; margin: 0 auto; padding: 24px 16px 64px; }
  h1 { font-size: 1.4rem; margin: 0 0 4px; } h2 { font-size: 1.05rem; margin: 28px 0 8px; }
  p.muted, .muted { color: var(--muted); }
  .card { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; margin: 8px 0; }
  .row { display: flex; flex-wrap: wrap; gap: 8px 16px; align-items: center; justify-content: space-between; }
  .who { font-weight: 600; word-break: break-all; }
  .meta { font-size: .85rem; color: var(--muted); }
  .actions { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
  form { margin: 0; display: inline-flex; gap: 6px; align-items: center; }
  button { font: inherit; border-radius: 8px; border: 1px solid var(--line); padding: 6px 12px; cursor: pointer;
    background: var(--card); color: var(--fg); }
  button.approve { border-color: var(--ok); color: var(--ok); }
  button.block, button.delete { border-color: var(--danger); color: var(--danger); }
  input[type=password] { font: inherit; padding: 8px 10px; border-radius: 8px; border: 1px solid var(--line);
    width: 100%; max-width: 420px; background: var(--card); color: var(--fg); }
  .badge { font-size: .75rem; border: 1px solid var(--line); border-radius: 999px; padding: 1px 8px; color: var(--muted); }
  .error { color: var(--danger); } .notice { color: var(--ok); }
  header.top { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
  label.confirm { font-size: .8rem; color: var(--muted); display: inline-flex; gap: 4px; align-items: center; }
`;

function page(title: string, body: string): string {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<meta name="robots" content="noindex, nofollow" />
<title>${escapeHtml(title)}</title>
<style>${STYLE}</style>
</head>
<body><main>${body}</main></body>
</html>`;
}

export function renderAdminNotConfigured(): string {
  return page(
    "Cloud admin",
    `<h1>Cloud admin is off</h1>
<p class="muted">Set the <code>ADMIN_TOKEN</code> secret (16 or more characters) on this Worker to turn it on:
<code>wrangler secret put ADMIN_TOKEN</code>.</p>`
  );
}

export function renderAdminLogin(error?: string): string {
  return page(
    "Cloud admin sign-in",
    `<h1>Cloud admin</h1>
<p class="muted">Enter the admin token you set with <code>wrangler secret put ADMIN_TOKEN</code>.</p>
${error ? `<p class="error">${escapeHtml(error)}</p>` : ""}
<form method="post" action="/admin/login" class="card" style="display:flex;flex-direction:column;align-items:flex-start;gap:10px">
  <label for="token">Admin token</label>
  <input id="token" name="token" type="password" autocomplete="current-password" required />
  <button type="submit">Sign in</button>
</form>`
  );
}

function actionForm(csrf: string, accountId: string, action: string, label: string, extra = ""): string {
  return `<form method="post" action="/admin/action">
<input type="hidden" name="csrf" value="${escapeHtml(csrf)}" />
<input type="hidden" name="accountId" value="${escapeHtml(accountId)}" />
<input type="hidden" name="action" value="${action}" />
${extra}<button type="submit" class="${action}">${label}</button>
</form>`;
}

function accountCard(a: AdminAccountView, csrf: string): string {
  const who =
    a.kind === "google"
      ? escapeHtml(a.email ?? a.accountId)
      : a.owner
        ? `Owner vault <span class="badge">${escapeHtml(a.accountId)}</span>`
        : `Vault request <span class="badge">${escapeHtml(a.accountId)}</span>`;
  const devices = a.deviceNames.length > 0 ? a.deviceNames.join(", ") : (a.deviceName ?? "—");
  const meta = [
    a.displayName ? escapeHtml(a.displayName) : null,
    `device: ${escapeHtml(devices)}`,
    `${a.status === "pending" ? "asked" : "since"} ${formatTime(a.requestedAt)}`,
    `last seen ${formatTime(a.lastSeenAt)}`,
    a.status === "pending" ? null : `uses ${formatBytes(a.usedBytes)}`,
  ]
    .filter((x): x is string => x !== null)
    .join(" · ");
  const buttons: string[] = [];
  if (a.status !== "approved") buttons.push(actionForm(csrf, a.accountId, "approve", a.status === "blocked" ? "Unblock" : "Approve"));
  if (a.status !== "blocked") buttons.push(actionForm(csrf, a.accountId, "block", "Block"));
  buttons.push(
    actionForm(
      csrf,
      a.accountId,
      "delete",
      "Delete account",
      `<label class="confirm"><input type="checkbox" name="confirm" value="yes" required /> sure</label>`
    )
  );
  return `<div class="card"><div class="row"><div><div class="who">${who}</div><div class="meta">${meta}</div></div>
<div class="actions">${buttons.join("")}</div></div></div>`;
}

function section(title: string, accounts: AdminAccountView[], csrf: string, empty: string): string {
  return `<h2>${title} (${accounts.length})</h2>${
    accounts.length === 0 ? `<p class="muted">${empty}</p>` : accounts.map((a) => accountCard(a, csrf)).join("")
  }`;
}

export function renderAdminDashboard(params: {
  listing: AdminListing;
  csrf: string;
  mode: string;
  policy: string;
  notice?: string;
}): string {
  const { listing, csrf } = params;
  const pending = listing.accounts.filter((a) => a.status === "pending");
  const approved = listing.accounts.filter((a) => a.status === "approved");
  const blocked = listing.accounts.filter((a) => a.status === "blocked");
  return page(
    "Cloud admin",
    `<header class="top"><div><h1>Cloud admin</h1>
<p class="muted">Mode: ${escapeHtml(params.mode)} · New accounts: ${escapeHtml(params.policy)}</p></div>
<form method="post" action="/admin/logout"><input type="hidden" name="csrf" value="${escapeHtml(csrf)}" />
<button type="submit">Sign out</button></form></header>
${params.notice ? `<p class="notice">${escapeHtml(params.notice)}</p>` : ""}
${section("Waiting for approval", pending, csrf, "Nobody is waiting.")}
${section("Approved", approved, csrf, "No approved accounts yet.")}
${section("Blocked", blocked, csrf, "Nobody is blocked.")}`
  );
}
