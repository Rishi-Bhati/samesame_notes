@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.sync.core.crypto

import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise

private fun allocUint8Array(length: Int): JsAny = js("new Uint8Array(length)")
private fun setUint8(arr: JsAny, index: Int, value: Int): Unit = js("arr[index] = value")
private fun uint8Length(arr: JsAny): Int = js("arr.length")
private fun uint8At(arr: JsAny, index: Int): Int = js("arr[index]")

internal fun ByteArray.toJsUint8Array(): JsAny {
    val out = allocUint8Array(size)
    for (i in indices) setUint8(out, i, this[i].toInt() and 0xFF)
    return out
}

internal fun JsAny.toKotlinByteArray(): ByteArray {
    val n = uint8Length(this)
    return ByteArray(n) { uint8At(this, it).toByte() }
}

private fun jsRandomBytes(length: Int): JsAny = js("""
  (() => {
    const out = new Uint8Array(length);
    if (length > 0) globalThis.crypto.getRandomValues(out);
    return out;
  })()
""")

private fun jsSha256(data: JsAny): Promise<JsAny?> = js("""
  (async () => {
    const buf = await globalThis.crypto.subtle.digest("SHA-256", data);
    return new Uint8Array(buf);
  })()
""")

private fun jsHmacSha256(key: JsAny, data: JsAny): Promise<JsAny?> = js("""
  (async () => {
    const cryptoKey = await globalThis.crypto.subtle.importKey(
      "raw",
      key,
      { name: "HMAC", hash: "SHA-256" },
      false,
      ["sign"]
    );
    const sig = await globalThis.crypto.subtle.sign("HMAC", cryptoKey, data);
    return new Uint8Array(sig);
  })()
""")

private fun jsHkdfSha256(ikm: JsAny, salt: JsAny, info: JsAny, lengthBits: Int): Promise<JsAny?> = js("""
  (async () => {
    const baseKey = await globalThis.crypto.subtle.importKey(
      "raw",
      ikm,
      "HKDF",
      false,
      ["deriveBits"]
    );
    const bits = await globalThis.crypto.subtle.deriveBits(
      { name: "HKDF", hash: "SHA-256", salt, info },
      baseKey,
      lengthBits
    );
    return new Uint8Array(bits);
  })()
""")

private fun jsPbkdf2Sha256(password: String, salt: JsAny, iterations: Int, lengthBits: Int): Promise<JsAny?> = js("""
  (async () => {
    const enc = new TextEncoder();
    const keyMaterial = await globalThis.crypto.subtle.importKey(
      "raw",
      enc.encode(password),
      "PBKDF2",
      false,
      ["deriveBits"]
    );
    const bits = await globalThis.crypto.subtle.deriveBits(
      { name: "PBKDF2", salt, iterations, hash: "SHA-256" },
      keyMaterial,
      lengthBits
    );
    return new Uint8Array(bits);
  })()
""")

private fun jsAesGcmEncrypt(key: JsAny, iv: JsAny, plaintext: JsAny, aad: JsAny?): Promise<JsAny?> = js("""
  (async () => {
    const cryptoKey = await globalThis.crypto.subtle.importKey(
      "raw",
      key,
      "AES-GCM",
      false,
      ["encrypt"]
    );
    const params = aad ? { name: "AES-GCM", iv, additionalData: aad } : { name: "AES-GCM", iv };
    const ct = await globalThis.crypto.subtle.encrypt(params, cryptoKey, plaintext);
    return new Uint8Array(ct);
  })()
""")

private fun jsAesGcmDecrypt(key: JsAny, iv: JsAny, ciphertext: JsAny, aad: JsAny?): Promise<JsAny?> = js("""
  (async () => {
    const cryptoKey = await globalThis.crypto.subtle.importKey(
      "raw",
      key,
      "AES-GCM",
      false,
      ["decrypt"]
    );
    const params = aad ? { name: "AES-GCM", iv, additionalData: aad } : { name: "AES-GCM", iv };
    const pt = await globalThis.crypto.subtle.decrypt(params, cryptoKey, ciphertext);
    return new Uint8Array(pt);
  })()
""")

private fun jsGenerateEcdhP256KeyPair(): Promise<JsAny?> = js("""
  (async () => {
    const kp = await globalThis.crypto.subtle.generateKey(
      { name: "ECDH", namedCurve: "P-256" },
      true,
      ["deriveBits"]
    );
    const pub = new Uint8Array(await globalThis.crypto.subtle.exportKey("raw", kp.publicKey));
    const priv = new Uint8Array(await globalThis.crypto.subtle.exportKey("pkcs8", kp.privateKey));
    return { pub, priv };
  })()
""")

private fun jsPairPub(pair: JsAny): JsAny = js("pair.pub")
private fun jsPairPriv(pair: JsAny): JsAny = js("pair.priv")

