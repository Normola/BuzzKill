package dev.buzzkill.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val UUID = "0000fff0-0000-1000-8000-00805f9b34fb"
private val dev = Device("lab-01", "AA:BB:CC:DD:EE:01", "DEV-X", listOf(UUID), listOf(0x1234))

class CoreTest {
    @Test fun addressMatchIgnoresCase() =
        assertTrue(dev.matches(Advert("aa:bb:cc:dd:ee:01", null, -50)))

    @Test fun rotatedAddressNeedsNameAndUuidOrMfr() {
        val other = "11:22:33:44:55:66"
        assertTrue(dev.matches(Advert(other, "DEV-X", -50, listOf(UUID.uppercase()))))
        assertTrue(dev.matches(Advert(other, "DEV-X", -50, manufacturerIds = listOf(0x1234))))
        assertFalse(dev.matches(Advert(other, "DEV-X", -50)))
        assertFalse(dev.matches(Advert(other, "OTHER", -50, listOf(UUID))))
    }

    @Test fun detectsOnceWithinCooldownThenExpires() {
        val t = Tracker(listOf(dev), cooldownMs = 60_000, rssiMin = -80)
        val adv = Advert(dev.address, "DEV-X", -60)
        assertEquals(1, t.onFound(listOf(adv), 0).size)
        assertEquals(0, t.onFound(listOf(adv), 30_000).size)
        assertEquals(0, t.onFound(listOf(adv.copy(rssi = -95)), 40_000).size) // too weak
        assertEquals(listOf<Event>(Event.Lost("lab-01")), t.expire(200_000))
        assertEquals(1, t.onFound(listOf(adv), 210_000).size)
    }

    @Test fun osLostEventClearsState() {
        val t = Tracker(listOf(dev), cooldownMs = 60_000)
        val adv = Advert(dev.address, "DEV-X", -60)
        t.onFound(listOf(adv), 0)
        assertEquals(listOf<Event>(Event.Lost("lab-01")), t.onLost(listOf(adv)))
        assertEquals(emptyList(), t.onLost(listOf(adv)))
    }
}

class MakerTrackerTest {
    private val apple = Watch("Apple, Inc.", companyId = 0x004C)

    @Test fun alertsOncePerMakerAcrossRotatingAddresses() {
        val t = MakerTracker(listOf(apple), cooldownMs = 60_000, rssiMin = -80)
        val a = Advert("4A:00:00:00:00:01", null, -60, manufacturerIds = listOf(0x004C))
        val b = a.copy(address = "4A:00:00:00:00:02")
        assertEquals(
            listOf<Event>(Event.MakerNearby("Apple, Inc.", "0x004C", a.address, -60)),
            t.onFound(listOf(a, b), 0),
        )
        assertEquals(emptyList(), t.onFound(listOf(b), 30_000))
        assertEquals(1, t.onFound(listOf(b), 200_000).size)
    }

    @Test fun ignoresUnwatchedAndWeak() {
        val t = MakerTracker(listOf(apple), cooldownMs = 60_000, rssiMin = -80)
        assertEquals(emptyList(), t.onFound(listOf(Advert("x", null, -50, manufacturerIds = listOf(0x0006))), 0))
        assertEquals(emptyList(), t.onFound(listOf(Advert("x", null, -95, manufacturerIds = listOf(0x004C))), 0))
    }

    @Test fun lostCountsAsSightingSoRotationDoesNotRealert() {
        val t = MakerTracker(listOf(apple), cooldownMs = 60_000)
        val a = Advert("4A:00:00:00:00:01", null, -60, manufacturerIds = listOf(0x004C))
        t.onFound(listOf(a), 0)
        t.onLost(listOf(a), 100_000)
        assertEquals(emptyList(), t.onFound(listOf(a.copy(address = "4A:00:00:00:00:03")), 100_500))
    }

