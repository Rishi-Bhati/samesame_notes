package org.samesame.notes.core.database

import android.content.Context
import androidx.room.Room

/** The app's catalog database, in the app's databases dir (the same `samesame.db` file every release opened). */
fun SameSameDatabases.androidDatabase(context: Context): SameSameDatabase =
    build(Room.databaseBuilder<SameSameDatabase>(context, FILE_NAME))
