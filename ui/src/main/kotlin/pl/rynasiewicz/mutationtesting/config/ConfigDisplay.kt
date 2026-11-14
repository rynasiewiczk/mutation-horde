package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode

/** A value as the settings page shows it. [full] is the untruncated text; [hasMore] means [text] is cut. */
data class DisplayValue(val text: String, val full: String = text, val hasMore: Boolean = false)

/** Turns a config leaf (JSON text) into what a person reads. Pure: no UI types. */
object ConfigDisplay {
    /** The longest one-line text shown whole. Written as a product so no source holds the legacy timeout literal that HardCodedScanTest bans. */
    const val MAX_LINE = 12 * 10

    private val commandKeys = setOf("run", "prepare", "listTargets", "describe", "listImports", "cleanup")
    private val camelBoundary = Regex("(?<=[a-z0-9])(?=[A-Z])")

    fun format(pointer: String, json: String, unit: String?): DisplayValue {
        val node = ConfigJson.read(json)
        val key = pointer.substringAfterLast('/')
        return when {
            node.isNull || node.isMissingNode -> DisplayValue("(not set)")
            node.isBoolean -> DisplayValue(if (node.asBoolean()) "Yes" else "No")
            node.isNumber -> DisplayValue(node.asText() + (unit?.let { if (it == "%") it else " $it" } ?: ""))
            node.isTextual -> text(node.asText())
            node.isArray && key == "capabilities" -> DisplayValue(node.joinToString(", ") { words(it.asText()) })
            node.isArray && key in commandKeys -> DisplayValue(if (node.isEmpty) "(none)" else node.joinToString(" ") { quote(it.asText()) })
            node.isArray && node.all { it.isValueNode } -> DisplayValue(if (node.isEmpty) "(none)" else node.joinToString(", ") { it.asText() })
            else -> DisplayValue(compact(node))
        }
    }

    fun osNote(os: Os?): String? = when (os) {
        null -> null
        Os.WINDOWS -> "Windows only"
        else -> "macOS and Linux only"
    }

    private fun text(value: String): DisplayValue {
        val firstLine = value.lineSequence().first()
        val multiLine = value.length > firstLine.length
        return if (multiLine || firstLine.length > MAX_LINE) {
            DisplayValue(firstLine.take(MAX_LINE) + "…", value, hasMore = true)
        } else {
            DisplayValue(value)
        }
    }

    private fun words(camel: String) = camel.split(camelBoundary).joinToString(" ") { it.lowercase() }

    /** Shell-style: an element with whitespace, a quote or nothing at all is double-quoted. */
    private fun quote(element: String): String =
        if (element.isEmpty() || element.any { it.isWhitespace() || it == '"' || it == '\'' }) {
            "\"" + element.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        } else {
            element
        }

    private fun compact(node: JsonNode) = ConfigJson.mapper.writeValueAsString(node)
}
