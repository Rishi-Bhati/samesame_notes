package org.samesame.notes.feature.composer.menus

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class ObjectFileActionsTest {
    @Test fun everyStoredPictureTypeHasAnImageMimeType() {
        for (ext in listOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "bmp", "HEIC")) {
            assertWithMessage(ext).that(ObjectFileActions.mimeFor(ext)).startsWith("image/")
        }
    }

    @Test fun decodedTypesKeepTheirExtension() {
        assertThat(ObjectFileActions.extensionFor("image/heic")).isEqualTo("heic")
        assertThat(ObjectFileActions.extensionFor("image/heif")).isEqualTo("heif")
        assertThat(ObjectFileActions.extensionFor("image/avif")).isEqualTo("avif")
        assertThat(ObjectFileActions.extensionFor("image/bmp")).isEqualTo("bmp")
        assertThat(ObjectFileActions.extensionFor(null)).isEqualTo("jpg")
    }

    @Test fun mimeTypeRoundTripsThroughTheExtension() {
        for (mime in listOf("image/png", "image/webp", "image/gif", "image/heic", "image/heif", "image/avif", "image/bmp")) {
            assertWithMessage(mime).that(ObjectFileActions.mimeFor(ObjectFileActions.extensionFor(mime))).isEqualTo(mime)
        }
    }
}
