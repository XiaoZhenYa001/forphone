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
import com.example.forphone.ext.host.AppRoute
import com.example.forphone.ext.host.BackgroundHostManager
import com.example.forphone.ext.host.BuiltInKeepAwakeSlot
import com.example.forphone.ext.host.BuiltInReferenceSlot
import com.example.forphone.ext.host.BuiltInSnippetSlot
import com.example.forphone.ext.host.KeepAwakeManagedOverlay
import com.example.forphone.ext.host.OverlayHostManager
import com.example.forphone.ext.host.ReferenceManagedOverlay
import com.example.forphone.ext.host.SidebarSlotProvider
import com.example.forphone.ext.host.SnippetManagedOverlay
import com.example.forphone.ext.model.BuiltInExtensionIds
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.registry.ExtensionPrefsStore
import com.example.forphone.ext.registry.ExtensionRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.roundToInt

class LightService : Service() {
    companion object {
        private const val CHANNEL = "screen_on"
        private const val NOTICE = 1
        private const val START = "start_timer"
        internal const val ACTION_EXTEND = "extend_timer"
        internal const val ACTION_STOP = "stop_timer"
        private const val HIDE = "hide_sidebar"
        private const val PIN_REF = "pin_reference"
        internal const val ACTION_CLOSE_REF = "close_reference"
        private const val SHOW_SNIPPETS = "show_snippets"
        private const val ADD_SNIPPET = "add_snippet"
        internal const val ACTION_HIDE_SNIPPETS = "hide_snippets"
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
        internal fun extend(context: Context, deltaSeconds: Int) = send(context, ACTION_EXTEND, deltaSeconds)
        internal fun stop(context: Context) = send(context, ACTION_STOP)
        internal fun pinReference(context: Context) = send(context, PIN_REF)
        internal fun closeReference(context: Context) = send(context, ACTION_CLOSE_REF)
        internal fun showOrSpawnSnippet(context: Context) = send(context, SHOW_SNIPPETS)
        internal fun spawnAdditionalSnippet(context: Context) = send(context, ADD_SNIPPET)
        internal fun hideSnippets(context: Context) = send(context, ACTION_HIDE_SNIPPETS)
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
    private val overlayHost = OverlayHostManager()
    private val backgroundHost = BackgroundHostManager()
    private val sidebarSlots = linkedMapOf<ExtensionId, SidebarSlotProvider>()

    private lateinit var keepAwakeOverlay: KeepAwakeManagedOverlay
    private lateinit var referenceOverlay: ReferenceManagedOverlay
    private lateinit var snippetOverlay: SnippetManagedOverlay

    private var sidebar: LightSidebar? = null
    private var capturingScreen = false

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sidebar?.collapse()
            overlayHost.dispatchScreenOff(this@LightService)
            refresh()
        }
    }

    private val overlayChanged = AppOpsManager.OnOpChangedListener { _, _ ->
        main.post {
            if (!Settings.canDrawOverlays(this)) {
                overlayHost.dispatchPermissionRevoked(this)
                refresh()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ExtensionPrefsStore.ensureMigrated(this)
        SnippetStore.ensureLoaded(this)

        keepAwakeOverlay = KeepAwakeManagedOverlay(
            serviceContext = this,
            mainHandler = main,
            endTimeFlow = endTime,
            sessionMsFlow = sessionMs,
            onRequestRefresh = { refresh() },
            onBeforeOpenExpanded = {
                overlayHost.enforceConcurrentFloatingLimit(BuiltInExtensionIds.KeepAwake)
            }
        )
        referenceOverlay = ReferenceManagedOverlay(onRequestRefresh = { refresh() })
        snippetOverlay = SnippetManagedOverlay(serviceContext = this, onRequestRefresh = { refresh() })

        overlayHost.register(keepAwakeOverlay)
        overlayHost.register(referenceOverlay)
        overlayHost.register(snippetOverlay)

        sidebarSlots[BuiltInExtensionIds.KeepAwake] = BuiltInKeepAwakeSlot(
            keepAwakeOverlay = keepAwakeOverlay,
            onStart = { keepAwakeOverlay.beginSession(it); refresh() },
            onExtend = { keepAwakeOverlay.extendSession(it); refresh() },
            onStop = { keepAwakeOverlay.endSession(); refresh() }
        )
        sidebarSlots[BuiltInExtensionIds.ReferenceImage] = BuiltInReferenceSlot(
            onCloseReference = {
                ReferenceStore.clearActive()
                refresh()
            }
        )
        sidebarSlots[BuiltInExtensionIds.SnippetBlocks] = BuiltInSnippetSlot(
            onSpawnSnippet = {
                overlayHost.enforceConcurrentFloatingLimit(BuiltInExtensionIds.SnippetBlocks)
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
        )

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
            START -> keepAwakeOverlay.beginSession(intent.getIntExtra(DURATION, 0))
            ACTION_EXTEND -> keepAwakeOverlay.extendSession(intent.getIntExtra(DURATION, 0))
            ACTION_STOP -> keepAwakeOverlay.endSession()
            HIDE -> options().edit().putBoolean(SIDEBAR, false).apply()
            PIN_REF -> overlayHost.enforceConcurrentFloatingLimit(BuiltInExtensionIds.ReferenceImage)
            ACTION_CLOSE_REF -> ReferenceStore.clearActive()
            SHOW_SNIPPETS -> {
                if (ensureOverlayAllowed()) {
                    overlayHost.enforceConcurrentFloatingLimit(BuiltInExtensionIds.SnippetBlocks)
                    SnippetStore.showOrSpawnFirst(this)
                }
            }
            ADD_SNIPPET -> {
                if (ensureOverlayAllowed()) {
                    overlayHost.enforceConcurrentFloatingLimit(BuiltInExtensionIds.SnippetBlocks)
                    SnippetStore.spawnNewAfter(this)
                }
            }
            ACTION_HIDE_SNIPPETS -> SnippetStore.hideAllOverlays()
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
        overlayHost.setAllTemporarilyHidden(hidden)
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

    private fun orderedSidebarSlots(): List<SidebarSlotProvider> {
        ExtensionPrefsStore.reload(this)
        val prefs = ExtensionPrefsStore.snapshot.value
        return ExtensionRegistry.orderedSidebarExtensions(prefs).mapNotNull { sidebarSlots[it.id] }
    }

    private fun openAppRoute(route: AppRoute) {
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(AppRoute.EXTRA_ROUTE, route.encode())
        startActivity(launch)
    }

    private fun hasAnyActiveFeature(): Boolean {
        return capturingScreen ||
            sidebar != null ||
            overlayHost.hasAnyActive() ||
            backgroundHost.hasAnyActive()
    }

    private fun refresh() {
        val prefs = options()
        val canOverlay = Settings.canDrawOverlays(this)

        // 1. Sync all managed overlays through unified OverlayHostManager
        overlayHost.syncAll(this, canOverlay)

        // 2. Sync edge sidebar (remains active even while floating tools are pinned on screen)
        val requestedSidebar = prefs.getBoolean(SIDEBAR, false)
        if (requestedSidebar && canOverlay) {
            try {
                val edge = sidebar ?: LightSidebar(
                    context = this,
                    slotProvidersProvider = ::orderedSidebarSlots,
                    onOpenAppRoute = ::openAppRoute,
                    onRequestRefresh = ::refresh
                ).also { sidebar = it }
                edge.sync(
                    leftEdge = prefs.getBoolean(LEFT, false),
                    offsetYFraction = edgeOffsetY(),
                    anyOverlayActive = overlayHost.hasAnyActive()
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
        val activeTimer = keepAwakeOverlay.isTimerRunning
        val summaries = overlayHost.activeSummaries() + backgroundHost.activeSummaries()
        val activeNames = summaries.mapNotNull { it.notificationLabel }

        val title = when {
            activeNames.isNotEmpty() -> activeNames.joinToString(" · ") + "运行中"
            else -> "侧边栏已开启"
        }
        val text = summaries.firstOrNull { !it.notificationHint.isNullOrBlank() }?.notificationHint
            ?: "点按屏幕边缘即可展开快捷工具"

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
                    setWhen(System.currentTimeMillis() + (keepAwakeOverlay.activeDeadlineMs - SystemClock.elapsedRealtime()))
                    setUsesChronometer(true)
                    setChronometerCountDown(true)
                }
                val actions = overlayHost.collectNotificationActions(this@LightService, maxActions = 3)
                if (actions.isNotEmpty()) {
                    actions.forEach { addAction(it) }
                } else {
                    val hideEdge = PendingIntent.getService(
                        this@LightService,
                        1,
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
        overlayHost.releaseAll()
        backgroundHost.stopAll(this)
        removeSidebar()
        getSystemService(AppOpsManager::class.java).stopWatchingMode(overlayChanged)
        unregisterReceiver(screenOff)
        super.onDestroy()
    }
}
