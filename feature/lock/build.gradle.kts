plugins {
    alias(libs.plugins.samesame.kmp.feature)
}

// Shared half of the note-lock feature: LockStateHolder (password / biometric state over LockRepository), lockout
// countdown maths, the page transition. The Hilt ViewModel, biometric prompt and the Android pages are in
// feature:lock-android.
kotlin {
    sourceSets {
        getByName("jvmSharedMain").dependencies {
            api(projects.core.security)
        }
    }
}
