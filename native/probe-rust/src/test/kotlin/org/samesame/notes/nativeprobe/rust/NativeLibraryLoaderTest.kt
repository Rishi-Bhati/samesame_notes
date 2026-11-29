package org.samesame.notes.nativeprobe.rust

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class NativeLibraryLoaderTest {
    @Test
    fun resolvesLinuxX64Paths() {
        val spec = NativeLibraryLoader.resolveSpec("ss_probe", osName = "Linux", osArch = "amd64")
        assertThat(spec.platform).isEqualTo("linux-x86_64")
        assertThat(spec.fileName).isEqualTo("libss_probe.so")
        assertThat(spec.resourcePath).isEqualTo("/native/linux-x86_64/libss_probe.so")
        assertThat(spec.tempSuffix).isEqualTo(".so")
    }

    @Test
    fun resolvesWindowsX64Paths() {
        val spec = NativeLibraryLoader.resolveSpec("ss_probe", osName = "Windows 11", osArch = "amd64")
        assertThat(spec.platform).isEqualTo("windows-x86_64")
        assertThat(spec.fileName).isEqualTo("ss_probe.dll")
        assertThat(spec.resourcePath).isEqualTo("/native/windows-x86_64/ss_probe.dll")
        assertThat(spec.tempPrefix).isEqualTo("ss_probe")
        assertThat(spec.tempSuffix).isEqualTo(".dll")
    }

    @Test
    fun rejectsUnsupportedPlatforms() {
        assertThrows(UnsatisfiedLinkError::class.java) {
            NativeLibraryLoader.resolveSpec("ss_probe", osName = "Windows 11", osArch = "aarch64")
        }
    }
}
