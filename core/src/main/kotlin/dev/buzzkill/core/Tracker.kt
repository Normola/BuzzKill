package dev.buzzkill.core

sealed interface Event {
    val label: String
    data class Detected(override val label: String, val address: String, val rssi: Int) : Event
    data class Lost(override val label: String) : Event
    /** A device from a watched manufacturer came into range. [label] is the company name, [key] its [Watch.key]. */
    data class MakerNearby(override val label: String, val key: String, val address: String, val rssi: Int) : Event
}

/**
 * Turns scan results into alerts. State lives in [lastSeen] so the caller can
 * persist it: on Android the receiver process may be killed between results.
 *
 * A device raises Detected once, then stays quiet until it has gone unseen for
 * [cooldownMs]. Lost comes from the OS (MATCH_LOST) when the chip supports it,
 * or from [expire] otherwise.
 */
class Tracker(
    private val devices: List<Device>,
    private val cooldownMs: Long,
    private val rssiMin: Int? = null,
    val lastSeen: MutableMap<String, Long> = mutableMapOf(),
) {
    fun onFound(adverts: List<Advert>, now: Long): List<Event> = buildList {
        for (adv in adverts) {
            if (rssiMin != null && adv.rssi < rssiMin) continue
            val dev = devices.match(adv) ?: continue
            val prev = lastSeen[dev.label]
            if (prev == null || now - prev > cooldownMs) add(Event.Detected(dev.label, adv.address, adv.rssi))
            lastSeen[dev.label] = now
        }
    }

    fun onLost(adverts: List<Advert>): List<Event> = adverts.mapNotNull { adv ->
        devices.match(adv)?.takeIf { lastSeen.remove(it.label) != null }?.let { Event.Lost(it.label) }
    }

    fun expire(now: Long): List<Event> {
        val gone = lastSeen.filterValues { now - it > cooldownMs }.keys
        gone.forEach { lastSeen.remove(it) }
        return gone.map { Event.Lost(it) }
    }
}
