plugins {
    alias(libs.plugins.samesame.jvm.library)
    alias(libs.plugins.kotlin.serialization)
}

// Backup encryption (cloud-and-web.md section 9a), pure JVM so folder backup and the later Drive backup (B2) share it:
// the backup key and its key.json (wrapped by a password-derived key), the 24-word recovery code, the password rule and
// the chunked AES-256-GCM file format. The password hash (Argon2id) is behind PasswordKdf; the implementation is in
// :core:backup-crypto-bc, chosen in the composition root.
dependencies {
    api(projects.core.security)
    implementation(libs.kotlinx.serialization.json)
}
