const BASE_CSS = `
  body { font-family: system-ui, -apple-system, sans-serif; max-width: 740px; margin: 3rem auto; padding: 0 1.25rem 3rem; color: #1b1b1f; background: #f8f9fc; line-height: 1.6; }
  header { border-bottom: 1px solid #dfe3ec; padding-bottom: 1rem; margin-bottom: 1.5rem; }
  h1 { font-size: 1.75rem; margin: 0 0 0.4rem; }
  h2 { font-size: 1.2rem; margin-top: 1.75rem; }
  p, li { color: #3b3e47; }
  code { background: #e8ecf4; padding: 0.15rem 0.35rem; border-radius: 4px; font-size: 0.92em; }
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
    "Privacy Policy",
    `<p>This Privacy Policy explains what data the hosted SameSame Cloud (<code>notes.rishibhati.in</code>) stores when you use it, how it is protected, and the choices you have. It applies to the hosted service; a SameSame Cloud server that you run yourself is controlled by you.</p>
    <p>The service is run by <strong>the SameSame project maintainers</strong> ("we", "the operator"). The contact point for any privacy question or request is the project's GitHub issue tracker: <a href="https://github.com/Rishi-Bhati/samesame_notes/issues">github.com/Rishi-Bhati/samesame_notes/issues</a>. Last updated: 12 December 2026.</p>

    <h2>1. Who may use it</h2>
    <p>Hosted SameSame Cloud is in alpha and is not open to everyone. A new hosted account has to be <strong>approved by the operator</strong> before it can create a vault. Signing in with an unapproved Google account leaves an access request that is waiting for review; until it is approved, no vault, notes or quota are created for that account. Requests, approvals and blocks are recorded by the server so the operator can manage them.</p>

    <h2>2. End-to-end encryption: what we cannot see</h2>
    <p>Note content is encrypted on your device before it is uploaded. Note titles, text, drawings, PDFs, audio, images, folder names and file names are all inside encrypted records. Vault keys are generated on your devices and are never sent to or stored by this server. We cannot read, search, or recover the contents of your notes.</p>

    <h2>3. What the server stores</h2>
    <p>Exactly what the hosted server keeps for an approved account:</p>
    <ul>
      <li><strong>Google sign-in identity</strong> (scopes <code>openid email profile</code>): your Google subject identifier as a one-way SHA-256 hash, your verified email address, your Google display name if one is set, the account creation time and the last sign-in time. Google receives the sign-in request itself under Google's own privacy policy.</li>
      <li><strong>Access requests</strong> for accounts that are waiting for approval: an account identifier, your email address, display name, the name of the device you signed in from, the state of the request, and request/decision times. Pending requests are capped and rate-limited.</li>
      <li><strong>Encrypted vault data</strong>: encrypted catalog records and folder entries, encrypted note updates and snapshots, and encrypted media and attachment blobs. Alongside the ciphertext the server keeps the technical fields it needs to deliver it: record sequence numbers, hybrid-logical-clock values, byte lengths, blob chunk counts, note identifiers, and timestamps.</li>
      <li><strong>Devices</strong>: the device name and platform you give when you pair a device, a device identifier, a public key where the protocol uses one, and hashed one-time refresh tokens. The raw tokens are held only on your devices.</li>
      <li><strong>Short-lived protocol state</strong>: OAuth state and nonce values, PKCE verifiers, redirect URIs, device names and one-time sign-in exchange codes (stored as hashes); one-time pairing codes and pending browser pairing sessions (hashes, public keys and device details). Each is deleted after a few minutes or after first use.</li>
      <li><strong>Abuse protection</strong>: counters keyed by a hash of the client IP address and by rate-limit bucket (for example sign-in attempts), kept for the current rate-limit window and then discarded.</li>
      <li><strong>Waitlist</strong>: if hosted sign-ups are closed or the account limit is reached, the email address you submit to the waitlist, the time you submitted it, and, if you were signed in, the hashed Google subject identifier.</li>
    </ul>
    <p>Infrastructure runs on Cloudflare (Workers, Durable Objects, and optionally R2 object storage) solely to operate the sync service. Cloudflare processes the data on our behalf.</p>

    <h2>4. What we do not do</h2>
    <p>There are no ads, no analytics, no tracking pixels and no data brokers. We do not sell personal data, and we do not share your email or encrypted data with third parties except the infrastructure processor above, or where the law requires it. The service is not directed at children.</p>

    <h2>5. Your choices and rights</h2>
    <p>If you are in India, India's Digital Personal Data Protection Act, 2023 (DPDP Act) applies. If you are in the EU or the UK, the General Data Protection Regulation (GDPR) applies. Either way, you can:</p>
    <ul>
      <li><strong>Access and portability</strong>: <code>GET /api/account</code> shows the account metadata and quota the server holds. <code>GET /api/account/export</code> downloads a ZIP with everything stored for your account, including the encrypted vault content.</li>
      <li><strong>Deletion</strong>: <code>DELETE /api/account</code>, or Delete cloud account in the app, erases the vault, its note rooms, stored blobs and the account record (including any pending or waitlist entry linked to it). Local notes on your devices are not touched.</li>
      <li><strong>Correction and withdrawal</strong>: your email and display name are refreshed from Google at sign-in. You can withdraw consent at any time by deleting the account and, if you want, running your own SameSame Cloud server instead.</li>
      <li><strong>Complaints</strong>: write to us through the GitHub issue tracker first. If you are in India, you may also complain to the Data Protection Board of India; in the EU or UK, to your local supervisory authority.</li>
    </ul>

    <h2>6. Retention</h2>
    <p>Account records, devices, encrypted records and blobs are kept while your account exists. Deleting the account removes them immediately. Pending access requests and waitlist entries are kept until they are decided or removed; you can ask for removal through the issue tracker. OAuth state and sign-in exchange codes expire within minutes. Rate-limit counters are discarded when their window passes.</p>

    <h2>7. Self-hosted servers</h2>
    <p>If you run SameSame Cloud on your own Cloudflare account, you are the operator of that server. This policy does not cover it; the server stores the same kinds of records described above, on your account, under your control.</p>

    <h2>8. Changes</h2>
    <p>If this policy changes in a way that matters, the new version is posted at this address with a new date before it takes effect.</p>`
  );
}

export function renderTermsPage(): string {
  return pageShell(
    "Terms of Service",
    `<p>These terms cover the hosted SameSame Cloud at <code>notes.rishibhati.in</code>, run by <strong>the SameSame project maintainers</strong>. By signing in to it you agree to them. The contact point for anything in these terms is the project's GitHub issue tracker: <a href="https://github.com/Rishi-Bhati/samesame_notes/issues">github.com/Rishi-Bhati/samesame_notes/issues</a>. Last updated: 12 December 2026.</p>

    <h2>1. Alpha service</h2>
    <p>Hosted SameSame Cloud is a free alpha service provided "as is" and "as available", with no service-level guarantee. Features, quotas and limits may change, and the service may be interrupted, suspended or discontinued. You can export your encrypted vault or move to a self-hosted SameSame Cloud server at any time.</p>

    <h2>2. Approval and acceptable use</h2>
    <p>New hosted accounts need the operator's approval, and the operator may decline, suspend or remove an account to protect the service or other people. Do not abuse the service: no bypassing quotas, rate limits or the approval process, no interfering with other accounts, no unlawful content, and no using the service to attack or overload infrastructure. Sharing accounts or automating sign-ups is not allowed.</p>

    <h2>3. Your content and your keys</h2>
    <p>You keep all rights to your notes. You give the operator only the limited permission needed to store and transmit the encrypted bytes that make up your vault. Note content is end-to-end encrypted and the operator cannot read it.</p>
    <p><strong>Keep your recovery kit.</strong> A hosted vault can be opened on a new device by signing in with the same Google account and entering your 24 recovery words, or by pairing from a device that is still connected. If you lose every paired device, the Google account and the recovery words, the notes in that vault cannot be recovered. Notes that exist only on a device are not affected by losing the vault.</p>

    <h2>4. Quotas, export and deletion</h2>
    <p>Each hosted account has a storage quota, shown by <code>GET /api/account</code> and <code>GET /api/vault/quota</code> (currently 1 GiB unless the server says otherwise). You can export the account at any time with <code>GET /api/account/export</code> and delete it with <code>DELETE /api/account</code> or Delete cloud account in the app. Deleting the account erases the server-side data described in the Privacy Policy; it does not delete notes stored on your devices.</p>

    <h2>5. No warranty and limitation of liability</h2>
    <p>The service is provided without warranties of any kind, to the extent the law allows. The operator is not liable for indirect, incidental or consequential damages, for lost profits, or for data loss caused by lost encryption keys, lost devices, or a failure to keep a recovery kit or backup. Nothing in these terms limits rights that applicable law does not allow to be limited.</p>

    <h2>6. Governing law and changes</h2>
    <p>These terms are governed by the laws of India. If a term changes in a way that matters, the new version is posted at this address with a new date before it takes effect. Continuing to use the service after that means you accept the new terms.</p>`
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
