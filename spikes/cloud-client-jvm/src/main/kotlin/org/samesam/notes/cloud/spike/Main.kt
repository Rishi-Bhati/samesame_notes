package org.samesam.notes.cloud.spike

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.samesam.notes.cloud.protocol.NotePullResponse
import org.samesam.notes.cloud.protocol.NoteUpdatePushRequest
import org.samesam.notes.cloud.protocol.NoteUpdatePushResponse
import org.samesam.notes.cloud.protocol.PairBootstrapRequest
import org.samesam.notes.cloud.protocol.PairCompleteRequest
import org.samesam.notes.cloud.protocol.PairCompleteResponse
import org.samesam.notes.cloud.protocol.Platform
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private val b64UrlEnc = Base64.getUrlEncoder().withoutPadding()
private val b64UrlDec = Base64.getUrlDecoder()

data class EncryptedBox(val ciphertext: String, val nonce: String)

fun encryptAesGcm(keyBytes: ByteArray, plaintext: String, aad: String): EncryptedBox {
    val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
    cipher.updateAAD(aad.toByteArray(StandardCharsets.UTF_8))
    val ct = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
    return EncryptedBox(
        ciphertext = b64UrlEnc.encodeToString(ct),
        nonce = b64UrlEnc.encodeToString(iv),
    )
}

fun decryptAesGcm(keyBytes: ByteArray, ciphertext: String, nonce: String, aad: String): String {
    val iv = b64UrlDec.decode(nonce)
    val ct = b64UrlDec.decode(ciphertext)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
    cipher.updateAAD(aad.toByteArray(StandardCharsets.UTF_8))
    return String(cipher.doFinal(ct), StandardCharsets.UTF_8)
}

fun main() {
    val baseUrl = (System.getenv("SAMESAME_CLOUD_URL") ?: "http://127.0.0.1:18790").trimEnd('/')
    val accountId = System.getenv("SAMESAME_ACCOUNT_ID") ?: "kotlin-spike"
    val setupCode = System.getenv("SAMESAME_SETUP_CODE") ?: "SAMESAME-DEV-SETUP"
    val pairCode = System.getenv("SAMESAME_PAIR_CODE")
    val noteId = "kotlin-note-1"

    val http = HttpClient.newHttpClient()

    // 1. Pair (either with one-time pairing code or initial bootstrap setup code)
    val paired: PairCompleteResponse = if (!pairCode.isNullOrBlank()) {
        val reqBody = json.encodeToString(
            PairCompleteRequest(code = pairCode, deviceName = "Kotlin JVM Spike", platform = Platform.JVM_TEST)
        )
        val req = HttpRequest.newBuilder(URI.create("$baseUrl/api/pair/complete"))
            .header("Content-Type", "application/json")
            .header("X-Account-Id", accountId)
            .POST(HttpRequest.BodyPublishers.ofString(reqBody))
            .build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofString())
        check(res.statusCode() == 201) { "Pair complete failed: HTTP ${res.statusCode()} ${res.body()}" }
        json.decodeFromString(res.body())
    } else {
        val reqBody = json.encodeToString(
            PairBootstrapRequest(setupCode = setupCode, deviceName = "Kotlin JVM Spike", platform = Platform.JVM_TEST)
        )
        val req = HttpRequest.newBuilder(URI.create("$baseUrl/api/pair/bootstrap"))
            .header("Content-Type", "application/json")
            .header("X-Account-Id", accountId)
            .POST(HttpRequest.BodyPublishers.ofString(reqBody))
            .build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofString())
        check(res.statusCode() == 201) { "Bootstrap failed: HTTP ${res.statusCode()} ${res.body()}" }
        json.decodeFromString(res.body())
    }

    // 2. Encrypt a note update client-side using AES-256-GCM (AAD = noteId)
    val noteKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val plaintext = """{"records":[{"id":"stroke-kt-1","type":"stroke","points":[[10,20,0.8],[30,40,0.9]]}]}"""
    val encrypted = encryptAesGcm(noteKey, plaintext, noteId)

    val pushBody = json.encodeToString(
        NoteUpdatePushRequest(
            updateId = "kt-upd-1",
            expectedBaseSeq = 0,
            ciphertext = encrypted.ciphertext,
            nonce = encrypted.nonce,
        )
    )
    val pushReq = HttpRequest.newBuilder(URI.create("$baseUrl/api/notes/$noteId/updates"))
        .header("Content-Type", "application/json")
        .header("Authorization", "Bearer ${paired.deviceToken}")
        .header("X-Account-Id", paired.accountId)
        .POST(HttpRequest.BodyPublishers.ofString(pushBody))
        .build()
    val pushRes = http.send(pushReq, HttpResponse.BodyHandlers.ofString())
    check(pushRes.statusCode() == 201) { "Push update failed: HTTP ${pushRes.statusCode()} ${pushRes.body()}" }
    val pushed: NoteUpdatePushResponse = json.decodeFromString(pushRes.body())

    // 3. Pull back and verify decryption matches byte-for-byte
    val pullReq = HttpRequest.newBuilder(URI.create("$baseUrl/api/notes/$noteId/updates?cursor=0"))
        .header("Authorization", "Bearer ${paired.deviceToken}")
        .header("X-Account-Id", paired.accountId)
        .GET()
        .build()
    val pullRes = http.send(pullReq, HttpResponse.BodyHandlers.ofString())
    check(pullRes.statusCode() == 200) { "Pull updates failed: HTTP ${pullRes.statusCode()} ${pullRes.body()}" }
    val pulled: NotePullResponse = json.decodeFromString(pullRes.body())
    check(pulled.updates.size == 1) { "Expected 1 update, got ${pulled.updates.size}" }

    val decrypted = decryptAesGcm(noteKey, pulled.updates[0].ciphertext, pulled.updates[0].nonce, noteId)
    check(decrypted == plaintext) { "Decrypted plaintext mismatch" }

    println(
        """{"status":"PASS","accountId":"${paired.accountId}","deviceId":"${paired.deviceId}","noteId":"$noteId","seq":${pushed.seq},"decryptedMatches":true}"""
    )
}
