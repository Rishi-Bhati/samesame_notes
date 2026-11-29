package org.samesame.notes.feature.notes

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import org.samesame.notes.core.data.repository.NoteRepository
import org.samesame.notes.core.data.repository.SearchHistoryRepository
import javax.inject.Inject

/** Android binding of the shared [SearchStateHolder]. */
@HiltViewModel
class SearchViewModel @Inject constructor(
    notes: NoteRepository,
    history: SearchHistoryRepository,
    savedState: SavedStateHandle,
) : SearchStateHolder(notes, history, SavedStateHandleViewState(savedState))
