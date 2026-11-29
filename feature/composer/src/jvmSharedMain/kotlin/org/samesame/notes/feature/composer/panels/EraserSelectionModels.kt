package org.samesame.notes.feature.composer.panels

/** What the eraser and selection-mode panels show and edit (shared with the desktop; the panels are per platform). */
enum class EraserMode { Stroke, Area }
enum class SelectionShape { Lasso, Rectangle }

data class EraserPanelModel(val mode: EraserMode = EraserMode.Stroke, val highlighterOnly: Boolean = false, val size: Int = 1)
data class SelectionPanelModel(val shape: SelectionShape = SelectionShape.Lasso, val includePartial: Boolean = true)
