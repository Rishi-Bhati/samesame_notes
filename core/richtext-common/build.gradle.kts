plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.compose)
}

// The platform-neutral half of the rich text engine (desktop-app.md 3): page geometry and pagination, tap placement,
// link/date detection, search, typing rules, math, Markdown parsing/analysis and the Compose Markdown preview. The
// Android editor (Spannable/Canvas/InputConnection) stays in :core:richtext, which re-exports this module. Package
// names are unchanged, so callers did not move.
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.mp.foundation)
        }
        getByName("jvmSharedMain").dependencies {
            api(projects.core.model)
            implementation(projects.core.designsystem)
            // Markdown (CommonMark + GFM tables, strikethrough, autolinks, task lists). Heading anchors are not needed:
            // the preview never links to a heading id.
            api(libs.commonmark.core)
            implementation(libs.commonmark.ext.gfm.tables)
            implementation(libs.commonmark.ext.gfm.strikethrough)
            implementation(libs.commonmark.ext.autolink)
            implementation(libs.commonmark.ext.task.list.items)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
