package dev.buzzkill.core

/**
 * A Bluetooth SIG company to alert on: any advert whose manufacturer-specific
 * data starts with [companyId] counts, whatever its address.
 */
data class Watch(val companyId: Int, val name: String)

/**
 * Arrival alerts for watched manufacturers, one per manufacturer rather than
 * per address: phones, earbuds and trackers rotate their random address every
 * few minutes, so per-address alerts would repeat for the same device.
 *
 * A manufacturer raises [Event.MakerNearby] when it is seen after at least
 * [cooldownMs] with none of its devices in range, then stays quiet. [lastSeen]
 * is keyed by company ID ("0x004C") so the caller can persist it.
 */
class MakerTracker(
    watches: List<Watch>,
    private val cooldownMs: Long,
    private val rssiMin: Int? = null,
    val lastSeen: MutableMap<String, Long> = mutableMapOf(),
) {
    private val byId = watches.associateBy { it.companyId }

    fun onFound(adverts: List<Advert>, now: Long): List<Event> = buildList {
        for (adv in adverts) {
            if (rssiMin != null && adv.rssi < rssiMin) continue
            for (w in adv.manufacturerIds.mapNotNull(byId::get).distinct()) {
                val key = key(w.companyId)
                val prev = lastSeen[key]
                if (prev == null || now - prev > cooldownMs) {
                    add(Event.MakerNearby(w.name, w.companyId, adv.address, adv.rssi))
                }
                lastSeen[key] = now
            }
        }
    }

    /**
     * The OS reports a device as lost once it stops advertising, so it was in
     * range until now. Counting that as a sighting stops a device that rotates
     * its address (lost under the old one, found under the new) from re-alerting.
     */
    fun onLost(adverts: List<Advert>, now: Long) {
        for (adv in adverts) for (id in adv.manufacturerIds) {
            if (id in byId) lastSeen[key(id)] = now
        }
    }

    /** Drops state for manufacturers no longer watched. */
    fun prune() {
        lastSeen.keys.retainAll(byId.keys.map(::key).toSet())
    }

    companion object {
        fun key(id: Int) = "0x%04X".format(id)
    }
}
