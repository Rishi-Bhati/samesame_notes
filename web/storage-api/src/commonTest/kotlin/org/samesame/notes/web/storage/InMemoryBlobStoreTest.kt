package org.samesame.notes.web.storage

class InMemoryBlobStoreTest : BlobStoreContract() {
    override fun createStore(): BlobStore = InMemoryBlobStore()
}
