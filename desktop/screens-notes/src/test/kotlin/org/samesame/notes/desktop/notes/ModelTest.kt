package org.samesame.notes.desktop.notes

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.core.commands.Key
import org.samesame.notes.core.designsystem.interaction.ItemPointerAction
import org.samesame.notes.core.model.FolderId
import org.samesame.notes.core.model.NoteId
import org.samesame.notes.desktop.notes.model.DragPayload
import org.samesame.notes.desktop.notes.model.DropPlan
import org.samesame.notes.desktop.notes.model.DropRouting
import org.samesame.notes.desktop.notes.model.DropSpot
import org.samesame.notes.desktop.notes.model.GridNavigation
import org.samesame.notes.desktop.notes.model.GridSection
import org.samesame.notes.desktop.notes.model.ItemKey
import org.samesame.notes.desktop.notes.model.ItemOutcome
import org.samesame.notes.desktop.notes.model.ListKey
import org.samesame.notes.desktop.notes.model.NavMove
import org.samesame.notes.desktop.notes.model.NotesMenuAction
import org.samesame.notes.desktop.notes.model.NotesMenus
import org.samesame.notes.desktop.notes.model.RefuseReason
import org.samesame.notes.desktop.notes.model.SelectionContext
import org.samesame.notes.desktop.notes.model.SelectionRules
import org.samesame.notes.desktop.notes.model.TypeAhead
import org.samesame.notes.desktop.notes.model.listKeyOf
import org.samesame.notes.feature.notes.SelectionCounts

class GridNavigationTest {
    // 5 folder cards in rows of 4, then 7 notes in rows of 3.
    private val sections = listOf(GridSection(5, 4), GridSection(7, 3))

    @Test fun leftRightStepInOrderAcrossSections() {
        assertThat(GridNavigation.move(4, NavMove.Right, sections)).isEqualTo(5)
        assertThat(GridNavigation.move(5, NavMove.Left, sections)).isEqualTo(4)
        assertThat(GridNavigation.move(0, NavMove.Left, sections)).isEqualTo(0)
        assertThat(GridNavigation.move(11, NavMove.Right, sections)).isEqualTo(11)
    }

    @Test fun upDownKeepTheColumnClampedToShortRows() {
        assertThat(GridNavigation.move(2, NavMove.Down, sections)).isEqualTo(4) // row 2 of folders has 1 card
        assertThat(GridNavigation.move(4, NavMove.Down, sections)).isEqualTo(5) // into the notes, column 0
        assertThat(GridNavigation.move(6, NavMove.Down, sections)).isEqualTo(9)
        assertThat(GridNavigation.move(9, NavMove.Down, sections)).isEqualTo(11) // last row has 1 note
        assertThat(GridNavigation.move(11, NavMove.Down, sections)).isEqualTo(11)
        assertThat(GridNavigation.move(7, NavMove.Up, sections)).isEqualTo(4) // back into the folders' last row
        assertThat(GridNavigation.move(1, NavMove.Up, sections)).isEqualTo(1)
    }

    @Test fun homeEndPagesAndNoFocus() {
        assertThat(GridNavigation.move(7, NavMove.Home, sections)).isEqualTo(0)
        assertThat(GridNavigation.move(0, NavMove.End, sections)).isEqualTo(11)
        assertThat(GridNavigation.move(-1, NavMove.Down, sections)).isEqualTo(0)
        assertThat(GridNavigation.move(-1, NavMove.End, sections)).isEqualTo(11)
        assertThat(GridNavigation.move(5, NavMove.PageDown, sections, pageRows = 2)).isEqualTo(11)
        assertThat(GridNavigation.move(5, NavMove.PageDown, sections, pageRows = 9)).isEqualTo(11)
        assertThat(GridNavigation.move(11, NavMove.PageUp, sections, pageRows = 9)).isEqualTo(0)
        assertThat(GridNavigation.move(0, NavMove.Down, emptyList())).isEqualTo(-1)
    }
}

class TypeAheadTest {
    private val labels = listOf("Alpha", "beta", "Meeting notes", "memo", "Monday", "Zed")

