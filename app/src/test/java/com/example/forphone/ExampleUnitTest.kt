package com.example.forphone

import android.content.Context
import androidx.compose.ui.graphics.Color
import com.example.forphone.ext.host.AppRoute
import com.example.forphone.ext.host.ManagedOverlay
import com.example.forphone.ext.host.OverlayHostManager
import com.example.forphone.ext.model.BuiltInExtensionIds
import com.example.forphone.ext.model.ExtensionDescriptor
import com.example.forphone.ext.model.ExtensionIconSpec
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.model.ExtensionOrigin
import com.example.forphone.ext.model.ExtensionRuntimeSummary
import com.example.forphone.ext.model.ExtensionSurfaceSpec
import com.example.forphone.ext.model.PipePortType
import com.example.forphone.ext.registry.ExtensionPrefsCodec
import com.example.forphone.ext.registry.ExtensionPrefsSnapshot
import com.example.forphone.ext.registry.ExtensionRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class ExampleUnitTest {
    @Test
    fun formatDurationCompact_handlesCommonUnits() {
        assertEquals("0秒", formatDurationCompact(0))
        assertEquals("45秒", formatDurationCompact(45))
        assertEquals("5分", formatDurationCompact(300))
        assertEquals("1分30秒", formatDurationCompact(90))
        assertEquals("1小时", formatDurationCompact(3600))
        assertEquals("1时15分", formatDurationCompact(4500))
        assertEquals("99时59分59秒", formatDurationCompact(MAX_SECONDS + 500))
    }

    @Test
    fun formatCountdownClock_formatsTabularReadout() {
        assertEquals("00:00", formatCountdownClock(0))
        assertEquals("04:59", formatCountdownClock(299))
        assertEquals("59:59", formatCountdownClock(3599))
        assertEquals("01:00:00", formatCountdownClock(3600))
        assertEquals("99:59:59", formatCountdownClock(MAX_SECONDS.toLong()))
    }

    @Test
    fun edgeVerticalAnchor_defaultsTo65PercentAndRespectsBounds() {
        val defaultPercent = ((0.5f + DEFAULT_EDGE_OFFSET_Y) * 100f).roundToInt()
        val minPercent = ((0.5f + MIN_EDGE_OFFSET_Y) * 100f).roundToInt()
        val maxPercent = ((0.5f + MAX_EDGE_OFFSET_Y) * 100f).roundToInt()
        assertEquals(65, defaultPercent)
        assertEquals(20, minPercent)
        assertEquals(85, maxPercent)
        assertTrue(DEFAULT_EDGE_OFFSET_Y in MIN_EDGE_OFFSET_Y..MAX_EDGE_OFFSET_Y)
    }

    @Test
    fun chineseSectionPrefix_generatesExpectedOrdinals() {
        assertEquals("一、", chineseSectionPrefix(0))
        assertEquals("二、", chineseSectionPrefix(1))
        assertEquals("三、", chineseSectionPrefix(2))
        assertEquals("十、", chineseSectionPrefix(9))
        assertEquals("十一、", chineseSectionPrefix(10))
        assertEquals("二十、", chineseSectionPrefix(19))
        assertEquals("二十三、", chineseSectionPrefix(22))
    }

    @Test
    fun snippetBlock_formatsSingleAndMergedSectionsCleanly() {
        val single = SnippetBlock(sections = listOf(SnippetSection(text = "核对尺寸 120cm")))
        assertEquals("核对尺寸 120cm", single.formattedCopyText())

        val merged = SnippetBlock(
            sections = listOf(
                SnippetSection(text = "主料：面粉 300g"),
                SnippetSection(text = "配料：酵母 3g"),
                SnippetSection(text = "烘焙：180度 20分钟")
            )
        )
        assertEquals(
            "一、主料：面粉 300g\n二、配料：酵母 3g\n三、烘焙：180度 20分钟",
            merged.formattedCopyText()
        )
    }

    @Test
    fun appRoute_encodesDecodesAndPreservesLegacyEnumNames() {
        val routes = listOf(
            AppRoute.Tools,
            AppRoute.Devices,
            AppRoute.Extensions,
            AppRoute.Layout,
            AppRoute.Settings,
            AppRoute.ExtensionDetail(BuiltInExtensionIds.KeepAwake),
            AppRoute.ExtensionDetail(ExtensionId("user.quick_fx")),
            AppRoute.ExtensionCreateWizard("tpl.calculator_form"),
            AppRoute.ExtensionCreateWizard(null),
            AppRoute.ExtensionImportReview("draft_42"),
            AppRoute.ExtensionCustomize(ExtensionId("user.quick_fx")),
            AppRoute.ExtensionDiagnostics(ExtensionId("user.quick_fx"))
        )
        routes.forEach { route ->
            assertEquals(route, AppRoute.decode(route.encode()))
        }
        assertEquals(AppRoute.ExtensionDetail(BuiltInExtensionIds.KeepAwake), AppRoute.decode("Timer"))
        assertEquals(AppRoute.ExtensionDetail(BuiltInExtensionIds.ReferenceImage), AppRoute.decode("Reference"))
        assertEquals(AppRoute.ExtensionDetail(BuiltInExtensionIds.SnippetBlocks), AppRoute.decode("Snippets"))
        assertEquals(AppRoute.Tools, AppRoute.decode("unknown_garbage"))
    }

    @Test
    fun extensionPrefsCodec_migratesLegacyFlagsAndReordersSafely() {
        val migrated = ExtensionPrefsCodec.migrateLegacySidebarVisibility(
            showLight = true,
            showReference = false,
            showSnippet = true
        )
        assertEquals(true, migrated[BuiltInExtensionIds.KeepAwake])
        assertEquals(false, migrated[BuiltInExtensionIds.ReferenceImage])
        assertEquals(true, migrated[BuiltInExtensionIds.SnippetBlocks])

        val initial = BuiltInExtensionIds.defaultSidebarOrder
        val moved = ExtensionPrefsCodec.moveOrder(initial, fromIndex = 2, toIndex = 0)
        assertEquals(
            listOf(BuiltInExtensionIds.SnippetBlocks, BuiltInExtensionIds.KeepAwake, BuiltInExtensionIds.ReferenceImage),
            moved
        )

        val encoded = ExtensionPrefsCodec.encodeOrder(moved)
        assertEquals(moved, ExtensionPrefsCodec.decodeOrder(encoded))

        val extraId = ExtensionId("user.quote_formatter")
        val merged = ExtensionPrefsCodec.mergeKnownOrder(moved, initial + extraId)
        assertEquals(moved + extraId, merged)
    }

    @Test
    fun extensionRegistry_respectsPipeOnlyAndSidebarOrder() {
        val pipeOnlyId = ExtensionId("user.quote_formatter")
        val pipeOnlyExt = ExtensionDescriptor(
            id = pipeOnlyId,
            origin = ExtensionOrigin.Imported,
            name = "报价排版",
            summary = "把分段浮块排成标准报价单",
            version = "1.0.0",
            icon = ExtensionIconSpec.Emoji("📋"),
            accentTint = Color(0xFFEEEAF8),
            surfaces = ExtensionSurfaceSpec(
                sidebarSupported = false,
                defaultShownInSidebar = false,
                homeCardSupported = false,
                defaultPinnedToHome = false
            ),
            inputPorts = setOf(PipePortType.Snippet, PipePortType.Text),
            outputPorts = setOf(PipePortType.Text)
        )
        try {
            ExtensionRegistry.registerDynamic(pipeOnlyExt)
            val prefs = ExtensionPrefsSnapshot(
                enabledIds = (BuiltInExtensionIds.defaultSidebarOrder + pipeOnlyId).toSet(),
                sidebarVisibleIds = setOf(BuiltInExtensionIds.SnippetBlocks, BuiltInExtensionIds.KeepAwake, pipeOnlyId),
                homePinnedIds = setOf(BuiltInExtensionIds.KeepAwake),
                sidebarOrder = listOf(BuiltInExtensionIds.SnippetBlocks, BuiltInExtensionIds.KeepAwake, BuiltInExtensionIds.ReferenceImage)
            )

            // Pipe-only extension must NOT appear in sidebar even if its ID is in sidebarVisibleIds
            val sidebar = ExtensionRegistry.orderedSidebarExtensions(prefs)
            assertEquals(listOf(BuiltInExtensionIds.SnippetBlocks, BuiltInExtensionIds.KeepAwake), sidebar.map { it.id })

            // Pipe query MUST discover both built-in SnippetBlocks and the pipe-only formatter
            val snippetReceivers = ExtensionRegistry.queryByInputPort(PipePortType.Snippet, prefs).map { it.id }
            assertTrue(pipeOnlyId in snippetReceivers)
            assertTrue(BuiltInExtensionIds.SnippetBlocks in snippetReceivers)
        } finally {
            ExtensionRegistry.unregisterDynamic(pipeOnlyId)
            assertNull(ExtensionRegistry.findById(pipeOnlyId))
        }
    }

    @Test
    fun overlayHostManager_enforcesConcurrentLimitByLruAndPropagatesHidden() {
        class FakeOverlay(
            override val extensionId: ExtensionId,
            override var lastInteractionUptimeMs: Long,
            private val canCollapse: Boolean
        ) : ManagedOverlay {
            override var isActive: Boolean = true
            override var isExpandedFloatingWindow: Boolean = true
            var hidden: Boolean = false
            var collapsedCalled: Boolean = false

            override fun setTemporarilyHidden(hidden: Boolean) { this.hidden = hidden }
            override fun collapseToCapsule(): Boolean {
                if (!canCollapse) return false
                collapsedCalled = true
                isExpandedFloatingWindow = false
                return true
            }
            override fun syncFromHost(context: Context, canDrawOverlays: Boolean) = Unit
            override fun onScreenOff(context: Context) = Unit
            override fun onOverlayPermissionRevoked(context: Context) = Unit
            override fun releaseImmediate() { isActive = false; isExpandedFloatingWindow = false }
            override fun runtimeSummary() = ExtensionRuntimeSummary(extensionId, isRunning = isActive)
        }

        val host = OverlayHostManager(maxExpandedFloating = 2)
        val oldest = FakeOverlay(ExtensionId("user.a"), lastInteractionUptimeMs = 100L, canCollapse = true)
        val newer = FakeOverlay(ExtensionId("user.b"), lastInteractionUptimeMs = 500L, canCollapse = true)
        host.register(oldest)
        host.register(newer)

        assertTrue(host.hasAnyActive())
        host.setAllTemporarilyHidden(true)
        assertTrue(oldest.hidden && newer.hidden)
        host.setAllTemporarilyHidden(false)
        assertFalse(oldest.hidden || newer.hidden)

        // Incoming 3rd expanded window exceeds cap=2 -> oldest LRU collapsible overlay must collapse
        val victim = host.enforceConcurrentFloatingLimit(ExtensionId("user.c"))
        assertEquals(oldest.extensionId, victim)
        assertTrue(oldest.collapsedCalled)
        assertFalse(oldest.isExpandedFloatingWindow)
        assertFalse(newer.collapsedCalled)
        assertTrue(newer.isExpandedFloatingWindow)

        // Now only 1 expanded remains -> another incoming window does not evict anyone
        assertNull(host.enforceConcurrentFloatingLimit(ExtensionId("user.d")))
    }
}
