package org.samesame.notes.core.data.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import org.samesame.notes.core.database.SameSameDatabase
import org.samesame.notes.core.database.SameSameDatabases
import org.samesame.notes.core.database.androidDatabase
import javax.inject.Singleton

/**
 * Android composition root for the shared catalog database (core:database is a KMP module, where the Hilt plugin
 * does not run). Same file, driver, callback and migrations as before: see [SameSameDatabases.build].
 */
@Module
@InstallIn(SingletonComponent::class)
internal object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): SameSameDatabase = SameSameDatabases.androidDatabase(context)

    @Provides fun noteDao(db: SameSameDatabase) = db.noteDao()
    @Provides fun folderDao(db: SameSameDatabase) = db.folderDao()
    @Provides fun tagDao(db: SameSameDatabase) = db.tagDao()
    @Provides fun searchDao(db: SameSameDatabase) = db.searchDao()
    @Provides fun viewStateDao(db: SameSameDatabase) = db.viewStateDao()
    @Provides fun libraryDao(db: SameSameDatabase) = db.libraryDao()
}
