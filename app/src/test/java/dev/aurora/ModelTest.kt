package dev.aurora

import dev.aurora.alarm.Alarm
import dev.aurora.alarm.Lights
import dev.aurora.alarm.Place
import dev.aurora.alarm.Schedule
import dev.aurora.alarm.TimerItem
import dev.aurora.core.Json
import dev.aurora.core.path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class ModelTest {
    private val gent = ZoneId.of("Europe/Brussels")
    // Tuesday 8 December 2026, 22:30
    private val now = ZonedDateTime.of(2026, 12, 8, 22, 30, 0, 0, gent)

    @Test fun onceAlarmRingsNextOccurrence() {
        val a = Alarm(1, hour = 7, minute = 0)
        assertEquals(ZonedDateTime.of(2026, 12, 9, 7, 0, 0, 0, gent), Schedule.next(a, now))
        val later = Alarm(2, hour = 23, minute = 0)
        assertEquals(ZonedDateTime.of(2026, 12, 8, 23, 0, 0, 0, gent), Schedule.next(later, now))
        assertNull(Schedule.next(a.copy(enabled = false), now))
    }

    @Test fun repeatingAlarmPicksTheRightDay() {
        val weekend = Alarm(1, hour = 9, minute = 30, days = 0x60)   // Sat, Sun
        assertEquals(ZonedDateTime.of(2026, 12, 12, 9, 30, 0, 0, gent), Schedule.next(weekend, now))
        val workdays = Alarm(2, hour = 6, minute = 45, days = 0x1F)
        assertEquals(ZonedDateTime.of(2026, 12, 9, 6, 45, 0, 0, gent), Schedule.next(workdays, now))
        // Friday evening → Monday
        val fri = ZonedDateTime.of(2026, 12, 11, 20, 0, 0, 0, gent)
        assertEquals(ZonedDateTime.of(2026, 12, 14, 6, 45, 0, 0, gent), Schedule.next(workdays, fri))
    }

    @Test fun skipMovesToFollowingOccurrence() {
        val daily = Alarm(1, hour = 7, minute = 0, days = 0x7F)
        val first = Schedule.next(daily, now)!!
        val skipped = daily.copy(skipUntil = first.toInstant().toEpochMilli() + 60_000)
        assertEquals(first.plusDays(1), Schedule.next(skipped, now))
    }

    @Test fun planIncludesSunriseAndLights() {
        val a = Alarm(1, hour = 7, minute = 0, sunriseMin = 20, lights = true, lightsMin = 30, lightsEntities = listOf("light.bureau"))
        val p = Schedule.plan(a, now)!!
        assertEquals(p.ring - 20 * 60_000, p.sunrise)
        assertEquals(p.ring - 30 * 60_000, p.lights)
        // Lights without chosen lamps: nothing to do
        assertNull(Schedule.plan(a.copy(lightsEntities = emptyList()), now)!!.lights)
        // Sunrise already passed (alarm in 10 min, sunrise 20 min): skipped, ring stays
        val soon = Alarm(2, hour = 22, minute = 40, sunriseMin = 20)
        assertNull(Schedule.plan(soon, now)!!.sunrise)
    }

    @Test fun texts() {
        assertEquals("Werkdagen", Schedule.daysText(0x1F))
        assertEquals("Weekend", Schedule.daysText(0x60))
        assertEquals("Eenmalig", Schedule.daysText(0))
        assertEquals("Ma Wo Vr", Schedule.daysText(0b10101))
        assertEquals("over 8 u 30 min", Schedule.until(0, (8 * 60 + 30) * 60_000L))
        assertEquals("over 1 min", Schedule.until(0, 30_000))
        assertEquals("morgen", Schedule.dayWord(Schedule.next(Alarm(1), now)!!, now))
    }

    @Test fun alarmJsonRoundTrip() {
        val a = Alarm(3, 6, 15, 0x1F, true, "School \"vroeg\"", "content://x/1", "Beep", false, 120, 5, 3, 20, true, true, 15, 70,
            listOf("light.bureau", "light.plafond"), true, 3, 90, 0, 70)
        assertEquals(listOf(a), Alarm.listFromJson(Alarm.listToJson(listOf(a))))
        assertEquals(emptyList<Alarm>(), Alarm.listFromJson("not json"))
    }

    @Test fun timers() {
        val t = TimerItem(1, "Pasta", 600_000).start(1_000)
        assertEquals(600_000, t.left(1_000)); assertEquals(300_000, t.left(301_000))
        val p = t.pause(301_000)
        assertEquals(300_000, p.left(999_999)); assertTrue(!p.running)
        val r = p.start(400_000); assertEquals(700_000, r.endAt)
        assertEquals(760_000, r.plus(60_000, 400_000).endAt)
        assertEquals(600_000, r.reset().left(0))
        assertEquals("10:00", TimerItem.format(600_000)); assertEquals("1:05:09", TimerItem.format(3_909_000)); assertEquals("0:01", TimerItem.format(1))
        assertEquals(listOf(r), TimerItem.listFromJson(TimerItem.listToJson(listOf(r))))
    }

    @Test fun worldClock() {
        val at = Instant.parse("2026-12-08T12:00:00Z")
        assertEquals("−6 u", Place.offsetText(ZoneId.of("America/New_York"), gent, at))
        assertEquals("+4 u 30", Place.offsetText(ZoneId.of("Asia/Kolkata"), gent, at))
        assertEquals("zelfde tijd", Place.offsetText(ZoneId.of("Europe/Paris"), gent, at))
        val res = Place.search("tok", ZoneId.getAvailableZoneIds())
        assertEquals("Tokio", res.first().name)
        assertTrue(Place.search("kinshasa", ZoneId.getAvailableZoneIds()).any { it.zone == "Africa/Kinshasa" })
        Place.CITIES.forEach { assertTrue(it.name, it.zoneId() != null) }
    }

    @Test fun lightsRiseSlowlyFromOnePercent() {
        assertEquals(1, Lights.rampPct(40, 0f))
        assertEquals(40, Lights.rampPct(40, 1f))
        assertEquals(11, Lights.rampPct(40, 0.5f))   // dim for a long time, like a real sunrise
        assertTrue((0..20).map { Lights.rampPct(80, it / 20f) }.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(22, Lights.stepSec(15 * 60)); assertEquals(10, Lights.stepSec(60)); assertEquals(30, Lights.stepSec(60 * 60))
        assertEquals(85, Alarm.fromMap(mapOf("id" to 1L))!!.volumePct)   // older saved alarms get the new default
    }

    @Test fun homeAssistant() {
        assertEquals("https://home.doxima.be", Lights.normalizeBase(" home.doxima.be/api/ "))
        assertEquals("http://10.0.0.20:8123", Lights.normalizeBase("http://10.0.0.20:8123/"))
        val body = Json.parse(Lights.turnOnBody(listOf("light.a"), 150, 900))
        assertEquals(100L, body.path("brightness_pct")); assertEquals(900L, body.path("transition")); assertEquals("light.a", body.path("entity_id", 0))
        assertNull(Json.parse(Lights.turnOnBody(listOf("light.a"), 5, 0)).path("transition"))
        val lights = Lights.parseLights("""[{"entity_id":"switch.x","state":"on"},{"entity_id":"light.plafond","state":"off","attributes":{"friendly_name":"Plafond"}},{"entity_id":"light.bureau_lamp","state":"on","attributes":{}}]""")
        assertEquals(listOf("bureau lamp", "Plafond"), lights.map { it.name })
        assertTrue(lights.first().on)
    }
}
