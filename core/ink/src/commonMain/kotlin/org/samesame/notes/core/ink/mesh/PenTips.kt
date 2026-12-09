package org.samesame.notes.core.ink.mesh

import org.samesame.notes.core.ink.PenKeys
import org.samesame.notes.core.model.PenType

/**
 * A pen family's tip and behaviours, as plain numbers the common [StrokeMesher] can use without androidx.ink. The
 * values are the ones `PenFamilies` (jvmSharedMain) builds its `BrushFamily` from; `PenTipsParityTest` (desktopTest)
 * checks the tip shapes against the real families, so a retuned brush fails until this table follows.
 *
 * Ranges are "multiplier at the source's low end to multiplier at its high end", like androidx.ink's `TargetNode`.
 */
data class PenTip(
    /** Tip width and height as a share of the brush size. */
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    /** 0 = sharp rectangle corners, 1 = fully round (circle or stadium). */
    val cornerRounding: Float = 1f,
    val rotationDegrees: Float = 0f,
    /** Size multiplier at pressure 0 and 1; null = no pressure behaviour (or a fixed-size preset). */
    val pressureSize: ClosedFloatingPointRange<Float>? = null,
    /** Opacity multiplier at pressure 0 and 1 (pencil). */
    val pressureOpacity: ClosedFloatingPointRange<Float>? = null,
    /** Fountain: speed 0..[speedFullBrushSizesPerSecond] brush sizes per second thins the line to [speedThinning]. */
    val speedThinning: Float? = null,
    val speedFullBrushSizesPerSecond: Float = 25f,
    /** Distance (brush sizes) over which the speed is smoothed. */
    val speedDampingBrushSizes: Float = 0.5f,
    /** Brush: size multiplier at both ends, growing to 1 over [taperBrushSizes]. */
    val taperFrom: Float? = null,
    val taperBrushSizes: Float = 3f,
    /** Pencil grain (the shared `GrainTexture`, tiled every [grainSizePu] page units). */
    val grain: Boolean = false,
    val grainSizePu: Float = 24f,
)

object PenTips {
    /** Tip for a stored family key; unknown keys fall back to the pressure pen, like `PenBrushes.familyForKey`. */
    fun forKey(key: String): PenTip {
        if (key == PenKeys.ROUND_MARKER_KEY) return ROUND_MARKER
        val (type, pressure) = PenKeys.parse(key) ?: (PenType.Pen to true)
        return of(type, pressure)
    }

    fun of(type: PenType, pressure: Boolean): PenTip = when (type) {
        PenType.Fountain -> PenTip(pressureSize = if (pressure) 0.35f..1f else null, speedThinning = 0.85f)
        PenType.Calligraphy -> PenTip(
            scaleY = 0.25f, cornerRounding = 0f, rotationDegrees = 45f,
            pressureSize = if (pressure) 0.75f..1f else null,
        )
        PenType.Pen -> PenTip(pressureSize = if (pressure) 0.85f..1f else null)
        PenType.Pencil -> PenTip(
            pressureSize = if (pressure) 0.6f..1f else null,
            pressureOpacity = if (pressure) 0.55f..1f else null,
            grain = true,
        )
        PenType.Brush -> PenTip(pressureSize = if (pressure) 0.1f..1f else null, taperFrom = 0.2f)
        PenType.Highlighter -> HIGHLIGHTER
    }

    /** Flat rectangular marker tip (alpha comes from `PenType.Highlighter.fixedAlpha` in the stored colour). */
    val HIGHLIGHTER = PenTip(scaleX = 0.5f, scaleY = 1f, cornerRounding = 0f)

    /** Round marker tip of the highlighter panel. */
    val ROUND_MARKER = PenTip()
}
