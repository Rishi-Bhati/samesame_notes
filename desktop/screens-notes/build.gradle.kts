plugins {
    alias(libs.plugins.samesame.desktop.library)
}

// Desktop screens of the notes list (desktop-ux.md 2.1-2.3, 2.7): list pane, sidebar + folder tree + rail, the
// Narrow single pane, inline search, Recycle bin, folders in pane, selection/keyboard/type-ahead, context menus,
// drag and drop and the list commands. Built on the shared state holders of feature:notes; never on feature:*-android.
// Ports (note opening, imports, exports, lock, files) are interfaces here; desktop:app's DesktopGraph binds them.
dependencies {
    api(projects.feature.notes)
    implementation(projects.feature.lock)
    api(projects.core.commands)
    api(projects.platform.api)
    api(projects.desktop.strings)
    implementation(projects.core.exportApi)
    implementation(libs.compose.mp.material3)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.swing)
    testImplementation(libs.kotlinx.coroutines.test)
}
