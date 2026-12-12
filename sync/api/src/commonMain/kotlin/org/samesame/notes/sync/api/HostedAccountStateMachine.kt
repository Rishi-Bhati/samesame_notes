package org.samesame.notes.sync.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI-neutral state machine for hosted SameSame Cloud account sign-in, waitlist, vault key unlock,
 * and account management (used on both Android and Web).
 */
sealed interface HostedAccountState {
    data object SignedOut : HostedAccountState
    data object SigningIn : HostedAccountState
    data class NeedsVaultKey(
        val session: AuthSession,
        val email: String,
        val displayName: String?,
    ) : HostedAccountState

    data class SignedIn(
        val accountId: String,
        val serverUrl: String,
        val email: String?,
        val displayName: String?,
        val usage: HostedAccountUsage?,
        val isNewAccount: Boolean = false,
    ) : HostedAccountState

    data class Waitlisted(
        val position: Int,
        val activeAccounts: Int,
        val maxAccounts: Int,
        val message: String,
    ) : HostedAccountState

    /** Signed in with Google, but the cloud's owner must approve [email] before it can sync. Local use continues. */
    data class PendingApproval(val email: String) : HostedAccountState

    /** The owner blocked this account (or it isn't on the cloud's list); [message] comes from the server. */
    data class AccessRefused(val email: String?, val message: String) : HostedAccountState

    data class Error(val message: String) : HostedAccountState
}

class HostedAccountStateMachine(initial: HostedAccountState = HostedAccountState.SignedOut) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<HostedAccountState> = _state.asStateFlow()

    fun beginSignIn() {
        _state.value = HostedAccountState.SigningIn
    }

    fun onSignInResult(result: HostedSignInResult, vaultReady: Boolean) {
        _state.value = when (result) {
            is HostedSignInResult.Waitlisted -> HostedAccountState.Waitlisted(
                position = result.position,
                activeAccounts = result.activeAccounts,
                maxAccounts = result.maxAccounts,
                message = result.message,
            )

            is HostedSignInResult.PendingApproval -> HostedAccountState.PendingApproval(result.email)

            is HostedSignInResult.AccessRefused -> HostedAccountState.AccessRefused(result.email, result.message)

            is HostedSignInResult.Success -> {
                if (vaultReady) {
                    HostedAccountState.SignedIn(
                        accountId = result.session.accountId,
                        serverUrl = result.session.serverUrl,
                        email = result.email,
                        displayName = result.displayName,
                        usage = null,
                        isNewAccount = result.isNewAccount,
                    )
                } else {
                    HostedAccountState.NeedsVaultKey(
                        session = result.session,
                        email = result.email,
                        displayName = result.displayName,
                    )
                }
            }
        }
    }

    fun onVaultUnlocked(
        accountId: String,
        serverUrl: String,
        email: String?,
        displayName: String?,
        usage: HostedAccountUsage? = null,
        isNewAccount: Boolean = false,
    ) {
        _state.value = HostedAccountState.SignedIn(
            accountId = accountId,
            serverUrl = serverUrl,
            email = email,
            displayName = displayName,
            usage = usage,
            isNewAccount = isNewAccount,
        )
    }

    fun onAccountInfoLoaded(info: HostedAccountInfo, serverUrl: String) {
        val prev = _state.value as? HostedAccountState.SignedIn
        _state.value = HostedAccountState.SignedIn(
            accountId = info.accountId,
            serverUrl = serverUrl,
            email = info.email ?: prev?.email,
            displayName = info.displayName ?: prev?.displayName,
            usage = info.usage,
            isNewAccount = prev?.isNewAccount ?: false,
        )
    }

    fun onWaitlisted(position: Int, activeAccounts: Int = 0, maxAccounts: Int = 0, message: String) {
        _state.value = HostedAccountState.Waitlisted(
            position = position,
            activeAccounts = activeAccounts,
            maxAccounts = maxAccounts,
            message = message,
        )
    }

    fun onPendingApproval(email: String) {
        _state.value = HostedAccountState.PendingApproval(email)
    }

    fun onAccessRefused(email: String?, message: String) {
        _state.value = HostedAccountState.AccessRefused(email, message)
    }

    fun onSignedOut() {
        _state.value = HostedAccountState.SignedOut
    }

    fun onError(message: String) {
        _state.value = HostedAccountState.Error(message)
    }

    fun clearError() {
        val current = _state.value
        if (current is HostedAccountState.Error || current is HostedAccountState.AccessRefused) {
            _state.value = HostedAccountState.SignedOut
        }
    }
}
