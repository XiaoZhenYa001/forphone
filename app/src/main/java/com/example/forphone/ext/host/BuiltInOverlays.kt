package com.example.forphone.ext.host

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import com.example.forphone.DURATION
import com.example.forphone.FloatingKeepAwake
import com.example.forphone.KeepAwakeFloatMode
import com.example.forphone.LightService
import com.example.forphone.MAX_SECONDS
import com.example.forphone.ReferenceOverlay
import com.example.forphone.ReferenceStore
import com.example.forphone.SnippetOverlayManager
import com.example.forphone.SnippetStore
import com.example.forphone.ext.model.BuiltInExtensionIds
import com.example.forphone.ext.model.ExtensionLifecycleState
import com.example.forphone.ext.model.ExtensionRuntimeSummary
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * First-party ManagedOverlay adapter wrapping Keep-Awake's WakeLock session
 * and its detached [FloatingKeepAwake] window.
 */
internal class KeepAwakeManagedOverlay(
    private val serviceContext: Context,
    private val mainHandler: Handler,
    private val endTimeFlow: MutableStateFlow<Long>,
    private val sessionMsFlow: MutableStateFlow<Long>,
    private val onRequestRefresh: () -> Unit,
    private val onBeforeOpenExpanded: () -> Unit
) : ManagedOverlay {
    override val extensionId = BuiltInExtensionIds.KeepAwake

    private var lock: PowerManager.WakeLock? = null
    private var floating: FloatingKeepAwake? = null
    private val expire = Runnable {
        endSession()
        onRequestRefresh()
    }

    val isTimerRunning: Boolean
        get() = lock != null && endTimeFlow.value > 0L

    val isDetachedShowing: Boolean
        get() = floating?.isShowing == true

    val activeDeadlineMs: Long
        get() = endTimeFlow.value

    val totalSessionMs: Long
        get() = sessionMsFlow.value

    override val isActive: Boolean
        get() = lock != null || isDetachedShowing

    override val isExpandedFloatingWindow: Boolean
        get() = floating?.let { it.isShowing && it.mode == KeepAwakeFloatMode.EXPANDED } == true

    override val lastInteractionUptimeMs: Long
        get() = floating?.lastInteractionUptimeMs ?: 0L

    @Suppress("DEPRECATION")
    fun beginSession(seconds: Int) {
        if (seconds !in 1..MAX_SECONDS || lock != null) return
        val power = serviceContext.getSystemService(PowerManager::class.java)
        if (!power.isInteractive) return
        if (!power.isWakeLockLevelSupported(PowerManager.SCREEN_BRIGHT_WAKE_LOCK)) {
            Toast.makeText(serviceContext, "此设备不支持跨应用常亮", Toast.LENGTH_LONG).show()
            return
        }
        val duration = seconds * 1000L
        val until = SystemClock.elapsedRealtime() + duration
        lock = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "ForPhone:ScreenOn").apply {
            setReferenceCounted(false)
            acquire(duration)
        }
        sessionMsFlow.value = duration
        endTimeFlow.value = until
        mainHandler.postDelayed(expire, duration)
    }

    fun extendSession(deltaSeconds: Int) {
        val heldLock = lock ?: return
        val currentUntil = endTimeFlow.value
        if (currentUntil <= 0L || deltaSeconds == 0) return
        val power = serviceContext.getSystemService(PowerManager::class.java)
        if (!power.isInteractive) return
        val now = SystemClock.elapsedRealtime()
        val remainingMs = (currentUntil - now).coerceAtLeast(0L)
        val updatedLeftMs = (remainingMs + deltaSeconds * 1000L).coerceIn(1000L, MAX_SECONDS * 1000L)
        val updatedUntil = now + updatedLeftMs
        mainHandler.removeCallbacks(expire)
        heldLock.acquire(updatedLeftMs)
        sessionMsFlow.value = maxOf(updatedLeftMs, sessionMsFlow.value + deltaSeconds * 1000L)
        endTimeFlow.value = updatedUntil
        mainHandler.postDelayed(expire, updatedLeftMs)
    }

    fun endSession() {
        mainHandler.removeCallbacks(expire)
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        endTimeFlow.value = 0L
        sessionMsFlow.value = 0L
    }

    fun showDetached(mode: KeepAwakeFloatMode, screenX: Int?, screenY: Int?) {
        if (mode == KeepAwakeFloatMode.EXPANDED) {
            onBeforeOpenExpanded()
        }
        ensureFloating().showDetached(mode, screenX, screenY, endTimeFlow.value, sessionMsFlow.value)
    }

    fun focusOrExpand() {
        floating?.focusOrExpand()
    }

    private fun ensureFloating(): FloatingKeepAwake {
        return floating ?: FloatingKeepAwake(
            context = serviceContext,
            onStart = { beginSession(it); onRequestRefresh() },
            onExtend = { extendSession(it); onRequestRefresh() },
            onStop = { endSession(); onRequestRefresh() },
            onDismissed = { onRequestRefresh() }
        ).also { floating = it }
    }

    override fun setTemporarilyHidden(hidden: Boolean) {
        floating?.setTemporarilyHidden(hidden)
    }

    override fun collapseToCapsule(): Boolean {
        return floating?.collapseToCapsuleIfExpanded() == true
    }

    override fun syncFromHost(context: Context, canDrawOverlays: Boolean) {
        if (canDrawOverlays) {
            floating?.sync(endTimeFlow.value, sessionMsFlow.value)
            if (floating?.mode == KeepAwakeFloatMode.NONE) {
                floating = null
            }
        } else {
            floating?.removeImmediate()
            floating = null
        }
    }

    override fun onScreenOff(context: Context) {
        floating?.removeImmediate()
        floating = null
        endSession()
    }

    override fun onOverlayPermissionRevoked(context: Context) {
        floating?.removeImmediate()
        floating = null
    }

    override fun releaseImmediate() {
        endSession()
        floating?.removeImmediate()
        floating = null
    }

    override fun runtimeSummary(): ExtensionRuntimeSummary {
        val timerActive = endTimeFlow.value > 0L
        return ExtensionRuntimeSummary(
            extensionId = extensionId,
            state = if (isActive) ExtensionLifecycleState.Active else ExtensionLifecycleState.Enabled,
            isRunning = timerActive,
            notificationLabel = if (timerActive) "常亮" else null,
            notificationHint = if (timerActive) "到时自动恢复系统休眠" else null
        )
    }

    override fun notificationActions(context: Context): List<Notification.Action> {
        if (endTimeFlow.value <= 0L) return emptyList()
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val addFive = PendingIntent.getService(
            context,
            2,
            Intent(context, LightService::class.java).setAction(LightService.ACTION_EXTEND).putExtra(DURATION, 300),
            immutable
        )
        val stopTimer = PendingIntent.getService(
            context,
            1,
            Intent(context, LightService::class.java).setAction(LightService.ACTION_STOP),
            immutable
        )
        return listOf(
            Notification.Action.Builder(null, "+5 分钟", addFive).build(),
            Notification.Action.Builder(null, "结束常亮", stopTimer).build()
        )
    }
}

