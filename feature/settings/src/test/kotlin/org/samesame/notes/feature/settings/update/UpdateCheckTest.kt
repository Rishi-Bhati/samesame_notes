package org.samesame.notes.feature.settings.update

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UpdateCheckTest {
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

    private val payload = """
        {"url":"https://api.github.com/x","html_url":"https://github.com/Rishi-Bhati/samesame_notes/releases/tag/v0.3.0-alpha",
         "tag_name":"v0.3.0-alpha","name":"0.3.0","draft":false,"prerelease":true,"assets":[{"name":"a.apk"}]}
    """.trimIndent()

    @Test fun parsesRealisticPayload() {
        val r = parseLatestRelease(payload)!!
        assertThat(r.displayVersion).isEqualTo("0.3.0-alpha")
        assertThat(r.version).isEqualTo(v("0.3.0-alpha"))
        assertThat(r.url).isEqualTo("https://github.com/Rishi-Bhati/samesame_notes/releases/tag/v0.3.0-alpha")
    }
    @Test fun missingTagIsNull() { assertThat(parseLatestRelease("""{"html_url":"https://github.com/Rishi-Bhati/samesame_notes/x"}""")).isNull() }
    @Test fun notJsonIsNull() { assertThat(parseLatestRelease("<html>")).isNull() }
    @Test fun foreignUrlFallsBack() {
        val r = parseLatestRelease("""{"tag_name":"v1.0.0","html_url":"https://evil.example/x"}""")!!
        assertThat(r.url).isEqualTo(RELEASES_PAGE)
    }

    @Test fun dottedAndDashedPreReleaseNumbers() {
        assertThat(v("0.5.0-beta.1")).isEqualTo(v("0.5.0-beta1"))
        assertThat(v("0.5.0-rc.2")).isGreaterThan(v("0.5.0-rc.1"))
        assertThat(v("0.5.0-alpha-2")).isEqualTo(v("0.5.0-alpha2"))
        assertThat(v("0.5.0")).isGreaterThan(v("0.5.0-rc.2"))
        assertThat(ReleaseVersion.parse("0.5.0-beta.")).isNotNull()
        assertThat(ReleaseVersion.parse("0.5.0-beta.x")).isNull()
    }

    private fun urlFor(html: String) =
        parseLatestRelease("""{"tag_name":"v1.0.0","html_url":"$html"}""")!!.url

    @Test fun onlyRepositoryReleaseLinksAreKept() {
        val ok = "https://github.com/Rishi-Bhati/samesame_notes/releases/tag/v1.0.0"
        assertThat(urlFor(ok)).isEqualTo(ok)
        listOf(
            "http://github.com/Rishi-Bhati/samesame_notes/releases",
            "https://github.com.evil.example/Rishi-Bhati/samesame_notes/releases",
            "https://github.com@evil.example/Rishi-Bhati/samesame_notes/releases",
            "https://user:pw@github.com/Rishi-Bhati/samesame_notes/releases",
            "https://github.com:444/Rishi-Bhati/samesame_notes/releases",
            "https://github.com/Rishi-Bhati/samesame_notes/../../evil/x",
            "https://github.com/Rishi-Bhati/samesame_notes/%2e%2e/evil",
            "https://github.com/Rishi-Bhati/samesame_notes_evil/releases",
            "https://github.com/Rishi-Bhati/other/releases",
            "https://github.com/Rishi-Bhati/samesame_notes/rel eases",
        ).forEach { assertThat(urlFor(it)).isEqualTo(RELEASES_PAGE) }
    }

    @Test fun displayVersionIsCapped() {
        val r = parseLatestRelease("""{"tag_name":"v1.0.0+${"x".repeat(500)}","html_url":"https://github.com/Rishi-Bhati/samesame_notes/x"}""")!!
        assertThat(r.displayVersion.length).isAtMost(40)
    }
}
