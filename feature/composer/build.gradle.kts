plugins {
    alias(libs.plugins.samesame.kmp.feature)
}

// The platform-neutral half of the editor (desktop-app.md 3, D3): document/session state, pages, tools and pens,
// undo/redo, selection and lasso, zoom/pan (Viewport, DocumentLayout), the input routing model (InputRouter over
// neutral pointer frames), find in note, toolbar/panel models, autosave/close orchestration and the voice playback
// model. The Android screens, views, IME and services are in :feature:composer-android.
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.ink)
            api(projects.core.richtextCommon)
        }
    }
}
