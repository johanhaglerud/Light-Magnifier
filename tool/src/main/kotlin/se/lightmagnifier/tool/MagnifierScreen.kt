package se.lightmagnifier.tool

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val MaxZoom = 6f
private enum class Permission { Checking, Granted, Denied, Unavailable }

@InitialScreen
internal class MagnifierScreen(activity: SealedLightActivity) : SimpleLightScreen<Unit>(activity) {
    private var foreground by mutableStateOf(false)

    override fun willShow() { foreground = true }
    override fun willHide() { foreground = false }
    override fun onAppPause() { foreground = false }

    @Composable
    override fun Content() {
        val launcher = rememberPermissionRequestLauncher(Manifest.permission.CAMERA)
        val control = remember { CameraControl() }
        var permission by remember { mutableStateOf(Permission.Checking) }
        var attempt by remember { mutableIntStateOf(0) }
        var ready by remember { mutableStateOf(false) }
        var freezing by remember { mutableStateOf(false) }
        var held by remember { mutableStateOf<Bitmap?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var freezeError by remember { mutableStateOf(false) }
        var zoom by remember { mutableFloatStateOf(1f) }
        var pan by remember { mutableStateOf(Offset.Zero) }
        var viewport by remember { mutableStateOf(IntSize.Zero) }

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
                    if (freezeError) {
                        LightText("Försök frysa bilden igen.", LightTextVariant.Detail,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 94.dp)
                                .background(Color.Black).padding(horizontal = 10.dp, vertical = 5.dp))
                    }
                    FreezeButton(
                        frozen = still != null, enabled = still != null || ready && !freezing,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
                    ) {
                        freezeError = false
                        if (still != null) {
                            ready = false
                            pan = Offset.Zero
                            held = null
                        } else {
                            freezing = control.freeze(zoom)
                            if (!freezing) freezeError = true
                        }
                    }
                }
            }
        }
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
