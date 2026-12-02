package se.lightmagnifier.tool

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

internal class FrozenBounds(
    val width: Float,
    val height: Float,
    private val viewport: IntSize,
) {
    fun clamp(pan: Offset): Offset {
        val xLimit = ((width - viewport.width) / 2f).coerceAtLeast(0f)
        val yLimit = ((height - viewport.height) / 2f).coerceAtLeast(0f)
        return Offset(
            if (xLimit == 0f) 0f else pan.x.coerceIn(-xLimit, xLimit),
            if (yLimit == 0f) 0f else pan.y.coerceIn(-yLimit, yLimit),
        )
    }
}

internal fun frozenBounds(viewport: IntSize, image: IntSize, zoom: Float): FrozenBounds {
    val scale = maxOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height) * zoom
    return FrozenBounds(image.width * scale, image.height * scale, viewport)
}