/**
 * First-party ManagedOverlay adapter wrapping [ReferenceOverlay] and [ReferenceStore].
 */
internal class ReferenceManagedOverlay(
    private val onRequestRefresh: () -> Unit
) : ManagedOverlay {
    override val extensionId = BuiltInExtensionIds.ReferenceImage

    private var overlay: ReferenceOverlay? = null
    private var lastTouchMs = 0L

    override val isActive: Boolean
        get() = overlay != null

    override val isExpandedFloatingWindow: Boolean
        get() = overlay != null

    override val lastInteractionUptimeMs: Long
        get() = lastTouchMs

    override fun setTemporarilyHidden(hidden: Boolean) {
        overlay?.setTemporarilyHidden(hidden)
    }

    override fun syncFromHost(context: Context, canDrawOverlays: Boolean) {
        val refBitmap = ReferenceStore.activeBitmap.value
        if (refBitmap != null && canDrawOverlays) {
            try {
                val holder = overlay ?: ReferenceOverlay(context) {
                    ReferenceStore.clearActive()
                    onRequestRefresh()
                }.also {
                    overlay = it
                    lastTouchMs = SystemClock.uptimeMillis()
                }
                holder.sync(refBitmap)
            } catch (_: WindowManager.BadTokenException) {
                clearAndRemove()
            } catch (_: SecurityException) {
                clearAndRemove()
            }
        } else {
            if (refBitmap != null) ReferenceStore.clearActive()
            removeOverlay()
        }
    }

    override fun onScreenOff(context: Context) = Unit

    override fun onOverlayPermissionRevoked(context: Context) {
        clearAndRemove()
    }

    override fun releaseImmediate() {
        removeOverlay()
    }

    private fun removeOverlay() {
        overlay?.remove()
        overlay = null
    }

    private fun clearAndRemove() {
        ReferenceStore.clearActive()
        removeOverlay()
    }

    override fun runtimeSummary(): ExtensionRuntimeSummary {
        val active = ReferenceStore.activeBitmap.value != null
        return ExtensionRuntimeSummary(
            extensionId = extensionId,
            state = if (active) ExtensionLifecycleState.Active else ExtensionLifecycleState.Enabled,
            isRunning = active,
            notificationLabel = if (active) "参考图" else null,
            notificationHint = if (active) "单指拖动、双指缩放，点右上角 × 关闭" else null
        )
    }

    override fun notificationActions(context: Context): List<Notification.Action> {
        if (ReferenceStore.activeBitmap.value == null) return emptyList()
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val closeRef = PendingIntent.getService(
            context,
            3,
            Intent(context, LightService::class.java).setAction(LightService.ACTION_CLOSE_REF),
            immutable
        )
        return listOf(Notification.Action.Builder(null, "关闭参考图", closeRef).build())
    }
}

