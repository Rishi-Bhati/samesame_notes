package org.samesame.notes.sync.core

import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.api.HostedAccountInfo
import org.samesame.notes.sync.api.HostedAccountState
import org.samesame.notes.sync.api.HostedAccountStateMachine
import org.samesame.notes.sync.api.HostedAccountUsage
import org.samesame.notes.sync.api.HostedSignInResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HostedAccountStateMachineTest {

    private fun sampleSession(accountId: String = "acc_123") = AuthSession(
        serverUrl = "https://notes.rishibhati.in",
        accountId = accountId,
        deviceId = "dev_1",
        deviceToken = "tok_1",
        refreshToken = "ref_1",
        expiresAtMs = 9_999_999_999L,
        vaultEpoch = 1L,
    )

    @Test
    fun initialStateIsSignedOut() {
        val sm = HostedAccountStateMachine()
        assertIs<HostedAccountState.SignedOut>(sm.state.value)
    }

    @Test
    fun newAccountTransitionsToSignedInWhenVaultReady() {
        val sm = HostedAccountStateMachine()
        sm.beginSignIn()
        assertIs<HostedAccountState.SigningIn>(sm.state.value)

        sm.onSignInResult(
            HostedSignInResult.Success(
                session = sampleSession(),
                email = "user@example.com",
                displayName = "Test User",
                isNewAccount = true,
            ),
            vaultReady = true,
        )
        val signedIn = assertIs<HostedAccountState.SignedIn>(sm.state.value)
        assertEquals("acc_123", signedIn.accountId)
        assertEquals("user@example.com", signedIn.email)
        assertEquals(true, signedIn.isNewAccount)
    }

    @Test
    fun existingAccountOnNewDeviceTransitionsToNeedsVaultKeyThenSignedIn() {
        val sm = HostedAccountStateMachine()
        sm.beginSignIn()
        val session = sampleSession()
        sm.onSignInResult(
            HostedSignInResult.Success(
                session = session,
                email = "user@example.com",
                displayName = null,
                isNewAccount = false,
            ),
            vaultReady = false,
        )
        val needsKey = assertIs<HostedAccountState.NeedsVaultKey>(sm.state.value)
        assertEquals("user@example.com", needsKey.email)

        sm.onVaultUnlocked(
            accountId = session.accountId,
            serverUrl = session.serverUrl,
            email = "user@example.com",
            displayName = null,
        )
        val signedIn = assertIs<HostedAccountState.SignedIn>(sm.state.value)
        assertEquals("acc_123", signedIn.accountId)

        sm.onAccountInfoLoaded(
            HostedAccountInfo(
                accountId = "acc_123",
                mode = "hosted",
                email = "user@example.com",
                displayName = "Test User",
                createdAtMs = 1000L,
                vaultEpoch = 1L,
                deviceCount = 2,
                usage = HostedAccountUsage(
                    usedBytes = 4096L,
                    maxAccountBytes = 1073741824L,
                    maxBlobBytes = 104857600L,
                    blobBytes = 2048L,
                    catalogBytes = 1024L,
                    noteBytes = 1024L,
                    blobStore = "r2",
                ),
            ),
            serverUrl = "https://notes.rishibhati.in",
        )
        val updated = assertIs<HostedAccountState.SignedIn>(sm.state.value)
        assertEquals(4096L, updated.usage?.usedBytes)
        assertEquals("Test User", updated.displayName)
    }

    @Test
    fun waitlistTransitionPreservesPositionAndMessage() {
        val sm = HostedAccountStateMachine()
        sm.beginSignIn()
        sm.onSignInResult(
            HostedSignInResult.Waitlisted(
                position = 12,
                activeAccounts = 100,
                maxAccounts = 100,
                message = "Cap reached",
            ),
            vaultReady = false,
        )
        val waitlisted = assertIs<HostedAccountState.Waitlisted>(sm.state.value)
        assertEquals(12, waitlisted.position)
        assertEquals(100, waitlisted.activeAccounts)
        assertEquals(100, waitlisted.maxAccounts)
        assertEquals("Cap reached", waitlisted.message)
    }

    @Test
    fun errorAndSignOutTransitionsReturnToSignedOut() = runTest {
        val sm = HostedAccountStateMachine()
        sm.beginSignIn()
        sm.onError("Network timeout")
        val err = assertIs<HostedAccountState.Error>(sm.state.value)
        assertEquals("Network timeout", err.message)

        sm.clearError()
        assertIs<HostedAccountState.SignedOut>(sm.state.value)

        sm.onVaultUnlocked("acc_123", "https://notes.rishibhati.in", "a@b.com", null)
        assertIs<HostedAccountState.SignedIn>(sm.state.value)
        sm.onSignedOut()
        assertIs<HostedAccountState.SignedOut>(sm.state.value)
    }

    @Test
    fun pendingApprovalAndRefusalAreTheirOwnStates() {
        val sm = HostedAccountStateMachine()
        sm.beginSignIn()
        sm.onSignInResult(HostedSignInResult.PendingApproval(email = "friend@example.com"), vaultReady = false)
        assertEquals("friend@example.com", assertIs<HostedAccountState.PendingApproval>(sm.state.value).email)

        // Retrying while still pending stays pending; once approved the next sign-in succeeds normally.
        sm.beginSignIn()
        sm.onSignInResult(HostedSignInResult.PendingApproval(email = "friend@example.com"), vaultReady = false)
        assertIs<HostedAccountState.PendingApproval>(sm.state.value)

        sm.onSignInResult(HostedSignInResult.AccessRefused(email = "x@example.com", message = "Blocked"), vaultReady = false)
        val refused = assertIs<HostedAccountState.AccessRefused>(sm.state.value)
        assertEquals("Blocked", refused.message)
        sm.clearError()
        assertIs<HostedAccountState.SignedOut>(sm.state.value)

        sm.onPendingApproval("web@example.com")
        assertEquals("web@example.com", assertIs<HostedAccountState.PendingApproval>(sm.state.value).email)
        sm.onAccessRefused(null, "Private cloud")
        assertIs<HostedAccountState.AccessRefused>(sm.state.value)
    }
}
