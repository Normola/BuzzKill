package dev.buzzkill.core

/**
 * Public company registries, used to show who made a device and to pick
 * manufacturers to watch (see [Watch]).
 *
 * - Bluetooth SIG company identifiers: the 16-bit ID at the start of BLE
 *   manufacturer-specific data.
 * - IEEE OUI (MA-L): the first three bytes of a public MAC address. Most BLE
 *   devices use random addresses, so this often says nothing.
 *
 * Only Bluetooth SIG IDs can be watched: Android's hardware scan filters can
 * match manufacturer data but not an address prefix.
 */
data class Company(val source: Source, val id: String, val name: String) {
    enum class Source { BLUETOOTH_SIG, IEEE_OUI }
}

object CompanyParsers {
    const val SIG_URL =
        "https://bitbucket.org/bluetooth-SIG/public/raw/main/assigned_numbers/company_identifiers/company_identifiers.yaml"
    const val OUI_URL = "https://standards-oui.ieee.org/oui/oui.csv"

    private val sigValue = Regex("""^\s*-\s*value:\s*0x([0-9A-Fa-f]+)\s*$""")
    private val sigName = Regex("""^\s*name:\s*(?:'((?:[^']|'')*)'|"([^"]*)"|(.+?))\s*$""")

    /** Parses company_identifiers.yaml (value/name pairs) without a YAML library. */
    fun parseSig(text: String): List<Company> {
        val out = mutableListOf<Company>()
        var pending: String? = null
        for (line in text.lineSequence()) {
            sigValue.find(line)?.let { pending = it.groupValues[1].uppercase().padStart(4, '0'); return@let }
            val id = pending ?: continue
            val m = sigName.find(line) ?: continue
            val name = m.groupValues[1].replace("''", "'").ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }
            out += Company(Company.Source.BLUETOOTH_SIG, "0x$id", name)
            pending = null
        }
        return out
    }

    /** Parses IEEE oui.csv: Registry,Assignment,Organization Name,Organization Address. */
    fun parseOui(text: String): List<Company> = text.lineSequence().drop(1).mapNotNull { line ->
        val f = csvFields(line)
        if (f.size < 3 || f[1].length != 6) null
        else Company(Company.Source.IEEE_OUI, f[1].uppercase().chunked(2).joinToString(":"), f[2].trim())
    }.toList()

    private fun csvFields(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && line.getOrNull(i + 1) == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += sb.toString(); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }
}

class CompanyDirectory(companies: List<Company>) {
    val all: List<Company> = companies.sortedBy { it.name.lowercase() }
    private val sig = companies.filter { it.source == Company.Source.BLUETOOTH_SIG }.associateBy { it.id.removePrefix("0x").toInt(16) }
    private val oui = companies.filter { it.source == Company.Source.IEEE_OUI }.associateBy { it.id }

    fun bySigId(id: Int): Company? = sig[id]

    /** OUI lookup, skipped for locally administered (random/private) addresses. */
    fun byAddress(address: String): Company? {
        val first = address.take(2).toIntOrNull(16) ?: return null
        if (first and 0x02 != 0) return null
        return oui[address.take(8).uppercase()]
    }

    /** Best-effort maker for an advert: manufacturer data first, then OUI. */
    fun makerOf(adv: Advert): Company? =
        adv.manufacturerIds.firstNotNullOfOrNull(::bySigId) ?: byAddress(adv.address)

    fun search(query: String, source: Company.Source? = null, limit: Int = 200): List<Company> {
        val q = query.trim().lowercase()
        return all.asSequence()
            .filter { source == null || it.source == source }
            .filter { q.isEmpty() || it.name.lowercase().contains(q) || it.id.lowercase().contains(q) }
            .take(limit).toList()
    }
}
