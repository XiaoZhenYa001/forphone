package com.example.forphone.ext.registry

import android.content.Context
import com.example.forphone.SHOW_IN_SIDEBAR_LIGHT
import com.example.forphone.SHOW_IN_SIDEBAR_REFERENCE
import com.example.forphone.SHOW_IN_SIDEBAR_SNIPPET
import com.example.forphone.ext.model.BuiltInExtensionIds
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.options
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ExtensionPrefsSnapshot(
    val enabledIds: Set<ExtensionId> = BuiltInExtensionIds.defaultSidebarOrder.toSet(),
    val sidebarVisibleIds: Set<ExtensionId> = BuiltInExtensionIds.defaultSidebarOrder.toSet(),
    val homePinnedIds: Set<ExtensionId> = BuiltInExtensionIds.defaultSidebarOrder.toSet(),
    val sidebarOrder: List<ExtensionId> = BuiltInExtensionIds.defaultSidebarOrder
)

/**
 * Pure JVM-testable codec & normalization utilities for extension preferences.
 */
internal object ExtensionPrefsCodec {
    fun encodeOrder(ids: List<ExtensionId>): String =
        ids.distinct().joinToString(",") { it.raw }

    fun decodeOrder(raw: String?, fallback: List<ExtensionId> = BuiltInExtensionIds.defaultSidebarOrder): List<ExtensionId> {
        if (raw.isNullOrBlank()) return fallback
        val cleaned = raw.trim().removePrefix("[").removeSuffix("]")
        val parsed = cleaned.split(',')
            .map { it.trim().trim('"') }
            .filter { it.isNotEmpty() }
            .distinct()
            .map { ExtensionId(it) }
        return if (parsed.isEmpty()) fallback else parsed
    }

    fun moveOrder(order: List<ExtensionId>, fromIndex: Int, toIndex: Int): List<ExtensionId> {
        if (order.isEmpty()) return order
        if (fromIndex !in order.indices || toIndex !in order.indices || fromIndex == toIndex) return order
        val mutable = order.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        return mutable
    }

    fun mergeKnownOrder(storedOrder: List<ExtensionId>, knownIds: List<ExtensionId>): List<ExtensionId> {
        val knownSet = knownIds.toSet()
        val filtered = storedOrder.filter { it in knownSet }
        val missing = knownIds.filter { it !in filtered }
        return filtered + missing
    }

    fun migrateLegacySidebarVisibility(
        showLight: Boolean,
        showReference: Boolean,
        showSnippet: Boolean
    ): Map<ExtensionId, Boolean> = mapOf(
        BuiltInExtensionIds.KeepAwake to showLight,
        BuiltInExtensionIds.ReferenceImage to showReference,
        BuiltInExtensionIds.SnippetBlocks to showSnippet
    )
}

/**
 * Single source of truth for per-extension enabled state, sidebar visibility, home pinning,
 * and custom sidebar ordering. Performs idempotent one-time migration from legacy light_options keys.
 */
internal object ExtensionPrefsStore {
    private const val KEY_MIGRATED_V1 = "ext_prefs_migrated_v1"
    private const val KEY_SIDEBAR_ORDER = "ext_sidebar_order_v1"
    private const val PREFIX_ENABLED = "ext_enabled_"
    private const val PREFIX_SIDEBAR = "ext_sidebar_"
    private const val PREFIX_HOME_PIN = "ext_home_pin_"

    private val _snapshot = MutableStateFlow(ExtensionPrefsSnapshot())
    val snapshot: StateFlow<ExtensionPrefsSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var migrated = false

    fun ensureMigrated(context: Context, knownIds: List<ExtensionId> = BuiltInExtensionIds.defaultSidebarOrder) {
        val prefs = context.options()
        if (!migrated && !prefs.getBoolean(KEY_MIGRATED_V1, false)) {
            val legacyMap = ExtensionPrefsCodec.migrateLegacySidebarVisibility(
                showLight = prefs.getBoolean(SHOW_IN_SIDEBAR_LIGHT, true),
                showReference = prefs.getBoolean(SHOW_IN_SIDEBAR_REFERENCE, true),
                showSnippet = prefs.getBoolean(SHOW_IN_SIDEBAR_SNIPPET, true)
            )
            val editor = prefs.edit()
            legacyMap.forEach { (id, shown) ->
                editor.putBoolean(PREFIX_ENABLED + id.raw, true)
                editor.putBoolean(PREFIX_SIDEBAR + id.raw, shown)
                editor.putBoolean(PREFIX_HOME_PIN + id.raw, true)
            }
            editor.putString(KEY_SIDEBAR_ORDER, ExtensionPrefsCodec.encodeOrder(BuiltInExtensionIds.defaultSidebarOrder))
            editor.putBoolean(KEY_MIGRATED_V1, true)
            editor.apply()
        }
        migrated = true
        reload(context, knownIds)
    }

