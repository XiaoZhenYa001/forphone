package com.example.forphone.ext.host

import com.example.forphone.ext.model.BuiltInExtensionIds
import com.example.forphone.ext.model.ExtensionId

/**
 * Zero-dependency serializable app route supporting both top-level tabs and parametric
 * extension destinations while preserving MainActivity's ArrayList<String> rememberSaveable stack.
 */
internal sealed interface AppRoute {
    fun encode(): String

    data object Tools : AppRoute { override fun encode() = "tab:tools" }
    data object Devices : AppRoute { override fun encode() = "tab:devices" }
    data object Extensions : AppRoute { override fun encode() = "tab:extensions" }
    data object Layout : AppRoute { override fun encode() = "sys:layout" }
    data object Settings : AppRoute { override fun encode() = "sys:settings" }

    data class ExtensionDetail(val id: ExtensionId) : AppRoute {
        override fun encode() = "ext:detail:${id.raw}"
    }

    data class ExtensionCreateWizard(val templateId: String? = null) : AppRoute {
        override fun encode() = "ext:create:${templateId.orEmpty()}"
    }

    data class ExtensionImportReview(val draftId: String) : AppRoute {
        override fun encode() = "ext:import:$draftId"
    }

    data class ExtensionCustomize(val id: ExtensionId) : AppRoute {
        override fun encode() = "ext:customize:${id.raw}"
    }

    data class ExtensionDiagnostics(val id: ExtensionId) : AppRoute {
        override fun encode() = "ext:diag:${id.raw}"
    }

    companion object {
        const val EXTRA_ROUTE = "forphone_route"

        val PrimaryTabs: List<AppRoute> = listOf(Tools, Devices, Extensions)

        fun decode(raw: String?): AppRoute = when {
            raw.isNullOrBlank() -> Tools
            raw == "tab:tools" || raw == "Tools" -> Tools
            raw == "tab:devices" || raw == "Devices" -> Devices
            raw == "tab:extensions" || raw == "Extensions" -> Extensions
            raw == "sys:layout" || raw == "Layout" -> Layout
            raw == "sys:settings" || raw == "Settings" -> Settings
            // Backward-compatibility for pre-Phase-0 Destination enum names
            raw == "Timer" -> ExtensionDetail(BuiltInExtensionIds.KeepAwake)
            raw == "Reference" -> ExtensionDetail(BuiltInExtensionIds.ReferenceImage)
            raw == "Snippets" -> ExtensionDetail(BuiltInExtensionIds.SnippetBlocks)
            raw.startsWith("ext:detail:") -> {
                val id = raw.removePrefix("ext:detail:").trim()
                if (id.isEmpty()) Tools else ExtensionDetail(ExtensionId(id))
            }
            raw.startsWith("ext:create:") -> {
                ExtensionCreateWizard(raw.removePrefix("ext:create:").trim().ifEmpty { null })
            }
            raw.startsWith("ext:import:") -> {
                val draft = raw.removePrefix("ext:import:").trim()
                if (draft.isEmpty()) Extensions else ExtensionImportReview(draft)
            }
            raw.startsWith("ext:customize:") -> {
                val id = raw.removePrefix("ext:customize:").trim()
                if (id.isEmpty()) Extensions else ExtensionCustomize(ExtensionId(id))
            }
            raw.startsWith("ext:diag:") -> {
                val id = raw.removePrefix("ext:diag:").trim()
                if (id.isEmpty()) Extensions else ExtensionDiagnostics(ExtensionId(id))
            }
            else -> Tools
        }
    }
}
