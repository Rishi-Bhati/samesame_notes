plugins {
    alias(libs.plugins.samesame.jvm.library)
}

// Command palette logic (desktop-ux.md 4.2): fuzzy matcher, query prefixes, sections, ranking by match then recency,
// keyboard selection. Pure Kotlin with no UI toolkit, so any screen (desktop now, an Android tablet later) can draw
// it. Items come from the caller (notes, folders, tags, settings rows) and from the core:commands registry.
dependencies {
    api(projects.core.commands)
}
