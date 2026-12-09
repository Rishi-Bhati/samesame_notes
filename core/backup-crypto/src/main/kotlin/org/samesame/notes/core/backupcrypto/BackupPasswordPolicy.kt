package org.samesame.notes.core.backupcrypto

import kotlin.math.ln

/** Result of checking a candidate backup password. */
enum class PasswordCheck { Ok, TooShort, TooWeak }

/**
 * The backup password rule (cloud-and-web.md 9a): a backup key file may sit in a cloud account, so anyone who gets in can
 * guess passwords offline. Needs at least [MIN_LENGTH] characters and a quick strength check: enough distinct
 * characters, not a common password (also with digits or symbols added), not a keyboard or alphabet run, and an
 * estimated strength of at least [MIN_BITS] bits. It is a floor, not a promise: Argon2id slows each guess, a long
 * random password is what makes guessing hopeless.
 */
object BackupPasswordPolicy {
    const val MIN_LENGTH = 10
    const val MIN_DISTINCT = 5
    const val MIN_BITS = 40.0

    private val common = setOf(
        "password", "passw0rd", "p@ssword", "qwerty", "qwertyuiop", "qwertyuio", "asdfghjkl", "zxcvbnm", "letmein",
        "welcome", "iloveyou", "admin", "administrator", "monkey", "dragon", "football", "baseball", "basketball",
        "superman", "batman", "trustno", "sunshine", "princess", "master", "shadow", "michael", "jennifer", "hello",
        "freedom", "whatever", "mustang", "starwars", "login", "secret", "abc", "samesame", "samesamenotes", "notes",
        "mynotes", "backup", "mybackup", "changeme", "default", "computer", "internet", "pokemon", "flower", "summer",
        "winter", "cricket", "india", "bollywood", "lockednotes", "lockpassword",
    )

    fun check(password: CharArray): PasswordCheck {
        if (password.size < MIN_LENGTH) return PasswordCheck.TooShort
        if (password.toSet().size < MIN_DISTINCT) return PasswordCheck.TooWeak
        if (isCommon(password)) return PasswordCheck.TooWeak
        if (isRun(password)) return PasswordCheck.TooWeak
        if (estimateBits(password) < MIN_BITS) return PasswordCheck.TooWeak
        return PasswordCheck.Ok
    }

    fun isAcceptable(password: CharArray): Boolean = check(password) == PasswordCheck.Ok

    /** A common password, alone or with up to four digits / symbols around it ("password1234", "!!qwerty"). */
    private fun isCommon(password: CharArray): Boolean {
        val lower = String(password).lowercase()
        val letters = lower.filter { it.isLetter() }
        if (lower in common || letters in common) return true
        val stripped = lower.trim { !it.isLetter() }
        if (stripped in common && lower.length - stripped.length <= 4) return true
        // A common word repeated ("passwordpassword").
        for (word in common) {
            if (word.length >= 4 && lower.length >= word.length && lower.length % word.length == 0 && word.repeat(lower.length / word.length) == lower) return true
        }
        return false
    }

    /** At least 80% of neighbouring characters one step apart ("abcdefghij", "1234567890", "9876543210"), or one character repeated. */
    private fun isRun(password: CharArray): Boolean {
        var steps = 0
        for (i in 1 until password.size) {
            val d = password[i].code - password[i - 1].code
            if (d == 1 || d == -1 || d == 0) steps++
        }
        return steps >= (password.size - 1) * 0.8
    }

    /** Pool size from the character classes used, times the length where repeated characters count half. */
    internal fun estimateBits(password: CharArray): Double {
        var pool = 0
        if (password.any { it in 'a'..'z' }) pool += 26
        if (password.any { it in 'A'..'Z' }) pool += 26
        if (password.any { it in '0'..'9' }) pool += 10
        if (password.any { !it.isLetterOrDigit() && it.code < 128 }) pool += 33
        if (password.any { it.code >= 128 }) pool += 64
        if (pool == 0) return 0.0
        val distinct = password.toSet().size
        val effective = distinct + (password.size - distinct) / 2.0
        return effective * ln(pool.toDouble()) / ln(2.0)
    }
}
