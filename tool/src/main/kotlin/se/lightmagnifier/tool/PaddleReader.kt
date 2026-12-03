package se.lightmagnifier.tool

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import com.thelightphone.sdk.SealedLightContext
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class ReadingKind { Title, Heading, Paragraph, Table, Caption }

internal data class ReadingBlock(val kind: ReadingKind, val lines: List<String>)

private enum class InputKind { Layout, Detection, Recognition }

private data class PositionedBlock(val block: ReadingBlock, val region: PageRegion)

private data class PageRegion(
    val label: Int,
    val score: Float,
    val query: Int,
    val points: FloatArray,
) {
    val left = (0..3).minOf { points[it * 2] }
    val right = (0..3).maxOf { points[it * 2] }
    val top = (0..3).minOf { points[it * 2 + 1] }
    val bottom = (0..3).maxOf { points[it * 2 + 1] }
    val area = (right - left) * (bottom - top)
    val kind = when (label) {
        6 -> ReadingKind.Title
        17 -> ReadingKind.Heading
        7, 8, 10, 12, 24 -> ReadingKind.Caption
        21 -> ReadingKind.Table
        else -> ReadingKind.Paragraph
    }
}

internal class PaddleReader(private val context: SealedLightContext) {
    private val lock = Mutex()

    suspend fun read(image: Bitmap): List<ReadingBlock> = withContext(Dispatchers.IO) {
        lock.withLock {
            val environment = OrtEnvironment.getEnvironment()
            val characters = listOf("") + context.readAsset("ocr/characters.txt").decodeToString()
                .split('\n').dropLast(1) + " "
            val result = session(environment, "layout").use { layout ->
                pageRegions(environment, layout, image)
            }
            ensureActive()
            session(environment, "det").use { detector ->
                session(environment, "rec").use { recognizer ->
                    if (result.isEmpty()) {
                        val lines = readRegion(environment, detector, recognizer, image, characters, false)
                        lines.takeIf { it.isNotEmpty() }?.let { listOf(ReadingBlock(ReadingKind.Paragraph, it)) }.orEmpty()
                    } else {
                        val recognized = result.mapNotNull { region ->
                            ensureActive()
                            val crop = rectify(image, region)
                            val lines = try {
                                readRegion(environment, detector, recognizer, crop, characters, region.kind == ReadingKind.Table)
                            } finally {
                                if (crop !== image) crop.recycle()
                            }
                            lines.takeIf { it.isNotEmpty() }
                                ?.let { PositionedBlock(ReadingBlock(region.kind, it), region) }
                        }
                        recoverUncoveredText(environment, detector, recognizer, image, characters, recognized)
                    }
                }
            }
        }
    }

    private fun session(environment: OrtEnvironment, name: String): OrtSession {
        val dir = File(context.filesDir, "paddle-layout-v4-ocr-v6").apply { mkdirs() }
        val model = File(dir, "$name.onnx")
        if (!model.isFile) {
            val temp = File.createTempFile(name, ".part", dir)
            try {
                temp.outputStream().buffered().use { output ->
                    val parts = context.readAsset("ocr/$name.parts").decodeToString().lineSequence()
                    parts.filter { it.isNotBlank() }.forEach { part ->
                        output.write(context.readAsset("ocr/$part"))
                    }
                }
                check(temp.renameTo(model))
            } finally {
                temp.delete()
            }
        }
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(3)
            options.setInterOpNumThreads(1)
            environment.createSession(model.absolutePath, options)
        }
    }
}

private fun pageRegions(environment: OrtEnvironment, model: OrtSession, image: Bitmap): List<PageRegion> {
    val side = 800
    return imageTensor(environment, image, side, side, InputKind.Layout).use { pixels ->
        floats(environment, floatArrayOf(800f, 800f), 1, 2).use { shape ->
            floats(environment, floatArrayOf(800f / image.height, 800f / image.width), 1, 2).use { scale ->
                model.run(mapOf("image" to pixels, "im_shape" to shape, "scale_factor" to scale)).use { output ->
                    val boxes = (output[0] as OnnxTensor).floatBuffer
                    val count = (output[1] as OnnxTensor).intBuffer.get(0)
                    val queries = (output[2] as OnnxTensor).longBuffer
                    val relations = (output[3] as OnnxTensor).floatBuffer
                    val successors = (output[4] as OnnxTensor).floatBuffer
                    val xOffset = .5f * image.width / side
                    val yOffset = .5f * image.height / side
                    val candidates = (0 until count).mapNotNull { i ->
                        val label = boxes[i * 10].toInt()
                        val score = boxes[i * 10 + 1]
                        // Photos, decorations, diagrams and standalone page numbers don't belong in the reading view.
                        if (label !in TextLabels || score < .5f) return@mapNotNull null
                        val points = FloatArray(8) { p -> boxes[i * 10 + 2 + p] + if (p % 2 == 0) xOffset else yOffset }
                        PageRegion(label, score, queries[i].toInt(), points).takeIf { it.area > 36 }
                    }.sortedByDescending { it.score }
                    val kept = mutableListOf<PageRegion>()
                    for (candidate in candidates) {
                        if (kept.none {
                            it.query == candidate.query ||
                                overlap(it, candidate) > if (it.label == candidate.label) .6f else .98f
                        }) {
                            kept += candidate
                        }
                    }
                    val index = ReadingOrder.sort(kept.map { it.query }, relations, successors)
                    index.map { kept[it] }
                }
            }
        }
    }
}

