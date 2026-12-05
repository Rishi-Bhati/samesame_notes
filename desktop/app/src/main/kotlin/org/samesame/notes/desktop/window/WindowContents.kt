package org.samesame.notes.desktop.window

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import kotlinx.coroutines.launch
import org.samesame.notes.core.designsystem.component.DropFeedback
import org.samesame.notes.core.designsystem.component.DropTargetOverlay
import org.samesame.notes.core.designsystem.pane.rememberPaneLayoutState
import org.samesame.notes.core.model.files.FileId
import org.samesame.notes.core.model.files.LibraryFile
import org.samesame.notes.desktop.files.FileViewerPane
import org.samesame.notes.desktop.files.QuickNoteEditorBody
import org.samesame.notes.desktop.files.TextDocWindowContent
import org.samesame.notes.desktop.files.toFileRef
import org.samesame.notes.desktop.notes.MainNotesWindow
import org.samesame.notes.desktop.editor.EditorHostActions
import org.samesame.notes.desktop.notes.NoteEditorPane
import org.samesame.notes.desktop.screens.QuickNoteBody
import org.samesame.notes.desktop.settings.DesktopSettingsController
import org.samesame.notes.desktop.settings.DesktopSettingsScreen
import org.samesame.notes.desktop.settings.OnboardingWindowContent
import org.samesame.notes.desktop.settings.SettingsEnvironment
import org.samesame.notes.desktop.settings.SettingsTab
import org.samesame.notes.desktop.shell.DesktopShell
import org.samesame.notes.desktop.shell.SettingsSection
import org.samesame.notes.desktop.shell.ShellCommands
import org.samesame.notes.desktop.shell.ShellWindow
import org.samesame.notes.desktop.shell.WindowKind
import org.samesame.notes.feature.onboarding.OnboardingImportStatus
import org.samesame.notes.feature.onboarding.OnboardingStateMachine
import java.awt.Desktop
import java.net.URI

