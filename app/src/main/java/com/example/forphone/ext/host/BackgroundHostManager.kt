package com.example.forphone.ext.host

import android.content.Context
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.model.ExtensionRuntimeSummary

/**
 * Host-managed native background channels reserved for event-driven extensions
 * (Phase 1A: AccessibilityRules; Phase 3: permanent DeviceLink).
 */
internal enum class BackgroundChannel { AccessibilityRules, DeviceLink }

internal interface BackgroundTriggerProvider {
    val extensionId: ExtensionId
    val channel: BackgroundChannel
    val isBackgroundActive: Boolean

    fun onHostStarted(context: Context)
    fun onHostStopped(context: Context)
    fun runtimeSummary(): ExtensionRuntimeSummary
}

/**
 * Coordinates host-managed background providers separately from floating overlay windows
 * so LightService stays clean and modular as background capabilities are introduced.
 */
internal class BackgroundHostManager {
    private val providers = linkedMapOf<ExtensionId, BackgroundTriggerProvider>()

    fun register(provider: BackgroundTriggerProvider) {
        providers[provider.extensionId] = provider
    }

    fun unregister(id: ExtensionId, context: Context) {
        providers.remove(id)?.onHostStopped(context)
    }

    fun hasAnyActive(): Boolean = providers.values.any { it.isBackgroundActive }

    fun hasActiveChannel(channel: BackgroundChannel): Boolean =
        providers.values.any { it.channel == channel && it.isBackgroundActive }

    fun activeSummaries(): List<ExtensionRuntimeSummary> =
        providers.values.map { it.runtimeSummary() }.filter { it.isRunning }

    fun stopAll(context: Context) {
        providers.values.forEach { it.onHostStopped(context) }
        providers.clear()
    }
}
