# Web app

The SameSame web app is a read-only viewer for your notes that runs in a browser and can be installed as an app (PWA).

## Open the web app

Open your SameSame Cloud address in a desktop or mobile browser (on your phone, you can tap your cloud address under **Settings** > **Sync** > **Your cloud**).

Without pairing, you can still use the web app locally:

- Click **Open sample note** on the empty screen to try the viewer.
- Click **Import .ssnote** (or `+` on narrow screens) or drag and drop `.ssnote` files anywhere on the window to open them in the browser.

## Install as an app (PWA)

You can install the web app so it opens in its own window and stays available offline:

- **Desktop (Chrome or Edge)**: click the install button in the address bar, or open the browser menu and choose **Install SameSame notes**.
- **Android (Chrome)**: open the browser menu and tap **Install app** or **Add to Home screen**.
- **iPhone or iPad (Safari)**: tap **Share** > **Add to Home Screen**.

## Pair with your phone

1. In the web app, click **Pair phone** (in the top toolbar or sidebar; on narrow screens, tap the sync icon).
2. Check **Cloud server URL** (it defaults to the server address you opened).
3. Leave **Remember this browser** checked on your own computer so you stay paired between visits. Uncheck it on a shared computer.
4. Click **Show pairing QR**. The screen shows a QR code and a `samesame://pair?…` link with a **Copy link** button.
5. On your phone, open **Settings** > **Sync** > **Pair a browser**:
   - Tap **Scan QR code** and scan the QR code, or
   - Tap **Paste link instead** (or open the copied link on your phone) and tap **Approve** on **Pair this browser?**.

Once paired, your notes sync down and decrypt in your browser. On supported browsers, you can click **Enable Passkey unlock (PRF)** to lock the vault key behind a passkey and **Unlock with Passkey** on later visits.

To check sync or disconnect, click **Sync** / **Account** in the web app, use **Sync now**, or click **Unpair this browser**. If you remove the browser from **Settings** > **Sync** on your phone, the web app clears its synced notes and keys and shows **This browser was removed from your notes**.

## Sign in with Google (hosted SameSame Cloud)

If you use the hosted SameSame Cloud and it has Google sign-in configured, the pairing screen offers **Sign in with
Google**. After signing in, unlock the vault with your 24 recovery words, or pair this browser from your phone.

New hosted accounts need the cloud owner's approval. Until it is approved, the screen says the account is waiting for
approval and no vault is created.

## What works offline

After the first visit, the browser caches the app files and saves imported or synced notes locally in browser storage (OPFS). While offline, you can:

- Open the installed app or cached page.
- Browse **All notes**, **Favourites**, **Locked notes**, and folders.
- Search by title, text, or folder, change the sort order, switch between grid and list views, and toggle **Light** or **Dark** mode.
- Read any notes that are already synced or imported in the browser, including zooming and switching pages.

Pulling new changes from your phone requires an internet connection.

## What is read-only for now

- **Note viewing only**: notes open as **Read-only**. You can view typed text, Markdown, handwritten ink, images, floating text boxes, and attachments, but you cannot edit text, draw ink, or annotate PDFs in the web app yet.
- **No sync back to your phone**: the web app only pulls synced notes from the cloud; it does not send edits, folder moves, favourites, or deletes back to your phone.
- **Locked notes** stay locked in your account. Tap one and enter the note's lock password to read it in the browser. A note deleted in the web app is gone after its Undo window, because the web app has no Trash yet.

## About and licences

At the bottom of the sidebar, **About and licences** explains what the browser stores and lists every open-source
component in the web build, with its licence.
