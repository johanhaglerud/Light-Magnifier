package se.lightmagnifier.tool

internal data class PreviewCrop(val scaleX: Float, val scaleY: Float)

internal fun centerCrop(frameAspect: Float, viewAspect: Float) = PreviewCrop(
    maxOf(1f, frameAspect / viewAspect),
    maxOf(1f, viewAspect / frameAspect),
)

/** Owned by the camera worker. Each slot is reused until the camera closes. */
internal class SharpFrames(val width: Int, val height: Int) {
    private class Frame(capacity: Int) {
        val bytes = ByteArray(capacity)
        var time: Long? = null
    }

    private val slots = Array(4) { Frame(width * height * 3 / 2) }
    private var next = 0

    fun add(bytes: ByteArray, time: Long) {
        val frame = slots[next]
        if (bytes.size < frame.bytes.size) return
        bytes.copyInto(frame.bytes, endIndex = frame.bytes.size)
        frame.time = time
        next = (next + 1) % slots.size
    }

    fun best(now: Long, zoom: Float, viewAspectInSensorAxes: Float): ByteArray? {
        val crop = centerCrop(width.toFloat() / height, viewAspectInSensorAxes)
        val halfWidth = (width * .28f / (zoom * crop.scaleX)).toInt().coerceIn(2, width / 2 - 1)
        val halfHeight = (height * .28f / (zoom * crop.scaleY)).toInt().coerceIn(2, height / 2 - 1)
        var best: Frame? = null
        var bestScore = Double.NEGATIVE_INFINITY
        var bestTime = Long.MIN_VALUE
        for (frame in slots) {
            val time = frame.time ?: continue
            if (now - time !in 0L..400L) continue
            val score = sharpness(frame.bytes, halfWidth, halfHeight)
            if (score > bestScore || (score == bestScore && time > bestTime)) {
                best = frame
                bestScore = score
                bestTime = time
            }
        }
        return best?.bytes
    }

    private fun sharpness(bytes: ByteArray, halfWidth: Int, halfHeight: Int): Double {
        var sum = 0L
        var squared = 0L
        var count = 0
        fun luma(index: Int) = bytes[index].toInt() and 255
        val top = height / 2 - halfHeight
        for (y in top until height / 2 + halfHeight step 4) {
            // Stagger the sampling grid so fine repeating print does not disappear between samples.
            val left = width / 2 - halfWidth + ((y - top) / 4) % 4
            for (x in left until width / 2 + halfWidth step 4) {
                val p = y * width + x
                val edge = 4 * luma(p) - luma(p - 1) - luma(p + 1) - luma(p - width) - luma(p + width)
                sum += edge
                squared += edge * edge
                count++
            }
        }
        val mean = sum.toDouble() / count
        return squared.toDouble() / count - mean * mean
    }
}
