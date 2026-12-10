package org.samesame.notes.core.ink.mesh

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.samesame.notes.core.ink.AndroidxInkSupport
import org.samesame.notes.core.ink.PenBrushes
import org.samesame.notes.core.ink.PenKeys
import org.samesame.notes.core.model.PenType

/**
 * The common mesher's tip table ([PenTips]) against the androidx.ink brush families the phone and the desktop draw
 * with: same tip shape, rotation and grain texture per stored key, so a retuned `PenFamilies` fails here until the
 * web follows.
 */
class PenTipsParityTest {
    private fun keys(): List<String> = PenType.entries.flatMap { t ->
        listOf(PenKeys.keyOf(t, true), PenKeys.keyOf(t, false))
    } + PenKeys.ROUND_MARKER_KEY

    @Test
    fun tipShapesMatchTheBrushFamilies() {
        assumeTrue("libink not loadable on this host", AndroidxInkSupport().isAvailable)
        for (key in keys()) {
            val family = PenBrushes.familyForKey(key)
            val coat = family.coats.single()
            val tip = coat.tip
            val common = PenTips.forKey(key)
            assertWithMessage("$key scaleX").that(common.scaleX).isEqualTo(tip.scaleX)
            assertWithMessage("$key scaleY").that(common.scaleY).isEqualTo(tip.scaleY)
            assertWithMessage("$key rounding").that(common.cornerRounding).isEqualTo(tip.cornerRounding)
            assertWithMessage("$key rotation").that(common.rotationDegrees).isEqualTo(tip.rotationDegrees)
            val pressureBehaviours = tip.behaviors.size
            val expected = listOfNotNull(common.pressureSize, common.pressureOpacity, common.speedThinning).size +
                (if (common.taperFrom != null) 2 else 0)
            assertWithMessage("$key behaviours").that(pressureBehaviours).isEqualTo(expected)
            val grain = coat.paintPreferences.any { p -> p.textureLayers.isNotEmpty() }
            assertWithMessage("$key grain").that(common.grain).isEqualTo(grain)
        }
    }
}
