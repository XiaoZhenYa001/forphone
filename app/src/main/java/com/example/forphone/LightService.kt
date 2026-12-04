package com.example.forphone

import android.app.*
import android.content.*
import android.os.*
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    private var referenceOverlay: ReferenceOverlay? = null

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sidebar?.collapse()
            endSession()
            refresh()
        }
    }
    private val overlayChanged = AppOpsManager.OnOpChangedListener { _, _ ->
        main.post {
            if ((sidebar != null || referenceOverlay != null) && !Settings.canDrawOverlays(this)) {
                refresh()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "ForPhone 贴边与常亮服务", NotificationManager.IMPORTANCE_LOW)
        )
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        getSystemService(AppOpsManager::class.java).startWatchingMode(
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, overlayChanged
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTICE, notification())
        when (intent?.action) {
            START -> beginSession(intent.getIntExtra(DURATION, 0))
            EXTEND -> extendSession(intent.getIntExtra(DURATION, 0))
            STOP -> endSession()
            HIDE -> options().edit().putBoolean(SIDEBAR, false).apply()
            PIN_REF -> Unit // Bitmap already committed in ReferenceStore; refresh() attaches it
            CLOSE_REF -> ReferenceStore.clearActive()
        }
        refresh()
        return if (sidebar == null) START_NOT_STICKY else START_STICKY
    }

    @Suppress("DEPRECATION") // The requested timer also covers other foreground applications.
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

    private fun refresh() {
        val prefs = options()
        val canOverlay = Settings.canDrawOverlays(this)

        // 1. Sync floating reference snippet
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

        // 2. Sync edge sidebar
        val requestedSidebar = prefs.getBoolean(SIDEBAR, false)
        if (requestedSidebar && canOverlay) {
            try {
                val edge = sidebar ?: LightSidebar(
                    context = this,
                    onStart = { beginSession(it); refresh() },
                    onExtend = { extendSession(it); refresh() },
                    onStop = { endSession(); refresh() },
                    onCloseReference = {
                        ReferenceStore.clearActive()
                        refresh()
                    }
                ).also { sidebar = it }
                edge.sync(
                    leftEdge = prefs.getBoolean(LEFT, false),
                    offsetYFraction = edgeOffsetY(),
                    deadline = endTime.value,
                    totalMs = sessionMs.value,
                    hasReference = ReferenceStore.activeBitmap.value != null
                )
            } catch (_: WindowManager.BadTokenException) {
                disableSidebar()
            } catch (_: SecurityException) {
                disableSidebar()
            }
        } else {
            if (requestedSidebar) disableSidebar() else removeSidebar()
        }

        if (lock == null && sidebar == null && referenceOverlay == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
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

        val title = when {
            activeTimer && activeRef -> "屏幕常亮与悬浮参考图运行中"
            activeTimer -> "屏幕常亮中"
            activeRef -> "悬浮参考图已贴出"
            else -> "侧边栏已开启"
        }
        val text = when {
            activeTimer -> "到时自动恢复系统休眠"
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
                if (!activeTimer && !activeRef) {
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
        removeReferenceOverlay()
        removeSidebar()
        getSystemService(AppOpsManager::class.java).stopWatchingMode(overlayChanged)
        unregisterReceiver(screenOff)
        super.onDestroy()
    }
}
