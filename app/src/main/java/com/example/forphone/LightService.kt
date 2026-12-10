package com.example.forphone

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.roundToInt

class LightService : Service() {
    companion object {
        private const val CHANNEL = "screen_on"
        private const val NOTICE = 1
        private const val START = "start_timer"
        private const val EXTEND = "extend_timer"
        private const val STOP = "stop_timer"
        private const val HIDE = "hide_sidebar"
        private const val PIN_REF = "pin_reference"
        private const val CLOSE_REF = "close_reference"
        private const val SHOW_SNIPPETS = "show_snippets"
        private const val ADD_SNIPPET = "add_snippet"
        private const val HIDE_SNIPPETS = "hide_snippets"
        private const val CLEAR_SNIPPETS = "clear_snippets"
        private const val CAPTURE_ONCE = "capture_screen_once"

        private const val EXTRA_PROJ_CODE = "proj_result_code"
        private const val EXTRA_PROJ_DATA = "proj_result_data"

        private val endTime = MutableStateFlow(0L)
        private val sessionMs = MutableStateFlow(0L)
        internal val deadline = endTime.asStateFlow()
        internal val totalDurationMs = sessionMs.asStateFlow()

        internal fun reconcile(context: Context) = send(context, null)
        internal fun start(context: Context, seconds: Int) = send(context, START, seconds)
        internal fun extend(context: Context, deltaSeconds: Int) = send(context, EXTEND, deltaSeconds)
        internal fun stop(context: Context) = send(context, STOP)
        internal fun pinReference(context: Context) = send(context, PIN_REF)
        internal fun closeReference(context: Context) = send(context, CLOSE_REF)
        internal fun showOrSpawnSnippet(context: Context) = send(context, SHOW_SNIPPETS)
        internal fun spawnAdditionalSnippet(context: Context) = send(context, ADD_SNIPPET)
        internal fun hideSnippets(context: Context) = send(context, HIDE_SNIPPETS)
        internal fun clearSnippets(context: Context) = send(context, CLEAR_SNIPPETS)

        internal fun captureScreenOnce(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, LightService::class.java)
                .setAction(CAPTURE_ONCE)
                .putExtra(EXTRA_PROJ_CODE, resultCode)
                .putExtra(EXTRA_PROJ_DATA, data)
            context.startForegroundService(intent)
        }