    @Test fun prefixBuildsWithinTheTimeout() {
        val t = TypeAhead(800)
        assertThat(t.type('m', 0, labels, -1)).isEqualTo(2)
        assertThat(t.type('e', 100, labels, 2)).isEqualTo(2) // "me" still matches Meeting
        assertThat(t.type('m', 200, labels, 2)).isEqualTo(3) // "mem" -> memo
    }

    @Test fun sameLetterCyclesAndTimeoutRestarts() {
        val t = TypeAhead(800)
        assertThat(t.type('m', 0, labels, -1)).isEqualTo(2)
        assertThat(t.type('m', 100, labels, 2)).isEqualTo(3)
        assertThat(t.type('m', 200, labels, 3)).isEqualTo(4)
        assertThat(t.type('m', 300, labels, 4)).isEqualTo(2) // wraps
        assertThat(t.type('z', 2000, labels, 2)).isEqualTo(5)
        assertThat(t.prefix).isEqualTo("z")
        assertThat(t.type('q', 2100, labels, 5)).isNull()
    }
}

class SelectionRulesTest {
    private val n = (1..4).map { ItemKey.OfNote(NoteId("n$it")) }
    private val f = ItemKey.OfFolder(FolderId("f"))
    private val keys = listOf(f) + n

    private fun ctx(selecting: Boolean = false, selected: Set<ItemKey> = emptySet(), anchor: ItemKey? = null, trash: Boolean = false) =
        SelectionContext(keys, selecting, selected, anchor, trash)

    @Test fun clickOpensOrTogglesLikeAndroid() {
        assertThat(SelectionRules.onPointer(ItemPointerAction.Click, n[0], ctx())).isEqualTo(ItemOutcome.Open(n[0]))
        assertThat(SelectionRules.onPointer(ItemPointerAction.Click, n[0], ctx(selecting = true))).isEqualTo(ItemOutcome.Toggle(n[0]))
        // Recycle bin: a tap selects, a trashed folder explains itself.
        assertThat(SelectionRules.onPointer(ItemPointerAction.Click, n[0], ctx(trash = true))).isEqualTo(ItemOutcome.Select(setOf(n[0]), n[0]))
        assertThat(SelectionRules.onPointer(ItemPointerAction.Click, f, ctx(trash = true))).isEqualTo(ItemOutcome.TrashFolderTap)
    }

    @Test fun doubleClickOpensANoteWindow() {
        assertThat(SelectionRules.onPointer(ItemPointerAction.DoubleClick, n[1], ctx())).isEqualTo(ItemOutcome.OpenInWindow(n[1]))
        assertThat(SelectionRules.onPointer(ItemPointerAction.DoubleClick, f, ctx())).isEqualTo(ItemOutcome.Open(f))
    }

    @Test fun primaryShiftAndRightClick() {
        assertThat(SelectionRules.onPointer(ItemPointerAction.ToggleSelect, n[1], ctx())).isEqualTo(ItemOutcome.Select(setOf(n[1]), n[1]))
        assertThat(SelectionRules.onPointer(ItemPointerAction.ToggleSelect, n[1], ctx(selecting = true))).isEqualTo(ItemOutcome.Toggle(n[1]))
        val range = SelectionRules.onPointer(ItemPointerAction.RangeSelect, n[3], ctx(selecting = true, anchor = n[0])) as ItemOutcome.Select
        assertThat(range.keys).containsExactly(n[0], n[1], n[2], n[3]).inOrder()
        assertThat(range.anchor).isEqualTo(n[0])
        // Range back past the anchor, folders included.
        assertThat((SelectionRules.onPointer(ItemPointerAction.RangeSelect, f, ctx(anchor = n[1])) as ItemOutcome.Select).keys).containsExactly(f, n[0], n[1])
        assertThat(SelectionRules.onPointer(ItemPointerAction.ContextMenu, n[2], ctx(selecting = true, selected = setOf(n[0], n[2]))))
            .isEqualTo(ItemOutcome.Menu(setOf(n[0], n[2]), reselect = false))
        assertThat(SelectionRules.onPointer(ItemPointerAction.ContextMenu, n[3], ctx(selecting = true, selected = setOf(n[0]))))
            .isEqualTo(ItemOutcome.Menu(setOf(n[3]), reselect = true))
        assertThat(SelectionRules.onPointer(ItemPointerAction.LongPress, n[0], ctx())).isEqualTo(ItemOutcome.Select(setOf(n[0]), n[0]))
    }

