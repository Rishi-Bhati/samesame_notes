package org.samesame.notes.sync.core

import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.core.hosted.GoogleAuthCallbackResult
import org.samesame.notes.sync.core.hosted.WebPkceHelpers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WebPkceHelpersTest {

    @Test
    fun verifierAndStateAreUrlSafeBase64AndRandom() {
        val v1 = WebPkceHelpers.generateCodeVerifier()
        val v2 = WebPkceHelpers.generateCodeVerifier()
        val s1 = WebPkceHelpers.generateState()
        val s2 = WebPkceHelpers.generateState()

        assertEquals(43, v1.length)
        assertEquals(43, s1.length)
        assertNotEquals(v1, v2)
        assertNotEquals(s1, s2)
        val allowed = Regex("^[A-Za-z0-9_-]+$")
        assertTrue(allowed.matches(v1))
        assertTrue(allowed.matches(s1))
    }

    @Test
    fun codeChallengeMatchesRfc7636Vector() = runTest {
        // RFC 7636 Appendix B test vector
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expectedChallenge, WebPkceHelpers.computeCodeChallenge(verifier))
    }

    @Test
    fun buildGoogleAuthStartUrlEncodesParams() {
        val url = WebPkceHelpers.buildGoogleAuthStartUrl(
            serverUrl = "https://notes.rishibhati.in/",
            redirectUri = "https://notes.rishibhati.in/auth/google/callback",
            deviceName = "My Browser",
            platform = "web",
        )
        assertTrue(url.startsWith("https://notes.rishibhati.in/api/auth/google/start?"))
        assertTrue(url.contains("redirect_uri=https%3A%2F%2Fnotes.rishibhati.in%2Fauth%2Fgoogle%2Fcallback"))
        assertTrue(url.contains("device_name=My%20Browser"))
        assertTrue(url.contains("platform=web"))
    }

    @Test
    fun parseCallbackFragmentHandlesCodeWaitlistErrorAndEmpty() {
        assertIs<GoogleAuthCallbackResult.None>(WebPkceHelpers.parseGoogleAuthCallbackFragment(null))
        assertIs<GoogleAuthCallbackResult.None>(WebPkceHelpers.parseGoogleAuthCallbackFragment(""))

        val code = assertIs<GoogleAuthCallbackResult.Code>(
            WebPkceHelpers.parseGoogleAuthCallbackFragment("#code=exch_1234567890abcdef"),
        )
        assertEquals("exch_1234567890abcdef", code.code)

        val waitlist = assertIs<GoogleAuthCallbackResult.Waitlisted>(
            WebPkceHelpers.parseGoogleAuthCallbackFragment("#error=signup_cap_reached&waitlisted=true&position=5"),
        )
        assertEquals(5, waitlist.position)

        val err = assertIs<GoogleAuthCallbackResult.Error>(
            WebPkceHelpers.parseGoogleAuthCallbackFragment("#error=access_denied&error_description=User+cancelled"),
        )
        assertEquals("access_denied", err.error)
        assertEquals("User cancelled", err.description)
    }

    @Test
    fun parseCallbackFragmentHandlesAccessGateOutcomes() {
        val pending = assertIs<GoogleAuthCallbackResult.PendingApproval>(
            WebPkceHelpers.parseGoogleAuthCallbackFragment(
                "#error=account_pending&email=friend%40example.com&error_description=Waiting",
            ),
        )
        assertEquals("friend@example.com", pending.email)

        val blocked = assertIs<GoogleAuthCallbackResult.AccessRefused>(
            WebPkceHelpers.parseGoogleAuthCallbackFragment(
                "#error=account_blocked&email=x%40example.com&error_description=Blocked+by+owner",
            ),
        )
        assertEquals("x@example.com", blocked.email)
        assertEquals("Blocked by owner", blocked.message)

        val notAllowed = assertIs<GoogleAuthCallbackResult.AccessRefused>(
            WebPkceHelpers.parseGoogleAuthCallbackFragment("#error=account_not_allowed"),
        )
        assertEquals(null, notAllowed.email)
        assertEquals(true, notAllowed.message.isNotBlank())
    }
}
