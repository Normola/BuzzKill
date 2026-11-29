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
        get() = inventory.filter { it.alert && it.company.source == Company.Source.BLUETOOTH_SIG }
            .mapNotNull { e -> e.company.id.removePrefix("0x").toIntOrNull(16)?.let { Watch(it, e.company.name) } }

    /** Per-manufacturer last sighting, for [dev.buzzkill.core.MakerTracker]. */
    var makerSeen: MutableMap<String, Long>
        get() {
            val o = JSONObject(prefs.getString("makerSeen", "{}"))
            return o.keys().asSequence().associateWith { o.getLong(it) }.toMutableMap()
        }
        set(v) = prefs.edit().putString("makerSeen", JSONObject(v as Map<*, *>).toString()).apply()

    private fun JSONArray.strings() = (0 until length()).map(::getString)
}

/** [alert] applies to Bluetooth SIG entries only; see [Store.watches]. */
data class InventoryEntry(val company: Company, val note: String = "", val alert: Boolean = false)
