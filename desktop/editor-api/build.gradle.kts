plugins {
    alias(libs.plugins.samesame.jvm.library)
}

// The desktop editor's seams for the jobs that plug into it (desktop-app.md 3a): wet ink capture (`InkCapture`, D3b)
// and body text input (`BodyTextBinder`, D4). Interfaces and their "not yet" defaults only; implementations live in their
// own modules and are picked in desktop:app's DesktopGraph. No Compose UI or Skia types here.
dependencies {
    api(projects.feature.composer)
}