/** What each window kind shows inside its frame. */
@Composable
fun WindowBody(shell: DesktopShell, w: ShellWindow, ownRowDrag: Modifier = Modifier) {
    val g = shell.graph
    val scope = rememberCoroutineScope()
    when (val kind = w.kind) {
        WindowKind.Main -> {
            val store = remember { WindowStatePaneStore(g.windowStates) }
            val panes = rememberPaneLayoutState(store = store, key = w.key)
            w.panes = panes
            MainNotesWindow(shell, w, panes, onLayoutClass = {
                w.layoutClass = it
                shell.registry.notifyStateChanged()
            })
        }
        is WindowKind.Note -> {
            val actions = remember(w) {
                object : EditorHostActions {
                    override fun onLeave() = shell.close(w)
                    override fun onDeleted(noteId: String) = shell.close(w)
                    override fun onTextInputFocus(focused: Boolean) { w.textInputFocused = focused }
                    override fun onOpenInFiles(fileId: String) { shell.openMain().filesMode = true }
                }
            }
            // The editor hosts the window's three note regions itself (top bar, body, toolbar).
            NoteEditorPane(g, shell.registry, w.regions, kind.noteId, actions)
        }
        WindowKind.Settings -> {
            val initialTab = when (w.settingsSection) {
                SettingsSection.General -> SettingsTab.General
                SettingsSection.Advanced -> SettingsTab.Advanced
                SettingsSection.Privacy -> SettingsTab.Privacy
                SettingsSection.Sync -> SettingsTab.Sync
                SettingsSection.Desktop -> SettingsTab.Desktop
                SettingsSection.KeyboardShortcuts -> SettingsTab.KeyboardShortcuts
                SettingsSection.About -> SettingsTab.About
            }
            val controller = remember {
                DesktopSettingsController(
                    SettingsEnvironment(
                        appSettings = g.appSettings,
                        desktopSettings = g.desktopSettings,
                        lockRepository = g.lockRepository,
                        notes = g.noteRepository,
                        importService = g.importService,
                        transferService = g.transferService,
                        backupService = g.backupService,
                        globalHotkeys = g.globalHotkeys,
                        commands = shell.registry,
                        files = g.desktopFiles,
                        fontsDir = shell.fontsDir,
                        strings = g.strings,
                        os = shell.os,
                        onOpenUrl = { url -> runCatching { Desktop.getDesktop().browse(URI(url)) } },
                        onTextInputFocus = { w.textInputFocused = it },
                    ),
                    initialSection = initialTab,
                )
            }
            val req = shell.requestedSettingsTarget
            LaunchedEffect(req) {
                if (req != null) {
                    controller.selectSection(req.tab)
                    controller.subPage = req.subPage
                    shell.requestedSettingsTarget = null
                }
            }
            DesktopSettingsScreen(controller, onSectionChanged = { tab ->
                w.settingsSection = when (tab) {
                    SettingsTab.General -> SettingsSection.General
                    SettingsTab.Advanced -> SettingsSection.Advanced
                    SettingsTab.Privacy -> SettingsSection.Privacy
                    SettingsTab.Sync -> SettingsSection.Sync
                    SettingsTab.Desktop -> SettingsSection.Desktop
                    SettingsTab.KeyboardShortcuts -> SettingsSection.KeyboardShortcuts
                    SettingsTab.About -> SettingsSection.About
                }
            })
        }
        WindowKind.QuickNote -> QuickNoteBody(
            w.regions,
            pinned = w.alwaysOnTop,
            onPin = { w.alwaysOnTop = !w.alwaysOnTop },
            onOpenInApp = {
                scope.launch {
                    val savedId = shell.quickNoteController.commitAndFinish()
                    val main = shell.openMain()
                    if (savedId != null) {
                        main.filesMode = false
                        main.openNote = savedId.value
                    }
                    main.requestFront()
                    shell.quickNoteController.reset()
                    shell.close(w)
                }
            },
            onClose = {
                scope.launch {
                    shell.quickNoteController.commitAndFinish()
                    shell.quickNoteController.reset()
                    ShellCommands.requestClose(w)
                }
            },
            inkAvailable = g.inkSupport.isAvailable,
            rowModifier = ownRowDrag,
            body = {
                QuickNoteEditorBody(
                    controller = shell.quickNoteController,
                    os = shell.os,
                    onOpenInApp = { id ->
                        val main = shell.openMain()
                        main.filesMode = false
                        main.openNote = id.value
                        main.requestFront()
                        shell.quickNoteController.reset()
                    },
                    onRequestClose = {
                        shell.quickNoteController.reset()
                        shell.close(w)
                    },
                )
            },
        )
        is WindowKind.TextDocument -> {
            val session = shell.textDocSessions[kind.docId]
            if (session != null) {
                LaunchedEffect(session.windowTitle) { w.title = session.windowTitle }
                LaunchedEffect(session) { w.closeInterceptor = { onCanClose -> session.requestClose(onCanClose) } }
                TextDocWindowContent(
                    session = session,
                    registry = shell.registry,
                    os = shell.os,
                    onOpenUrl = { url -> runCatching { Desktop.getDesktop().browse(URI(url)) } },
                    onCloseWindow = { shell.requestCloseWindow(w) },
                )
            }
        }
        is WindowKind.FileViewer -> {
            val file by produceState<LibraryFile?>(initialValue = null, key1 = kind.fileId) {
                value = g.filesRepository.getFile(FileId(kind.fileId))
            }
            FileViewerPane(
                c = shell.filesController,
                file = file,
                onClose = { shell.requestCloseWindow(w) },
            )
        }
        WindowKind.Onboarding -> {
            val machine = remember { OnboardingStateMachine(g.onboardingStore) }
            var dropFeedback by remember { mutableStateOf<DropFeedback>(DropFeedback.None) }
            fun runOnboardingImport(refs: List<org.samesame.notes.platform.api.FileRef>) {
                if (refs.isEmpty()) return
                scope.launch {
                    machine.updateImport(OnboardingImportStatus(running = true, done = 0, total = refs.size))
                    val report = g.noteFileImporter.importNotes(refs, null)
                    machine.updateImport(
                        OnboardingImportStatus(
                            running = false,
                            done = refs.size,
                            total = refs.size,
                            imported = report.created.size,
                            failed = report.failed,
                        ),
                    )
                }
            }
            @OptIn(ExperimentalComposeUiApi::class)
            val onboardingDropTarget = remember(g.fileDragAndDrop) {
                object : DragAndDropTarget {
                    private fun update(e: DragAndDropEvent) {
                        val t = e.awtTransferable
                        if (!g.fileDragAndDrop.carriesFiles(t)) {
                            dropFeedback = DropFeedback.None
                            return
                        }
                        val count = runCatching { g.fileDragAndDrop.filesIn(t) }.getOrNull()?.size
                        dropFeedback = DropFeedback.Accept(if (count != null && count > 0) "Import $count file(s)" else "Import files")
                    }
                    override fun onEntered(event: DragAndDropEvent) = update(event)
                    override fun onChanged(event: DragAndDropEvent) = update(event)
                    override fun onExited(event: DragAndDropEvent) { dropFeedback = DropFeedback.None }
                    override fun onEnded(event: DragAndDropEvent) { dropFeedback = DropFeedback.None }
                    override fun onDrop(event: DragAndDropEvent): Boolean {
                        dropFeedback = DropFeedback.None
                        val refs = g.fileDragAndDrop.filesIn(event.awtTransferable).orEmpty()
                        if (refs.isEmpty()) return false
                        runOnboardingImport(refs)
                        return true
                    }
                }
            }
            @OptIn(ExperimentalComposeUiApi::class)
            Box(
                Modifier.fillMaxSize().dragAndDropTarget(
                    shouldStartDragAndDrop = { e -> g.fileDragAndDrop.carriesFiles(e.awtTransferable) },
                    target = onboardingDropTarget,
                ),
            ) {
                OnboardingWindowContent(
                    machine = machine,
                    desktopSettings = shell.desktopSettings,
                    hotkeyAvailability = g.globalHotkeys.availability(),
                    onUpdateDesktop = shell::updateDesktopSettings,
                    onChooseFiles = {
                        val picked = g.desktopFiles.chooseFiles("Choose files", listOf("ssnote", "sdocx", "pdf", "md", "txt"))
                        runOnboardingImport(picked)
                    },
                    onChooseFolder = {
                        val dir = g.desktopFiles.chooseDirectory("Choose folder")
                        val refs = dir?.walkTopDown()?.filter { it.isFile }?.map { it.toFileRef() }?.toList().orEmpty()
                        runOnboardingImport(refs)
                    },
                    onDone = {
                        shell.close(w)
                        shell.openMain().requestFront()
                    },
                    dropOverlay = { DropTargetOverlay(dropFeedback) },
                )
            }
        }
    }
}
