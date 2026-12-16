package dev.aurora

import dev.aurora.alarm.Alarm
import dev.aurora.alarm.Challenge
import dev.aurora.alarm.Holidays
import dev.aurora.alarm.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ChallengeTest {
    @Test fun easterDates() {
        assertEquals(LocalDate.of(2026, 4, 5), Holidays.easter(2026))
        assertEquals(LocalDate.of(2027, 3, 28), Holidays.easter(2027))
        assertEquals(LocalDate.of(2024, 3, 31), Holidays.easter(2024))
    }

    @Test fun belgianHolidays2027() {
        assertEquals("Paasmaandag", Holidays.name(LocalDate.of(2027, 3, 29)))
        assertEquals("O.L.H. Hemelvaart", Holidays.name(LocalDate.of(2027, 5, 6)))
        assertEquals("Pinkstermaandag", Holidays.name(LocalDate.of(2027, 5, 17)))
        assertEquals("Nationale feestdag", Holidays.name(LocalDate.of(2027, 7, 21)))
        assertEquals(null, Holidays.name(LocalDate.of(2027, 7, 22)))
        assertEquals(LocalDate.of(2026, 12, 25), Holidays.next(LocalDate.of(2026, 12, 16)).first)
        assertEquals(LocalDate.of(2027, 1, 1), Holidays.next(LocalDate.of(2026, 12, 26)).first)
    }

    @Test fun skipsHolidayRing() {
        val z = ZoneId.of("Europe/Brussels")
        // Thursday 24 Dec 2026 evening; weekday alarm at 7:00 → Friday 25 Dec is Christmas → Monday 28.
        val now = ZonedDateTime.of(2026, 12, 24, 22, 0, 0, 0, z)
        val a = Alarm(1, hour = 7, minute = 0, days = 0x1F, skipHolidays = true)
        assertEquals(LocalDate.of(2026, 12, 28), Schedule.next(a, now)!!.toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 25), Schedule.next(a.copy(skipHolidays = false), now)!!.toLocalDate())
    }

    @Test fun mathAnswersAreRight() {
        val r = java.util.Random(42)
        repeat(300) { lvl ->
            val p = Challenge.math(lvl % 3 + 1, r)
            val expr = p.text.replace("×", "*")
            val v = if (expr.contains("+") && expr.contains("*")) {
                val (m, add) = expr.split("+").map { it.trim() }
                m.split("*").map { it.trim().toInt() }.reduce { x, y -> x * y } + add.toInt()
            } else if (expr.contains("*")) expr.split("*").map { it.trim().toInt() }.reduce { x, y -> x * y }
            else expr.split("+").sumOf { it.trim().toInt() }
            assertEquals(p.text, v, p.answer)
        }
    }

    @Test fun phraseMatching() {
        assertTrue(Challenge.matches("  vandaag WORDT een goede dag. ", "Vandaag wordt een goede dag"))
        assertFalse(Challenge.matches("vandaag wordt een dag", "Vandaag wordt een goede dag"))
    }

    @Test fun roundTripNewFields() {
        val a = Alarm(3, challenge = "shake", challengeLevel = 3, challengeCount = 4, skipHolidays = true, earlyNotice = false)
        assertEquals(a, Alarm.listFromJson(Alarm.listToJson(listOf(a))).single())
        assertEquals("none", Alarm.listFromJson("""[{"id":1,"challenge":"evil"}]""").single().challenge)
    }
}
