package org.samesame.notes.sync.core.setup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Small, non-secret sync preferences of this device (secrets live in the [org.samesame.notes.sync.api.KeyStore]). */
@Serializable
data class SyncSettings(
    val serverUrl: String = "",
    val accountId: String? = null,
    val recoveryKitConfirmed: Boolean = true,
    /** Random id of this install for hybrid logical clocks (stable across set ups). */
    val nodeId: String = "",
) {
    companion object {
        val JsonCodec: Json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }
    }
}

/** Persistence seam for [SyncSettings]. */
interface SyncSettingsStore {
    suspend fun load(): SyncSettings
    suspend fun save(settings: SyncSettings)
}

class InMemorySyncSettingsStore(private var settings: SyncSettings = SyncSettings()) : SyncSettingsStore {
    override suspend fun load(): SyncSettings = settings
    override suspend fun save(settings: SyncSettings) {
        this.settings = settings
    }
}
