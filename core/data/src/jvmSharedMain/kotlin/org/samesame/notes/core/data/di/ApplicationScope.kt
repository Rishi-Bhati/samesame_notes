package org.samesame.notes.core.data.di

import javax.inject.Qualifier

/** A scope that outlives screens, for work that must finish (e.g. the final autosave). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
