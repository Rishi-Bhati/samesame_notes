package org.samesame.notes.feature.lock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay

/** Ceil seconds to display for a lockout of [remainingMs]; 0 when not locked. */
fun lockoutSeconds(remainingMs: Long): Int =
    if (remainingMs <= 0) 0 else (((remainingMs + 999) / 1000).toInt()).coerceAtLeast(1)

/** Ceil minutes to display for a lockout of [seconds]; used only when seconds >= 60. */
fun lockoutMinutes(seconds: Int): Int = if (seconds <= 0) 0 else (seconds + 59) / 60

/**
 * Delay until the displayed countdown next changes, aligned to the next whole second
 * (1..1000 ms); 0 when not locked.
 */
fun nextLockoutTickDelayMs(remainingMs: Long): Long =
    if (remainingMs <= 0) 0L else {
        val rest = remainingMs % 1000
        if (rest == 0L) 1000L else rest
    }

/**
 * While [active], re-read the lockout remaining time ([readRemainingMs] — the source of truth, so a restart still
 * counts down from the right number) about every second, aligned to the next whole second, reporting each fresh value
 * via [onTick] (the caller stores it so [lockoutMessage] ticks), and call [onExpired] once the lockout reaches 0.
 * Shared by the unlock and change-password flows.
 */
@Composable
fun LockoutCountdownEffect(
    active: Boolean,
    readRemainingMs: () -> Long,
    onTick: (Long) -> Unit,
    onExpired: () -> Unit,
) {
    val latestRead by rememberUpdatedState(readRemainingMs)
    val latestOnTick by rememberUpdatedState(onTick)
    val latestOnExpired by rememberUpdatedState(onExpired)
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var remaining = latestRead()
        if (remaining <= 0) {
            latestOnExpired()
            return@LaunchedEffect
        }
        latestOnTick(remaining)
        while (true) {
            delay(nextLockoutTickDelayMs(remaining))
            remaining = latestRead()
            if (remaining <= 0) {
                latestOnExpired()
                break
            }
            latestOnTick(remaining)
        }
    }
}
