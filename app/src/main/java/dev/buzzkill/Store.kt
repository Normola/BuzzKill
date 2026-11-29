package dev.buzzkill

import android.content.Context
import dev.buzzkill.core.Device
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

    private fun JSONArray.strings() = (0 until length()).map(::getString)
}