        private fun send(context: Context, action: String?, seconds: Int = 0) {
            val intent = Intent(context, LightService::class.java)
                .setAction(action)
                .putExtra(DURATION, seconds)
            context.startForegroundService(intent)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { endSession(); refresh() }
    private var lock: PowerManager.WakeLock? = null
    private var sidebar: LightSidebar? = null
    private var floatingKeepAwake: FloatingKeepAwake? = null
    private var referenceOverlay: ReferenceOverlay? = null
    private var snippetManager: SnippetOverlayManager? = null
    private var capturingScreen = false

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sidebar?.collapse()
            floatingKeepAwake?.removeImmediate()
            endSession()
            refresh()
        }
    }

    private val overlayChanged = AppOpsManager.OnOpChangedListener { _, _ ->
        main.post {
            if (!Settings.canDrawOverlays(this)) {
                refresh()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        SnippetStore.ensureLoaded(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "ForPhone 贴边与浮层服务", NotificationManager.IMPORTANCE_LOW)
        )
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        getSystemService(AppOpsManager::class.java).startWatchingMode(
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, overlayChanged
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == CAPTURE_ONCE) {
            val code = intent.getIntExtra(EXTRA_PROJ_CODE, Activity.RESULT_CANCELED)
            val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_PROJ_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_PROJ_DATA)
            }
            if (code == Activity.RESULT_OK && data != null) {
                performOneShotScreenCapture(code, data)
            } else {
                promoteForeground(includeMediaProjection = false)
                ScreenCaptureBus.publish(null)
                refresh()
            }
            return if (sidebar == null) START_NOT_STICKY else START_STICKY
        }

        promoteForeground(includeMediaProjection = false)
        when (action) {
            START -> beginSession(intent.getIntExtra(DURATION, 0))
            EXTEND -> extendSession(intent.getIntExtra(DURATION, 0))
            STOP -> endSession()
            HIDE -> options().edit().putBoolean(SIDEBAR, false).apply()
            PIN_REF -> Unit
            CLOSE_REF -> ReferenceStore.clearActive()
            SHOW_SNIPPETS -> {
                if (ensureOverlayAllowed()) SnippetStore.showOrSpawnFirst(this)
            }
            ADD_SNIPPET -> {
                if (ensureOverlayAllowed()) SnippetStore.spawnNewAfter(this)
            }
            HIDE_SNIPPETS -> SnippetStore.hideAllOverlays()
            CLEAR_SNIPPETS -> SnippetStore.clearAll(this)
        }
        refresh()
        return if (sidebar == null) START_NOT_STICKY else START_STICKY
    }

    private fun ensureOverlayAllowed(): Boolean {
        if (Settings.canDrawOverlays(this)) return true
        Toast.makeText(this, "请先在设置中允许 ForPhone 显示在其他应用上层", Toast.LENGTH_LONG).show()
        return false
    }

    private fun promoteForeground(includeMediaProjection: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var fgType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (includeMediaProjection) {
                fgType = fgType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            startForeground(NOTICE, notification(), fgType)
        } else if (includeMediaProjection) {
            startForeground(NOTICE, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTICE, notification())
        }
    }

    private fun setAllOverlaysHidden(hidden: Boolean) {
        sidebar?.setTemporarilyHidden(hidden)
        floatingKeepAwake?.setTemporarilyHidden(hidden)
        referenceOverlay?.setTemporarilyHidden(hidden)
        snippetManager?.setTemporarilyHidden(hidden)
    }

    /**
     * Captures a single clean screen frame via MediaProjection while temporarily hiding
     * ForPhone's own floating overlays, then immediately tears down the projection without
     * writing any screenshot file to the user's photo gallery.
     */
    private fun performOneShotScreenCapture(resultCode: Int, resultData: Intent) {
        capturingScreen = true
        promoteForeground(includeMediaProjection = true)
        setAllOverlaysHidden(true)

        val mgr = getSystemService(MediaProjectionManager::class.java)
        val projection = runCatching { mgr?.getMediaProjection(resultCode, resultData) }.getOrNull()
        if (projection == null) {
            finishCaptureAttempt(null)
            return
        }

        val dm = resources.displayMetrics
        val maxSide = max(dm.widthPixels, dm.heightPixels)
        val scale = if (maxSide > 2400) 2400f / maxSide.toFloat() else 1f
        val capW = (dm.widthPixels * scale).roundToInt().coerceAtLeast(1)
        val capH = (dm.heightPixels * scale).roundToInt().coerceAtLeast(1)
        val capDpi = (dm.densityDpi * scale).roundToInt().coerceAtLeast(72)

        var completed = false
        var virtualDisplay: VirtualDisplay? = null
        val imageReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)

        val projectionCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (!completed) {
                    completed = true
                    runCatching { virtualDisplay?.release() }
                    runCatching { imageReader.close() }
                    finishCaptureAttempt(null)
                }
            }
        }

        val timeoutGuard = Runnable {
            if (!completed) {
                completed = true
                runCatching { virtualDisplay?.release() }
                runCatching { imageReader.close() }
                runCatching { projection.unregisterCallback(projectionCallback) }
                runCatching { projection.stop() }
                finishCaptureAttempt(null)
            }
        }

        imageReader.setOnImageAvailableListener({ reader ->
            if (completed) return@setOnImageAvailableListener
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            val bitmap = runCatching {
                val plane = image.planes[0]
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * capW
                val paddedW = capW + rowPadding / pixelStride
                val rawBmp = Bitmap.createBitmap(paddedW, capH, Bitmap.Config.ARGB_8888)
                rawBmp.copyPixelsFromBuffer(plane.buffer)
                if (paddedW == capW) rawBmp else {
                    Bitmap.createBitmap(rawBmp, 0, 0, capW, capH).also { rawBmp.recycle() }
                }
            }.getOrNull()
            image.close()

            if (bitmap != null) {
                completed = true
                main.removeCallbacks(timeoutGuard)
                runCatching { virtualDisplay?.release() }
                runCatching { reader.close() }
                runCatching { projection.unregisterCallback(projectionCallback) }
                runCatching { projection.stop() }
                finishCaptureAttempt(bitmap)
            }
        }, main)

        // Wait briefly for compositor to flush hidden overlays before starting virtual display
        main.postDelayed({
            if (completed) return@postDelayed
            try {
                projection.registerCallback(projectionCallback, main)
                virtualDisplay = projection.createVirtualDisplay(
                    "ForPhoneScreenSnip",
                    capW,
                    capH,
                    capDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.surface,
                    null,
                    main
                )
                main.postDelayed(timeoutGuard, 2500L)
            } catch (_: Exception) {
                completed = true
                runCatching { imageReader.close() }
                runCatching { projection.stop() }
                finishCaptureAttempt(null)
            }
        }, 48L)
    }

    private fun finishCaptureAttempt(bitmap: Bitmap?) {
        capturingScreen = false
        setAllOverlaysHidden(false)
        ScreenCaptureBus.publish(bitmap)
        if (hasAnyActiveFeature()) {
            promoteForeground(includeMediaProjection = false)
        }
        refresh()
    }

    @Suppress("DEPRECATION")
    private fun beginSession(seconds: Int) {
        if (seconds !in 1..MAX_SECONDS || lock != null) return
        val power = getSystemService(PowerManager::class.java)
        if (!power.isInteractive) return
        if (!power.isWakeLockLevelSupported(PowerManager.SCREEN_BRIGHT_WAKE_LOCK)) {
            Toast.makeText(this, "此设备不支持跨应用常亮", Toast.LENGTH_LONG).show()
            return
        }
        val duration = seconds * 1000L
        val until = SystemClock.elapsedRealtime() + duration
        lock = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "ForPhone:ScreenOn").apply {
            setReferenceCounted(false)
            acquire(duration)
        }
        sessionMs.value = duration
        endTime.value = until
        main.postDelayed(expire, duration)
    }

    private fun extendSession(deltaSeconds: Int) {
        val heldLock = lock ?: return
        val currentUntil = endTime.value
        if (currentUntil <= 0L || deltaSeconds == 0) return
        val power = getSystemService(PowerManager::class.java)
        if (!power.isInteractive) return
        val now = SystemClock.elapsedRealtime()
        val remainingMs = (currentUntil - now).coerceAtLeast(0L)
        val updatedLeftMs = (remainingMs + deltaSeconds * 1000L).coerceIn(1000L, MAX_SECONDS * 1000L)
        val updatedUntil = now + updatedLeftMs
        main.removeCallbacks(expire)
        heldLock.acquire(updatedLeftMs)
        sessionMs.value = maxOf(updatedLeftMs, sessionMs.value + deltaSeconds * 1000L)
        endTime.value = updatedUntil
        main.postDelayed(expire, updatedLeftMs)
    }

    private fun endSession() {
        main.removeCallbacks(expire)
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        endTime.value = 0L
        sessionMs.value = 0L
    }

    private fun ensureFloatingKeepAwake(): FloatingKeepAwake {
        return floatingKeepAwake ?: FloatingKeepAwake(
            context = this,
            onStart = { beginSession(it); refresh() },
            onExtend = { extendSession(it); refresh() },
            onStop = { endSession(); refresh() },
            onDismissed = { refresh() }
        ).also { floatingKeepAwake = it }
    }

    private fun hasAnyActiveFeature(): Boolean {
        return capturingScreen ||
            lock != null ||
            sidebar != null ||
            floatingKeepAwake?.isShowing == true ||
            referenceOverlay != null ||
            snippetManager?.hasActiveWindows == true
    }

    private fun refresh() {
        val prefs = options()
        val canOverlay = Settings.canDrawOverlays(this)

        // 1. Sync detached FloatingKeepAwake widget
        if (canOverlay) {
            floatingKeepAwake?.sync(endTime.value, sessionMs.value)
            if (floatingKeepAwake?.mode == KeepAwakeFloatMode.NONE) {
                floatingKeepAwake = null
            }
        } else {
            floatingKeepAwake?.removeImmediate()
            floatingKeepAwake = null
        }

        // 2. Sync floating reference snippet
        val refBitmap = ReferenceStore.activeBitmap.value
        if (refBitmap != null && canOverlay) {
            try {
                val holder = referenceOverlay ?: ReferenceOverlay(this) {
                    ReferenceStore.clearActive()
                    refresh()
                }.also { referenceOverlay = it }
                holder.sync(refBitmap)
            } catch (_: WindowManager.BadTokenException) {
                clearReferenceOverlay()
            } catch (_: SecurityException) {
                clearReferenceOverlay()
            }
        } else {
            if (refBitmap != null) ReferenceStore.clearActive()
            removeReferenceOverlay()
        }

        // 3. Sync floating snippet blocks
        val wantSnippets = SnippetStore.overlayVisible.value && SnippetStore.blocks.value.isNotEmpty()
        if (wantSnippets && canOverlay) {
            try {
                val mgr = snippetManager ?: SnippetOverlayManager(this) {
                    refresh()
                }.also { snippetManager = it }
                mgr.sync()
            } catch (_: WindowManager.BadTokenException) {
                SnippetStore.hideAllOverlays()
                removeSnippetOverlays()
            } catch (_: SecurityException) {
                SnippetStore.hideAllOverlays()
                removeSnippetOverlays()
            }
        } else {
            if (wantSnippets) SnippetStore.hideAllOverlays()
            removeSnippetOverlays()
        }

        // 4. Sync edge sidebar (remains active even while Keep-Awake / Reference / Snippets float on screen!)
        val requestedSidebar = prefs.getBoolean(SIDEBAR, false)
        if (requestedSidebar && canOverlay) {
            try {
                val edge = sidebar ?: LightSidebar(
                    context = this,
                    onStart = { beginSession(it); refresh() },
                    onExtend = { extendSession(it); refresh() },
                    onStop = { endSession(); refresh() },
                    onDetachKeepAwake = { mode, sx, sy ->
                        ensureFloatingKeepAwake().showDetached(mode, sx, sy, endTime.value, sessionMs.value)
                        refresh()
                    },
                    onFocusDetachedKeepAwake = {
                        floatingKeepAwake?.focusOrExpand()
                    },
                    onCloseReference = {
                        ReferenceStore.clearActive()
                        refresh()
                    },
                    onSpawnSnippet = {
                        SnippetStore.showOrSpawnFirst(this)
                        refresh()
                    },
                    onHideSnippets = {
                        SnippetStore.hideAllOverlays()
                        refresh()
                    },
                    onClearSnippets = {
                        SnippetStore.clearAll(this)
                        refresh()
                    }
                ).also { sidebar = it }
                edge.sync(
                    leftEdge = prefs.getBoolean(LEFT, false),
                    offsetYFraction = edgeOffsetY(),
                    deadline = endTime.value,
                    totalMs = sessionMs.value,
                    isKeepAwakeDetached = floatingKeepAwake?.isShowing == true,
                    hasReference = ReferenceStore.activeBitmap.value != null,
                    snippetCount = if (SnippetStore.overlayVisible.value) SnippetStore.blocks.value.size else 0
                )
            } catch (_: WindowManager.BadTokenException) {
                disableSidebar()
            } catch (_: SecurityException) {
                disableSidebar()
            }
        } else {
            if (requestedSidebar) disableSidebar() else removeSidebar()
        }

        if (!hasAnyActiveFeature()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else if (!capturingScreen) {
            getSystemService(NotificationManager::class.java).notify(NOTICE, notification())
        }
    }

    private fun removeReferenceOverlay() {
        referenceOverlay?.remove()
        referenceOverlay = null
    }

    private fun clearReferenceOverlay() {
        ReferenceStore.clearActive()
        removeReferenceOverlay()
    }

    private fun removeSnippetOverlays() {
        snippetManager?.removeAll()
        snippetManager = null
    }

    private fun removeSidebar() {
        sidebar?.remove()
        sidebar = null
    }

    private fun disableSidebar() {
        removeSidebar()
        options().edit().putBoolean(SIDEBAR, false).apply()
        Toast.makeText(this, "侧边栏已关闭，可在应用内重新开启", Toast.LENGTH_SHORT).show()
    }

    private fun notification(): Notification {
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), immutable)
        val activeTimer = endTime.value > 0L
        val activeRef = ReferenceStore.activeBitmap.value != null
        val activeSnippets = SnippetStore.overlayVisible.value && SnippetStore.blocks.value.isNotEmpty()

        val activeNames = buildList {
            if (activeTimer) add("常亮")
            if (activeRef) add("参考图")
            if (activeSnippets) add("分段浮块")
        }
        val title = when {
            activeNames.isNotEmpty() -> activeNames.joinToString(" · ") + "运行中"
            else -> "侧边栏已开启"
        }
        val text = when {
            activeTimer -> "到时自动恢复系统休眠"
            activeSnippets -> "拖动浮块到目标块可自动合并编号"
            activeRef -> "单指拖动、双指缩放，点右上角 × 关闭"
            else -> "点按屏幕边缘即可展开快捷工具"
        }

        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sun)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setShowWhen(activeTimer)
            .apply {
                if (activeTimer) {
                    setWhen(System.currentTimeMillis() + (endTime.value - SystemClock.elapsedRealtime()))
                    setUsesChronometer(true)
                    setChronometerCountDown(true)
                    val addFive = PendingIntent.getService(
                        this@LightService, 2,
                        Intent(this@LightService, LightService::class.java).setAction(EXTEND).putExtra(DURATION, 300),
                        immutable
                    )
                    addAction(Notification.Action.Builder(null, "+5 分钟", addFive).build())
                    val stopTimer = PendingIntent.getService(
                        this@LightService, 1,
                        Intent(this@LightService, LightService::class.java).setAction(STOP),
                        immutable
                    )
                    addAction(Notification.Action.Builder(null, "结束常亮", stopTimer).build())
                }
                if (activeRef) {
                    val closeRef = PendingIntent.getService(
                        this@LightService, 3,
                        Intent(this@LightService, LightService::class.java).setAction(CLOSE_REF),
                        immutable
                    )
                    addAction(Notification.Action.Builder(null, "关闭参考图", closeRef).build())
                }
                if (!activeTimer && activeSnippets) {
                    val hideSnip = PendingIntent.getService(
                        this@LightService, 4,
                        Intent(this@LightService, LightService::class.java).setAction(HIDE_SNIPPETS),
                        immutable
                    )
                    addAction(Notification.Action.Builder(null, "收起浮块", hideSnip).build())
                }
                if (!activeTimer && !activeRef && !activeSnippets) {
                    val hideEdge = PendingIntent.getService(
                        this@LightService, 1,
                        Intent(this@LightService, LightService::class.java).setAction(HIDE),
                        immutable
                    )
                    addAction(Notification.Action.Builder(null, "关闭侧边栏", hideEdge).build())
                }
            }
            .build()
    }

    override fun onBind(intent: Intent?) = null

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        endSession()
        floatingKeepAwake?.removeImmediate()
        floatingKeepAwake = null
        removeReferenceOverlay()
        removeSnippetOverlays()
        removeSidebar()
        getSystemService(AppOpsManager::class.java).stopWatchingMode(overlayChanged)
        unregisterReceiver(screenOff)
        super.onDestroy()
    }
}
