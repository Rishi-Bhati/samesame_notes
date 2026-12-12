@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.web.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.samesame.notes.sync.api.AuthSession
import org.samesame.notes.sync.cloud.SameSameCloudTransport
import org.samesame.notes.sync.core.pairing.BrowserPairingClient
import org.samesame.notes.sync.core.pairing.BrowserPairingOutcome
import org.samesame.notes.sync.core.pairing.BrowserPasskeyPrfUnlock
import org.samesame.notes.sync.core.pairing.PendingBrowserPairing
import org.samesame.notes.sync.core.storage.BrowserIndexedDbKeyStore
import org.samesame.notes.web.library.ui.PairingServerDefault
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise

private fun browserOrigin(): String = js("(globalThis.location && /^https?:$/.test(globalThis.location.protocol)) ? globalThis.location.origin : ''")

/**
 * Quietly probes `<origin>/api/health` (3 s timeout) and returns the body, or '' when it fails or isn't JSON.
 * Uses the service worker probe path when active (turning non-200 into a synthetic 200 so static hosts don't log
 * a 404 console error), and otherwise only probes `/api/health` if the page response carries `X-Server-Version`.
 */
private fun jsFetchOwnHealth(path: String): Promise<JsAny?> = js(
    """(async () => {
      try {
        if (!globalThis.location || !/^https?:$/.test(globalThis.location.protocol)) return '';
        const ctl = typeof AbortController !== 'undefined' ? new AbortController() : null;
        const timer = ctl ? setTimeout(() => ctl.abort(), 3000) : null;
        const signal = ctl ? ctl.signal : undefined;
        const sw = typeof navigator !== 'undefined' ? navigator.serviceWorker : null;
        if (sw && !sw.controller && sw.getRegistration) {
          const reg = await Promise.race([
            sw.getRegistration(),
            new Promise(r => setTimeout(() => r(null), 150))
          ]);
          if (reg && (reg.installing || reg.waiting) && !sw.controller) {
            await new Promise(resolve => {
              const done = () => { sw.removeEventListener('controllerchange', done); resolve(); };
              sw.addEventListener('controllerchange', done);
              setTimeout(done, 400);
            });
          }
        }
        if (sw && sw.controller) {
          const res = await fetch(globalThis.location.origin + path, {
            cache: 'no-store',
            headers: { 'X-SameSame-Probe': '1' },
            signal
          });
          if (timer) clearTimeout(timer);
          if (!res.ok) return '';
          const type = res.headers.get('content-type') || '';
          return type.indexOf('json') >= 0 ? await res.text() : '';
        }
        const selfRes = await fetch(globalThis.location.href, { cache: 'no-store', signal });
        if (selfRes.headers && selfRes.headers.get('x-server-version')) {
          const res = await fetch(globalThis.location.origin + path, { cache: 'no-store', signal });
          if (timer) clearTimeout(timer);
          if (!res.ok) return '';
          const type = res.headers.get('content-type') || '';
          return type.indexOf('json') >= 0 ? await res.text() : '';
        }
        if (timer) clearTimeout(timer);
        return '';
      } catch (_) {
        return '';
      }
    })()""",
)

/** True when this page was served by a SameSame Cloud Worker (its own `/api/health` answers as samesame-cloud). */
private suspend fun originIsSameSameCloud(): Boolean {
    val body = runCatching { jsFetchOwnHealth(PairingServerDefault.HEALTH_PATH).await<JsAny?>()?.toString() }.getOrNull()
    return PairingServerDefault.isCloudHealthBody(body)
}
private fun browserHostname(): String = js("globalThis.location ? globalThis.location.hostname : 'notes.rishibhati.in'")
private fun browserUserAgent(): String = js("globalThis.navigator ? globalThis.navigator.userAgent : 'Web Browser'")

private fun jsSetWindowPairingLink(link: String): Unit = js(
    """(() => {
      if (typeof window !== 'undefined') window.samesamePairingLink = link;
      else globalThis.samesamePairingLink = link;
    })()""",
)

private fun jsClearWindowPairingLink(): Unit = js(
    """(() => {
      if (typeof window !== 'undefined') delete window.samesamePairingLink;
      else delete globalThis.samesamePairingLink;
    })()""",
)

