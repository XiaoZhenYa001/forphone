package com.example.forphone.ext.host

import android.app.Notification
import android.content.Context
import com.example.forphone.ext.model.ExtensionGuardrails
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.model.ExtensionRuntimeSummary

/**
 * Uniform lifecycle contract for any floating overlay managed by LightService
 * (both built-in first-party tools and future external extensions).
 */
internal interface ManagedOverlay {
    val extensionId: ExtensionId

    /** True while holding a visible floating window or an active foreground session (e.g. WakeLock). */
    val isActive: Boolean

    /** True while occupying screen space as an expanded floating window (counted against concurrency cap). */
    val isExpandedFloatingWindow: Boolean

    /** Last user interaction timestamp (SystemClock.uptimeMillis) for LRU auto-capsule selection. */
    val lastInteractionUptimeMs: Long

    /** Called during one-shot screen capture so ForPhone's own overlays never leak into captures. */
    fun setTemporarilyHidden(hidden: Boolean)

    /** Smoothly collapses an expanded window into a compact capsule when concurrency cap is reached. */
    fun collapseToCapsule(): Boolean = false

    /** Synchronizes overlay windows with latest reactive state and overlay permission. */
    fun syncFromHost(context: Context, canDrawOverlays: Boolean)

    /** Called on ACTION_SCREEN_OFF. */
    fun onScreenOff(context: Context)

    /** Called when SYSTEM_ALERT_WINDOW permission is revoked. */
    fun onOverlayPermissionRevoked(context: Context)

    /** Immediate cleanup when the service is destroyed or the extension is uninstalled. */
    fun releaseImmediate()

    fun runtimeSummary(): ExtensionRuntimeSummary

    fun notificationActions(context: Context): List<Notification.Action> = emptyList()
}

/**
 * Centralized coordinator managing all active overlays, temporary hide during screen capture,
 * concurrent floating window guardrails, screen-off handling, and notification aggregation.
 */
internal class OverlayHostManager(
    private val maxExpandedFloating: Int = ExtensionGuardrails.MAX_CONCURRENT_FLOATING
) {
    private val overlays = linkedMapOf<ExtensionId, ManagedOverlay>()

    fun register(overlay: ManagedOverlay) {
        overlays[overlay.extensionId] = overlay
    }

    fun unregister(id: ExtensionId) {
        overlays.remove(id)?.releaseImmediate()
    }

    fun get(id: ExtensionId): ManagedOverlay? = overlays[id]

    fun setAllTemporarilyHidden(hidden: Boolean) {
        overlays.values.forEach { it.setTemporarilyHidden(hidden) }
    }

    fun hasAnyActive(): Boolean = overlays.values.any { it.isActive }

    fun isRunning(id: ExtensionId): Boolean = overlays[id]?.isActive == true

    /**
     * Enforces [maxExpandedFloating] when a new expanded floating window opens.
     * Collapses the least-recently-interacted collapsible overlay into a compact capsule
     * instead of destructively killing user state.
     */
    fun enforceConcurrentFloatingLimit(incomingId: ExtensionId): ExtensionId? {
        val expanded = overlays.values
            .filter { it.extensionId != incomingId && it.isExpandedFloatingWindow }
            .sortedBy { it.lastInteractionUptimeMs }
        if (expanded.size < maxExpandedFloating) return null
        val victim = expanded.firstOrNull { it.collapseToCapsule() }
        return victim?.extensionId
    }

    fun syncAll(context: Context, canDrawOverlays: Boolean) {
        overlays.values.forEach { it.syncFromHost(context, canDrawOverlays) }
    }

    fun dispatchScreenOff(context: Context) {
        overlays.values.forEach { it.onScreenOff(context) }
    }

    fun dispatchPermissionRevoked(context: Context) {
        overlays.values.forEach { it.onOverlayPermissionRevoked(context) }
    }

    fun releaseAll() {
        overlays.values.forEach { it.releaseImmediate() }
        overlays.clear()
    }

    fun activeSummaries(): List<ExtensionRuntimeSummary> =
        overlays.values.map { it.runtimeSummary() }.filter { it.isRunning }

    fun collectNotificationActions(context: Context, maxActions: Int = 3): List<Notification.Action> =
        overlays.values.flatMap { it.notificationActions(context) }.take(maxActions)
}
