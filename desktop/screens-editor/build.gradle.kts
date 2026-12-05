plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// Desktop U4a screens: Composer host built on feature:composer shared pieces, Skia ink rendering via
// core:render-skia, toolbars/panels/menus/dialogs, wheel/zoom/pan + InputRouter, find in note, and seams
// for D3b (wet ink capture), D4 (body text input/IME), pdf:api, and media/voice playback.
dependencies {
    api(projects.feature.composer)
    api(projects.desktop.editorApi)
    api(projects.core.data)
    api(projects.core.commands)
    api(projects.core.designsystem)
    api(projects.core.document)
    api(projects.core.ink)
    api(projects.core.model)
    api(projects.core.richtextCommon)
    api(projects.core.renderApi)
    api(projects.core.renderSkia)
    api(projects.core.security)
    api(projects.platform.api)
    api(projects.desktop.strings)
    api(projects.desktop.screensNotes)
    implementation(libs.compose.mp.material3)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.swing)
    testImplementation(libs.kotlinx.coroutines.test)
}
