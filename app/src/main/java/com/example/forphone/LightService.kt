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
        private val endTime = MutableStateFlow(0L)
        private val sessionMs = MutableStateFlow(0L)
        internal val deadline = endTime.asStateFlow()
        internal val totalDurationMs = sessionMs.asStateFlow()

        internal fun reconcile(context: Context) = send(context, null)
        internal fun start(context: Context, seconds: Int) = send(context, START, seconds)
        internal fun extend(context: Context, deltaSeconds: Int) = send(context, EXTEND, deltaSeconds)
        internal fun stop(context: Context) = send(context, STOP)
        private fun send(context: Context, action: String?, seconds: Int = 0) {
            val intent = Intent(context, LightService::class.java).setAction(action)
                .putExtra(DURATION, seconds)
            context.startForegroundService(intent)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { endSession(); refresh() }
    private var lock: PowerManager.WakeLock? = null
    private var sidebar: LightSidebar? = null
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sidebar?.collapse()
            endSession()
            refresh()
        }
    }
    private val overlayChanged = AppOpsManager.OnOpChangedListener { _, _ ->
        main.post { if (sidebar != null && !Settings.canDrawOverlays(this)) refresh() }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "屏幕常亮", NotificationManager.IMPORTANCE_LOW)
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
        val requested = prefs.getBoolean(SIDEBAR, false)
        if (requested && Settings.canDrawOverlays(this)) {
            try {
                val edge = sidebar ?: LightSidebar(
                    context = this,
                    onStart = { beginSession(it); refresh() },
                    onExtend = { extendSession(it); refresh() },
                    onStop = { endSession(); refresh() }
                ).also { sidebar = it }
                edge.sync(
                    leftEdge = prefs.getBoolean(LEFT, false),
                    offsetYFraction = edgeOffsetY(),
                    deadline = endTime.value,
                    totalMs = sessionMs.value
                )
            } catch (_: WindowManager.BadTokenException) { disableSidebar() }
              catch (_: SecurityException) { disableSidebar() }
        } else {
            if (requested) disableSidebar() else removeSidebar()
        }
        if (lock == null && sidebar == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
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
        val active = endTime.value > 0
        val action = if (active) STOP else HIDE
        val control = PendingIntent.getService(this, 1, Intent(this, LightService::class.java).setAction(action), immutable)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sun).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle(if (active) "屏幕常亮中" else "侧边栏已开启")
            .setContentText(if (active) "到时自动恢复系统休眠" else "点按屏幕边缘即可设置常亮时长")
            .setContentIntent(open).setShowWhen(active)
            .apply {
                if (active) {
                    setWhen(System.currentTimeMillis() + (endTime.value - SystemClock.elapsedRealtime()))
                    setUsesChronometer(true)
                    setChronometerCountDown(true)
                    val addFive = PendingIntent.getService(
                        this@LightService, 2,
                        Intent(this@LightService, LightService::class.java).setAction(EXTEND).putExtra(DURATION, 300),
                        immutable
                    )
                    addAction(Notification.Action.Builder(null, "+5 分钟", addFive).build())
                }
            }
            .addAction(Notification.Action.Builder(null, if (active) "提前结束" else "关闭侧边栏", control).build())
            .build()
    }

    override fun onBind(intent: Intent?) = null
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        endSession()
        removeSidebar()
        getSystemService(AppOpsManager::class.java).stopWatchingMode(overlayChanged)
        unregisterReceiver(screenOff)
        super.onDestroy()
    }
}
