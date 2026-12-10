package com.example.forphone

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.RectF
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.forphone.ui.theme.ForPhoneTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CropDragHandle {
    NW, NE, SW, SE, N, S, W, E, MOVE, NEW_BOX
}

/**
 * Fullscreen/translucent crop & snip activity supporting:
 * 1. Live Screen Snip (captures current screen frame via one-shot MediaProjection without cluttering Gallery)
 * 2. System Share target (ACTION_SEND for images)
 * 3. Photo Picker / Recrop
 */
class ReferenceCropActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_MODE = "crop_mode"
        private const val MODE_PICK = "pick"
        private const val MODE_RECROP = "recrop"
        private const val MODE_CAPTURE = "capture"

        internal fun openPicker(context: Context) {
            val intent = Intent(context, ReferenceCropActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_PICK)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            context.startActivity(intent)
        }

        internal fun openScreenCapture(context: Context) {
            val intent = Intent(context, ReferenceCropActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_CAPTURE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            context.startActivity(intent)
        }

        internal fun openRecrop(context: Context) {
            val intent = Intent(context, ReferenceCropActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_RECROP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            context.startActivity(intent)
        }
    }

    private var sourceBitmap by mutableStateOf<Bitmap?>(null)
    private var loading by mutableStateOf(false)
    private var awaitingScreenCapture by mutableStateOf(false)
    private var cropRect by mutableStateOf(RectF(0.08f, 0.30f, 0.92f, 0.60f))
    private var pendingOverlayCommit = false

    private val pickVisualMedia = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            decodeUri(uri, resetRect = true)
        } else if (sourceBitmap == null) {
            finish()
        }
    }

    private val fallbackGetContent = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            decodeUri(uri, resetRect = true)
        } else if (sourceBitmap == null) {
            finish()
        }
    }

    private val requestScreenCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == Activity.RESULT_OK && data != null) {
            lifecycleScope.launch {
                // Allow the system MediaProjection confirmation dialog to finish its fade-out animation
                delay(220L)
                LightService.captureScreenOnce(this@ReferenceCropActivity, res.resultCode, data)
                val captured = withTimeoutOrNull(4000L) {
                    ScreenCaptureBus.results.first()
                }
                awaitingScreenCapture = false
                if (captured != null) {
                    sourceBitmap = captured
                    cropRect = RectF(0.10f, 0.30f, 0.90f, 0.58f)
                    Haptics.confirm(window.decorView)
                } else {
                    Toast.makeText(this@ReferenceCropActivity, "抓屏未能完成，请重试", Toast.LENGTH_SHORT).show()
                    if (sourceBitmap == null) finish()
                }
            }
        } else {
            awaitingScreenCapture = false
            if (sourceBitmap == null) finish()
        }
    }

    private val authorizeOverlay = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (pendingOverlayCommit) {
            pendingOverlayCommit = false
            if (Settings.canDrawOverlays(this) && ReferenceStore.activeBitmap.value != null) {
                LightService.pinReference(this)
                finish()
            } else {
                ReferenceStore.clearActive()
                Toast.makeText(this, "需要允许显示在其他应用上层才能贴出参考图", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        handleIncomingIntent(intent, isFirstLaunch = savedInstanceState == null)
        setContent {
            ForPhoneTheme(darkTheme = true, dynamicColor = false) {
                ReferenceEditorScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, isFirstLaunch = true)
    }

    private fun handleIncomingIntent(incoming: Intent?, isFirstLaunch: Boolean) {
        if (incoming == null) return
        if (incoming.action == Intent.ACTION_SEND && incoming.type?.startsWith("image/") == true) {
            awaitingScreenCapture = false
            val sharedUri = extractSharedUri(incoming)
            if (sharedUri != null) {
                decodeUri(sharedUri, resetRect = true)
                return
            } else {
                Toast.makeText(this, "未读取到分享的图片", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
        }
        val mode = incoming.getStringExtra(EXTRA_MODE)
        when {
            mode == MODE_RECROP && ReferenceStore.sourceBitmap != null -> {
                awaitingScreenCapture = false
                sourceBitmap = ReferenceStore.sourceBitmap
                cropRect = RectF(ReferenceStore.lastCropNorm)
            }
            mode == MODE_CAPTURE && isFirstLaunch -> {
                launchScreenCapture()
            }
            isFirstLaunch && sourceBitmap == null -> {
                launchImagePicker()
            }
        }
    }

    private fun launchScreenCapture() {
        val mgr = getSystemService(MediaProjectionManager::class.java)
        if (mgr == null) {
            Toast.makeText(this, "当前设备不支持抓屏", Toast.LENGTH_SHORT).show()
            if (sourceBitmap == null) finish()
            return
        }
        // Clear current bitmap temporarily so our translucent Activity reveals the underlying screen
        sourceBitmap = null
        awaitingScreenCapture = true
        try {
            requestScreenCapture.launch(mgr.createScreenCaptureIntent())
        } catch (_: ActivityNotFoundException) {
            awaitingScreenCapture = false
            Toast.makeText(this, "无法唤起系统屏幕捕获授权", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun extractSharedUri(intent: Intent): Uri? {
        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        return streamUri ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
    }

    private fun launchImagePicker() {
        awaitingScreenCapture = false
        try {
            pickVisualMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            try {
                fallbackGetContent.launch("image/*")
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "未找到可用的图片选择器", Toast.LENGTH_SHORT).show()
                if (sourceBitmap == null) finish()
            }
        }
    }

    private fun decodeUri(uri: Uri, resetRect: Boolean) {
        loading = true
        lifecycleScope.launch {
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    val src = ImageDecoder.createSource(contentResolver, uri)
                    ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.isMutableRequired = false
                        val w = info.size.width
                        val h = info.size.height
                        val maxSide = max(w, h)
                        if (maxSide > 2400) {
                            val scale = 2400f / maxSide.toFloat()
                            decoder.setTargetSize(
                                (w * scale).roundToInt().coerceAtLeast(1),
                                (h * scale).roundToInt().coerceAtLeast(1)
                            )
                        }
                    }
                }.getOrNull()
            }
            loading = false
            if (decoded != null) {
                sourceBitmap = decoded
                if (resetRect) {
                    cropRect = RectF(0.08f, 0.30f, 0.92f, 0.60f)
                }
            } else {
                Toast.makeText(this@ReferenceCropActivity, "图片读取失败，请重新选择", Toast.LENGTH_SHORT).show()
                if (sourceBitmap == null) finish()
            }
        }
    }

    private fun commitSelection(stageScreenRect: Rect?) {
        val bmp = sourceBitmap ?: return
        val leftPx = (cropRect.left * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
        val topPx = (cropRect.top * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
        val rightPx = (cropRect.right * bmp.width).roundToInt().coerceIn(leftPx + 1, bmp.width)
        val bottomPx = (cropRect.bottom * bmp.height).roundToInt().coerceIn(topPx + 1, bmp.height)

        val cropped = runCatching {
            Bitmap.createBitmap(bmp, leftPx, topPx, rightPx - leftPx, bottomPx - topPx)
        }.getOrNull() ?: return

        val selectionScreenRect = stageScreenRect?.let { stage ->
            Rect(
                (stage.left + cropRect.left * stage.width()).roundToInt(),
                (stage.top + cropRect.top * stage.height()).roundToInt(),
                (stage.left + cropRect.right * stage.width()).roundToInt(),
                (stage.top + cropRect.bottom * stage.height()).roundToInt()
            )
        }

        ReferenceStore.commitCrop(
            source = bmp,
            cropNorm = cropRect,
            cropped = cropped,
            screenRect = selectionScreenRect
        )

        if (Settings.canDrawOverlays(this)) {
            LightService.pinReference(this)
            finish()
        } else {
            pendingOverlayCommit = true
            Toast.makeText(this, "请允许 ForPhone 显示在其他应用上层，返回后自动贴出", Toast.LENGTH_LONG).show()
            try {
                authorizeOverlay.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            } catch (_: ActivityNotFoundException) {
                pendingOverlayCommit = false
                ReferenceStore.clearActive()
            }
        }
    }

    @Composable
    private fun ReferenceEditorScreen() {
        val bmp = sourceBitmap
        // Stay 100% transparent while waiting for MediaProjection or Photo Picker so underlying app remains pure
        if (bmp == null && !loading) {
            Box(Modifier.fillMaxSize())
            return
        }

        var touchingCrop by remember { mutableStateOf(false) }
        var stageWindowBounds by remember { mutableStateOf<Rect?>(null) }

        val chromeAlpha by animateFloatAsState(
            targetValue = if (touchingCrop) 0f else 1f,
            animationSpec = tween(140),
            label = "chromeAlpha"
        )
        val flipFooterToTop = bmp != null && cropRect.bottom > 0.84f && cropRect.top > 0.20f

        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0xFF41453E), Color(0xFF262925))
                    )
                )
                .safeDrawingPadding()
        ) {
            if (bmp != null) {
                CropStage(
                    bitmap = bmp,
                    selection = cropRect,
                    onSelectionChange = { cropRect = it },
                    onTouchActiveChange = { touchingCrop = it },
                    onStagePositioned = { stageWindowBounds = it },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = 14.dp)
                )
            } else {
                CircularProgressIndicator(
                    color = Color(0xFFDAD4EA),
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            Box(
                Modifier
                    .align(if (flipFooterToTop) Alignment.BottomCenter else Alignment.TopCenter)
                    .padding(vertical = 12.dp, horizontal = 16.dp)
                    .alpha(chromeAlpha)
                    .shadow(8.dp, RoundedCornerShape(24.dp))
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xF0F9F7F2))
                    .border(1.dp, Color(0xAAFFFFFF), RoundedCornerShape(24.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Copy(
                    text = "拖动边角调整，空白处直接拉框，或双指缩放选区",
                    size = 12,
                    line = 16,
                    color = Color(0xFF4E4755),
                    weight = FontWeight.Medium
                )
            }

            Row(
                Modifier
                    .align(if (flipFooterToTop) Alignment.TopCenter else Alignment.BottomCenter)
                    .padding(vertical = 12.dp, horizontal = 12.dp)
                    .alpha(chromeAlpha)
                    .shadow(10.dp, RoundedCornerShape(26.dp))
                    .clip(RoundedCornerShape(26.dp))
                    .background(Color(0xF4F9F7F2))
                    .border(1.dp, Color(0xB8FFFFFF), RoundedCornerShape(26.dp))
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box(
                    Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .tactileClickable(
                            enabled = !touchingCrop,
                            scaleDown = 0.93f,
                            haptic = HapticKind.Tap
                        ) { finish() }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Copy("取消", 13, 18, Color(0xFF342F3A), FontWeight.Medium)
                }

                Box(Modifier.width(1.dp).height(16.dp).background(Color(0xFFD5CED7)))

                Box(
                    Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .tactileClickable(
                            enabled = !touchingCrop && !awaitingScreenCapture,
                            scaleDown = 0.93f,
                            haptic = HapticKind.Tap
                        ) { launchScreenCapture() }
                        .padding(horizontal = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Copy("抓当前屏", 13, 18, Color(0xFF342F3A), FontWeight.Medium)
                }

                Box(
                    Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .tactileClickable(
                            enabled = !touchingCrop,
                            scaleDown = 0.93f,
                            haptic = HapticKind.Tap
                        ) { launchImagePicker() }
                        .padding(horizontal = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Copy("选相册图", 13, 18, Color(0xFF342F3A), FontWeight.Medium)
                }

                val canPin = bmp != null && !loading && !touchingCrop
                Box(
                    Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (canPin) Color(0xFF5E4E70) else Color(0x805E4E70))
                        .tactileClickable(
                            enabled = canPin,
                            scaleDown = 0.94f,
                            highlightColor = Color.White,
                            highlightAlpha = 0.1f,
                            haptic = HapticKind.Confirm
                        ) { commitSelection(stageWindowBounds) }
                        .padding(horizontal = 15.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Copy("悬浮选区", 13, 18, Color.White, FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun CropStage(
    bitmap: Bitmap,
    selection: RectF,
    onSelectionChange: (RectF) -> Unit,
    onTouchActiveChange: (Boolean) -> Unit,
    onStagePositioned: (Rect) -> Unit,
    modifier: Modifier = Modifier
) {
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val view = LocalView.current
    val density = LocalDensity.current
    val currentSelection by rememberUpdatedState(selection)
    val onUpdate by rememberUpdatedState(onSelectionChange)
    val onTouchState by rememberUpdatedState(onTouchActiveChange)
    var activelyDragging by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        val availW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val availH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val scale = min(availW / bitmap.width.toFloat(), availH / bitmap.height.toFloat())
        val stageW = (bitmap.width * scale).coerceAtLeast(1f)
        val stageH = (bitmap.height * scale).coerceAtLeast(1f)
        val stageWidthDp = with(density) { stageW.toDp() }
        val stageHeightDp = with(density) { stageH.toDp() }

        val minNormW = min(1f, with(density) { 28.dp.toPx() } / stageW)
        val minNormH = min(1f, with(density) { 24.dp.toPx() } / stageH)
        val hitRadiusPx = with(density) { 26.dp.toPx() }

        Canvas(
            Modifier
                .size(stageWidthDp, stageHeightDp)
                .shadow(6.dp, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .onGloballyPositioned { coords ->
                    val b = coords.boundsInWindow()
                    val winLoc = IntArray(2)
                    view.getLocationOnScreen(winLoc)
                    onStagePositioned(
                        Rect(
                            (winLoc[0] + b.left).roundToInt(),
                            (winLoc[1] + b.top).roundToInt(),
                            (winLoc[0] + b.right).roundToInt(),
                            (winLoc[1] + b.bottom).roundToInt()
                        )
                    )
                }
                .pointerInput(bitmap, stageW, stageH) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()

                        val initRect = RectF(currentSelection)
                        val lPx = initRect.left * stageW
                        val tPx = initRect.top * stageH
                        val rPx = initRect.right * stageW
                        val bPx = initRect.bottom * stageH
                        val p = down.position

                        val handle = detectHandle(p.x, p.y, lPx, tPx, rPx, bPx, hitRadiusPx)
                        Haptics.tap(view)
                        activelyDragging = true
                        onTouchState(true)

                        var baseRect = RectF(initRect)
                        var anchorX = p.x
                        var anchorY = p.y
                        var anchorSpan = 1f
                        var wasMultiTouch = false
                        val drawOriginNormX = (p.x / stageW).coerceIn(0f, 1f)
                        val drawOriginNormY = (p.y / stageH).coerceIn(0f, 1f)

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                event.changes.forEach { it.consume() }

                                if (pressed.size >= 2) {
                                    val a = pressed[0].position
                                    val b = pressed[1].position
                                    val midX = (a.x + b.x) / 2f
                                    val midY = (a.y + b.y) / 2f
                                    val span = max(1f, hypot(a.x - b.x, a.y - b.y))
                                    if (!wasMultiTouch) {
                                        wasMultiTouch = true
                                        baseRect = RectF(currentSelection)
                                        anchorX = midX
                                        anchorY = midY
                                        anchorSpan = span
                                        Haptics.tick(view, throttleMs = 60L)
                                    } else {
                                        val k = (span / anchorSpan).coerceIn(
                                            max(minNormW / baseRect.width(), minNormH / baseRect.height()),
                                            min(1f / baseRect.width(), 1f / baseRect.height())
                                        )
                                        val anchorNormX = anchorX / stageW
                                        val anchorNormY = anchorY / stageH
                                        val nowNormX = midX / stageW
                                        val nowNormY = midY / stageH
                                        val w = (baseRect.width() * k).coerceIn(minNormW, 1f)
                                        val h = (baseRect.height() * k).coerceIn(minNormH, 1f)
                                        val nx = (nowNormX - (anchorNormX - baseRect.left) * k).coerceIn(0f, 1f - w)
                                        val ny = (nowNormY - (anchorNormY - baseRect.top) * k).coerceIn(0f, 1f - h)
                                        onUpdate(RectF(nx, ny, nx + w, ny + h))
                                    }
                                } else {
                                    val cur = pressed[0].position
                                    if (wasMultiTouch) {
                                        wasMultiTouch = false
                                        baseRect = RectF(currentSelection)
                                        anchorX = cur.x
                                        anchorY = cur.y
                                    }
                                    val dx = (cur.x - anchorX) / stageW
                                    val dy = (cur.y - anchorY) / stageH

                                    val updated = when (handle) {
                                        CropDragHandle.MOVE -> {
                                            val w = baseRect.width()
                                            val h = baseRect.height()
                                            val nx = (baseRect.left + dx).coerceIn(0f, 1f - w)
                                            val ny = (baseRect.top + dy).coerceIn(0f, 1f - h)
                                            RectF(nx, ny, nx + w, ny + h)
                                        }
                                        CropDragHandle.NEW_BOX -> {
                                            val curNormX = (cur.x / stageW).coerceIn(0f, 1f)
                                            val curNormY = (cur.y / stageH).coerceIn(0f, 1f)
                                            if (hypot(cur.x - anchorX, cur.y - anchorY) < with(density) { 10.dp.toPx() }) {
                                                val w = baseRect.width()
                                                val h = baseRect.height()
                                                val nx = (drawOriginNormX - w / 2f).coerceIn(0f, 1f - w)
                                                val ny = (drawOriginNormY - h / 2f).coerceIn(0f, 1f - h)
                                                RectF(nx, ny, nx + w, ny + h)
                                            } else {
                                                val left = min(drawOriginNormX, curNormX)
                                                val top = min(drawOriginNormY, curNormY)
                                                val right = max(drawOriginNormX, curNormX).coerceAtLeast((left + minNormW).coerceAtMost(1f))
                                                val bottom = max(drawOriginNormY, curNormY).coerceAtLeast((top + minNormH).coerceAtMost(1f))
                                                RectF(
                                                    (right - max(minNormW, right - left)).coerceAtLeast(0f),
                                                    (bottom - max(minNormH, bottom - top)).coerceAtLeast(0f),
                                                    right,
                                                    bottom
                                                )
                                            }
                                        }
                                        else -> resizeRect(baseRect, dx, dy, handle, minNormW, minNormH)
                                    }
                                    onUpdate(updated)
                                }
                            }
                        } finally {
                            activelyDragging = false
                            onTouchState(false)
                        }
                    }
                }
        ) {
            drawImage(
                image = imageBitmap,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
            )

            val left = selection.left * size.width
            val top = selection.top * size.height
            val right = selection.right * size.width
            val bottom = selection.bottom * size.height
            val selW = (right - left).coerceAtLeast(1f)
            val selH = (bottom - top).coerceAtLeast(1f)

            val scrimPath = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                addRect(androidx.compose.ui.geometry.Rect(left, top, right, bottom))
            }
            drawPath(scrimPath, Color(0x78231F2B))

            if (activelyDragging) {
                val guideColor = Color(0x52FFFFFF)
                val sw = 0.8.dp.toPx()
                drawLine(guideColor, Offset(left + selW / 3f, top), Offset(left + selW / 3f, bottom), sw)
                drawLine(guideColor, Offset(left + selW * 2f / 3f, top), Offset(left + selW * 2f / 3f, bottom), sw)
                drawLine(guideColor, Offset(left, top + selH / 3f), Offset(right, top + selH / 3f), sw)
                drawLine(guideColor, Offset(left, top + selH * 2f / 3f), Offset(right, top + selH * 2f / 3f), sw)
            }

            drawRect(
                color = Color(0xFF594768),
                topLeft = Offset(left, top),
                size = Size(selW, selH),
                style = Stroke(width = 1.5.dp.toPx())
            )
            val inset = 1.2.dp.toPx()
            if (selW > inset * 2 && selH > inset * 2) {
                drawRect(
                    color = Color(0xB3FFFFFF),
                    topLeft = Offset(left + inset, top + inset),
                    size = Size(selW - inset * 2, selH - inset * 2),
                    style = Stroke(width = 1.dp.toPx())
                )
            }

            val pillLen = min(18.dp.toPx(), min(selW, selH) * 0.32f)
            val pillThick = 3.dp.toPx()
            if (selW > 56.dp.toPx()) {
                for (y in listOf(top, bottom)) {
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset((left + right - pillLen) / 2f, y - pillThick / 2f),
                        size = Size(pillLen, pillThick),
                        cornerRadius = CornerRadius(pillThick / 2f)
                    )
                }
            }
            if (selH > 56.dp.toPx()) {
                for (x in listOf(left, right)) {
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(x - pillThick / 2f, (top + bottom - pillLen) / 2f),
                        size = Size(pillThick, pillLen),
                        cornerRadius = CornerRadius(pillThick / 2f)
                    )
                }
            }

            val outerR = 6.2.dp.toPx()
            val innerR = 4.3.dp.toPx()
            for (pt in listOf(
                Offset(left, top),
                Offset(right, top),
                Offset(left, bottom),
                Offset(right, bottom)
            )) {
                drawCircle(Color(0x551F182C), radius = outerR + 1.2.dp.toPx(), center = pt + Offset(0f, 1.dp.toPx()))
                drawCircle(Color.White, radius = outerR, center = pt)
                drawCircle(Color(0xFF746084), radius = innerR, center = pt)
            }
        }
    }
}

private fun detectHandle(
    x: Float,
    y: Float,
    l: Float,
    t: Float,
    r: Float,
    b: Float,
    radius: Float
): CropDragHandle {
    val corners = listOf(
        CropDragHandle.NW to hypot(x - l, y - t),
        CropDragHandle.NE to hypot(x - r, y - t),
        CropDragHandle.SW to hypot(x - l, y - b),
        CropDragHandle.SE to hypot(x - r, y - b)
    )
    val nearestCorner = corners.minBy { it.second }
    if (nearestCorner.second <= radius) return nearestCorner.first

    val edgeBand = radius * 0.72f
    if (x in (l + edgeBand)..(r - edgeBand)) {
        if (kotlin.math.abs(y - t) <= edgeBand) return CropDragHandle.N
        if (kotlin.math.abs(y - b) <= edgeBand) return CropDragHandle.S
    }
    if (y in (t + edgeBand)..(b - edgeBand)) {
        if (kotlin.math.abs(x - l) <= edgeBand) return CropDragHandle.W
        if (kotlin.math.abs(x - r) <= edgeBand) return CropDragHandle.E
    }
    return if (x in l..r && y in t..b) CropDragHandle.MOVE else CropDragHandle.NEW_BOX
}

private fun resizeRect(
    r: RectF,
    dx: Float,
    dy: Float,
    mode: CropDragHandle,
    minW: Float,
    minH: Float
): RectF {
    val moveW = mode == CropDragHandle.NW || mode == CropDragHandle.SW || mode == CropDragHandle.W
    val moveE = mode == CropDragHandle.NE || mode == CropDragHandle.SE || mode == CropDragHandle.E
    val moveN = mode == CropDragHandle.NW || mode == CropDragHandle.NE || mode == CropDragHandle.N
    val moveS = mode == CropDragHandle.SW || mode == CropDragHandle.SE || mode == CropDragHandle.S

    val newLeft = if (moveW) (r.left + dx).coerceIn(0f, r.right - minW) else r.left
    val newTop = if (moveN) (r.top + dy).coerceIn(0f, r.bottom - minH) else r.top
    val newRight = if (moveE) (r.right + dx).coerceIn(newLeft + minW, 1f) else r.right
    val newBottom = if (moveS) (r.bottom + dy).coerceIn(newTop + minH, 1f) else r.bottom
    return RectF(newLeft, newTop, newRight, newBottom)
}
