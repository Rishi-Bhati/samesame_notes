package org.samesame.notes.sync.cloud

import io.ktor.client.HttpClient

/** Creates the platform default Ktor [HttpClient] with WebSockets and kotlinx.serialization JSON installed. */
expect fun createDefaultCloudHttpClient(): HttpClient