/**
 * First-party ManagedOverlay adapter wrapping [SnippetOverlayManager] and [SnippetStore].
 */
internal class SnippetManagedOverlay(
    private val serviceContext: Context,
    private val onRequestRefresh: () -> Unit
) : ManagedOverlay {
    override val extensionId = BuiltInExtensionIds.SnippetBlocks

    private var manager: SnippetOverlayManager? = null
    private var lastTouchMs = 0L

    override val isActive: Boolean
        get() = manager?.hasActiveWindows == true

    override val isExpandedFloatingWindow: Boolean
        get() = SnippetStore.overlayVisible.value && SnippetStore.blocks.value.any { !it.collapsed }

    override val lastInteractionUptimeMs: Long
        get() = lastTouchMs

    override fun setTemporarilyHidden(hidden: Boolean) {
        manager?.setTemporarilyHidden(hidden)
    }

    override fun collapseToCapsule(): Boolean {
        val expanded = SnippetStore.blocks.value.filter { !it.collapsed }
        if (expanded.isEmpty()) return false
        expanded.forEach { SnippetStore.setCollapsed(serviceContext, it.id, true) }
        manager?.sync()
        return true
    }

    override fun syncFromHost(context: Context, canDrawOverlays: Boolean) {
        val wantSnippets = SnippetStore.overlayVisible.value && SnippetStore.blocks.value.isNotEmpty()
        if (wantSnippets && canDrawOverlays) {
            try {
                val mgr = manager ?: SnippetOverlayManager(context) {
                    onRequestRefresh()
                }.also {
                    manager = it
                    lastTouchMs = SystemClock.uptimeMillis()
                }
                mgr.sync()
            } catch (_: WindowManager.BadTokenException) {
                SnippetStore.hideAllOverlays()
                releaseImmediate()
            } catch (_: SecurityException) {
                SnippetStore.hideAllOverlays()
                releaseImmediate()
            }
        } else {
            if (wantSnippets) SnippetStore.hideAllOverlays()
            releaseImmediate()
        }
    }

    override fun onScreenOff(context: Context) = Unit

    override fun onOverlayPermissionRevoked(context: Context) {
        SnippetStore.hideAllOverlays()
        releaseImmediate()
    }

    override fun releaseImmediate() {
        manager?.removeAll()
        manager = null
    }

    override fun runtimeSummary(): ExtensionRuntimeSummary {
        val active = SnippetStore.overlayVisible.value && SnippetStore.blocks.value.isNotEmpty()
        return ExtensionRuntimeSummary(
            extensionId = extensionId,
            state = if (active) ExtensionLifecycleState.Active else ExtensionLifecycleState.Enabled,
            isRunning = active,
            notificationLabel = if (active) "分段浮块" else null,
            notificationHint = if (active) "拖动浮块到目标块可自动合并编号" else null
        )
    }

    override fun notificationActions(context: Context): List<Notification.Action> {
        if (!SnippetStore.overlayVisible.value || SnippetStore.blocks.value.isEmpty()) return emptyList()
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val hideSnip = PendingIntent.getService(
            context,
            4,
            Intent(context, LightService::class.java).setAction(LightService.ACTION_HIDE_SNIPPETS),
            immutable
        )
        return listOf(Notification.Action.Builder(null, "收起浮块", hideSnip).build())
    }
}
