plugins {
    alias(libs.plugins.samesame.jvm.library)
}

// Commands, contexts, key chords and the per-OS default keymap (desktop-ux.md section 4). Pure Kotlin, no UI
// toolkit: menus, the palette, tooltips and the Keyboard shortcuts page all read from here, so a shortcut is defined
// once. Compose key events are mapped to KeyStroke in core:designsystem (desktop source).
