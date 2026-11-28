package org.samesame.notes.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import org.samesame.notes.core.security.BiometricKeyStore
import org.samesame.notes.platform.api.AppDirs
import java.io.File
import javax.crypto.Cipher

/** Desktop pieces the data layer needs that Android gets from its framework. Used by desktop:app's graph. */
object DesktopData {
    /**
     * A preferences DataStore at `<dataDir>/datastore/<name>.preferences_pb`, the same relative path Android's
     * `preferencesDataStore(name)` uses under `filesDir`. Create one per name per process.
     */
    fun preferences(dirs: AppDirs, name: String): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { File(File(dirs.dataDir, "datastore"), "$name.preferences_pb") })

    /** No biometric unlock on the desktop yet (Windows Hello / Touch ID come with the OS keychain work). */
    val noBiometrics: BiometricKeyStore = object : BiometricKeyStore {
        override fun isAvailable(): Boolean = false
        override fun newEnrollCipher(): Cipher? = null
        override fun unlockCipher(wrapped: ByteArray): Cipher? = null
        override fun deleteKey() = Unit
    }
}
