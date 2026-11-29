package org.samesame.notes.feature.lock

import dagger.hilt.android.lifecycle.HiltViewModel
import org.samesame.notes.core.data.repository.LockRepository
import javax.inject.Inject

/** Android binding of the shared [LockStateHolder] (Hilt can't run in the KMP module). */
@HiltViewModel
class LockViewModel @Inject constructor(repo: LockRepository) : LockStateHolder(repo)
