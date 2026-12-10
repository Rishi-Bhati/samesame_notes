# Project-specific R8 rules. Library rules (Compose, Room, Hilt, ink) ship with the libraries.

# PdfBox-Android: JPEG 2000 (JPX) support is an optional dependency we don't ship. Its filter references the
# decoder/encoder classes; without them JPX images are skipped, which is PdfBox's documented behaviour.
-dontwarn com.gemalto.jp2.**

# Ktor + kotlinx.serialization (sync:cloud / sync:core / sync:records)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class org.samesame.notes.sync.**$$serializer { *; }
-keepclassmembers class org.samesame.notes.sync.** { *** Companion; }
-keepclasseswithmembers class org.samesame.notes.sync.** { kotlinx.serialization.KSerializer serializer(...); }
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
