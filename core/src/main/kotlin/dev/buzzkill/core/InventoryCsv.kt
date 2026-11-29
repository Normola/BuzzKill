package dev.buzzkill.core

/** One entry in the user's manufacturer list. [alert] makes it a [Watch]. */
data class InventoryEntry(val company: Company, val note: String = "", val alert: Boolean = false) {
    val key: Pair<Company.Source, String> get() = company.source to company.id
}

/**
 * The manufacturer list as CSV: `source,id,name,note,alert`, every field
 * quoted. Import accepts that, plus hand-edited variants: columns matched by
 * header in any order, `alert` optional, IDs like `4C`, `0x4c`, `00-1a-7d`.
 */
object InventoryCsv {
    const val HEADER = "source,id,name,note,alert"

    fun format(entries: List<InventoryEntry>): String {
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        return HEADER + "\n" + entries.joinToString("\n") { e ->
            listOf(e.company.source.name, e.company.id, e.company.name, e.note, e.alert.toString()).joinToString(",", transform = ::q)
        }
    }

    data class Result(val entries: List<InventoryEntry>, val skipped: List<String>)

    /** [nameOf] fills in a missing name, e.g. from the downloaded registries. */
    fun parse(text: String, nameOf: (Company.Source, String) -> String? = { _, _ -> null }): Result {
        val records = records(text.removePrefix("﻿")).filter { r -> r.any { it.isNotBlank() } }
        if (records.isEmpty()) return Result(emptyList(), emptyList())

        val header = records.first().map { it.trim().lowercase() }
        val hasHeader = "source" in header && "id" in header
        val col = if (hasHeader) header.withIndex().associate { (i, h) -> h to i }
            else HEADER.split(",").withIndex().associate { (i, h) -> h to i }
        val rows = if (hasHeader) records.drop(1) else records

        val out = LinkedHashMap<Pair<Company.Source, String>, InventoryEntry>()
        val skipped = mutableListOf<String>()
        rows.forEachIndexed { n, r ->
            val line = n + if (hasHeader) 2 else 1
            fun f(name: String) = col[name]?.let { r.getOrNull(it) }?.trim().orEmpty()
            val source = source(f("source")) ?: return@forEachIndexed run { skipped += "row $line: unknown source '${f("source")}'" }
            val id = normaliseId(source, f("id")) ?: return@forEachIndexed run { skipped += "row $line: bad ID '${f("id")}'" }
            val name = f("name").ifEmpty { nameOf(source, id) ?: id }
            val alert = f("alert").lowercase() in setOf("true", "yes", "y", "1")
            out[source to id] = InventoryEntry(Company(source, id, name), f("note"), alert)
        }
        return Result(out.values.toList(), skipped)
    }

    /** Imported entries replace existing ones with the same source and ID; the rest are kept. */
    fun merge(existing: List<InventoryEntry>, imported: List<InventoryEntry>): List<InventoryEntry> {
        val keys = imported.map { it.key }.toSet()
        return existing.filterNot { it.key in keys } + imported
    }

    private fun source(s: String): Company.Source? = when (s.uppercase().replace(" ", "_")) {
        "BLUETOOTH_SIG", "BT_SIG", "SIG" -> Company.Source.BLUETOOTH_SIG
        "IEEE_OUI", "OUI" -> Company.Source.IEEE_OUI
        else -> null
    }

    fun normaliseId(source: Company.Source, raw: String): String? {
        val hex = raw.trim().removePrefix("0x").removePrefix("0X").replace(":", "").replace("-", "")
        if (hex.isEmpty() || hex.any { it.digitToIntOrNull(16) == null }) return null
        return when (source) {
            Company.Source.BLUETOOTH_SIG -> if (hex.length > 4) null else "0x" + hex.uppercase().padStart(4, '0')
            Company.Source.IEEE_OUI -> if (hex.length != 6) null else hex.uppercase().chunked(2).joinToString(":")
        }
    }

    /** RFC 4180 records: quoted fields may hold commas, doubled quotes and newlines. */
    internal fun records(text: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        fun endField() { row += sb.toString(); sb.clear() }
        fun endRow() { endField(); out += row; row = mutableListOf() }
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                !quoted && c == ',' -> endField()
                !quoted && c == '\r' -> { if (text.getOrNull(i + 1) == '\n') i++; endRow() }
                !quoted && c == '\n' -> endRow()
                else -> sb.append(c)
            }
            i++
        }
        if (sb.isNotEmpty() || row.isNotEmpty()) endRow()
        return out
    }
}
