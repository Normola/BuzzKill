package dev.buzzkill.core

/**
 * A manufacturer to alert on, by Bluetooth SIG company ID (matched against the
 * advert's manufacturer data) or IEEE OUI (matched against a public address).
 *
 * Only company-ID watches work in the background: hardware scan filters can
 * match manufacturer data but not an address prefix. OUI watches need the
 * active (unfiltered) scan.
 */
data class Watch(val name: String, val companyId: Int? = null, val oui: String? = null) {
    init { require((companyId == null) != (oui == null)) { "set exactly one of companyId or oui" } }

    val key: String get() = companyId?.let(::sigKey) ?: "OUI ${oui!!.uppercase()}"
    val background: Boolean get() = companyId != null

    fun matches(adv: Advert): Boolean =
        if (companyId != null) companyId in adv.manufacturerIds
        else publicOui(adv.address)?.equals(oui, ignoreCase = true) == true

    companion object {
        fun sigKey(id: Int) = "0x%04X".format(id)

        /** First three bytes of a public address; null for locally administered (random) ones. */
        fun publicOui(address: String): String? {
            val first = address.take(2).toIntOrNull(16) ?: return null
            return if (first and 0x02 != 0) null else address.take(8)
        }
    }
}

/**
 * Arrival alerts for watched manufacturers, one per manufacturer rather than
 * per address: phones, earbuds and trackers rotate their random address every
 * few minutes, so per-address alerts would repeat for the same device.
 *
 * A manufacturer raises [Event.MakerNearby] when it is seen after at least
 * [cooldownMs] with none of its devices in range, then stays quiet. [lastSeen]
 * is keyed by [Watch.key] so the caller can persist it.
 */
class MakerTracker(
    private val watches: List<Watch>,
    private val cooldownMs: Long,
    private val rssiMin: Int? = null,
    val lastSeen: MutableMap<String, Long> = mutableMapOf(),
) {
    fun onFound(adverts: List<Advert>, now: Long): List<Event> = buildList {
        for (adv in adverts) {
            if (rssiMin != null && adv.rssi < rssiMin) continue
            for (w in watches) {
                if (!w.matches(adv)) continue
                val prev = lastSeen[w.key]
                if (prev == null || now - prev > cooldownMs) add(Event.MakerNearby(w.name, w.key, adv.address, adv.rssi))
                lastSeen[w.key] = now
            }
        }
    }

    /**
     * The OS reports a device as lost once it stops advertising, so it was in
     * range until now. Counting that as a sighting stops a device that rotates
     * its address (lost under the old one, found under the new) from re-alerting.
     */
    fun onLost(adverts: List<Advert>, now: Long) {
        for (adv in adverts) for (w in watches) if (w.matches(adv)) lastSeen[w.key] = now
    }

    /** Drops state for manufacturers no longer watched. */
    fun prune() {
        lastSeen.keys.retainAll(watches.map { it.key }.toSet())
    }
}

/**
 * Fitting watches into the chip's hardware filter slots. Enrolled devices
 * always get their filters; watches are split into groups that fit in what is
 * left, and the background scan rotates through the groups.
 */
object FilterPlan {
    fun groups(watches: List<Watch>, budget: Int, deviceFilters: Int): List<List<Watch>> {
        if (watches.isEmpty()) return listOf(emptyList())
        return watches.chunked((budget - deviceFilters).coerceAtLeast(1))
    }

    /**
     * Cooldown long enough that a maker which stays in range is not re-alerted
     * just because its group was off-rotation: it can go unseen for every other
     * group's turn.
     */
    fun cooldown(base: Long, groups: Int, rotateMs: Long) = base + (groups - 1).coerceAtLeast(0) * rotateMs

    /** Smaller budget after the chip ran out of filter slots; null when it can't shrink. */
    fun shrink(budget: Int, deviceFilters: Int): Int? {
        val next = maxOf(budget / 2, deviceFilters + 1)
        return next.takeIf { it < budget }
    }
}
