package com.example.forphone.ext.model

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color

@JvmInline
internal value class ExtensionId(val raw: String) {
    val isBuiltIn: Boolean get() = raw.startsWith("builtin.")
}

internal object BuiltInExtensionIds {
    val KeepAwake = ExtensionId("builtin.keep_awake")
    val ReferenceImage = ExtensionId("builtin.reference_image")
    val SnippetBlocks = ExtensionId("builtin.snippet_blocks")

    val defaultSidebarOrder: List<ExtensionId> = listOf(KeepAwake, ReferenceImage, SnippetBlocks)
}

internal enum class ExtensionOrigin { BuiltIn, Template, Imported }

internal enum class ExtensionRunMode {
    /** Cold-started only when triggered by user from sidebar, home, or pipe menu. */
    OnDemand,

    /** Registered with host-managed native background daemon (e.g., a11y rules, device link). */
    BackgroundHosted
}

internal enum class SidebarInvokeMode {
    /** Execute immediately, collapse sidebar, and show an in-place micro receipt. */
    DirectAction,

    /** Expand inside the 174dp sidebar panel (optionally detachable to floating window). */
    InlinePanel,

    /** Spawn or focus an independent floating window / capsule directly. */
    DetachedOverlay,

    /** Collapse sidebar and route to an in-app screen. */
    OpenPage
}

internal enum class ExtensionLifecycleState {
    Installed, Enabled, Active, Suspended, Faulted
}

internal enum class PipePortType { Text, Image, Snippet, Url }

internal enum class ReceiptTone { Info, Success, Warn, Danger }

internal sealed interface ExtensionIconSpec {
    data class Drawable(@DrawableRes val resId: Int) : ExtensionIconSpec
    data class Preset(val name: String) : ExtensionIconSpec
    data class AssetFile(val relativePath: String) : ExtensionIconSpec
    data class Emoji(val glyph: String) : ExtensionIconSpec
}

internal data class ExtensionSurfaceSpec(
    val sidebarSupported: Boolean = true,
    val defaultShownInSidebar: Boolean = true,
    val sidebarInvokeMode: SidebarInvokeMode = SidebarInvokeMode.InlinePanel,
    val allowPinDetach: Boolean = true,
    val floatingSupported: Boolean = true,
    val defaultWidthDp: Int = 180,
    val allowCapsule: Boolean = true,
    val needsIme: Boolean = false,
    val homeCardSupported: Boolean = true,
    val defaultPinnedToHome: Boolean = false
)

internal data class ExtensionDescriptor(
    val id: ExtensionId,
    val origin: ExtensionOrigin,
    val runMode: ExtensionRunMode = ExtensionRunMode.OnDemand,
    val name: String,
    val summary: String,
    val version: String,
    val icon: ExtensionIconSpec,
    val sidebarIcon: ExtensionIconSpec = icon,
    val miniSidebarIcon: ExtensionIconSpec = sidebarIcon,
    val accentTint: Color,
    val surfaces: ExtensionSurfaceSpec,
    val inputPorts: Set<PipePortType> = emptySet(),
    val outputPorts: Set<PipePortType> = emptySet()
)

internal data class ExtensionRuntimeSummary(
    val extensionId: ExtensionId,
    val state: ExtensionLifecycleState = ExtensionLifecycleState.Enabled,
    val isRunning: Boolean = false,
    val badgeText: String? = null,
    val capsuleTitle: String? = null,
    val capsuleValue: String? = null,
    val notificationLabel: String? = null,
    val notificationHint: String? = null,
    val lastErrorSummary: String? = null
)
