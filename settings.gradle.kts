// Repository content filters (supply chain): Google's Maven serves only Google/AndroidX groups, and those groups are
// never taken from Maven Central or the Plugin Portal, so a look-alike artifact published there cannot be picked up.
pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral {
            content {
                excludeGroupByRegex("com\\.android.*")
                excludeGroupByRegex("androidx.*")
            }
        }
        gradlePluginPortal {
            content {
                excludeGroupByRegex("com\\.android.*")
                excludeGroupByRegex("androidx.*")
            }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral {
            content {
                excludeGroupByRegex("com\\.android.*")
                excludeGroupByRegex("androidx.*")
            }
        }
    }
}

rootProject.name = "samesame-notes"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":app")

include(":core:model")
include(":core:designsystem")
include(":core:database")
include(":core:ink")
include(":core:document")
include(":core:data")
include(":core:data-android")
include(":core:export-api")
include(":core:richtext")
include(":core:richtext-common")
include(":core:export")
include(":core:sdocx")
include(":core:security")
// Backup encryption (cloud-and-web.md 9a): key file, recovery code, file format; Argon2id implementation in its own module.
include(":core:backup-crypto")
include(":core:backup-crypto-bc")
include(":core:files")
include(":core:commands")
// In-app updates: interface/policy in update-api, GitHub source and PackageInstaller backend in their own modules.
include(":core:update-api")
include(":core:update-github")
include(":core:update-android")
// Ink renderer seam: interface + contract in render-api, one module per implementation (desktop-app.md 3a, 4).
include(":core:render-api")
include(":core:render-skia")
include(":core:render-android")

// Cloud sync record model and engine (cloud-and-web.md 3, 4.3, 5).
include(":sync:records")
include(":sync:api")
include(":sync:core")
include(":sync:cloud")
include(":sync:android")
// Text CRDT seam and Loro implementation (Android + JVM + wasmJs; C7I).
include(":sync:text-crdt-api")
include(":sync:text-crdt-loro")

// Self-host Cloudflare deployer (cloud-and-web.md 8).
include(":cloud:deployer:deployer-api")
include(":cloud:deployer:deployer-cloudflare")
include(":cloud:deployer:deployer-fake")
include(":cloud:deployer:deployer-jvm")

include(":feature:notes")
include(":feature:notes-android")
include(":feature:composer")
include(":feature:composer-android")
include(":feature:settings")
include(":feature:settings-android")
include(":feature:update")
include(":feature:lock")
include(":feature:lock-android")
include(":feature:share")
include(":feature:share-android")
include(":feature:camera")
include(":feature:files")
include(":feature:files-android")
include(":feature:textdoc")
include(":feature:textdoc-android")
include(":feature:palette")
include(":feature:onboarding")
include(":feature:widgets")

// Platform services: interfaces in platform:api, one implementation module per platform (desktop-app.md 3a).
include(":platform:api")
include(":platform:android")
include(":platform:desktop")

// Native (Rust) pieces, each behind an api module (desktop-app.md 3a, 4a)
include(":native:probe-api")
include(":native:probe-rust")
include(":native:probe-kotlin")
include(":native:search-api")
include(":native:search-rust")
include(":native:search-kotlin")
include(":native:hotkey-rust")

include(":desktop:strings")
include(":desktop:ink-capture")
include(":desktop:screens-notes")
include(":desktop:screens-settings")
include(":desktop:screens-files")
include(":desktop:editor-api")
include(":desktop:screens-editor")
// D4 text input: seams in text-input-api, the editor in text-input (desktop-app.md 3a).
include(":desktop:text-input-api")
include(":desktop:text-input")
include(":desktop:gallery")
include(":desktop:app")

// The web app: Compose Multiplatform on wasmJs (cloud-and-web.md 6).
include(":web:storage-api")
include(":web:storage-opfs")
include(":web:library")
// Unlocks password-protected PDFs at import (pure Kotlin, no password kept), wired in web:app.
include(":web:pdf-unlock")
include(":web:viewer")
include(":web:app")

// CLI tools for multi-writer sync testing (C7J).
include(":tools:sync-cli")
