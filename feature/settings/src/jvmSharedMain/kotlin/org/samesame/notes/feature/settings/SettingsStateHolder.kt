package org.samesame.notes.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.samesame.notes.core.data.repository.AppSettingsRepository
import org.samesame.notes.core.model.AppSettings

/**
 * The app settings and the one way to change them. Shared by the Android screens and the desktop Settings window;
 * Android's Hilt `SettingsViewModel` extends it with the custom-font import (a Uri picked through the system).
 */
open class SettingsStateHolder(private val repository: AppSettingsRepository) : ViewModel() {
    val settings: StateFlow<AppSettings> =
        repository.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { repository.update(transform) }
    }
}
