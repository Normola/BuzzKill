package dev.buzzkill.core

/**
 * Something to alert on, matched against what a device broadcasts:
 *
 * - [companyId]: Bluetooth SIG company ID at the start of manufacturer
 *   specific data (AD type 0xFF).
 * - [serviceUuid]: an advertised service UUID (AD types 0x02-0x07), stored as
 *   the full lower-case 128-bit form.
 * - [namePrefix]: the start of the advertised local name (AD types 0x08/0x09),
 *   case-insensitive.
 *
 * Exactly one is set. Company IDs and service UUIDs can be hardware filters,
 * so they work in the background; Android's filters only match a whole name,
 * so name prefixes need the active (unfiltered) scan.
 */
data class Watch(
    val name: String,
    val companyId: Int? = null,
    val serviceUuid: String? = null,
    val namePrefix: String? = null,
) {
    init { require(listOfNotNull(companyId, serviceUuid, namePrefix).size == 1) { "set exactly one match field" } }

    val key: String get() = when {
        companyId != null -> sigKey(companyId)
        serviceUuid != null -> "uuid $serviceUuid"
        else -> "name ${namePrefix!!.lowercase()}"
    }
    val background: Boolean get() = namePrefix == null

    /** Short human description of what is matched, e.g. "name starts with ABC-". */
    val describe: String get() = when {
        companyId != null -> "company ID ${sigKey(companyId)}"
        serviceUuid != null -> "service $serviceUuid"
        else -> "name starts with $namePrefix"
    }

    fun matches(adv: Advert): Boolean = when {
        companyId != null -> companyId in adv.manufacturerIds
        serviceUuid != null -> adv.serviceUuids.any { it.equals(serviceUuid, ignoreCase = true) }
        else -> adv.name?.startsWith(namePrefix!!, ignoreCase = true) == true
    }

    enum class Kind { NAME_PREFIX, SERVICE_UUID, COMPANY_ID }

    companion object {
        fun sigKey(id: Int) = "0x%04X".format(id)

        private const val BASE_UUID_TAIL = "-0000-1000-8000-00805f9b34fb"
        private val full = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        /** Accepts full UUIDs (with or without dashes) and 16/32-bit short forms; null if invalid. */
        fun parseUuid(raw: String): String? {
            val s = raw.trim().lowercase().removePrefix("0x")
            if (full.matches(s)) return s
            if (s.length == 32 && s.all { it.digitToIntOrNull(16) != null }) {
                return "${s.substring(0, 8)}-${s.substring(8, 12)}-${s.substring(12, 16)}-${s.substring(16, 20)}-${s.substring(20)}"
            }
            if ((s.length == 4 || s.length == 8) && s.all { it.digitToIntOrNull(16) != null }) {
                return s.padStart(8, '0') + BASE_UUID_TAIL
            }
            return null
        }

        fun parseCompanyId(raw: String): Int? {
            val s = raw.trim().removePrefix("0x").removePrefix("0X")
            return s.takeIf { it.length in 1..4 }?.toIntOrNull(16)
        }

        /** Builds a watch from user input; null when [value] doesn't fit [kind]. */
        fun of(kind: Kind, label: String, value: String): Watch? {
            val name = label.trim().ifEmpty { value.trim() }
            return when (kind) {
                Kind.NAME_PREFIX -> value.trim().takeIf { it.isNotEmpty() }?.let { Watch(name, namePrefix = it) }
                Kind.SERVICE_UUID -> parseUuid(value)?.let { Watch(name, serviceUuid = it) }
                Kind.COMPANY_ID -> parseCompanyId(value)?.let { Watch(name, companyId = it) }
            }
        }

        /** First three bytes of a public address; null for locally administered (random) ones. */
        fun publicOui(address: String): String? {
            val first = address.take(2).toIntOrNull(16) ?: return null
            return if (first and 0x02 != 0) null else address.take(8)
        }
    }

    val kind: Kind get() = when {
        companyId != null -> Kind.COMPANY_ID
        serviceUuid != null -> Kind.SERVICE_UUID
        else -> Kind.NAME_PREFIX
    }
    /** The value as the user would type it back in. */
    val value: String get() = companyId?.let(::sigKey) ?: serviceUuid ?: namePrefix!!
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
