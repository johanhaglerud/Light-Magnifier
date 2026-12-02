package se.lightmagnifier.tool

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class FrozenViewportTest {
    private val viewport = IntSize(400, 400)
    private val image = IntSize(400, 600)

    @Test
    fun baseZoomCanRevealTheCroppedEdges() {
        val bounds = frozenBounds(viewport, image, 1f)

        assertEquals(Offset(0f, 60f), bounds.clamp(Offset(60f, 60f)))
        assertEquals(Offset(0f, -100f), bounds.clamp(Offset(500f, -500f)))
    }

    @Test
    fun magnificationAllowsDragOnBothAxesAndZoomingOutClampsAgain() {
        val pan = frozenBounds(viewport, image, 2f).clamp(Offset(-500f, 500f))

        assertEquals(Offset(-200f, 400f), pan)
        assertEquals(Offset(0f, 100f), frozenBounds(viewport, image, 1f).clamp(pan))
    }
}
