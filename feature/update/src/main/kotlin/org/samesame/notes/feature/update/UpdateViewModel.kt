package org.samesame.notes.feature.update

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import org.samesame.notes.core.update.UpdateManager
import org.samesame.notes.core.update.UpdateStatus

@HiltViewModel
class UpdateViewModel @Inject constructor(private val manager: UpdateManager) : ViewModel() {
    val status: StateFlow<UpdateStatus> = manager.state
    val promptVisible: StateFlow<Boolean> = manager.promptVisible

    fun checkOnStart() = manager.checkAutomatically()
    fun checkNow() = manager.checkNow()
    fun install() = manager.install()
    fun dismiss() = manager.dismissPrompt()
    fun skip() = manager.skipCurrentVersion()
    fun canInstallPackages(): Boolean = manager.canInstallPackages()
    fun refreshPermission() = manager.refreshPermission()
}
