package org.samesame.notes.sync.cloud

import io.ktor.client.HttpClient
import org.samesame.notes.sync.api.KeyStore
import org.samesame.notes.sync.api.SyncTransport
import org.samesame.notes.sync.api.SyncTransportFactory

/** [SyncTransportFactory] for SameSame Cloud; all transports share one HTTP client. */
class SameSameCloudTransportFactory(
    private val clientVersion: String,
    private val httpClient: HttpClient = createDefaultCloudHttpClient(),
) : SyncTransportFactory {
    override fun create(serverUrl: String, accountId: String, keyStore: KeyStore): SyncTransport =
        SameSameCloudTransport(
            serverUrl = serverUrl,
            keyStore = keyStore,
            defaultAccountId = accountId,
            clientVersion = clientVersion,
            httpClient = httpClient,
        )
}
