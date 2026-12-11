plugins {
    alias(libs.plugins.samesame.kmp.library)
    alias(libs.plugins.samesame.kmp.web)
}

// Removes the password from a protected PDF the way the Android importer does with PdfBox (PdfPasswordManager):
// the note keeps an unlocked copy, never the password. Pure Kotlin (MD5, SHA-2, RC4, AES, PDF object rewriter) so
// it runs in the browser and is tested on the JVM and in Node.js. Wired only in web:app's composition root.
kotlin {
    sourceSets {
        commonMain.dependencies {
            // FlateDecode for object streams (KotlinInflater).
            implementation(projects.core.ink)
        }
    }
}
