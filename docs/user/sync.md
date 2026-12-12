# Sync (SameSame Cloud)

SameSame Cloud syncs your notes, folders, attachments, and locked notes between your devices. Everything is encrypted on your device before it leaves your phone.

Open **Settings** > **Sync** to set up or manage sync.

## Turn on sync

If you already have a SameSame Cloud server address and a setup code:

1. Open **Settings** > **Sync**.
2. Tap **SameSame Cloud server**, enter your server URL (`https://…`), and tap **Save**.
3. Under **Set up**, tap **Create a new vault**.
4. Check **SameSame Cloud server**, enter your **Setup code** and **Device name**, and tap **Create**.

If you want to run your own server first, see [Use your own cloud](#use-your-own-cloud) below. It sets up the server and pairs your phone as the owner automatically.

## Save the recovery kit

After creating a vault, a **Recovery kit** row appears in **Settings** > **Sync**:

1. Tap **Save your recovery kit** to view your **24 recovery words**.
2. Write the 24 words down in order and keep them somewhere safe, or tap **Copy** to store them in a password manager.
3. Tap **I've saved them**.

The recovery words are shown until you tap **I've saved them**. They unlock your encrypted notes on a new device:

- **Hosted SameSame Cloud**: install the app on the new device, sign in with the same Google account, and enter
  the 24 words.
- **Your own cloud**: pair the new device from a device that is still connected (scan its QR code, or enter its
  pairing code and then your 24 words). The words alone cannot bring a self-hosted vault back once every device is
  lost, because the server only accepts a new device with a pairing code.

Notes that are only on this phone are not affected by losing the cloud vault. **Settings** > **Backup** also keeps a
separate copy of your notes in a folder you choose.

## Sign in with Google (hosted cloud)

On the hosted SameSame Cloud, **Settings** > **Sync** can connect this phone to your cloud account with Google. This
is only available when that cloud has Google sign-in configured. A new hosted account has to be approved by the cloud
owner first; until then the app shows that the account is waiting for approval and no vault is created.

After signing in, you can create a vault (and save its recovery kit) or enter your 24 recovery words to open the vault
that is already on the account.

## Add a phone

1. On your already-paired phone, open **Settings** > **Sync**.
2. Under **Devices**, tap **Add another device**. It shows a pairing QR code, a one-time **Pairing code**, your **Vault ID**, and the server URL.
3. On the new phone, open **Settings** > **Sync** and choose one of two options under **Set up**:
   - **Join an existing vault (scan QR)**: point the camera at the QR code on your first phone.
   - **Join with pairing code & recovery words**: enter **SameSame Cloud server**, **Vault ID**, **Pairing code**, your **24 recovery words**, and **Device name**, then tap **Join**.

## Pair a browser

1. Open the SameSame web app in your browser and click **Pair phone** > **Show pairing QR**.
2. On your phone, open **Settings** > **Sync** > **Pair a browser**.
3. Choose **Scan QR code** to scan the QR code on screen, or **Paste link instead** to paste the `samesame://pair?…` **Pairing link** (you can also open a `samesame://pair?…` link directly on your phone).
4. Review the server and vault in **Pair this browser?**, then tap **Approve**.

## Remove a device or turn off sync

- **Remove another device**: In **Settings** > **Sync**, under **Devices**, tap the device you want to disconnect, then tap **Remove**. That device can no longer sync with your vault. Removing a paired browser wipes its synced notes and keys when it next checks in.
- **Disconnect this phone**: Under **Manage**, tap **Turn off sync** > **Turn off**. Your local notes stay on this device, and sync keys are removed. To connect this device again later, sign in with Google (hosted cloud) or use a pairing code from a connected device, and then your 24 recovery words.

## Use your own cloud

You can self-host SameSame Cloud for free on your own Cloudflare account (no card needed). **Use my own cloud** is available under **Cloud** in **Settings** > **Sync** before a vault is set up (if sync is already on, use **Turn off sync** first).

1. Open **Settings** > **Sync** and tap **Use my own cloud** to open **Your own cloud, in 3 steps**.
2. Tap **Create a Cloudflare account** (or **I already have an account** if you have one). If creating an account, sign up in the browser, verify your email, and tap **I've created my account**.
3. On **Give SameSame permission**, optionally toggle **Include my own domain permission** if you want to use your own Cloudflare domain, then tap **Open Cloudflare permission page**.
4. On Cloudflare's page, tap **Continue to summary** > **Create Token** > **Copy** (the key starts with `cfut_`), return to SameSame, and tap **I've copied the key**.
5. On **Paste your key**, tap **Use copied key** or **Paste from clipboard**, then tap **Continue**. (Your key is stored in Android Keystore on this device.)
6. If asked, pick your Cloudflare account under **Which Cloudflare account?**.
7. Under **What should your cloud be called?**, choose **Free address (recommended)** (`samesame-cloud.<name>.workers.dev`) or **My own address**, then tap **Set up my cloud**.
8. Wait for **Setting up your cloud** to finish. On **Your cloud is ready**, copy and save the one-time **Setup code** with **Copy setup code** (Cloudflare never shows it again). SameSame pairs this device as the owner automatically; tap **Done**.

Once deployed, **Settings** > **Sync** shows a **Your cloud** section where you can tap your cloud address to open the web app, tap **Update my cloud** when a server update is bundled, or tap **Remove my key** to delete the Cloudflare API key from this device's keystore.
