@file:Suppress("DEPRECATION")

package se.lightmagnifier.tool

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.Camera
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal class CameraControl {
    internal var freezeFrame: ((Float) -> Boolean)? = null
    fun freeze(zoom: Float): Boolean = freezeFrame?.invoke(zoom) ?: false
}

@Composable
internal fun MagnifierCamera(
    control: CameraControl,
    onReady: () -> Unit,
    onFrozen: (Bitmap?) -> Unit,
    onFailure: (String) -> Unit,
    modifier: Modifier,
) {
    val ready = rememberUpdatedState(onReady)
    val frozen = rememberUpdatedState(onFrozen)
    val failure = rememberUpdatedState(onFailure)
    AndroidView(modifier = modifier, factory = { context ->
        TextureView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            surfaceTextureListener = CameraSurface(
                this, control, { ready.value() }, { frozen.value(it) }, { failure.value(it) },
            )
        }
    })
}

private class CameraSurface(
    private val view: TextureView,
    private val control: CameraControl,
    private val onReady: () -> Unit,
    private val onFrozen: (Bitmap?) -> Unit,
    private val onFailure: (String) -> Unit,
) : TextureView.SurfaceTextureListener {
    private var stream: CameraStream? = null
    private var aspect = 0f

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val owner = CameraStream(surface, { ratio ->
            aspect = ratio
            crop(view.width, view.height)
        }, onReady, onFrozen, onFailure)
        stream = owner
        control.freezeFrame = { zoom ->
            val width = view.width
            val height = view.height
            if (width > 0 && height > 0) {
                owner.freeze(zoom, width.toFloat() / height)
                true
            } else false
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        crop(width, height)
    }

    private fun crop(width: Int, height: Int) {
        if (aspect <= 0f || width == 0 || height == 0) return
        val crop = centerCrop(aspect, width.toFloat() / height)
        view.setTransform(Matrix().apply {
            setScale(crop.scaleX, crop.scaleY, width / 2f, height / 2f)
        })
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val owner = stream ?: return true
        stream = null
        control.freezeFrame = null
        owner.close()
        return false
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}

private class CameraStream(
    private val surface: SurfaceTexture,
    private val onAspect: (Float) -> Unit,
    private val onReady: () -> Unit,
    private val onFrozen: (Bitmap?) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val closed = AtomicBoolean()
    private val thread = HandlerThread("MagnifierCamera").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var camera: Camera? = null
    private var frames: SharpFrames? = null
    private var orientation = 0
    private var lastSample = -75L

    init { worker.post(::open) }

    @SuppressLint("MissingPermission")
    private fun open() {
        if (closed.get()) return
        try {
            val info = Camera.CameraInfo()
            val id = (0 until Camera.getNumberOfCameras()).firstOrNull {
                Camera.getCameraInfo(it, info)
                info.facing == Camera.CameraInfo.CAMERA_FACING_BACK
            }
            if (id == null) return failure("Ingen bakre kamera hittades.")
            val device = Camera.open(id)
            camera = device
            if (closed.get()) return
            val parameters = device.parameters
            val sizes = parameters.supportedPreviewSizes.orEmpty().filter {
                it.width >= 8 && it.height >= 8 && it.width % 2 == 0 && it.height % 2 == 0
            }
            val size = sizes.filter { it.width * it.height <= 1920 * 1080 }
                .maxByOrNull { it.width * it.height } ?: sizes.minByOrNull { it.width * it.height }
            if (size == null || ImageFormat.NV21 !in parameters.supportedPreviewFormats.orEmpty()) {
                return failure("Kameran kan inte visa en livebild.")
            }
            parameters.setPreviewSize(size.width, size.height)
            parameters.previewFormat = ImageFormat.NV21
            listOf(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE, Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO)
                .firstOrNull { it in parameters.supportedFocusModes.orEmpty() }
                ?.let { parameters.focusMode = it }
            device.parameters = parameters
            val actual = device.parameters.previewSize
            val buffer = SharpFrames(actual.width, actual.height)
            frames = buffer
            orientation = info.orientation
            device.setDisplayOrientation(orientation)
            val rotated = orientation == 90 || orientation == 270
            val aspect = if (rotated) actual.height.toFloat() / actual.width else actual.width.toFloat() / actual.height
            surface.setDefaultBufferSize(actual.width, actual.height)
            device.setPreviewTexture(surface)
            device.setErrorCallback { _, _ -> failure("Kameran avbröts.") }
            device.setPreviewCallbackWithBuffer { bytes, owner ->
                try {
                    if (!closed.get() && camera === owner && bytes != null) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastSample >= 75) {
                            buffer.add(bytes, now)
                            if (lastSample < 0L) deliver(onReady)
                            lastSample = now
                        }
                    }
                } finally {
                    if (!closed.get() && camera === owner && bytes != null) owner.addCallbackBuffer(bytes)
                }
            }
            repeat(3) { device.addCallbackBuffer(ByteArray(actual.width * actual.height * 3 / 2)) }
            device.startPreview()
            deliver { onAspect(aspect) }
        } catch (_: IOException) {
            failure("Kameran kunde inte visa en bild.")
        } catch (_: SecurityException) {
            failure("Förstoringsglas behöver tillgång till kameran.")
        } catch (_: RuntimeException) {
            failure("Kameran kunde inte starta.")
        }
    }

    fun freeze(zoom: Float, viewAspect: Float) {
        val tappedAt = SystemClock.elapsedRealtime()
        worker.post {
            if (closed.get()) return@post
            val frame = try {
                frames?.let { buffer ->
                    val rotated = orientation == 90 || orientation == 270
                    val sensorAspect = if (rotated) 1f / viewAspect else viewAspect
                    buffer.best(tappedAt, zoom, sensorAspect)?.let { decode(it, buffer) }
                }
            } catch (_: RuntimeException) {
                null
            }
            deliver { onFrozen(frame) }
        }
    }

    private fun decode(bytes: ByteArray, buffer: SharpFrames): Bitmap? {
        val jpeg = ByteArrayOutputStream()
        val yuv = YuvImage(bytes, ImageFormat.NV21, buffer.width, buffer.height, null)
        if (!yuv.compressToJpeg(Rect(0, 0, buffer.width, buffer.height), 95, jpeg)) return null
        val data = jpeg.toByteArray()
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
        if (orientation == 0) return bitmap
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
            Matrix().apply { postRotate(orientation.toFloat()) }, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun deliver(action: () -> Unit) {
        main.post { if (!closed.get()) action() }
    }

    private fun failure(message: String) {
        if (closed.get()) return
        releaseCamera()
        deliver { onFailure(message) }
    }

    private fun releaseCamera() {
        frames = null
        val device = camera ?: return
        camera = null
        runCatching { device.setPreviewCallbackWithBuffer(null) }
        runCatching { device.setErrorCallback(null) }
        runCatching { device.stopPreview() }
        runCatching { device.release() }
    }

    fun close() {
        if (closed.getAndSet(true)) return
        worker.post {
            releaseCamera()
            surface.release()
            thread.quitSafely()
        }
    }
}
