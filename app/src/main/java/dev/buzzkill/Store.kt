package dev.buzzkill

import android.content.Context
import dev.buzzkill.core.Company
import dev.buzzkill.core.Device
import dev.buzzkill.core.Watch
import org.json.JSONArray
import org.json.JSONObject

/** Enrolled devices, settings and tracker state, kept in SharedPreferences. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("buzzkill", Context.MODE_PRIVATE)

    var devices: List<Device>
        get() {
            val arr = JSONArray(prefs.getString("devices", "[]"))
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Device(
                    label = o.getString("label"),
                    address = o.getString("address"),
                    name = o.optString("name").ifEmpty { null },
                    serviceUuids = o.getJSONArray("uuids").strings(),
                    manufacturerIds = o.getJSONArray("mfr").let { a -> (0 until a.length()).map(a::getInt) },
                )
            }
        }
        set(value) {
            val arr = JSONArray()
            value.forEach { d ->
                arr.put(JSONObject()
                    .put("label", d.label).put("address", d.address).put("name", d.name ?: "")
                    .put("uuids", JSONArray(d.serviceUuids)).put("mfr", JSONArray(d.manufacturerIds)))
            }
            prefs.edit().putString("devices", arr.toString()).apply()
        }

    var monitoring: Boolean
        get() = prefs.getBoolean("monitoring", false)
        set(v) = prefs.edit().putBoolean("monitoring", v).apply()

    /** Signals weaker than this are ignored, so only nearby devices alert. */
    var rssiMin: Int
        get() = prefs.getInt("rssiMin", -85)
        set(v) = prefs.edit().putInt("rssiMin", v).apply()

    var lastSeen: MutableMap<String, Long>
        get() {
            val o = JSONObject(prefs.getString("lastSeen", "{}"))
            return o.keys().asSequence().associateWith { o.getLong(it) }.toMutableMap()
        }
        set(v) = prefs.edit().putString("lastSeen", JSONObject(v as Map<*, *>).toString()).apply()

    /**
     * The user's own manufacturer list: companies picked from the public
     * registries, with notes. Bluetooth SIG entries with [InventoryEntry.alert]
     * set become [watches].
     */
    var inventory: List<InventoryEntry>
        get() {
            val arr = JSONArray(prefs.getString("inventory", "[]"))
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                InventoryEntry(
                    Company(Company.Source.valueOf(o.getString("source")), o.getString("id"), o.getString("name")),
                    o.optString("note"),
                    o.optBoolean("alert"),
                )
            }
        }
        set(value) {
            val arr = JSONArray()
            value.forEach { e ->
                arr.put(JSONObject().put("source", e.company.source.name).put("id", e.company.id)
                    .put("name", e.company.name).put("note", e.note).put("alert", e.alert))
            }
            prefs.edit().putString("inventory", arr.toString()).apply()
        }

    /** Manufacturers that raise an alert when one of their devices comes into range. */
    val watches: List<Watch>
        get() = inventory.filter { it.alert }.mapNotNull { e ->
            when (e.company.source) {
                Company.Source.BLUETOOTH_SIG ->
                    e.company.id.removePrefix("0x").toIntOrNull(16)?.let { Watch(e.company.name, companyId = it) }
                Company.Source.IEEE_OUI -> Watch(e.company.name, oui = e.company.id)
            }
        }

    /** Watches the background scan can filter on in hardware (company IDs only). */
    val backgroundWatches: List<Watch> get() = watches.filter { it.background }

    /** Per-manufacturer last sighting, for [dev.buzzkill.core.MakerTracker]. */
    var makerSeen: MutableMap<String, Long>
        get() {
            val o = JSONObject(prefs.getString("makerSeen", "{}"))
            return o.keys().asSequence().associateWith { o.getLong(it) }.toMutableMap()
        }
        set(v) = prefs.edit().putString("makerSeen", JSONObject(v as Map<*, *>).toString()).apply()

    /**
     * Saves sightings, keeping the newer time per key: the background receiver
     * and the active scan both write here, and neither should undo the other.
     * Returns the merged map.
     */
    fun mergeMakerSeen(update: Map<String, Long>): MutableMap<String, Long> {
        val merged = makerSeen
        update.forEach { (k, v) -> if (v > (merged[k] ?: 0L)) merged[k] = v }
        makerSeen = merged
        return merged
    }

    /** Hardware filters to use at most. Halved automatically when the chip runs out. */
    var filterBudget: Int
        get() = prefs.getInt("filterBudget", 16)
        set(v) = prefs.edit().putInt("filterBudget", v).apply()

    /** Which watch group the background scan is on, and how many groups there are. */
    var rotationIndex: Int
        get() = prefs.getInt("rotationIndex", 0)
        set(v) = prefs.edit().putInt("rotationIndex", v).apply()
    var rotationGroups: Int
        get() = prefs.getInt("rotationGroups", 1)
        set(v) = prefs.edit().putInt("rotationGroups", v).apply()

    /** Last background scan error, shown on the main screen. 0 = none. */
    var lastScanError: Int
        get() = prefs.getInt("lastScanError", 0)
        set(v) = prefs.edit().putInt("lastScanError", v).putLong("lastScanErrorAt", System.currentTimeMillis()).apply()
    val lastScanErrorAt: Long get() = prefs.getLong("lastScanErrorAt", 0)

    private fun JSONArray.strings() = (0 until length()).map(::getString)
}

/** [alert]: watch this maker; IEEE OUI entries alert from the active scan only. See [Store.watches]. */
data class InventoryEntry(val company: Company, val note: String = "", val alert: Boolean = false)