private fun jsCopyToClipboard(text: String): Promise<JsAny?> = js(
    """(async () => {
      if (typeof navigator !== 'undefined' && navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(text);
        return true;
      }
      return false;
    })()""",
)

private sealed interface PairingUiState {
    data object Idle : PairingUiState
    data class ShowingQr(val pending: PendingBrowserPairing, val matrix: QrMatrix) : PairingUiState
    data class Paired(val session: AuthSession, val passkeyEnrolled: Boolean) : PairingUiState
    data class Error(val message: String) : PairingUiState
}

/**
 * Minimal browser pairing screen (C6S): generates an ephemeral ECDH P-256 QR code, polls the relay until the
 * phone approves, persists the vault key wrapped in IndexedDB when "Remember this browser" is checked, and
 * optionally enrolls/unlocks with a WebAuthn PRF passkey where supported.
 */
@Composable
fun PairingScreen(
    keyStore: BrowserIndexedDbKeyStore,
    passkeyUnlock: BrowserPasskeyPrfUnlock,
    onClose: () -> Unit,
    onPaired: (AuthSession) -> Unit = {},
    onUnpaired: () -> Unit = {},
    onDownloadFile: (org.samesame.notes.web.library.export.ExportedFile) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    // Prefilled once the saved session / own origin / last-used URL is known (PairingServerDefault); not overwritten
    // after the user has typed.
    var serverUrl by remember { mutableStateOf(PairingServerDefault.normalize(loadLastPairingServer()).orEmpty()) }
    var serverUrlEdited by remember { mutableStateOf(false) }
    var rememberBrowser by remember { mutableStateOf(keyStore.rememberBrowser) }
    var passkeySupported by remember { mutableStateOf(false) }
    var hasPasskey by remember { mutableStateOf(false) }
    var uiState by remember { mutableStateOf<PairingUiState>(PairingUiState.Idle) }
    var pollJob by remember { mutableStateOf<Job?>(null) }
    var linkCopied by remember { mutableStateOf(false) }
    // Escape closes the dialog like the Close button (WEB-6); the screen owns focus so keys anywhere inside reach it.
    val closeFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }

    LaunchedEffect(uiState) {
        val current = uiState
        if (current is PairingUiState.ShowingQr) {
            jsSetWindowPairingLink(current.pending.qrUri)
        } else {
            linkCopied = false
            jsClearWindowPairingLink()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            jsClearWindowPairingLink()
        }
    }

    LaunchedEffect(Unit) {
        passkeySupported = passkeyUnlock.isSupported()
        hasPasskey = passkeyUnlock.hasEnrollment()
        val existingSession = keyStore.loadSession()
        val existingKey = keyStore.loadVaultKey()
        val resolved = PairingServerDefault.resolve(
            sessionServerUrl = existingSession?.serverUrl,
            origin = browserOrigin(),
            originIsCloud = originIsSameSameCloud(),
            lastUsedServerUrl = loadLastPairingServer(),
        )
        if (!serverUrlEdited && resolved.isNotEmpty()) serverUrl = resolved
        if (existingSession != null && existingKey != null) {
            uiState = PairingUiState.Paired(existingSession, hasPasskey)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .focusRequester(closeFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                    pollJob?.cancel()
                    onClose()
                    true
                } else {
                    false
                }
            }
            .background(Color.Black.copy(alpha = 0.45f))
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .background(Color.White, RoundedCornerShape(16.dp))
                .border(1.dp, Color(0xFFE3E3E3), RoundedCornerShape(16.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Pair this browser",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1B1B1B),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = {
                    pollJob?.cancel()
                    onClose()
                }) { Text("Close", fontSize = 12.sp) }
            }

            Text(
                "On your phone, open Settings > Sync > Pair a browser and scan this QR code or paste the pairing link. " +
                    "Your vault key is encrypted end-to-end to this browser's ephemeral key.",
                fontSize = 13.sp,
                color = Color(0xFF5A5A5A),
            )

            HostedWebAuthSection(
                serverUrl = serverUrl,
                keyStore = keyStore,
                onPaired = { session ->
                    uiState = PairingUiState.Paired(session, hasPasskey)
                    onPaired(session)
                },
                onUnpaired = {
                    uiState = PairingUiState.Idle
                    onUnpaired()
                },
                onDownloadFile = onDownloadFile,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = rememberBrowser,
                    onCheckedChange = { checked ->
                        rememberBrowser = checked
                        scope.launch { keyStore.setRememberBrowser(checked) }
                    },
                )
                Column {
                    Text(
                        "Remember this browser",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF1B1B1B),
                    )
                    Text(
                        "Uncheck on a shared computer.",
                        fontSize = 11.sp,
                        color = Color(0xFF5A5A5A),
                    )
                }
            }

            if (passkeySupported && hasPasskey && uiState !is PairingUiState.Paired) {
                Button(
                    onClick = {
                        scope.launch {
                            runCatching {
                                val unlocked = passkeyUnlock.unlock()
                                val session = keyStore.loadSession()
                                if (unlocked != null) {
                                    keyStore.saveVaultKey(unlocked)
                                    if (session != null) {
                                        uiState = PairingUiState.Paired(session, passkeyEnrolled = true)
                                        onPaired(session)
                                    } else {
                                        uiState = PairingUiState.Error("Vault key unlocked via passkey, but no saved session was found.")
                                    }
                                }
                            }.onFailure { err ->
                                uiState = PairingUiState.Error(friendlyPairingError(err))
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B1B1B)),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Text("Unlock with Passkey", fontSize = 13.sp)
                }
            }

            when (val state = uiState) {
                is PairingUiState.Idle, is PairingUiState.Error -> {
                    if (state is PairingUiState.Error) {
                        Text(state.message, fontSize = 12.sp, color = Color(0xFFB3261E))
                    }
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = {
                            serverUrl = it
                            serverUrlEdited = true
                        },
                        label = { Text("SameSame Cloud server") },
                        placeholder = { Text("https://…") },
                        supportingText = {
                            Text("The server your phone syncs with. Your phone shows it in Settings > Sync.")
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            pollJob?.cancel()
                            val chosenServer = PairingServerDefault.normalize(serverUrl)
                            if (chosenServer == null) {
                                uiState = PairingUiState.Error("Enter your SameSame Cloud server address (https://…).")
                                return@Button
                            }
                            serverUrl = chosenServer
                            pollJob = scope.launch {
                                try {
                                    keyStore.setRememberBrowser(rememberBrowser)
                                    saveLastPairingServer(chosenServer)
                                    val transport = SameSameCloudTransport(
                                        serverUrl = chosenServer,
                                        keyStore = keyStore,
                                        defaultAccountId = null,
                                    )
                                    val client = BrowserPairingClient(transport, keyStore)
                                    val deviceName = browserUserAgent().take(60).ifBlank { "SameSame Web" }
                                    val pending = client.startPairing(
                                        serverUrl = chosenServer,
                                        accountId = null,
                                        deviceName = deviceName,
                                    )
                                    val matrix = QrCodeEncoder.encode(pending.qrUri)
                                    uiState = PairingUiState.ShowingQr(pending, matrix)

                                    when (val outcome = client.awaitCompletion(pending)) {
                                        is BrowserPairingOutcome.Paired -> {
                                            uiState = PairingUiState.Paired(outcome.session, hasPasskey)
                                            onPaired(outcome.session)
                                        }
                                        BrowserPairingOutcome.Expired -> {
                                            uiState = PairingUiState.Error("Pairing code expired. Generate a new QR code.")
                                        }
                                        BrowserPairingOutcome.AlreadyClaimed -> {
                                            uiState = PairingUiState.Error("Pairing session was already claimed.")
                                        }
                                        BrowserPairingOutcome.Pending -> Unit
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    uiState = PairingUiState.Error(friendlyPairingError(e))
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B1B1B)),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text("Show pairing QR", fontSize = 13.sp)
                    }
                }

                is PairingUiState.ShowingQr -> {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        QrCodeCanvas(state.matrix, Modifier.size(220.dp))
                        Text("Waiting for phone approval...", fontSize = 13.sp, color = Color(0xFF5A5A5A))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFF6F6F6), RoundedCornerShape(8.dp))
                                .border(1.dp, Color(0xFFE3E3E3), RoundedCornerShape(8.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "No camera? Copy this pairing link on your phone:",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF5A5A5A),
                            )
                            SelectionContainer {
                                Text(
                                    state.pending.qrUri,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFF1B1B1B),
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        runCatching { jsCopyToClipboard(state.pending.qrUri).await<JsAny?>() }
                                            .onSuccess {
                                                linkCopied = true
                                                delay(2_000L)
                                                linkCopied = false
                                            }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B1B1B)),
                                shape = RoundedCornerShape(20.dp),
                            ) {
                                Text(if (linkCopied) "Copied!" else "Copy link", fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = {
                                pollJob?.cancel()
                                uiState = PairingUiState.Idle
                            }) { Text("Cancel", fontSize = 12.sp) }
                        }
                    }
                }

                is PairingUiState.Paired -> {
                    Text(
                        "Paired as ${state.session.deviceId} on ${state.session.serverUrl}",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF1E6B3A),
                    )
                    if (passkeySupported && !state.passkeyEnrolled) {
                        OutlinedButton(onClick = {
                            scope.launch {
                                runCatching {
                                    val vaultKey = keyStore.loadVaultKey()
                                        ?: error("Vault key is not loaded")
                                    passkeyUnlock.enroll(
                                        vaultKey = vaultKey,
                                        rpId = browserHostname().ifBlank { "localhost" },
                                        userName = state.session.accountId,
                                    )
                                    hasPasskey = true
                                    uiState = state.copy(passkeyEnrolled = true)
                                }.onFailure { err ->
                                    uiState = PairingUiState.Error(err.message ?: "Passkey enrollment failed")
                                }
                            }
                        }) {
                            Text("Enable Passkey unlock (PRF)", fontSize = 13.sp)
                        }
                    } else if (state.passkeyEnrolled) {
                        Text("Passkey PRF unlock is enabled.", fontSize = 12.sp, color = Color(0xFF5A5A5A))
                    }
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(onClick = {
                        scope.launch {
                            removeBrowserFromServer(keyStore)
                            keyStore.clearVaultKey()
                            keyStore.clearSession()
                            passkeyUnlock.clear()
                            hasPasskey = false
                            uiState = PairingUiState.Idle
                            onUnpaired()
                        }
                    }) {
                        Text("Unpair this browser", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

internal fun friendlyPairingError(error: Throwable): String {
    val raw = error.message.orEmpty().trim()
    val lower = raw.lowercase()
    return when {
        lower.contains("<!doctype") || lower.contains("<html") || lower.contains("<body") ||
            lower.contains("404") || lower.contains("405") || lower.contains("501") ||
            lower.contains("not found") || lower.contains("not supported") ->
            "This server does not support SameSame Cloud pairing."
        lower.contains("failed to fetch") || lower.contains("networkerror") ||
            lower.contains("load failed") || lower.contains("cors") ||
            lower.contains("timeout") || lower.contains("unreachable") ||
            lower.contains("connect") ->
            "Could not reach the sync server. Check the URL and your connection."
        lower.contains("401") || lower.contains("403") || lower.contains("unauthorized") ->
            "Not authorized on this sync server."
        lower.contains("429") || lower.contains("rate") ->
            "Too many requests. Please wait a moment and try again."
        raw.isBlank() ->
            "Could not start pairing. Check the server URL."
        else -> {
            val cleaned = raw.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim()
            if (cleaned.length <= 120) cleaned else cleaned.take(117).trimEnd() + "…"
        }
    }
}

@Composable
private fun QrCodeCanvas(matrix: QrMatrix, modifier: Modifier = Modifier) {
    Canvas(modifier.background(Color.White).border(1.dp, Color(0xFFE3E3E3)).padding(12.dp)) {
        val quiet = 2
        val total = matrix.size + quiet * 2
        val cell = minOf(size.width, size.height) / total
        val xOff = (size.width - cell * total) / 2f
        val yOff = (size.height - cell * total) / 2f
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix[x, y]) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(xOff + (x + quiet) * cell, yOff + (y + quiet) * cell),
                        size = Size(cell + 0.5f, cell + 0.5f),
                    )
                }
            }
        }
    }
}
