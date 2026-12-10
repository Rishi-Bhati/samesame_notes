const BASE_CSS = `
  body { font-family: system-ui, -apple-system, sans-serif; max-width: 740px; margin: 3rem auto; padding: 0 1.25rem 3rem; color: #1b1b1f; background: #f8f9fc; line-height: 1.6; }
  header { border-bottom: 1px solid #dfe3ec; padding-bottom: 1rem; margin-bottom: 1.5rem; }
  h1 { font-size: 1.75rem; margin: 0 0 0.4rem; }
  h2 { font-size: 1.2rem; margin-top: 1.75rem; }
  p, li { color: #3b3e47; }
  code { background: #e8ecf4; padding: 0.15rem 0.35rem; border-radius: 4px; font-size: 0.92em; }
  .draft-banner { background: #fff4d6; border: 1px solid #e0b84c; color: #5c4200; padding: 0.85rem 1rem; border-radius: 8px; margin-bottom: 1.5rem; font-weight: 500; }
  .card { background: #ffffff; border: 1px solid #dfe3ec; border-radius: 10px; padding: 1rem 1.25rem; margin: 1rem 0; }
  .badge { display: inline-block; padding: 0.2rem 0.55rem; border-radius: 999px; font-size: 0.85rem; font-weight: 600; }
  .badge-ok { background: #dff5e6; color: #165e2d; }
  .badge-wait { background: #fff0d6; color: #7a4b00; }
  nav a { color: #2b59c3; text-decoration: none; margin-right: 1rem; }
  nav a:hover { text-decoration: underline; }
  footer { margin-top: 2.5rem; padding-top: 1rem; border-top: 1px solid #dfe3ec; font-size: 0.9rem; color: #5f636e; }
`;

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function pageShell(title: string, body: string): string {
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>${escapeHtml(title)} — SameSame Cloud</title>
  <style>${BASE_CSS}</style>
</head>
<body>
  <header>
    <h1>${escapeHtml(title)}</h1>
    <nav>
      <a href="/">Home</a>
      <a href="/status">Status</a>
      <a href="/privacy">Privacy</a>
      <a href="/terms">Terms</a>
    </nav>
  </header>
  ${body}
  <footer>
    SameSame Cloud &middot; End-to-end encrypted sync server.
  </footer>
</body>
</html>`;
}

export function renderHostedHomePage(origin: string): string {
  return pageShell(
    "SameSame Cloud",
    `<p>End-to-end encrypted sync service for SameSame Notes (hosted mode at <code>${escapeHtml(origin)}</code>).</p>
    <div class="card">
      <p><strong>Zero-knowledge storage:</strong> Your notes, ink strokes, attachments, and titles are encrypted on your device before upload. This server stores your Google account email for sign-in and opaque ciphertext only — never your vault key or note plaintext.</p>
      <p>Sign in with Google via <code>GET /api/auth/google/start</code> (browser PKCE) or <code>POST /api/auth/google/token</code> (Android/AppAuth).</p>
    </div>`
  );
}

export function renderPrivacyPolicyPage(): string {
  return pageShell(
    "Privacy Policy (DRAFT)",
    `<div class="draft-banner">
      DRAFT — For owner review before public launch. Replace contact details and effective date before publishing.
    </div>
    <p>This Privacy Policy explains what data SameSame Cloud collects when you use the hosted sync service (<code>notes.rishibhati.in</code>), how it is protected, and your rights under India's Digital Personal Data Protection Act, 2023 (DPDP Act) and the EU/UK General Data Protection Regulation (GDPR).</p>

    <h2>1. End-to-End Encryption (What We Cannot See)</h2>
    <p>SameSame is designed so the server stores <strong>only your Google account email (and optional display name) plus end-to-end encrypted ciphertext</strong>. Your vault key is generated on your device and is never sent to or stored by this server. We cannot read, search, or recover your notes, drawings, PDFs, audio, or titles.</p>

    <h2>2. Data We Collect and Why</h2>
    <ul>
      <li><strong>Google Sign-In identity</strong> (OpenID scopes <code>openid email profile</code>): your Google subject identifier (stored as a one-way SHA-256 hash), verified email address, and display name. Used solely to authenticate your account, enforce per-account quotas, and manage waitlist/sign-up limits.</li>
      <li><strong>Encrypted vault data</strong>: encrypted catalog records, encrypted note updates/snapshots, and encrypted media blobs, along with technical metadata (record sequence numbers, byte sizes, timestamps, and device names you register).</li>
      <li><strong>Waitlist email</strong>: if you join the waitlist when sign-ups are capped, we store your email address to manage waitlist order and notify you when a slot opens.</li>
      <li><strong>Operational security</strong>: transient IP-based rate-limit counters to prevent abuse.</li>
    </ul>

    <h2>3. No Ads, No Tracking, No Third-Party Selling</h2>
    <p>We do not sell personal data, serve ads, or share your email or ciphertext with data brokers. Infrastructure runs on Cloudflare Workers and Durable Objects solely to deliver the sync service.</p>

    <h2>4. Your Rights (India DPDP Act &amp; GDPR)</h2>
    <ul>
      <li><strong>Access &amp; Portability</strong>: View your stored account metadata and quota usage at <code>GET /api/account</code>, and download a complete copy of your encrypted vault at <code>GET /api/account/export</code> (ZIP archive).</li>
      <li><strong>Erasure (Right to be Forgotten)</strong>: Permanently delete your account at any time via <code>DELETE /api/account</code> (or in app settings). Deletion immediately erases your Vault Durable Object, all Note Room Durable Objects, all stored blobs, and your Google sign-in mapping.</li>
      <li><strong>Correction &amp; Consent Withdrawal</strong>: Your email/name updates automatically from Google on sign-in. You may withdraw consent at any time by deleting your account or moving to a self-hosted SameSame Cloud server.</li>
    </ul>

    <h2>5. Data Retention &amp; Contact</h2>
    <p>Account records and encrypted sync data are retained only while your account is active and are deleted immediately upon account deletion. Waitlist entries are removed when you create an account or request removal.</p>
    <p>Data Fiduciary / Controller contact (DRAFT placeholder): <code>privacy@rishibhati.in</code>.</p>`
  );
}

export function renderTermsPage(): string {
  return pageShell(
    "Terms of Service (DRAFT)",
    `<div class="draft-banner">
      DRAFT — For owner review before public launch. Confirm governing law, quota limits, and contact email before publishing.
    </div>
    <p>By signing in to hosted SameSame Cloud (<code>notes.rishibhati.in</code>), you agree to these terms.</p>

    <h2>1. Alpha Service &amp; Availability</h2>
    <p>Hosted SameSame Cloud is provided on an "as is" and "as available" basis during alpha. We may enforce a sign-up cap, waitlist, rate limits, and per-account storage quotas to keep the service reliable. You can export your encrypted vault or self-host the open-source SameSame Cloud server at any time.</p>

    <h2>2. End-to-End Encryption &amp; Key Responsibility</h2>
    <p>Your notes are end-to-end encrypted with a key held only on your devices. <strong>If you lose all paired devices and your recovery code/backup password, SameSame cannot recover your notes.</strong> Please keep a recovery kit or local backup.</p>

    <h2>3. Acceptable Use</h2>
    <p>You agree not to abuse the service, bypass quotas or rate limits, interfere with other users, or use share links to distribute unlawful content. We may suspend or remove accounts that abuse infrastructure limits or violate applicable law.</p>

    <h2>4. Quotas &amp; Account Deletion</h2>
    <p>Each hosted account is subject to the storage quota shown at <code>GET /api/account</code> (and <code>GET /api/vault/quota</code>). You may delete your account and all server-side data at any time via <code>DELETE /api/account</code>.</p>

    <h2>5. Limitation of Liability &amp; Governing Law</h2>
    <p>To the maximum extent permitted by law, SameSame and its operator are not liable for indirect, incidental, or consequential damages, or for data loss resulting from lost encryption keys. Governing law (DRAFT placeholder): laws of India. Contact: <code>support@rishibhati.in</code>.</p>`
  );
}

export interface StatusPageData {
  ok: boolean;
  mode: "hosted" | "selfhost";
  serverVersion: string;
  protocolVersion: number;
  blobStore: string;
  serverTime: number;
  signupsOpen?: boolean;
  activeAccounts?: number;
  maxAccounts?: number;
}

export function renderStatusPage(data: StatusPageData): string {
  const statusBadge = data.ok
    ? `<span class="badge badge-ok">Operational</span>`
    : `<span class="badge badge-wait">Degraded</span>`;
  const signupInfo =
    data.mode === "hosted" && data.signupsOpen !== undefined
      ? `<p><strong>New Sign-ups:</strong> ${
          data.signupsOpen
            ? `<span class="badge badge-ok">Open</span>`
            : `<span class="badge badge-wait">Waitlist only</span>`
        }</p>`
      : "";

  return pageShell(
    "Service Status",
    `<div class="card">
      <p><strong>Status:</strong> ${statusBadge}</p>
      <p><strong>Mode:</strong> <code>${escapeHtml(data.mode)}</code></p>
      <p><strong>Server Version:</strong> <code>${escapeHtml(data.serverVersion)}</code> (protocol v${data.protocolVersion})</p>
      <p><strong>Blob Storage:</strong> <code>${escapeHtml(data.blobStore)}</code></p>
      ${signupInfo}
      <p><strong>Server Time (UTC):</strong> <code>${escapeHtml(new Date(data.serverTime).toISOString())}</code></p>
    </div>
    <p>Machine-readable JSON health check: <a href="/api/health"><code>GET /api/health</code></a>.</p>`
  );
}