    @Test fun shiftArrowExtendsFromTheAnchor() {
        val (sel, anchor) = SelectionRules.extend(keys, anchor = null, from = n[1], to = n[3])
        assertThat(anchor).isEqualTo(n[1])
        assertThat(sel).containsExactly(n[1], n[2], n[3])
        assertThat(SelectionRules.extend(keys, n[1], n[3], n[0]).first).containsExactly(n[0], n[1])
    }
}

class ListKeysTest {
    @Test fun mapsTheListKeys() {
        assertThat(listKeyOf(Key.Down, shift = false, primary = false, alt = false, typed = null)).isEqualTo(ListKey.Move(NavMove.Down, false))
        assertThat(listKeyOf(Key.Up, shift = true, primary = false, alt = false, typed = null)).isEqualTo(ListKey.Move(NavMove.Up, true))
        assertThat(listKeyOf(Key.PageDown, false, false, false, null)).isEqualTo(ListKey.Move(NavMove.PageDown, false))
        assertThat(listKeyOf(Key.Enter, false, false, false, null)).isEqualTo(ListKey.Open)
        assertThat(listKeyOf(Key.Space, false, false, false, ' ')).isEqualTo(ListKey.ToggleFocused)
        assertThat(listKeyOf(Key.Escape, false, false, false, null)).isEqualTo(ListKey.LeaveSelection)
        assertThat(listKeyOf(Key.M, false, false, false, 'm')).isEqualTo(ListKey.Type('m'))
        assertThat(listKeyOf(Key.M, true, false, false, 'M')).isEqualTo(ListKey.Type('M'))
    }

    @Test fun shortcutsAreNotListKeys() {
        assertThat(listKeyOf(Key.A, false, primary = true, alt = false, typed = 'a')).isNull()
        assertThat(listKeyOf(Key.Left, false, false, alt = true, typed = null)).isNull() // Alt+Left = Back
        assertThat(listKeyOf(Key.Slash, false, false, false, '/')).isNull() // "/" = Search notes (registry)
        assertThat(listKeyOf(Key.Delete, false, false, false, null)).isNull() // Delete = Move to Recycle bin (registry)
    }
}

class NotesMenusTest {
    private fun actions(groups: List<List<org.samesame.notes.desktop.notes.model.MenuRow>>) = groups.map { g -> g.map { it.action } }

    @Test fun oneUnlockedNote() {
        assertThat(actions(NotesMenus.itemMenu(SelectionCounts(notes = 1), isTrash = false, sideBySide = true))).isEqualTo(
            listOf(
                listOf(NotesMenuAction.Open, NotesMenuAction.OpenInNewWindow, NotesMenuAction.OpenSideBySide),
                listOf(NotesMenuAction.Move, NotesMenuAction.Share, NotesMenuAction.Delete),
                listOf(NotesMenuAction.Lock, NotesMenuAction.SaveAsFile, NotesMenuAction.Duplicate, NotesMenuAction.AddFavorite),
            ),
        )
    }

    @Test fun lockedMixedFavouritesAndMany() {
        // One locked note: Unlock, no Duplicate.
        assertThat(actions(NotesMenus.itemMenu(SelectionCounts(1, locked = 1), false, false)).last())
            .containsExactly(NotesMenuAction.Unlock, NotesMenuAction.SaveAsFile, NotesMenuAction.AddFavorite).inOrder()
        // Mixed locked/unlocked: Lock, no Duplicate; two notes: no Open group.
        val mixed = actions(NotesMenus.itemMenu(SelectionCounts(2, locked = 1), false, false))
        assertThat(mixed.first()).containsExactly(NotesMenuAction.Move, NotesMenuAction.Share, NotesMenuAction.Delete).inOrder()
        assertThat(mixed.last()).containsExactly(NotesMenuAction.Lock, NotesMenuAction.SaveAsFile, NotesMenuAction.AddFavorite).inOrder()
        // All favourites: Remove from favourites.
        assertThat(actions(NotesMenus.itemMenu(SelectionCounts(2, favorites = 2), false, false)).last()).contains(NotesMenuAction.RemoveFavorite)
    }

