package dev.buzzkill.core

/** The parts of one BLE advertisement BuzzKill looks at. */
data class Advert(
    val address: String,
    val name: String?,
    val rssi: Int,
    val serviceUuids: List<String> = emptyList(),
    val manufacturerIds: List<Int> = emptyList(),
)

/**
 * A lab device enrolled by hand from a scan of your own hardware.
 * BuzzKill ships with no vendor database: it recognises only what is enrolled.
 */
data class Device(
    val label: String,
    val address: String,
    val name: String? = null,
    val serviceUuids: List<String> = emptyList(),
    val manufacturerIds: List<Int> = emptyList(),
) {
    /**
     * Match on address first. Many devices rotate their address, so fall back to
     * the exact advertised name plus a shared service UUID or manufacturer ID.
     */
    fun matches(adv: Advert): Boolean {
        if (adv.address.equals(address, ignoreCase = true)) return true
        if (name == null || adv.name != name) return false
        val mine = serviceUuids.map { it.lowercase() }.toSet()
        if (adv.serviceUuids.any { it.lowercase() in mine }) return true
        return adv.manufacturerIds.any { it in manufacturerIds }
    }
}

fun List<Device>.match(adv: Advert): Device? = firstOrNull { it.matches(adv) }
