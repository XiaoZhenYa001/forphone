package com.example.forphone.ext.model

/**
 * Single source of truth for all extension resource & UX guardrails (see EXTENSION_DESIGN.md §7.3).
 * Centralized here so future tuning / adaptive device tiers never hunt for scattered magic numbers.
 */
internal object ExtensionGuardrails {
    const val HOST_SCHEMA_VERSION = 1
    const val HOST_API_VERSION = 1

    const val MAX_PACKAGE_BYTES = 2L * 1024L * 1024L
    const val MAX_SINGLE_FILE_BYTES = 512L * 1024L
    const val MAX_LOCAL_STORAGE_BYTES = 1024L * 1024L

    const val JS_SYNC_TIMEOUT_MS = 200L
    const val JS_MAX_HEAP_BYTES = 8L * 1024L * 1024L
    const val MIN_TIMER_INTERVAL_MS = 250L

    const val MAX_CONCURRENT_FLOATING = 4
    const val MAX_UI_NODES = 120
    const val MAX_UI_DEPTH = 8

    const val MAX_SIDEBAR_QUICK_SETTINGS = 3
    const val COMPACT_RECOMMENDED_NAME_LEN = 8
    const val COMPACT_RECOMMENDED_WIDGET_COUNT = 18
}