    @Test fun folderSelectionAndRecycleBin() {
        val withFolder = NotesMenus.itemMenu(SelectionCounts(notes = 0, folders = 1), false, false)
        assertThat(actions(withFolder)).isEqualTo(listOf(listOf(NotesMenuAction.Move, NotesMenuAction.Delete)))
        assertThat(withFolder.single().first().enabled).isFalse()
        assertThat(actions(NotesMenus.itemMenu(SelectionCounts(notes = 3), isTrash = true, sideBySide = true)))
            .isEqualTo(listOf(listOf(NotesMenuAction.Restore, NotesMenuAction.DeleteForever)))
    }

    @Test fun folderAndOverflowMenus() {
        assertThat(actions(NotesMenus.folderMenu())).isEqualTo(
            listOf(listOf(NotesMenuAction.NewNoteInFolder), listOf(NotesMenuAction.CreateSubfolder, NotesMenuAction.RenameFolder, NotesMenuAction.DeleteFolder)),
        )
        assertThat(NotesMenus.folderMenu(canNest = false)[1][0].enabled).isFalse()
        assertThat(NotesMenus.overflow(false).map { it.action })
            .containsExactly(NotesMenuAction.NewMarkdownNote, NotesMenuAction.Edit, NotesMenuAction.View, NotesMenuAction.PinFavourites).inOrder()
        assertThat(NotesMenus.overflow(true).map { it.action }).containsExactly(NotesMenuAction.Empty)
    }
}

class DropRoutingTest {
    private val work = FolderId("work")
    private val a = NoteId("a")

    @Test fun notesOnAFolderMove() {
        assertThat(DropRouting.plan(DragPayload.Notes(listOf(a)), DropSpot.Folder(work))).isEqualTo(DropPlan.MoveNotes(listOf(a), work))
        // Already there, or dropped back on the list: nothing to do.
        assertThat(DropRouting.plan(DragPayload.Notes(listOf(a)), DropSpot.Folder(work)) { work }).isEqualTo(DropPlan.Refuse(RefuseReason.SameFolder))
        assertThat(DropRouting.plan(DragPayload.Notes(listOf(a)), DropSpot.List(null))).isEqualTo(DropPlan.Refuse(RefuseReason.SameFolder))
    }

    @Test fun osFilesSplitByKind() {
        val names = listOf("a.ssnote", "b.SDOCX", "c.pdf", "d.png", "e.jpg", "f.md", "g.exe")
        val plan = DropRouting.plan(DragPayload.Files(names), DropSpot.List(work)) as DropPlan.Import
        assertThat(plan.folder).isEqualTo(work)
        assertThat(plan.notes).containsExactly(0, 1)
        assertThat(plan.pdfs).containsExactly(2)
        assertThat(plan.images).containsExactly(3, 4)
        assertThat(plan.texts).containsExactly(5)
        assertThat(plan.textsAsNotes).isFalse()
        assertThat(plan.skipped).isEqualTo(1)
        // On a folder, text files import as notes into it; Alt-drop imports too.
        assertThat((DropRouting.plan(DragPayload.Files(listOf("x.txt")), DropSpot.Folder(work)) as DropPlan.Import).textsAsNotes).isTrue()
        assertThat((DropRouting.plan(DragPayload.Files(listOf("x.txt"), alt = true), DropSpot.List(null)) as DropPlan.Import).textsAsNotes).isTrue()
    }

    @Test fun refusals() {
        assertThat(DropRouting.plan(DragPayload.Files(listOf("x.exe")), DropSpot.List(null))).isEqualTo(DropPlan.Refuse(RefuseReason.NothingSupported))
        assertThat(DropRouting.plan(DragPayload.Files(listOf("x.pdf")), DropSpot.List(null, isTrash = true))).isEqualTo(DropPlan.Refuse(RefuseReason.InTrash))
        assertThat(DropRouting.plan(DragPayload.Folder(work), DropSpot.Folder(FolderId("other")))).isEqualTo(DropPlan.Refuse(RefuseReason.FolderMoveUnsupported))
        assertThat(DropRouting.plan(DragPayload.Folder(work), DropSpot.Folder(work))).isEqualTo(DropPlan.Refuse(RefuseReason.SameFolder))
    }
}
