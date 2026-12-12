# Security policy

## Reporting a vulnerability

Please report vulnerabilities privately through GitHub private vulnerability reporting:
open the repository's **Security** tab and choose **Report a vulnerability**. Do not open a
public issue for a security problem.

A useful report includes the affected version or commit, the steps to reproduce the problem,
and the impact you expect.

## Supported versions

Security fixes are made on the latest commit of `main`. The project is in alpha and does not
maintain fixes for older releases.

## Security model

- SameSame notes keeps notes on the device unless sync is turned on. The app declares the `INTERNET` permission for the
  manual Check for updates in Settings, for optional SameSame Cloud sync, for Google sign-in on the hosted cloud, and for
  the self-host wizard's calls to the Cloudflare API. Nothing is uploaded without an action you take.
- Sync is end-to-end encrypted. Note content, titles, folders and attachments are encrypted on the device before upload;
  vault keys never leave the devices. The server stores ciphertext, sync metadata, and (hosted only) the Google account
  email, display name and a hashed Google subject identifier. See the hosted Privacy Policy at `/privacy`.
- The self-host wizard keeps the Cloudflare API token in the Android Keystore and sends it only to Cloudflare's API to
  create or update your own server. Removing the key deletes it from the device.
- The cloud worker's public API answers with `Access-Control-Allow-Origin: *`. That is deliberate: the API authenticates
  every call with a bearer token, not with cookies, so a wildcard origin does not grant access to another account's data.
  The owner admin page (access gate) must not depend on CORS for its security; it authenticates with `ADMIN_TOKEN` and
  its own session handling.
- Note content is stored as files in the app's private storage; the database is a catalog and
  search index, not the note content itself.
- A locked note is encrypted with AES-GCM, using a key derived from the user's password with
  PBKDF2-HMAC-SHA256.
- Optional biometric unlock releases a key held in the Android Keystore.
- Android backups include the catalog and note files but never the key for a locked note, so a
  restored locked note cannot be opened without the original key.
- Backups to a folder (Settings > Backup) are written to the folder the user picks, which other apps with
  storage access may be able to read. Locked notes stay encrypted there and their titles are left out; every
  other note and the Files library are stored as they are. Version history keeps only encrypted copies of locked
  notes, and a note's versions are deleted when it is locked. Folder backups made before the lock keep their plain
  copy until those backups are deleted.
- Files received from other apps are copied into app storage; sharing and export go through a
  content provider limited to the app's own cache and share directories.
- Release builds are minified and not debuggable. The exported components are the main activity, the share target,
  the text editor (`TextDocActivity`) and the widget configuration activities. The main activity only opens the app:
  files and text sent to it go to the "Save to SameSame" sheet, which shows what arrived and asks before saving. The
  widget receivers are not exported; the configuration activities only accept widgets of this app. The text editor
  accepts only `content://` URIs from other apps, with `text/*`, `application/json`, `application/xml`,
  `application/javascript`, `application/x-sh`, `application/yaml` or `application/toml` types. It writes back only
  when the sender granted write access. A file inside the backup folder is opened only when the sending app granted
  access to it. Notes and library files open in `NoteTextDocActivity`, which is not exported. All other components
  are not exported.
- Text, Markdown and HTML files from other apps are untrusted: HTML is previewed without JavaScript, network, file
  access or navigation; a link in Markdown or in a note opens only http, https or mailto targets, and only in apps
  that accept browser links. Exports (HTML, Word, PowerPoint) drop script and file links.
- Dependency versions and checksums are pinned; the Gradle wrapper and the dependency
  verification metadata are committed and validated in continuous integration.

## Security and bug audit for 0.4.1-alpha

For 0.4.1-alpha, the whole app was audited again, block by block, for security issues and bugs. No critical or high
issues were found. Two medium issues were fixed: a read error could make the app save a locked note without its
encryption, and a planted folder backup could overwrite a different note when restored. Low issues fixed include:

- Files and text sent straight to the main activity were saved without asking; they now go to the "Save to SameSame"
  sheet.
- Moving the device clock forward ended the wrong-password wait.
- Opening a locked Markdown note left a decrypted copy on the device, and objects copied from a locked note stayed on
  the in-app clipboard after it locked again.
- Links in notes could open any app's links; they now open only web and e-mail links.
- Hostile note, `.sdocx` and backup files could use too much memory, storage or time, or build folders deeper than
  allowed. Their sizes, counts and depths are now checked.
- Another app could make SameSame read a file in the backup folder through the app's own access to that folder.

Many data-safety bugs were fixed at the same time, among them lost edits after a clock change, restored notes put
into folders in the Recycle bin, and live notes deleted with a trashed folder.

## Security review of 0.4.0-alpha

Before the 0.4.0-alpha release, the code for the text editor, Markdown, exports, backups and version history was
reviewed. The review found no critical or high issues. Two medium and five low issues were found and fixed, with tests:

- An HTML file from another app could start other apps through a link or a redirect. The HTML preview no longer
  follows links.
- Very deeply nested Markdown could crash the app in Preview and in exports. Parsing now falls back to plain text,
  and nesting is capped.
- The Markdown preview opened any kind of link, and exports kept unsafe link targets such as script links. The preview
  now opens only web and e-mail links, and exports keep only safe kinds of link.
- A web link stored in a note opens only in apps that accept browser links.
- A flag from another app cannot make a file editable. Only a write grant on the file does.
- Restoring a folder backup uses random temporary names and sanitised file names.

Two low-impact recommendations were left for a later release: importing a note file that another app sends directly
did not ask first, and changing the backup folder kept access to the old folder. Both are fixed in 0.4.1-alpha.

