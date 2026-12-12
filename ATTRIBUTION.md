# Attribution

SameSame notes is licensed under either the MIT License (`LICENSE-MIT`) or the Apache License 2.0
(`LICENSE-APACHE`), at your option. Unless you state otherwise, any contribution you submit for inclusion is
dual-licensed the same way, without additional terms.

## Independence

SameSame notes is an independent open-source project. It is not affiliated with, endorsed by or sponsored by
Samsung Electronics. It can read and write the `.sdocx` file format for interoperability. All trademarks belong
to their owners.

## Icons

UI icons come from the [oneui-icons](https://github.com/OneUIProject/oneui-icons) library
(`io.github.oneuiproject:icons`), which is published under the MIT licence. Its README states that the icons were
taken from Samsung's apps, so the original icon artwork may be subject to Samsung's rights. The MIT label of that
library does not clear them. If you redistribute SameSame notes, review this yourself; if you hold rights to any
of the artwork and want it removed, open an issue and it will be replaced.

## Fonts

Two fonts ship with the app, both under the SIL Open Font License 1.1 (texts in `third_party/fonts/`): Atkinson
Hyperlegible (Braille Institute of America) and IBM Plex Serif (IBM Corp.).

## Recovery code word list

The 24-word backup recovery code uses the BIP-39 English word list (MIT licence, the Bitcoin Improvement Proposals
repository), embedded in `core/backup-crypto` for folder backups and in `sync/core` for the cloud vault. Argon2id for
backup passwords comes from Bouncy Castle (Bouncy Castle Licence, MIT-style).

## Other components

The app and the web app ship open-source dependencies, each under its own licence: AndroidX (core libraries, Compose,
Ink, Room and SQLite, Biometric, CameraX, Credential Manager and Google Identity), Dagger and Hilt, Kotlin and
kotlinx, Ktor, Coil, PDFBox-Android, ZXing, commonmark-java, Bouncy Castle, oneui-icons, Loro, Compose Multiplatform
and Skiko, and pdf.js. The complete, current list with the licence of each component is in the app under
Settings > About > Open source licences and in the web app under About and licences; that list is generated from
`core/designsystem/.../about/LicenceCatalog.kt` and is the canonical one for redistribution.
