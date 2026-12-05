@file:OptIn(InkInternalOnlyApi::class)

package androidx.ink.nativeloader

import androidx.ink.strokes.MutableStrokeInputBatch
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream

class NativeLoaderTest {
    @Test
    fun resolvesAllSixDesktopPlatforms() {
        val linuxX64 = NativeLoader.resolvePlatformLib(osName = "Linux", osArch = "amd64")
        assertThat(linuxX64.resourcePath).isEqualTo("linux-x86_64/libink.so")
        assertThat(linuxX64.tempSuffix).isEqualTo(".so")

        val linuxArm64 = NativeLoader.resolvePlatformLib(osName = "Linux", osArch = "aarch64")
        assertThat(linuxArm64.resourcePath).isEqualTo("linux-aarch64/libink.so")
        assertThat(linuxArm64.tempSuffix).isEqualTo(".so")

        val macArm64 = NativeLoader.resolvePlatformLib(osName = "Mac OS X", osArch = "aarch64")
        assertThat(macArm64.resourcePath).isEqualTo("macos-arm64/libink.dylib")
        assertThat(macArm64.fallbackResourcePath).isEqualTo("macos-arm64/libink.so")
        assertThat(macArm64.tempSuffix).isEqualTo(".dylib")

        val macX64 = NativeLoader.resolvePlatformLib(osName = "Mac OS X", osArch = "x86_64")
        assertThat(macX64.resourcePath).isEqualTo("macos-x86_64/libink.dylib")
        assertThat(macX64.fallbackResourcePath).isEqualTo("macos-x86_64/libink.so")
        assertThat(macX64.tempSuffix).isEqualTo(".dylib")

        val winX64 = NativeLoader.resolvePlatformLib(osName = "Windows 11", osArch = "amd64")
        assertThat(winX64.resourcePath).isEqualTo("windows-x86_64/libink.dll")
        assertThat(winX64.tempSuffix).isEqualTo(".dll")

        val winArm64 = NativeLoader.resolvePlatformLib(osName = "Windows 11", osArch = "aarch64")
        assertThat(winArm64.resourcePath).isEqualTo("windows-arm64/libink.dll")
        assertThat(winArm64.tempSuffix).isEqualTo(".dll")
    }

    @Test
    fun throwsIllegalStateExceptionOnUnsupportedPlatform() {
        val err = assertThrows(IllegalStateException::class.java) {
            NativeLoader.resolvePlatformLib(osName = "FreeBSD", osArch = "riscv64")
        }
        assertThat(err).hasMessageThat().contains("Unsupported platform")
    }

    @Test
    fun throwsIllegalStateExceptionWhenResourceIsMissing() {
        val winX64 = NativeLoader.resolvePlatformLib(osName = "Windows 11", osArch = "amd64")
        val err = assertThrows(IllegalStateException::class.java) {
            NativeLoader.openResource(winX64) { null }
        }
        assertThat(err).hasMessageThat().contains("Could not find resource windows-x86_64/libink.dll")
    }

    @Test
    fun macOsFallsBackToStockLibinkSoNameWhenDylibIsAbsent() {
        val macArm64 = NativeLoader.resolvePlatformLib(osName = "Mac OS X", osArch = "aarch64")
        val opened = NativeLoader.openResource(macArm64) { path ->
            if (path == "macos-arm64/libink.so") ByteArrayInputStream(byteArrayOf(1, 2, 3)) else null
        }
        assertThat(opened.readBytes()).isEqualTo(byteArrayOf(1, 2, 3))
    }

    /**
     * The guard every desktop CI job runs: libink must load on this host. A platform without its libink fails here,
     * loudly, instead of the ink tests elsewhere skipping themselves.
     */
    @Test
    fun loadsLibinkForThisHostAndInitializesInk() {
        val lib = NativeLoader.resolvePlatformLib()
        val present = NativeLoader::class.java.classLoader.getResource(lib.resourcePath) != null ||
            lib.fallbackResourcePath?.let { NativeLoader::class.java.classLoader.getResource(it) } != null
        assertWithMessage("libink missing from the classpath for this host (${lib.resourcePath})").that(present).isTrue()

        NativeLoader.load()
        assertThat(StatusNative.statusCodeOk()).isEqualTo(0)

        val batch = MutableStrokeInputBatch()
        assertThat(batch.size).isEqualTo(0)
    }
}
