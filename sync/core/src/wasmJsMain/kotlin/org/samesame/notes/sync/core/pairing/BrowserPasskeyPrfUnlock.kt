@file:OptIn(ExperimentalWasmJsInterop::class)

package org.samesame.notes.sync.core.pairing

import kotlinx.coroutines.await
import kotlinx.serialization.json.Json
import org.samesame.notes.sync.core.crypto.CryptoPrimitives
import org.samesame.notes.sync.core.crypto.Encoding
import org.samesame.notes.sync.core.crypto.toJsUint8Array
import org.samesame.notes.sync.core.crypto.toKotlinByteArray
import org.samesame.notes.sync.core.storage.BrowserIndexedDbKeyStore
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise

private const val PASSKEY_ENROLLMENT_KEY = "passkey-prf-enrollment-v1"

private fun jsCheckWebAuthnPrfSupport(): Promise<JsAny?> = js("""
  (async () => {
    if (typeof globalThis.PublicKeyCredential === "undefined" || !globalThis.navigator || !globalThis.navigator.credentials) {
      return false;
    }
    try {
      if (typeof globalThis.PublicKeyCredential.getClientCapabilities === "function") {
        const caps = await globalThis.PublicKeyCredential.getClientCapabilities();
        if (caps && typeof caps["extension:prf"] === "boolean") {
          return caps["extension:prf"];
        }
      }
      if (typeof globalThis.PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable === "function") {
        return await globalThis.PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable();
      }
      return true;
    } catch {
      return false;
    }
  })()
""")

private fun jsCreatePasskeyWithPrf(
    rpId: String,
    userName: String,
    userIdBytes: JsAny,
    challengeBytes: JsAny,
    prfSaltBytes: JsAny,
): Promise<JsAny?> = js("""
  (async () => {
    const cred = await globalThis.navigator.credentials.create({
      publicKey: {
        rp: { name: "SameSame Notes", id: rpId },
        user: { id: userIdBytes, name: userName, displayName: userName },
        challenge: challengeBytes,
        pubKeyCredParams: [
          { type: "public-key", alg: -7 },
          { type: "public-key", alg: -257 }
        ],
        authenticatorSelection: {
          residentKey: "preferred",
          userVerification: "required"
        },
        extensions: {
          prf: { eval: { first: prfSaltBytes } }
        }
      }
    });
    if (!cred) throw new Error("Passkey creation cancelled");
    const rawId = new Uint8Array(cred.rawId);
    const ext = cred.getClientExtensionResults ? cred.getClientExtensionResults() : {};
    const prf = ext && ext.prf ? ext.prf : {};
    let prfOut = prf.results && prf.results.first ? new Uint8Array(prf.results.first) : null;
    if (!prfOut) {
      if (!prf.enabled) {
        throw new Error("This browser or authenticator does not support the WebAuthn PRF extension");
      }
      // Some authenticators report prf.enabled=true on create and evaluate PRF on the first assertion.
      const getChallenge = new Uint8Array(32);
      globalThis.crypto.getRandomValues(getChallenge);
      const assertion = await globalThis.navigator.credentials.get({
        publicKey: {
          rpId,
          challenge: getChallenge,
          userVerification: "required",
          allowCredentials: [{ type: "public-key", id: rawId }],
          extensions: { prf: { eval: { first: prfSaltBytes } } }
        }
      });
      const getExt = assertion && assertion.getClientExtensionResults ? assertion.getClientExtensionResults() : {};
      const first = getExt && getExt.prf && getExt.prf.results && getExt.prf.results.first;
      if (!first) throw new Error("Authenticator did not return WebAuthn PRF output");
      prfOut = new Uint8Array(first);
    }
    return { rawId, prfOut };
  })()
""")

