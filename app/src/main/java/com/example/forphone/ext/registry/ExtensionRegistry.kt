package com.example.forphone.ext.registry

import androidx.compose.ui.graphics.Color
import com.example.forphone.CoolTint
import com.example.forphone.R
import com.example.forphone.WarmTint
import com.example.forphone.ext.host.AppRoute
import com.example.forphone.ext.model.BuiltInExtensionIds
import com.example.forphone.ext.model.ExtensionDescriptor
import com.example.forphone.ext.model.ExtensionIconSpec
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.model.ExtensionOrigin
import com.example.forphone.ext.model.ExtensionRunMode
import com.example.forphone.ext.model.ExtensionSurfaceSpec
import com.example.forphone.ext.model.PipePortType
import com.example.forphone.ext.model.SidebarInvokeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object BuiltInExtensions {
    val KeepAwake = ExtensionDescriptor(
        id = BuiltInExtensionIds.KeepAwake,
        origin = ExtensionOrigin.BuiltIn,
        runMode = ExtensionRunMode.OnDemand,
        name = "屏幕常亮",
        summary = "按需设定亮屏时长",
        version = "1.0.0",
        icon = ExtensionIconSpec.Drawable(R.drawable.design_sun),
        sidebarIcon = ExtensionIconSpec.Drawable(R.drawable.ic_sun),
        miniSidebarIcon = ExtensionIconSpec.Drawable(R.drawable.design_mini_sun),
        accentTint = WarmTint,
        surfaces = ExtensionSurfaceSpec(
            sidebarSupported = true,
            defaultShownInSidebar = true,
            sidebarInvokeMode = SidebarInvokeMode.InlinePanel,
            allowPinDetach = true,
            floatingSupported = true,
            defaultWidthDp = 174,
            allowCapsule = true,
            needsIme = false,
            homeCardSupported = true,
            defaultPinnedToHome = true
        )
    )

    val ReferenceImage = ExtensionDescriptor(
        id = BuiltInExtensionIds.ReferenceImage,
        origin = ExtensionOrigin.BuiltIn,
        runMode = ExtensionRunMode.OnDemand,
        name = "悬浮参考图",
        summary = "抓屏或选图框选贴在屏幕上",
        version = "1.0.0",
        icon = ExtensionIconSpec.Drawable(R.drawable.ic_crop),
        sidebarIcon = ExtensionIconSpec.Drawable(R.drawable.ic_crop),
        miniSidebarIcon = ExtensionIconSpec.Drawable(R.drawable.ic_crop),
        accentTint = Color(0xFFECE7F9),
        surfaces = ExtensionSurfaceSpec(
            sidebarSupported = true,
            defaultShownInSidebar = true,
            sidebarInvokeMode = SidebarInvokeMode.InlinePanel,
            allowPinDetach = true,
            floatingSupported = true,
            defaultWidthDp = 174,
            allowCapsule = false,
            needsIme = false,
            homeCardSupported = true,
            defaultPinnedToHome = true
        ),
        outputPorts = setOf(PipePortType.Image)
    )

    val SnippetBlocks = ExtensionDescriptor(
        id = BuiltInExtensionIds.SnippetBlocks,
        origin = ExtensionOrigin.BuiltIn,
        runMode = ExtensionRunMode.OnDemand,
        name = "分段浮块",
        summary = "空白输入与拖拽合并自动编号",
        version = "1.0.0",
        icon = ExtensionIconSpec.Drawable(R.drawable.ic_snippet),
        sidebarIcon = ExtensionIconSpec.Drawable(R.drawable.ic_snippet),
        miniSidebarIcon = ExtensionIconSpec.Drawable(R.drawable.ic_snippet),
        accentTint = CoolTint,
        surfaces = ExtensionSurfaceSpec(
            sidebarSupported = true,
            defaultShownInSidebar = true,
            sidebarInvokeMode = SidebarInvokeMode.DetachedOverlay,
            allowPinDetach = true,
            floatingSupported = true,
            defaultWidthDp = 174,
            allowCapsule = true,
            needsIme = true,
            homeCardSupported = true,
            defaultPinnedToHome = true
        ),
        inputPorts = setOf(PipePortType.Text, PipePortType.Snippet),
        outputPorts = setOf(PipePortType.Text, PipePortType.Snippet)
    )

    val all: List<ExtensionDescriptor> = listOf(KeepAwake, ReferenceImage, SnippetBlocks)
}

/**
 * Unified dynamic registry hosting both first-party built-in tools (Dogfooding)
 * and future user-installed extensions.
 */
internal object ExtensionRegistry {
    private val _extensions = MutableStateFlow(BuiltInExtensions.all)
    val extensions: StateFlow<List<ExtensionDescriptor>> = _extensions.asStateFlow()

    fun allIds(): List<ExtensionId> = _extensions.value.map { it.id }

    fun findById(id: ExtensionId): ExtensionDescriptor? = _extensions.value.firstOrNull { it.id == id }

    fun registerDynamic(descriptor: ExtensionDescriptor) {
        if (descriptor.id.isBuiltIn) return
        val current = _extensions.value
        val existingIndex = current.indexOfFirst { it.id == descriptor.id }
        _extensions.value = if (existingIndex >= 0) {
            current.toMutableList().apply { set(existingIndex, descriptor) }
        } else {
            current + descriptor
        }
    }

    fun unregisterDynamic(id: ExtensionId) {
        if (id.isBuiltIn) return
        _extensions.value = _extensions.value.filterNot { it.id == id }
    }

    /** Extensions eligible for sidebar display, ordered according to user preference. */
    fun allSidebarEligibleOrdered(prefs: ExtensionPrefsSnapshot): List<ExtensionDescriptor> {
        val byId = _extensions.value
            .filter { it.surfaces.sidebarSupported && it.id in prefs.enabledIds }
            .associateBy { it.id }
        val ordered = prefs.sidebarOrder.mapNotNull { byId[it] }
        val remaining = byId.values.filter { it !in ordered }
        return ordered + remaining
    }

    /** Extensions currently active in the edge sidebar tool column. */
    fun orderedSidebarExtensions(prefs: ExtensionPrefsSnapshot): List<ExtensionDescriptor> =
        allSidebarEligibleOrdered(prefs).filter { it.id in prefs.sidebarVisibleIds }

    /** Extensions pinned to the main Tools home workbench. */
    fun homePinnedExtensions(prefs: ExtensionPrefsSnapshot): List<ExtensionDescriptor> =
        _extensions.value.filter {
            it.surfaces.homeCardSupported &&
                it.id in prefs.enabledIds &&
                it.id in prefs.homePinnedIds
        }

    /** Enabled extensions declaring support for receiving a specific cross-tool pipe payload. */
    fun queryByInputPort(port: PipePortType, prefs: ExtensionPrefsSnapshot): List<ExtensionDescriptor> =
        _extensions.value.filter { it.id in prefs.enabledIds && port in it.inputPorts }

    fun titleFor(route: AppRoute): String = when (route) {
        AppRoute.Tools -> "我的工具"
        AppRoute.Devices -> "设备"
        AppRoute.Extensions -> "扩展"
        AppRoute.Layout -> "侧边栏"
        AppRoute.Settings -> "设置"
        is AppRoute.ExtensionDetail -> findById(route.id)?.name ?: "扩展详情"
        is AppRoute.ExtensionCreateWizard -> "新建扩展"
        is AppRoute.ExtensionImportReview -> "导入扩展"
        is AppRoute.ExtensionCustomize -> "深度定制"
        is AppRoute.ExtensionDiagnostics -> "运行诊断"
    }
}