    @Test fun namePrefixAndServiceUuidWatches() {
        val byName = Watch.of(Watch.Kind.NAME_PREFIX, "Acme", "ACM-")!!
        val byUuid = Watch.of(Watch.Kind.SERVICE_UUID, "", "FFF0")!!
        assertEquals("$UUID", byUuid.serviceUuid)
        assertEquals("FFF0", byUuid.name)
        val t = MakerTracker(listOf(byName, byUuid), cooldownMs = 60_000)
        val events = t.onFound(listOf(
            Advert("a", "acm-1234", -50),
            Advert("b", "XACM-", -50),
            Advert("c", null, -50, listOf(UUID.uppercase())),
        ), 0)
        assertEquals(listOf("name acm-", "uuid $UUID"), events.map { (it as Event.MakerNearby).key })
        assertFalse(byName.background)
        assertTrue(byUuid.background)
    }

    @Test fun parsesUserInput() {
        assertEquals(UUID, Watch.parseUuid("0000FFF0000010008000-00805F9B34FB".replace("-", "")))
        assertEquals(null, Watch.parseUuid("not-a-uuid"))
        assertEquals(0x05A5, Watch.parseCompanyId("0x5a5"))
        assertEquals(null, Watch.parseCompanyId("12345"))
        assertEquals(null, Watch.of(Watch.Kind.NAME_PREFIX, "x", "  "))
    }

    @Test fun pruneDropsUnwatched() {
        val t = MakerTracker(listOf(apple), 60_000, lastSeen = mutableMapOf("0x004C" to 1L, "0x0006" to 2L))
        t.prune()
        assertEquals(setOf("0x004C"), t.lastSeen.keys)
    }
}

class FilterPlanTest {
    private val ws = (1..10).map { Watch("m$it", companyId = it) }

    @Test fun groupsFitBesideDeviceFilters() {
        assertEquals(listOf(4, 4, 2), FilterPlan.groups(ws, budget = 7, deviceFilters = 3).map { it.size })
        assertEquals(listOf(10), FilterPlan.groups(ws, budget = 16, deviceFilters = 3).map { it.size })
        assertEquals(10, FilterPlan.groups(ws, budget = 2, deviceFilters = 5).size) // at least one per group
        assertEquals(listOf(emptyList<Watch>()), FilterPlan.groups(emptyList(), 16, 0))
    }

    @Test fun cooldownCoversOffRotationTime() {
        assertEquals(600L, FilterPlan.cooldown(600, groups = 1, rotateMs = 100))
        assertEquals(800L, FilterPlan.cooldown(600, groups = 3, rotateMs = 100))
    }

    @Test fun shrinkHalvesButKeepsRoomForOneWatch() {
        assertEquals(8, FilterPlan.shrink(16, deviceFilters = 2))
        assertEquals(4, FilterPlan.shrink(5, deviceFilters = 3))
        assertEquals(null, FilterPlan.shrink(4, deviceFilters = 3))
    }
}

class InventoryCsvTest {
    private val apple = InventoryEntry(Company(Company.Source.BLUETOOTH_SIG, "0x004C", "Apple, Inc."), "has \"quotes\",\nand a newline", true)
    private val acme = InventoryEntry(Company(Company.Source.IEEE_OUI, "00:1A:7D", "Acme"))

    @Test fun roundTrips() {
        val r = InventoryCsv.parse(InventoryCsv.format(listOf(apple, acme)))
        assertEquals(listOf(apple, acme), r.entries)
        assertEquals(emptyList(), r.skipped)
    }

    @Test fun acceptsHandEditedFiles() {
        val csv = "id,source,Name\r\n4c,sig,\r\n001a7d,OUI,Acme\r\nzz,SIG,x\r\n1,MARS,x\r\n"
        val r = InventoryCsv.parse(csv) { _, id -> if (id == "0x004C") "Apple, Inc." else null }
        assertEquals(listOf(apple.copy(note = "", alert = false), acme), r.entries)
        assertEquals(2, r.skipped.size)
    }

    @Test fun oldExportsWithoutAlertColumnStillImport() {
        val r = InventoryCsv.parse("\"source\",\"id\",\"name\",\"note\"\n\"IEEE_OUI\",\"00:1a:7d\",\"Acme\",\"\"")
        assertEquals(listOf(acme), r.entries)
    }

    @Test fun mergeReplacesSameKeyKeepsOthers() {
        val updated = apple.copy(note = "new")
        assertEquals(listOf(acme, updated), InventoryCsv.merge(listOf(apple, acme), listOf(updated)))
    }
}
