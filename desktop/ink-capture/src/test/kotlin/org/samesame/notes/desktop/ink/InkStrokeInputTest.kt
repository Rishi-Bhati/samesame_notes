package org.samesame.notes.desktop.ink

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.StrokeInput
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.samesame.notes.desktop.editor.api.InkSource

class InkStrokeInputTest {
    private val clock = FakeClock()

    @Test
    fun mouseCarriesNoPressureAndMouseToolType() {
        val input = InkStrokeInput(InkSource.Mouse, clock::now)
        input.begin(10f, 20f)
        clock.advance(16)
        input.add(12f, 22f, pressure = 0.7f)

        assertThat(input.size).isEqualTo(2)
        assertThat(input.toolType).isEqualTo(InputToolType.MOUSE)
        val first = input.inputs.get(0)
        val second = input.inputs.get(1)
        assertThat(first.x).isEqualTo(10f)
        assertThat(first.y).isEqualTo(20f)
        assertThat(first.elapsedTimeMillis).isEqualTo(0L)
        assertThat(second.elapsedTimeMillis).isEqualTo(16L)
        // Mouse/finger pressure is always the Android no-pressure value, even if the platform reports one.
        assertThat(first.hasPressure).isFalse()
        assertThat(second.hasPressure).isFalse()
        assertThat(second.pressure).isEqualTo(StrokeInput.NO_PRESSURE)
        assertThat(second.hasTilt).isFalse()
        assertThat(second.hasOrientation).isFalse()
    }

    @Test
    fun stylusKeepsPressureTiltAndOrientation() {
        val input = InkStrokeInput(InkSource.Pen, clock::now)
        input.begin(1f, 2f, pressure = 0.25f, tiltRadians = 0.4f, orientationRadians = 1.2f)
        clock.advance(8)
        input.add(3f, 4f, pressure = 1.4f, tiltRadians = 0.5f, orientationRadians = 2f)

        val second = input.inputs.get(1)
        assertThat(input.toolType).isEqualTo(InputToolType.STYLUS)
        assertThat(second.hasPressure).isTrue()
        assertThat(second.pressure).isEqualTo(1f) // clamped like Android
        assertThat(second.hasTilt).isTrue()
        assertThat(second.tiltRadians).isEqualTo(0.5f)
        assertThat(second.hasOrientation).isTrue()
        assertThat(second.orientationRadians).isEqualTo(2f)
    }

    @Test
    fun exactDuplicateSamplesAreDropped() {
        val input = InkStrokeInput(InkSource.Touch, clock::now)
        input.begin(5f, 6f)
        // Same point, same time, same pressure: an exact duplicate.
        assertThat(input.add(5f, 6f)).isNull()
        assertThat(input.size).isEqualTo(1)
        // A later event at the same point is a valid new sample (its time differs).
        clock.advance(4)
        assertThat(input.add(5f, 6f)).isNotNull()
        assertThat(input.size).isEqualTo(2)
    }

    @Test
    fun elapsedTimeNeverGoesBackwards() {
        val input = InkStrokeInput(InkSource.Mouse, clock::now)
        input.begin(0f, 0f)
        clock.advance(20)
        input.add(1f, 0f)
        clock.advance(-30) // a coarse or non-monotonic platform clock
        input.add(2f, 0f)
        assertThat(input.inputs.get(1).elapsedTimeMillis).isEqualTo(20L)
        assertThat(input.inputs.get(2).elapsedTimeMillis).isEqualTo(20L)
    }

    @Test
    fun replayTimesAreExplicit() {
        val input = InkStrokeInput(InkSource.Pen)
        input.beginAt(5L, 0f, 0f, pressure = 0.5f)
        input.addAt(21L, 9f, 9f, pressure = 0.5f)
        assertThat(input.inputs.get(0).elapsedTimeMillis).isEqualTo(5L)
        assertThat(input.inputs.get(1).elapsedTimeMillis).isEqualTo(21L)
    }
}
