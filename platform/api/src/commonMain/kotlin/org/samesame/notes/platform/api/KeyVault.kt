package org.samesame.notes.platform.api

/**
 * A device-bound secret key that never leaves this device (Android Keystore; on desktop an OS keychain, see the
 * implementation). [seal] encrypts with it and [open] decrypts; the blob format is the implementation's own and
 * only that implementation reads it back. Used to bind the lock vault to the device so a copied vault file cannot be
 * attacked offline.
 */
interface KeyVault {
    /** Encrypts [data] with the device key, creating the key on first use. */
    fun seal(data: ByteArray): ByteArray

    /**
     * Decrypts a blob made by [seal]. Throws [KeyUnavailableException] when the device key is gone (app data restored
     * elsewhere, key invalidated); other failures (a tampered blob) throw whatever the implementation's crypto throws.
     */
    fun open(sealed: ByteArray): ByteArray
}

/** The device key needed to open a sealed blob does not exist on this device. */
class KeyUnavailableException(message: String = "Device key unavailable", cause: Throwable? = null) :
    Exception(message, cause)
