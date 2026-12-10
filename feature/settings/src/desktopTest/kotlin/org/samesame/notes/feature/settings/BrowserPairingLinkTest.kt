package org.samesame.notes.feature.settings

import org.samesame.notes.sync.api.SyncSetup
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BrowserPairingLinkTest {

    private val validPubKey: String = run {
        val bytes = ByteArray(65) { i -> if (i == 0) 0x04 else (i and 0xFF).toByte() }
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private val setup = SyncSetup(
        enabled = true,
        serverUrl = "https://samesame-dev.rishibhati.in",
        accountId = "v0123456789abcdef",
        deviceId = "dev-phone-1",
    )

    private fun validUri(
        server: String = "https%3A%2F%2Fsamesame-dev.rishibhati.in",
        account: String = "v0123456789abcdef",
        sessionId: String = "ps_abc123",
        pk: String = validPubKey,
        version: String = "1",
    ): String = "samesame://pair?v=$version&s=$server&a=$account&id=$sessionId&pk=$pk"

    @Test
    fun acceptsValidPairingLinkAndTrimsWhitespaceAndTrailingSlash() {
        val uri = "  ${validUri(server = "https%3A%2F%2Fsamesame-dev.rishibhati.in%2F")}  "
        val result = validateBrowserPairingLink(uri, setup)
        val valid = assertIs<PairingLinkValidation.Valid>(result)
        assertEquals("https://samesame-dev.rishibhati.in", valid.link.serverUrl)
        assertEquals("v0123456789abcdef", valid.link.accountId)
        assertEquals("ps_abc123", valid.link.sessionId)
        assertEquals(validPubKey, valid.link.browserPublicKey)
    }

    @Test
    fun acceptsAccountlessPairingLink() {
        val uri = "samesame://pair?v=1&s=https%3A%2F%2Fsamesame-dev.rishibhati.in&id=ps_relay_1&pk=$validPubKey"
        val result = validateBrowserPairingLink(uri, setup)
        val valid = assertIs<PairingLinkValidation.Valid>(result)
        assertEquals("https://samesame-dev.rishibhati.in", valid.link.serverUrl)
        assertEquals(null, valid.link.accountId)
        assertEquals("ps_relay_1", valid.link.sessionId)
    }

    @Test
    fun rejectsBadLinks() {
        assertIs<PairingLinkValidation.InvalidLink>(validateBrowserPairingLink("", setup))
        assertIs<PairingLinkValidation.InvalidLink>(validateBrowserPairingLink("https://example.com/pair", setup))
        assertIs<PairingLinkValidation.InvalidLink>(validateBrowserPairingLink(validUri(version = "2"), setup))
        assertIs<PairingLinkValidation.InvalidLink>(validateBrowserPairingLink(validUri(sessionId = ""), setup))
        assertIs<PairingLinkValidation.InvalidLink>(validateBrowserPairingLink(validUri(server = "ftp%3A%2F%2Fbad"), setup))
        assertIs<PairingLinkValidation.InvalidLink>(validateBrowserPairingLink(validUri(pk = "AAAA"), setup))
        assertIs<PairingLinkValidation.InvalidLink>(validateBrowserPairingLink(validUri(pk = "not*base64!"), setup))
        assertIs<PairingLinkValidation.InvalidLink>(
            validateBrowserPairingLink("samesame://pair?v=1&broken_param_without_eq", setup),
        )
    }

    @Test
    fun rejectsWrongServerOrWrongVault() {
        val wrongServer = validateBrowserPairingLink(
            validUri(server = "https%3A%2F%2Fother.example.com"),
            setup,
        )
        assertIs<PairingLinkValidation.WrongServerOrVault>(wrongServer)
        assertEquals("https://other.example.com", wrongServer.actualServerUrl)
        assertEquals("https://samesame-dev.rishibhati.in", wrongServer.expectedServerUrl)

        val wrongVault = validateBrowserPairingLink(
            validUri(account = "v-other-vault"),
            setup,
        )
        assertIs<PairingLinkValidation.WrongServerOrVault>(wrongVault)
        assertEquals("v-other-vault", wrongVault.actualAccountId)
    }

    @Test
    fun rejectsWhenSyncIsNotEnabled() {
        val disabled = SyncSetup(enabled = false)
        assertIs<PairingLinkValidation.SyncNotEnabled>(validateBrowserPairingLink(validUri(), disabled))
    }
}
