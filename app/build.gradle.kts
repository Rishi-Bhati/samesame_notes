plugins {
    alias(libs.plugins.samesame.android.application)
    alias(libs.plugins.samesame.android.compose)
    alias(libs.plugins.samesame.hilt)
    alias(libs.plugins.kotlin.serialization)
}

// Build flag for store builds: `-Psamesame.updateChecks=false` turns the whole in-app updater off.
val updateChecksEnabled = (providers.gradleProperty("samesame.updateChecks").orNull ?: "true").toBoolean()

android {
    namespace = "org.samesame.notes"

    buildFeatures {
        buildConfig = true
    }

    // Release signing is supplied by CI (release.yml) or a local build, never committed: point SAMESAME_KEYSTORE_PATH
    // at the alpha keystore and pass its passwords. Without them the release APK stays unsigned, as before.
    val releaseKeystorePath = providers.environmentVariable("SAMESAME_KEYSTORE_PATH").orNull
    if (releaseKeystorePath != null) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = providers.environmentVariable("SAMESAME_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("SAMESAME_KEY_ALIAS").orNull ?: "samesame"
                keyPassword = providers.environmentVariable("SAMESAME_KEY_PASSWORD").orNull
                    ?: providers.environmentVariable("SAMESAME_KEYSTORE_PASSWORD").orNull
            }
        }
    }

    defaultConfig {
        applicationId = "org.samesame.notes"
        versionCode = 10
        versionName = "0.4.1-alpha"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "UPDATE_CHECKS_ENABLED", updateChecksEnabled.toString())
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // CI signs debug too when the keystore is present, so consecutive CI debug APKs keep the same signature and
            // the updater's certificate check accepts them. A local build without the keystore keeps the default key.
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        create("benchmark") {
            // Compare optimized code against debug using the same dummy notes and signing key.
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(projects.core.designsystem)
    implementation(projects.core.data)
    // Hilt bindings of the data layer (core:data is KMP; its Android composition root lives there).
    implementation(projects.core.dataAndroid)
    implementation(projects.feature.notesAndroid)
    implementation(projects.feature.composerAndroid)
    implementation(projects.feature.settingsAndroid)
    implementation(projects.feature.filesAndroid)
    implementation(projects.feature.shareAndroid)
    implementation(projects.feature.textdocAndroid)
    implementation(projects.feature.widgets)
    implementation(projects.feature.update)
    // In-app updater composition root: GitHub Releases source + PackageInstaller backend.
    implementation(projects.core.updateApi)
    implementation(projects.core.updateGithub)
    implementation(projects.core.updateAndroid)
    // Save sync: binds the sync:api interfaces (composition root, see sync/android).
    implementation(projects.sync.android)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
