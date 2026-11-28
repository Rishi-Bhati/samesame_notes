package org.samesame.notes.core.data.backup

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Makes the singleton component implement [BackupWorker.Deps], which the worker looks up (core:data has no Hilt). */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface BackupWorkerEntryPoint : BackupWorker.Deps