private fun jsEcdhP256SharedSecret(privateKeyPkcs8: JsAny, peerPublicKeyRaw: JsAny): Promise<JsAny?> = js("""
  (async () => {
    const priv = await globalThis.crypto.subtle.importKey(
      "pkcs8",
      privateKeyPkcs8,
      { name: "ECDH", namedCurve: "P-256" },
      false,
      ["deriveBits"]
    );
    const pub = await globalThis.crypto.subtle.importKey(
      "raw",
      peerPublicKeyRaw,
      { name: "ECDH", namedCurve: "P-256" },
      false,
      []
    );
    const bits = await globalThis.crypto.subtle.deriveBits(
      { name: "ECDH", public: pub },
      priv,
      256
    );
    return new Uint8Array(bits);
  })()
""")

actual object CryptoPrimitives {
    actual fun randomBytes(length: Int): ByteArray {
        require(length >= 0) { "length must be >= 0" }
        return jsRandomBytes(length).toKotlinByteArray()
    }

    actual suspend fun sha256(data: ByteArray): ByteArray =
        jsSha256(data.toJsUint8Array()).await<JsAny?>()!!.toKotlinByteArray()

    actual suspend fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        jsHmacSha256(key.toJsUint8Array(), data.toJsUint8Array()).await<JsAny?>()!!.toKotlinByteArray()

    actual suspend fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        lengthBytes: Int,
    ): ByteArray {
        require(lengthBytes in 1..(255 * 32)) { "Invalid HKDF output length: $lengthBytes" }
        return jsHkdfSha256(
            ikm = ikm.toJsUint8Array(),
            salt = salt.toJsUint8Array(),
            info = info.toJsUint8Array(),
            lengthBits = lengthBytes * 8,
        ).await<JsAny?>()!!.toKotlinByteArray()
    }

    actual suspend fun pbkdf2Sha256(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        lengthBytes: Int,
    ): ByteArray {
        require(iterations > 0) { "PBKDF2 iterations must be > 0" }
        require(lengthBytes in 1..1024) { "Invalid PBKDF2 output length: $lengthBytes" }
        return jsPbkdf2Sha256(
            password = password.concatToString(),
            salt = salt.toJsUint8Array(),
            iterations = iterations,
            lengthBits = lengthBytes * 8,
        ).await<JsAny?>()!!.toKotlinByteArray()
    }

    actual suspend fun aesGcmEncrypt(
        key: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray?,
    ): ByteArray {
        require(key.size == 32) { "AES-256-GCM key must be 32 bytes, got ${key.size}" }
        require(iv.size == 12) { "AES-GCM IV must be 12 bytes, got ${iv.size}" }
        val jsAad = if (aad != null && aad.isNotEmpty()) aad.toJsUint8Array() else null
        return jsAesGcmEncrypt(
            key = key.toJsUint8Array(),
            iv = iv.toJsUint8Array(),
            plaintext = plaintext.toJsUint8Array(),
            aad = jsAad,
        ).await<JsAny?>()!!.toKotlinByteArray()
    }

    actual suspend fun aesGcmDecrypt(
        key: ByteArray,
        iv: ByteArray,
        ciphertextWithTag: ByteArray,
        aad: ByteArray?,
    ): ByteArray {
        require(key.size == 32) { "AES-256-GCM key must be 32 bytes, got ${key.size}" }
        require(iv.size == 12) { "AES-GCM IV must be 12 bytes, got ${iv.size}" }
        val jsAad = if (aad != null && aad.isNotEmpty()) aad.toJsUint8Array() else null
        return jsAesGcmDecrypt(
            key = key.toJsUint8Array(),
            iv = iv.toJsUint8Array(),
            ciphertext = ciphertextWithTag.toJsUint8Array(),
            aad = jsAad,
        ).await<JsAny?>()!!.toKotlinByteArray()
    }

    actual suspend fun generateEcdhP256KeyPair(): EcdhKeyPair {
        val pair = jsGenerateEcdhP256KeyPair().await<JsAny?>()!!
        return EcdhKeyPair(
            publicKey = jsPairPub(pair).toKotlinByteArray(),
            privateKey = jsPairPriv(pair).toKotlinByteArray(),
        )
    }

    actual suspend fun ecdhP256SharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        require(peerPublicKey.size == 65 && peerPublicKey[0] == 0x04.toByte()) {
            "Expected 65-byte uncompressed P-256 public key (0x04 || X || Y), got ${peerPublicKey.size} bytes"
        }
        return jsEcdhP256SharedSecret(
            privateKeyPkcs8 = privateKey.toJsUint8Array(),
            peerPublicKeyRaw = peerPublicKey.toJsUint8Array(),
        ).await<JsAny?>()!!.toKotlinByteArray()
    }
}
