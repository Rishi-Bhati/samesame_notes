package org.samesame.notes.core.update

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReleaseVersionTest {
    private fun v(s: String) = ReleaseVersion.parse(s)!!

    @Test fun leadingVIsIgnored() { assertThat(v("v0.3.0-alpha")).isEqualTo(v("0.3.0-alpha")) }
    @Test fun patchIsNewer() { assertThat(v("0.3.1-alpha")).isGreaterThan(v("0.3.0-alpha")) }
    @Test fun numericNotLexical() { assertThat(v("0.10.0")).isGreaterThan(v("0.9.9")) }
    @Test fun labelOrder() {
        assertThat(v("1.0.0")).isGreaterThan(v("1.0.0-rc1"))
        assertThat(v("1.0.0-rc1")).isGreaterThan(v("1.0.0-beta2"))
        assertThat(v("1.0.0-beta2")).isGreaterThan(v("1.0.0-alpha"))
    }
    @Test fun labelNumbers() {
        assertThat(v("1.0.0-rc2")).isGreaterThan(v("1.0.0-rc1"))
        assertThat(v("1.0.0-alpha")).isEqualTo(v("1.0.0-alpha0"))
    }
    @Test fun buildMetadataIgnored() { assertThat(v("1.0.0+5")).isEqualTo(v("1.0.0")) }
    @Test fun garbageIsNull() {
        assertThat(ReleaseVersion.parse("garbage")).isNull()
        assertThat(ReleaseVersion.parse("1.0")).isNull()
        assertThat(ReleaseVersion.parse("")).isNull()
    }

    @Test fun dottedAndDashedPreReleaseNumbers() {
        assertThat(v("0.5.0-beta.1")).isEqualTo(v("0.5.0-beta1"))
        assertThat(v("0.5.0-rc.2")).isGreaterThan(v("0.5.0-rc.1"))
        assertThat(v("0.5.0-alpha-2")).isEqualTo(v("0.5.0-alpha2"))
        assertThat(v("0.5.0")).isGreaterThan(v("0.5.0-rc.2"))
        assertThat(ReleaseVersion.parse("0.5.0-beta.")).isNotNull()
        assertThat(ReleaseVersion.parse("0.5.0-beta.x")).isNull()
    }

    @Test fun prereleaseFlag() {
        assertThat(v("0.5.0-alpha").isPrerelease).isTrue()
        assertThat(v("0.5.0-beta").isPrerelease).isTrue()
        assertThat(v("0.5.0-rc1").isPrerelease).isTrue()
        assertThat(v("0.5.0").isPrerelease).isFalse()
    }

    @Test fun alphaSuffixOrderMatchesAndroidUpgradeOrder() {
        // 0.5.0-alpha < 0.5.0-alpha2 < 0.5.0-beta < 0.5.0-rc < 0.5.0
        val ordered = listOf("0.4.2-alpha", "0.5.0-alpha", "0.5.0-alpha2", "0.5.0-beta", "0.5.0-rc1", "0.5.0")
        ordered.zipWithNext().forEach { (a, b) -> assertThat(v(a)).isLessThan(v(b)) }
    }
}