private fun jsAssertPasskeyWithPrf(
    rpId: String,
    credentialIdBytes: JsAny,
    challengeBytes: JsAny,
    prfSaltBytes: JsAny,
): Promise<JsAny?> = js("""
  (async () => {
    const assertion = await globalThis.navigator.credentials.get({
      publicKey: {
        rpId,
        challenge: challengeBytes,
        userVerification: "required",
        allowCredentials: [{ type: "public-key", id: credentialIdBytes }],
        extensions: { prf: { eval: { first: prfSaltBytes } } }
      }
    });
    if (!assertion) return null;
    const ext = assertion.getClientExtensionResults ? assertion.getClientExtensionResults() : {};
    const first = ext && ext.prf && ext.prf.results && ext.prf.results.first;
    if (!first) throw new Error("Authenticator did not return WebAuthn PRF output");
    return new Uint8Array(first);
  })()
""")

private fun jsBoolVal(v: JsAny?): Boolean = js("Boolean(v)")
private fun jsEnrollRawId(obj: JsAny): JsAny = js("obj.rawId")
private fun jsEnrollPrfOut(obj: JsAny): JsAny = js("obj.prfOut")

/**
 * Browser WebAuthn PRF passkey unlock implementation.
 * Wraps the 32-byte vault key with a KEK derived from the authenticator's PRF output and stores only the
 * wrapped record in IndexedDB via [keyStore].
 */
class BrowserPasskeyPrfUnlock(
    private val keyStore: BrowserIndexedDbKeyStore,
) : PasskeyUnlock {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun isSupported(): Boolean =
        runCatching { jsBoolVal(jsCheckWebAuthnPrfSupport().await<JsAny?>()) }.getOrDefault(false)

    override suspend fun hasEnrollment(): Boolean = loadEnrollment() != null

    override suspend fun enroll(vaultKey: ByteArray, rpId: String, userName: String): PasskeyPrfEnrollment {
        val userId = CryptoPrimitives.randomBytes(16)
        val challenge = CryptoPrimitives.randomBytes(32)
        val prfSalt = CryptoPrimitives.randomBytes(32)
        val created = jsCreatePasskeyWithPrf(
            rpId = rpId,
            userName = userName,
            userIdBytes = userId.toJsUint8Array(),
            challengeBytes = challenge.toJsUint8Array(),
            prfSaltBytes = prfSalt.toJsUint8Array(),
        ).await<JsAny?>() ?: error("Passkey enrollment failed")

        val credentialId = Encoding.toBase64Url(jsEnrollRawId(created).toKotlinByteArray())
        val prfOutput = jsEnrollPrfOut(created).toKotlinByteArray()

        val enrollment = PasskeyPrfCrypto.wrapVaultKey(
            vaultKey = vaultKey,
            prfOutput = prfOutput,
            credentialId = credentialId,
            prfSalt = prfSalt,
            rpId = rpId,
            userName = userName,
        )
        keyStore.putRawString(PASSKEY_ENROLLMENT_KEY, json.encodeToString(PasskeyPrfEnrollment.serializer(), enrollment))
        return enrollment
    }

    override suspend fun unlock(): ByteArray? {
        val enrollment = loadEnrollment() ?: return null
        val credBytes = Encoding.fromBase64Url(enrollment.credentialId)
        val saltBytes = Encoding.fromBase64Url(enrollment.prfSalt)
        val challenge = CryptoPrimitives.randomBytes(32)
        val prfOutput = jsAssertPasskeyWithPrf(
            rpId = enrollment.rpId,
            credentialIdBytes = credBytes.toJsUint8Array(),
            challengeBytes = challenge.toJsUint8Array(),
            prfSaltBytes = saltBytes.toJsUint8Array(),
        ).await<JsAny?>()?.toKotlinByteArray() ?: return null
        return PasskeyPrfCrypto.unwrapVaultKey(enrollment, prfOutput)
    }

    override suspend fun clear() {
        keyStore.deleteRawString(PASSKEY_ENROLLMENT_KEY)
    }

    private suspend fun loadEnrollment(): PasskeyPrfEnrollment? {
        val raw = keyStore.getRawString(PASSKEY_ENROLLMENT_KEY) ?: return null
        return runCatching { json.decodeFromString(PasskeyPrfEnrollment.serializer(), raw) }.getOrNull()
    }
}
