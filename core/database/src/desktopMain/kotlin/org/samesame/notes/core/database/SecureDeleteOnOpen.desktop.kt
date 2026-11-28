package org.samesame.notes.core.database

import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

internal actual object SecureDeleteOnOpen : RoomDatabase.Callback() {
    actual override fun onOpen(connection: SQLiteConnection) = connection.execSQL(DatabaseMaintenance.SECURE_DELETE)
}
