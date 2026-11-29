plugins {
    alias(libs.plugins.samesame.jvm.library)
}

// First-run onboarding state machine (desktop-ux.md 5.10): welcome, bring your notes (file/folder import or start
// fresh), desktop extras (quick-note hotkey, reopen notes, file associations), skip from any step, one-time Ctrl+K tip.
dependencies {
    api(projects.core.model)
    api(projects.platform.api)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