    fun reload(context: Context, knownIds: List<ExtensionId> = ExtensionRegistry.allIds()) {
        val prefs = context.options()
        val effectiveKnown = if (knownIds.isEmpty()) BuiltInExtensionIds.defaultSidebarOrder else knownIds
        val enabled = mutableSetOf<ExtensionId>()
        val sidebar = mutableSetOf<ExtensionId>()
        val homePinned = mutableSetOf<ExtensionId>()

        for (id in effectiveKnown) {
            val desc = ExtensionRegistry.findById(id)
            val defaultSidebar = desc?.surfaces?.defaultShownInSidebar ?: true
            val defaultHome = desc?.surfaces?.defaultPinnedToHome ?: id.isBuiltIn

            if (prefs.getBoolean(PREFIX_ENABLED + id.raw, true)) {
                enabled += id
            }
            if (prefs.getBoolean(PREFIX_SIDEBAR + id.raw, defaultSidebar)) {
                sidebar += id
            }
            if (prefs.getBoolean(PREFIX_HOME_PIN + id.raw, defaultHome)) {
                homePinned += id
            }
        }

        val storedOrder = ExtensionPrefsCodec.decodeOrder(prefs.getString(KEY_SIDEBAR_ORDER, null))
        val mergedOrder = ExtensionPrefsCodec.mergeKnownOrder(storedOrder, effectiveKnown)
        _snapshot.value = ExtensionPrefsSnapshot(
            enabledIds = enabled,
            sidebarVisibleIds = sidebar,
            homePinnedIds = homePinned,
            sidebarOrder = mergedOrder
        )
    }

    fun isEnabled(id: ExtensionId): Boolean = id in _snapshot.value.enabledIds

    fun setEnabled(context: Context, id: ExtensionId, enabled: Boolean) {
        if (id.isBuiltIn) return
        context.options().edit().putBoolean(PREFIX_ENABLED + id.raw, enabled).apply()
        reload(context)
    }

    fun isShownInSidebar(id: ExtensionId): Boolean = id in _snapshot.value.sidebarVisibleIds

    fun setShownInSidebar(context: Context, id: ExtensionId, shown: Boolean) {
        val editor = context.options().edit().putBoolean(PREFIX_SIDEBAR + id.raw, shown)
        // Mirror legacy keys for built-ins so downgrade/existing readers never diverge
        when (id) {
            BuiltInExtensionIds.KeepAwake -> editor.putBoolean(SHOW_IN_SIDEBAR_LIGHT, shown)
            BuiltInExtensionIds.ReferenceImage -> editor.putBoolean(SHOW_IN_SIDEBAR_REFERENCE, shown)
            BuiltInExtensionIds.SnippetBlocks -> editor.putBoolean(SHOW_IN_SIDEBAR_SNIPPET, shown)
        }
        editor.apply()
        reload(context)
    }

    fun isPinnedToHome(id: ExtensionId): Boolean = id in _snapshot.value.homePinnedIds

    fun setPinnedToHome(context: Context, id: ExtensionId, pinned: Boolean) {
        context.options().edit().putBoolean(PREFIX_HOME_PIN + id.raw, pinned).apply()
        reload(context)
    }

    fun moveSidebarOrder(context: Context, fromIndex: Int, toIndex: Int) {
        val currentOrder = _snapshot.value.sidebarOrder
        val updated = ExtensionPrefsCodec.moveOrder(currentOrder, fromIndex, toIndex)
        if (updated == currentOrder) return
        context.options().edit().putString(KEY_SIDEBAR_ORDER, ExtensionPrefsCodec.encodeOrder(updated)).apply()
        reload(context)
    }

    fun initializeDefaultsIfAbsent(
        context: Context,
        id: ExtensionId,
        defaultSidebar: Boolean,
        defaultHomePinned: Boolean
    ) {
        val prefs = context.options()
        val editor = prefs.edit()
        var dirty = false
        if (!prefs.contains(PREFIX_ENABLED + id.raw)) {
            editor.putBoolean(PREFIX_ENABLED + id.raw, true)
            dirty = true
        }
        if (!prefs.contains(PREFIX_SIDEBAR + id.raw)) {
            editor.putBoolean(PREFIX_SIDEBAR + id.raw, defaultSidebar)
            dirty = true
        }
        if (!prefs.contains(PREFIX_HOME_PIN + id.raw)) {
            editor.putBoolean(PREFIX_HOME_PIN + id.raw, defaultHomePinned)
            dirty = true
        }
        val order = ExtensionPrefsCodec.decodeOrder(prefs.getString(KEY_SIDEBAR_ORDER, null))
        if (id !in order) {
            editor.putString(KEY_SIDEBAR_ORDER, ExtensionPrefsCodec.encodeOrder(order + id))
            dirty = true
        }
        if (dirty) editor.apply()
        reload(context)
    }

    fun removePrefs(context: Context, id: ExtensionId) {
        if (id.isBuiltIn) return
        val prefs = context.options()
        val updatedOrder = ExtensionPrefsCodec.decodeOrder(prefs.getString(KEY_SIDEBAR_ORDER, null))
            .filterNot { it == id }
        prefs.edit()
            .remove(PREFIX_ENABLED + id.raw)
            .remove(PREFIX_SIDEBAR + id.raw)
            .remove(PREFIX_HOME_PIN + id.raw)
            .putString(KEY_SIDEBAR_ORDER, ExtensionPrefsCodec.encodeOrder(updatedOrder))
            .apply()
        reload(context)
    }
}
