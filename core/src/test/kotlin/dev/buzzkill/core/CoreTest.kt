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
    private val apple = Watch(0x004C, "Apple, Inc.")

    @Test fun alertsOncePerMakerAcrossRotatingAddresses() {
        val t = MakerTracker(listOf(apple), cooldownMs = 60_000, rssiMin = -80)
        val a = Advert("4A:00:00:00:00:01", null, -60, manufacturerIds = listOf(0x004C))
        val b = a.copy(address = "4A:00:00:00:00:02")
        assertEquals(
            listOf<Event>(Event.MakerNearby("Apple, Inc.", 0x004C, a.address, -60)),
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

    @Test fun pruneDropsUnwatched() {
        val t = MakerTracker(listOf(apple), 60_000, lastSeen = mutableMapOf("0x004C" to 1L, "0x0006" to 2L))
        t.prune()
        assertEquals(setOf("0x004C"), t.lastSeen.keys)
    }
}