private val TextLabels = setOf(0, 1, 2, 4, 6, 7, 8, 10, 12, 17, 18, 19, 21, 22, 23, 24)

private fun overlap(a: PageRegion, b: PageRegion): Float {
    val width = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f)
    val height = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
    val shared = width * height
    return shared / (a.area + b.area - shared)
}

private fun rectify(image: Bitmap, region: PageRegion): Bitmap {
    val points = (0..3).map { i ->
        region.points[i * 2].coerceIn(0f, image.width.toFloat()) to
            region.points[i * 2 + 1].coerceIn(0f, image.height.toFloat())
    }
    val topLeft = points.minBy { it.first + it.second }
    val topRight = points.maxBy { it.first - it.second }
    val bottomRight = points.maxBy { it.first + it.second }
    val bottomLeft = points.minBy { it.first - it.second }
    val ordered = listOf(topLeft, topRight, bottomRight, bottomLeft)
    fun edge(a: Pair<Float, Float>, b: Pair<Float, Float>) = hypot(a.first - b.first, a.second - b.second)
    val width = ceil(maxOf(edge(topLeft, topRight), edge(bottomLeft, bottomRight))).toInt().coerceAtLeast(1)
    val height = ceil(maxOf(edge(topLeft, bottomLeft), edge(topRight, bottomRight))).toInt().coerceAtLeast(1)
    val margin = 4f
    if (ordered.distinct().size == 4 && width >= 4 && height >= 4) {
        val source = ordered.flatMap { listOf(it.first, it.second) }.toFloatArray()
        val target = floatArrayOf(margin, margin, width + margin, margin,
            width + margin, height + margin, margin, height + margin)
        val transform = Matrix()
        if (transform.setPolyToPoly(source, 0, target, 0, 4)) {
            return Bitmap.createBitmap(width + 8, height + 8, Bitmap.Config.ARGB_8888).also { cropped ->
                android.graphics.Canvas(cropped).apply {
                    drawColor(android.graphics.Color.WHITE)
                    drawBitmap(image, transform, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                }
            }
        }
    }
    val left = region.left.toInt().coerceIn(0, image.width - 1)
    val top = region.top.toInt().coerceIn(0, image.height - 1)
    val right = ceil(region.right).toInt().coerceIn(left + 1, image.width)
    val bottom = ceil(region.bottom).toInt().coerceIn(top + 1, image.height)
    return Bitmap.createBitmap(image, left, top, right - left, bottom - top)
}

private suspend fun readRegion(
    environment: OrtEnvironment,
    detector: OrtSession,
    recognizer: OrtSession,
    image: Bitmap,
    characters: List<String>,
    table: Boolean,
): List<String> = textRows(detectText(environment, detector, image))
    .mapNotNull { row -> readRow(environment, recognizer, image, characters, row, table) }

private fun detectText(
    environment: OrtEnvironment,
    detector: OrtSession,
    image: Bitmap,
): List<Rect> {
    val scale = minOf(1f, 960f / maxOf(image.width, image.height))
    fun detectorSize(length: Int) = (length * scale / 32).roundToInt().coerceIn(1, 30) * 32
    val width = detectorSize(image.width)
    val height = detectorSize(image.height)
    return imageTensor(environment, image, width, height, InputKind.Detection).use { input ->
        detector.run(mapOf("x" to input)).use { output ->
            val mask = (output[0] as OnnxTensor).floatBuffer
            textBoxes(mask, width, height, image.width, image.height)
        }
    }
}

private suspend fun readRow(
    environment: OrtEnvironment,
    recognizer: OrtSession,
    image: Bitmap,
    characters: List<String>,
    row: List<Rect>,
    table: Boolean,
): String? {
    val text = row.mapNotNull { box ->
        kotlin.coroutines.coroutineContext.ensureActive()
        val piece = Bitmap.createBitmap(image, box.left, box.top, box.width(), box.height())
        try {
            recognizeLine(environment, recognizer, piece, characters).takeIf { it.isNotBlank() }
        } finally {
            if (piece !== image) piece.recycle()
        }
    }.joinToString(if (table) "  ·  " else " ")
    return text.takeIf { it.any(Char::isLetterOrDigit) }
}

// A region detector can miss a lone menu row or a sign caption. Recover text
// outside the regions that produced OCR results while keeping their column order.
private suspend fun recoverUncoveredText(
    environment: OrtEnvironment,
    detector: OrtSession,
    recognizer: OrtSession,
    image: Bitmap,
    characters: List<String>,
    recognized: List<PositionedBlock>,
): List<ReadingBlock> {
    kotlin.coroutines.coroutineContext.ensureActive()
    val orphanBoxes = detectText(environment, detector, image).filter { box ->
        recognized.none { (_, region) ->
            box.exactCenterX() in (region.left - 4f)..(region.right + 4f) &&
                box.exactCenterY() in (region.top - 4f)..(region.bottom + 4f)
        }
    }
    val extra = textRows(orphanBoxes).mapNotNull { row ->
        val text = readRow(environment, recognizer, image, characters, row, table = false)
            ?: return@mapNotNull null
        val left = row.minOf { it.left }
        val right = row.maxOf { it.right }
        val y = row.map { it.exactCenterY() }.average().toFloat()
        val anchor = recognized.indices.minByOrNull { index ->
            val region = recognized[index].region
            val dx = maxOf(0f, region.left - right, left - region.right)
            val dy = maxOf(0f, region.top - y, y - region.bottom)
            dx * 2 + dy
        }
        val position = anchor?.let { index ->
            val region = recognized[index].region
            index + if (y < (region.top + region.bottom) / 2f) -.5f else .5f
        } ?: 0f
        position to ReadingBlock(ReadingKind.Paragraph, listOf(text))
    }
    return (recognized.mapIndexed { index, item -> index.toFloat() to item.block } + extra)
        .sortedBy { it.first }.map { it.second }
}

private fun recognizeLine(environment: OrtEnvironment, model: OrtSession, image: Bitmap, characters: List<String>): String {
    val height = 48
    val width = ceil(height * image.width.toFloat() / image.height).toInt().coerceIn(16, 3200)
    return imageTensor(environment, image, width, height, InputKind.Recognition).use { input ->
        model.run(mapOf("x" to input)).use { output ->
            val tensor = output[0] as OnnxTensor
            val shape = tensor.info.shape
            val scores = tensor.floatBuffer
            val classes = shape[2].toInt()
            check(classes == characters.size)
            buildString {
                var previous = 0
                repeat(shape[1].toInt()) { row ->
                    val offset = row * classes
                    var best = 0
                    var score = scores[offset]
                    for (candidate in 1 until classes) {
                        val current = scores[offset + candidate]
                        if (current > score) {
                            best = candidate
                            score = current
                        }
                    }
                    if (best != 0 && best != previous) append(characters[best])
                    previous = best
                }
            }.trim()
        }
    }
}

private fun imageTensor(environment: OrtEnvironment, image: Bitmap, width: Int, height: Int, kind: InputKind): OnnxTensor {
    val resized = Bitmap.createScaledBitmap(image, width, height, true)
    val count = width * height
    val pixels = IntArray(count)
    try {
        resized.getPixels(pixels, 0, width, 0, 0, width, height)
    } finally {
        if (resized !== image) resized.recycle()
    }
    val data = FloatArray(count * 3)
    for (channel in 0..2) {
        val shift = if (kind == InputKind.Detection) 8 * channel else 16 - 8 * channel
        for (i in pixels.indices) {
            val value = ((pixels[i] shr shift) and 255) / 255f
            data[channel * count + i] = when (kind) {
                InputKind.Layout -> value
                InputKind.Detection -> (value - DetectionMean[channel]) / DetectionDeviation[channel]
                InputKind.Recognition -> (value - .5f) * 2f
            }
        }
    }
    return floats(environment, data, 1, 3, height.toLong(), width.toLong())
}

private val DetectionMean = floatArrayOf(.485f, .456f, .406f)
private val DetectionDeviation = floatArrayOf(.229f, .224f, .225f)

private fun floats(environment: OrtEnvironment, values: FloatArray, vararg shape: Long): OnnxTensor =
    OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape)
