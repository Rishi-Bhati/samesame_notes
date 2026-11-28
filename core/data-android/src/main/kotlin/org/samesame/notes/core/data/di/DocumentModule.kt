package org.samesame.notes.core.data.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import org.samesame.notes.core.document.NoteDocumentStore
import org.samesame.notes.core.document.NoteStoreDirs
import org.samesame.notes.core.document.android
import javax.inject.Singleton

/**
 * Android composition root for the shared note store (core:document is a KMP module, where the Hilt plugin does not
 * run). Same directories as before: [NoteStoreDirs.Companion.android].
 */
@Module
@InstallIn(SingletonComponent::class)
internal object DocumentModule {
    @Provides
    @Singleton
    fun noteDocumentStore(@ApplicationContext context: Context): NoteDocumentStore =
        NoteDocumentStore(NoteStoreDirs.android(context))
}
