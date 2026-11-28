# Project-specific R8 rules. Library rules (Compose, Room, Hilt, ink) ship with the libraries.

# PdfBox-Android: JPEG 2000 (JPX) support is an optional dependency we don't ship. Its filter references the
# decoder/encoder classes; without them JPX images are skipped, which is PdfBox's documented behaviour.
-dontwarn com.gemalto.jp2.**
