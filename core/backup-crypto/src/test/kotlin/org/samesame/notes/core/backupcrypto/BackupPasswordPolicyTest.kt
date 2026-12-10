package org.samesame.notes.core.backupcrypto

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BackupPasswordPolicyTest {
    private fun check(s: String) = BackupPasswordPolicy.check(s.toCharArray())

    @Test
    fun `short passwords are too short`() {
        assertThat(check("Abc123!x")).isEqualTo(PasswordCheck.TooShort)
        assertThat(check("123456789")).isEqualTo(PasswordCheck.TooShort)
    }

    @Test
    fun `common, repeated and run passwords are too weak`() {
        for (p in listOf("password1234", "1234567890", "qwertyuiop", "aaaaaaaaaaaa", "abcdefghijkl", "Password123!", "passwordpassword", "0987654321", "iloveyou2024", "samesame99")) {
            assertThat(check(p)).isEqualTo(PasswordCheck.TooWeak)
        }
    }

    @Test
    fun `reasonable passwords and passphrases pass`() {
        for (p in listOf("purple tractor jumps", "k7#Pq2mZ9x", "correctbatteryhorse", "Blue-Fox-Runs-42", "tr0ub4dor&3xyz")) {
            assertThat(check(p)).isEqualTo(PasswordCheck.Ok)
        }
    }
}
