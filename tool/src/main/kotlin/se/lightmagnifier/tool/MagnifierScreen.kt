package se.lightmagnifier.tool

import android.Manifest
import android.graphics.Bitmap
import android.view.KeyEvent
import ai.onnxruntime.OrtException
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.getOrNull
import com.thelightphone.sdk.ui.*
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val MaxZoom = 6f
private enum class Permission { Checking, Granted, Denied, Unavailable }
private sealed interface ReadingResult {
    data class Ready(val blocks: List<ReadingBlock>) : ReadingResult
    data object NoText : ReadingResult
    data object Failed : ReadingResult
}

@InitialScreen
internal class MagnifierScreen(activity: SealedLightActivity) : SimpleLightScreen<Unit>(activity) {
    private var foreground by mutableStateOf(false)
    private var shutterAction: (() -> Unit)? = null
    private val reader = PaddleReader(lightContext)
    private val readerSettings = ReaderSettings(lightContext.dataStore)
    private var held by mutableStateOf<Bitmap?>(null)
    private var document by mutableStateOf<ReadingResult?>(null)
    private var zoom by mutableFloatStateOf(1f)
    private var pan by mutableStateOf(Offset.Zero)

    override fun willShow() { foreground = true }
    override fun willHide() { foreground = false }
    override fun onAppPause() { foreground = false }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!foreground || !keyCode.isShutterKey()) return super.onKeyDown(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_CAMERA && event.repeatCount == 0) shutterAction?.invoke()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        (foreground && keyCode.isShutterKey()) || super.onKeyUp(keyCode, event)

    private fun Int.isShutterKey(): Boolean =
        this == KeyEvent.KEYCODE_FOCUS || this == KeyEvent.KEYCODE_CAMERA

    @Composable
    override fun Content() {
        val launcher = rememberPermissionRequestLauncher(Manifest.permission.CAMERA)
        val control = remember { CameraControl() }
        var permission by remember { mutableStateOf(Permission.Checking) }
        var attempt by remember { mutableIntStateOf(0) }
        var ready by remember { mutableStateOf(false) }
        var freezing by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var freezeError by remember { mutableStateOf(false) }
        var viewport by remember { mutableStateOf(IntSize.Zero) }

        fun canToggleFreeze(): Boolean = foreground && permission == Permission.Granted &&
            error == null && (held != null || ready && !freezing)

        fun toggleFreeze() {
            if (!canToggleFreeze()) return
            freezeError = false
            if (held != null) {
                ready = false
                pan = Offset.Zero
                held = null
                document = null
            } else {
                freezing = control.freeze(zoom)
                if (!freezing) freezeError = true
            }
        }

        val currentShutterAction by rememberUpdatedState(newValue = ::toggleFreeze)
        DisposableEffect(Unit) {
            shutterAction = { currentShutterAction() }
            onDispose { shutterAction = null }
        }

        LaunchedEffect(held, foreground) {
            val frame = held ?: return@LaunchedEffect
            if (!foreground || document != null) return@LaunchedEffect
            document = try {
                val blocks = reader.read(frame)
                if (blocks.isEmpty()) ReadingResult.NoText else ReadingResult.Ready(blocks)
            } catch (_: OrtException) {
                ReadingResult.Failed
            } catch (_: IOException) {
                ReadingResult.Failed
            } catch (_: IllegalStateException) {
                ReadingResult.Failed
            } catch (_: IllegalArgumentException) {
                ReadingResult.Failed
            } catch (_: LinkageError) {
                ReadingResult.Failed
            }
        }

        LaunchedEffect(foreground, attempt) {
            if (!foreground) {
                ready = false
                freezing = false
                return@LaunchedEffect
            }
            val result = withTimeoutOrNull(4500) {
                checkPermission(Manifest.permission.CAMERA).getOrNull()?.permissionResult
            }
            permission = when (result) {
                LightServiceMethod.GetPermission.Result.Granted -> Permission.Granted
                LightServiceMethod.GetPermission.Result.Denied -> Permission.Denied
                else -> Permission.Unavailable
            }
        }

        LightTheme(colors = LightThemeColors.Dark) {
            Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds()) {
                val still = held
                val active = foreground && permission == Permission.Granted && still == null && error == null
                val imageSize = still?.let { IntSize(it.width, it.height) }

                fun transform(factor: Float, drag: Offset = Offset.Zero, fromCenter: Offset = Offset.Zero) {
                    val nextZoom = (zoom * factor).coerceIn(1f, MaxZoom)
                    if (imageSize != null && viewport.width > 0 && viewport.height > 0) {
                        val nextPan = fromCenter + (pan - fromCenter) * (nextZoom / zoom) + drag
                        pan = frozenBounds(viewport, imageSize, nextZoom).clamp(nextPan)
                    }
                    zoom = nextZoom
                }

                Box(
                    Modifier.matchParentSize()
                        .onSizeChanged { viewport = it }
                        .pointerInput(still) {
                            detectTransformGestures { centroid, drag, factor, _ ->
                                transform(factor, drag, centroid - Offset(size.width / 2f, size.height / 2f))
                            }
                        }
                        .semantics {
                            customActions = listOf(
                                CustomAccessibilityAction("Zooma in") { transform(1.5f); true },
                                CustomAccessibilityAction("Zooma ut") { transform(1f / 1.5f); true },
                            )
                        },
                ) {
                    if (still != null) {
                        val image = remember(still) { still.asImageBitmap() }
                        Canvas(Modifier.matchParentSize().semantics { contentDescription = "Fryst kamerabild" }) {
                            val viewSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                            val bounds = frozenBounds(viewSize, IntSize(image.width, image.height), zoom)
                            val position = bounds.clamp(pan)
                            drawImage(
                                image = image,
                                dstOffset = IntOffset(
                                    ((size.width - bounds.width) / 2f + position.x).roundToInt(),
                                    ((size.height - bounds.height) / 2f + position.y).roundToInt(),
                                ),
                                dstSize = IntSize(ceil(bounds.width).toInt(), ceil(bounds.height).toInt()),
                            )
                        }
                    } else if (active) {
                        MagnifierCamera(
                            control, onReady = { ready = true },
                            onFrozen = { frame ->
                                freezing = false
                                if (frame == null) freezeError = true else held = frame
                            },
                            onFailure = { message ->
                                ready = false
                                freezing = false
                                error = message
                            },
                            modifier = Modifier.matchParentSize().graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                            },
                        )
                        LaunchedEffect(ready) {
                            if (!ready) {
                                delay(6000)
                                error = "Ingen bild från kameran ännu."
                            }
                        }
                    }
                }
                if (permission != Permission.Granted || error != null) {
                    val denied = permission == Permission.Denied && error == null
                    val message = error ?: when (permission) {
                        Permission.Checking -> "Kontrollerar kameran…"
                        Permission.Denied -> "Tillåt kamera för att förstora."
                        else -> "Kunde inte kontrollera kameran."
                    }
                    Column(Modifier.align(Alignment.Center).padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LightText(message, LightTextVariant.Copy, align = TextAlign.Center)
                        if (permission != Permission.Checking || error != null) {
                            val enabled = !denied || launcher != null
                            LightText(if (denied) "Tillåt kamera" else "Försök igen",
                                LightTextVariant.Button, underline = enabled,
                                modifier = Modifier.lightClickable(enabled = enabled, role = Role.Button) {
                                    if (denied) launcher?.launch() else {
                                        error = null
                                        ready = false
                                        attempt++
                                    }
                                }.padding(12.dp))
                        }
                    }
                } else {
                    val notice = when {
                        freezeError -> "Försök frysa bilden igen."
                        still == null -> null
                        document == null -> "Letar efter text…"
                        document == ReadingResult.NoText -> "Ingen text hittades."
                        document == ReadingResult.Failed -> "Kunde inte läsa texten."
                        else -> null
                    }
                    if (notice != null) {
                        LightText(notice, LightTextVariant.Detail,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 94.dp)
                                .background(Color.Black).padding(horizontal = 10.dp, vertical = 5.dp))
                    }
                    Row(
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.size(50.dp))
                        FreezeButton(
                            frozen = still != null, enabled = canToggleFreeze(),
                            modifier = Modifier, onClick = ::toggleFreeze,
                        )
                        val result = document
                        if (result is ReadingResult.Ready) {
                            CameraAction(
                                "Visa text", Modifier,
                                onClick = { navigateTo({ ReadingScreen(it, result.blocks, readerSettings) }) },
                            ) {
                                Icon(painterResource(R.drawable.ic_reading), contentDescription = null, tint = Color.White)
                            }
                        } else Spacer(Modifier.size(50.dp))
                    }
                }
                CameraAction(
                    "Textstorlek",
                    Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 12.dp),
                    onClick = { navigateTo({ ReaderSizeScreen(it, readerSettings) }) },
                ) {
                    LightIcon(LightIcons.SETTINGS, contentDescription = null)
                }
            }
        }
    }
}

@Composable
private fun CameraAction(label: String, modifier: Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier.size(50.dp).background(Color.Black.copy(alpha = .85f), CircleShape)
            .border(1.dp, Color.White.copy(alpha = .65f), CircleShape)
            .semantics { contentDescription = label }
            .lightClickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun FreezeButton(frozen: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val label = if (frozen) "Tillbaka till livebild" else "Frys bild"
    val edge = Color.White.copy(alpha = if (enabled) 1f else .45f)
    Box(
        modifier.size(64.dp).background(Color.Black.copy(alpha = .8f), CircleShape)
            .border(2.dp, edge, CircleShape)
            .semantics { contentDescription = label }
            .lightClickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (frozen) LightIcon(LightIcons.CLOSE, contentDescription = null)
        else Box(Modifier.size(48.dp).background(edge, CircleShape))
    }
}
