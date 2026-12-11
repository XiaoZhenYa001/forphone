package com.example.forphone.ext.host

import android.content.Context
import android.view.View
import com.example.forphone.ext.model.ExtensionDescriptor
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.model.ReceiptTone

/**
 * Host callbacks exposed to any [SidebarSlotProvider] when rendering or interacting inside [LightSidebar].
 */
internal interface SidebarHostCallbacks {
    fun openInlinePanel(extensionId: ExtensionId, isSettingsFace: Boolean = false)
    fun showReceipt(text: String, tone: ReceiptTone = ReceiptTone.Success, durationMs: Long = 1400L)
    fun backToTools()
    fun collapseSidebar()
    fun collapseIfNotPinned()
    fun createInPlacePinButton(): View
    fun detachCurrentPanel(onDetached: (screenX: Int, screenY: Int) -> Unit)
    fun openAppRoute(route: AppRoute)
    fun requestServiceRefresh()
}

/**
 * Uniform sidebar slot contract decoupling [LightSidebar] from concrete tool logic.
 * Built-in tools and future extensions both implement this interface to participate
 * in the edge tool rail, settings face flip, and 174dp inline panel container.
 */
internal interface SidebarSlotProvider {
    val descriptor: ExtensionDescriptor

    fun isRunning(): Boolean

    /** Lightweight state key used by LightSidebar.sync() to detect meaningful UI updates. */
    fun stateSignature(): String

    /** Triggered when the user taps this tool on the sidebar's Tools face. */
    fun onToolFaceClick(context: Context, host: SidebarHostCallbacks)

    /**
     * Triggered when the user taps this tool on the sidebar's Settings face.
     * Defaults to opening an inline quick-settings panel when supported, or opening the
     * extension's full in-app detail/settings page otherwise.
     */
    fun onSettingsFaceClick(context: Context, host: SidebarHostCallbacks) {
        if (hasQuickSettings()) {
            host.openInlinePanel(descriptor.id, isSettingsFace = true)
        } else {
            host.collapseSidebar()
            host.openAppRoute(AppRoute.ExtensionDetail(descriptor.id))
        }
    }

    fun hasQuickSettings(): Boolean = false

    fun panelWidthDp(isSettingsFace: Boolean): Int = descriptor.surfaces.defaultWidthDp

    /** Builds the inline panel content for either the tool panel or quick-settings face. */
    fun buildPanelView(
        context: Context,
        isSettingsFace: Boolean,
        host: SidebarHostCallbacks
    ): View? = null

    /**
     * Called when [LightSidebar.sync] observes a host refresh while this slot is registered.
     * Returns true if the currently open panel should animate its refresh transition.
     */
    fun onHostStateSynced(
        isPanelOpen: Boolean,
        isSettingsFace: Boolean,
        host: SidebarHostCallbacks
    ): Boolean = false

    /** Called when the inline panel is closed or replaced so active timers/listeners can clean up. */
    fun onPanelDetachedFromSidebar() {}
}
