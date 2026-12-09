package dev.aurora.alarm

import dev.aurora.core.Json
import dev.aurora.core.path
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/*
 * Plain Kotlin (no Android) so the scheduling rules are unit-tested.
 */

/** One alarm and everything it does around waking you up. */
data class Alarm(
    val id: Int,
    val hour: Int = 7,
    val minute: Int = 0,
    /** Bit 0 = Monday … bit 6 = Sunday. 0 = rings once. */
    val days: Int = 0,
    val enabled: Boolean = true,
    val label: String = "",
    /** "" = the phone's default alarm sound, "silent" = no sound, otherwise a ringtone URI. */
    val sound: String = "",
    val soundName: String = "",
    val vibrate: Boolean = true,
    /** Seconds over which the volume rises from soft to full. 0 = full at once. */
    val rampSec: Int = 60,
    val snoozeMin: Int = 9,
    /** 0 = unlimited. */
    val maxSnoozes: Int = 0,
    /** Minutes before the alarm that the screen starts to glow like a sunrise. 0 = off. */
    val sunriseMin: Int = 0,
    /** Flashlight rises with the sunrise (or with the alarm when there is no sunrise). */
    val torch: Boolean = false,
    /** Home Assistant lights. */
    val lights: Boolean = false,
    val lightsMin: Int = 15,
    val lightsPct: Int = 40,
    val lightsEntities: List<String> = emptyList(),
    /** "Are you really awake?" check after dismissing. */
    val awake: Boolean = true,
    val awakeAfterMin: Int = 5,
    val awakeTimeoutSec: Int = 60,
    /** Skip the occurrence at or before this moment (epoch ms). 0 = nothing skipped. */
    val skipUntil: Long = 0,
    /** Alarm volume while ringing, as % of the phone's maximum. 0 = leave the phone's alarm volume. */
    val volumePct: Int = 85,
) {
    val repeating get() = days != 0
    val timeText get() = "%02d:%02d".format(hour, minute)

    fun toMap(): Map<String, Any?> = mapOf(
        "id" to id, "hour" to hour, "minute" to minute, "days" to days, "enabled" to enabled, "label" to label,
        "sound" to sound, "soundName" to soundName, "vibrate" to vibrate, "rampSec" to rampSec,
        "snoozeMin" to snoozeMin, "maxSnoozes" to maxSnoozes, "sunriseMin" to sunriseMin, "torch" to torch,
        "lights" to lights, "lightsMin" to lightsMin, "lightsPct" to lightsPct, "lightsEntities" to lightsEntities,
        "awake" to awake, "awakeAfterMin" to awakeAfterMin, "awakeTimeoutSec" to awakeTimeoutSec, "skipUntil" to skipUntil, "volumePct" to volumePct,
    )

    companion object {
        private fun Any?.int(d: Int) = (this as? Number)?.toInt() ?: d
        private fun Any?.long(d: Long) = (this as? Number)?.toLong() ?: d
        private fun Any?.bool(d: Boolean) = this as? Boolean ?: d
        private fun Any?.str(d: String) = this as? String ?: d

        fun fromMap(m: Any?): Alarm? {
            val id = (m.path("id") as? Number)?.toInt() ?: return null
            val d = Alarm(id)
            return Alarm(
                id = id,
                hour = m.path("hour").int(d.hour).coerceIn(0, 23),
                minute = m.path("minute").int(d.minute).coerceIn(0, 59),
                days = m.path("days").int(0) and 0x7F,
                enabled = m.path("enabled").bool(true),
                label = m.path("label").str(""),
                sound = m.path("sound").str(""),
                soundName = m.path("soundName").str(""),
                vibrate = m.path("vibrate").bool(d.vibrate),
                rampSec = m.path("rampSec").int(d.rampSec),
                snoozeMin = m.path("snoozeMin").int(d.snoozeMin).coerceAtLeast(1),
                maxSnoozes = m.path("maxSnoozes").int(0),
                sunriseMin = m.path("sunriseMin").int(0),
                torch = m.path("torch").bool(false),
                lights = m.path("lights").bool(false),
                lightsMin = m.path("lightsMin").int(d.lightsMin),
                lightsPct = m.path("lightsPct").int(d.lightsPct).coerceIn(1, 100),
                lightsEntities = (m.path("lightsEntities") as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
                awake = m.path("awake").bool(d.awake),
                awakeAfterMin = m.path("awakeAfterMin").int(d.awakeAfterMin).coerceAtLeast(1),
                awakeTimeoutSec = m.path("awakeTimeoutSec").int(d.awakeTimeoutSec).coerceAtLeast(10),
                skipUntil = m.path("skipUntil").long(0),
                volumePct = m.path("volumePct").int(d.volumePct).coerceIn(0, 100),
            )
        }

        fun listToJson(list: List<Alarm>) = Json.write(list.map { it.toMap() })
        fun listFromJson(s: String?): List<Alarm> = try {
            (Json.parse(s ?: "[]") as? List<*>)?.mapNotNull { fromMap(it) } ?: emptyList()
        } catch (e: Exception) { emptyList() }
    }
}

/** The moments an alarm needs the phone to wake up for. */
data class Plan(val ring: Long, val sunrise: Long?, val lights: Long?)

object Schedule {

    fun isOn(days: Int, d: DayOfWeek) = days and (1 shl (d.value - 1)) != 0

    /** Next time this alarm rings, strictly after [now]; null when it's off. */
    fun next(a: Alarm, now: ZonedDateTime): ZonedDateTime? {
        if (!a.enabled) return null
        val t = LocalTime.of(a.hour, a.minute)
        var date: LocalDate = now.toLocalDate()
        for (i in 0..8) {
            val candidate = ZonedDateTime.of(date, t, now.zone)
            val dayOk = !a.repeating || isOn(a.days, date.dayOfWeek)
            if (dayOk && candidate.isAfter(now) && candidate.toInstant().toEpochMilli() > a.skipUntil) return candidate
            date = date.plusDays(1)
        }
        return null
    }

    /** Ring time plus the earlier moments for the sunrise and the lights (only those still in the future). */
    fun plan(a: Alarm, now: ZonedDateTime): Plan? {
        val ring = next(a, now) ?: return null
        val r = ring.toInstant().toEpochMilli()
        val n = now.toInstant().toEpochMilli()
        val sunrise = if (a.sunriseMin > 0) (r - a.sunriseMin * 60_000L).takeIf { it > n } else null
        val lights = if (a.lights && a.lightsEntities.isNotEmpty()) (r - a.lightsMin * 60_000L).takeIf { it > n } else null
        return Plan(r, sunrise, lights)
    }

    /** The alarm that rings first. */
    fun nextOf(alarms: List<Alarm>, now: ZonedDateTime): Pair<Alarm, ZonedDateTime>? =
        alarms.mapNotNull { a -> next(a, now)?.let { a to it } }.minByOrNull { it.second }

    /** "Ma Di Wo Do Vr", "Elke dag", "Werkdagen", "Weekend", "Eenmalig". */
    fun daysText(days: Int): String = when (days) {
        0 -> "Eenmalig"
        0x7F -> "Elke dag"
        0x1F -> "Werkdagen"
        0x60 -> "Weekend"
        else -> DayOfWeek.values().filter { isOn(days, it) }.joinToString(" ") { short(it) }
    }

    fun short(d: DayOfWeek): String = d.getDisplayName(TextStyle.SHORT, Locale("nl")).trimEnd('.').replaceFirstChar { it.uppercase() }

    /** "over 7 u 12 min" */
    fun until(from: Long, to: Long): String {
        val mins = ((to - from + 59_999) / 60_000).coerceAtLeast(0)
        val d = mins / (24 * 60); val h = (mins % (24 * 60)) / 60; val m = mins % 60
        return when {
            d > 0 -> "over $d d $h u"
            h > 0 -> "over $h u $m min"
            m > 0 -> "over $m min"
            else -> "over minder dan een minuut"
        }
    }

    /** Short "when" text for the alarm list: "vandaag", "morgen", or a weekday. */
    fun dayWord(t: ZonedDateTime, now: ZonedDateTime): String {
        val days = Duration.between(now.toLocalDate().atStartOfDay(now.zone), t.toLocalDate().atStartOfDay(t.zone)).toDays()
        return when (days) {
            0L -> "vandaag"
            1L -> "morgen"
            else -> t.dayOfWeek.getDisplayName(TextStyle.FULL, Locale("nl"))
        }
    }
}

/** A countdown timer. Running: [endAt] set. Paused: [remainingMs] set. */
data class TimerItem(
    val id: Int,
    val label: String,
    val totalMs: Long,
    val endAt: Long = 0,
    val remainingMs: Long = totalMs,
) {
    val running get() = endAt > 0
    fun left(now: Long) = if (running) (endAt - now).coerceAtLeast(0) else remainingMs
    fun start(now: Long) = if (running) this else copy(endAt = now + remainingMs)
    fun pause(now: Long) = if (!running) this else copy(endAt = 0, remainingMs = (endAt - now).coerceAtLeast(0))
    fun reset() = copy(endAt = 0, remainingMs = totalMs)
    fun plus(ms: Long, now: Long) = if (running) copy(endAt = maxOf(endAt, now) + ms, totalMs = totalMs + ms)
                                    else copy(remainingMs = remainingMs + ms, totalMs = totalMs + ms)

    fun toMap(): Map<String, Any?> = mapOf("id" to id, "label" to label, "totalMs" to totalMs, "endAt" to endAt, "remainingMs" to remainingMs)

    companion object {
        fun fromMap(m: Any?): TimerItem? {
            val id = (m.path("id") as? Number)?.toInt() ?: return null
            val total = (m.path("totalMs") as? Number)?.toLong() ?: return null
            return TimerItem(id, m.path("label") as? String ?: "", total,
                (m.path("endAt") as? Number)?.toLong() ?: 0, (m.path("remainingMs") as? Number)?.toLong() ?: total)
        }
        fun listToJson(list: List<TimerItem>) = Json.write(list.map { it.toMap() })
        fun listFromJson(s: String?): List<TimerItem> = try {
            (Json.parse(s ?: "[]") as? List<*>)?.mapNotNull { fromMap(it) } ?: emptyList()
        } catch (e: Exception) { emptyList() }

        /** "1:05:09", "4:30", "0:07" */
        fun format(ms: Long): String {
            val s = (ms + 999) / 1000
            val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
        }
    }
}

/** A place in the world clock. */
data class Place(val name: String, val zone: String) {
    fun zoneId(): ZoneId? = try { ZoneId.of(zone) } catch (e: Exception) { null }

    companion object {
        /** Popular cities, so you can search by city name rather than by time-zone id. */
        val CITIES: List<Place> = listOf(
            "Gent" to "Europe/Brussels", "Brussel" to "Europe/Brussels", "Amsterdam" to "Europe/Amsterdam",
            "Londen" to "Europe/London", "Dublin" to "Europe/Dublin", "Lissabon" to "Europe/Lisbon",
            "Parijs" to "Europe/Paris", "Madrid" to "Europe/Madrid", "Barcelona" to "Europe/Madrid",
            "Berlijn" to "Europe/Berlin", "Rome" to "Europe/Rome", "Wenen" to "Europe/Vienna", "Zürich" to "Europe/Zurich",
            "Stockholm" to "Europe/Stockholm", "Oslo" to "Europe/Oslo", "Kopenhagen" to "Europe/Copenhagen",
            "Helsinki" to "Europe/Helsinki", "Warschau" to "Europe/Warsaw", "Praag" to "Europe/Prague",
            "Boedapest" to "Europe/Budapest", "Athene" to "Europe/Athens", "Boekarest" to "Europe/Bucharest",
            "Sofia" to "Europe/Sofia", "Belgrado" to "Europe/Belgrade", "Kyiv" to "Europe/Kyiv", "Istanbul" to "Europe/Istanbul",
            "Moskou" to "Europe/Moscow", "Tbilisi" to "Asia/Tbilisi", "Jerevan" to "Asia/Yerevan",
            "Jeruzalem" to "Asia/Jerusalem", "Beiroet" to "Asia/Beirut", "Caïro" to "Africa/Cairo", "Addis Abeba" to "Africa/Addis_Ababa",
            "Nairobi" to "Africa/Nairobi", "Lagos" to "Africa/Lagos", "Kinshasa" to "Africa/Kinshasa", "Johannesburg" to "Africa/Johannesburg",
            "Casablanca" to "Africa/Casablanca", "Dubai" to "Asia/Dubai", "Riyad" to "Asia/Riyadh", "Teheran" to "Asia/Tehran",
            "Karachi" to "Asia/Karachi", "Delhi" to "Asia/Kolkata", "Mumbai" to "Asia/Kolkata", "Kathmandu" to "Asia/Kathmandu",
            "Dhaka" to "Asia/Dhaka", "Bangkok" to "Asia/Bangkok", "Jakarta" to "Asia/Jakarta", "Singapore" to "Asia/Singapore",
            "Kuala Lumpur" to "Asia/Kuala_Lumpur", "Manilla" to "Asia/Manila", "Hongkong" to "Asia/Hong_Kong",
            "Shanghai" to "Asia/Shanghai", "Peking" to "Asia/Shanghai", "Taipei" to "Asia/Taipei", "Seoul" to "Asia/Seoul",
            "Tokio" to "Asia/Tokyo", "Perth" to "Australia/Perth", "Sydney" to "Australia/Sydney", "Melbourne" to "Australia/Melbourne",
            "Auckland" to "Pacific/Auckland", "Honolulu" to "Pacific/Honolulu", "Anchorage" to "America/Anchorage",
            "Los Angeles" to "America/Los_Angeles", "San Francisco" to "America/Los_Angeles", "Vancouver" to "America/Vancouver",
            "Denver" to "America/Denver", "Phoenix" to "America/Phoenix", "Chicago" to "America/Chicago", "Mexico-Stad" to "America/Mexico_City",
            "New York" to "America/New_York", "Toronto" to "America/Toronto", "Montréal" to "America/Toronto", "Miami" to "America/New_York",
            "Havana" to "America/Havana", "Bogotá" to "America/Bogota", "Lima" to "America/Lima", "Caracas" to "America/Caracas",
            "Santiago" to "America/Santiago", "Buenos Aires" to "America/Argentina/Buenos_Aires", "São Paulo" to "America/Sao_Paulo",
            "Rio de Janeiro" to "America/Sao_Paulo", "Reykjavik" to "Atlantic/Reykjavik", "Paramaribo" to "America/Paramaribo",
            "Curaçao" to "America/Curacao",
        ).map { Place(it.first, it.second) }

        /** Cities first, then every other time zone by its region name. */
        fun search(q: String, allZones: Collection<String>): List<Place> {
            val query = q.trim().lowercase()
            val cities = CITIES.filter { query.isEmpty() || it.name.lowercase().contains(query) }
            if (query.isEmpty()) return cities
            val known = CITIES.map { it.zone }.toSet()
            val zones = allZones.filter { it.contains('/') && !it.startsWith("Etc/") && it.lowercase().replace('_', ' ').contains(query) }
                .sorted().map { Place(it.substringAfterLast('/').replace('_', ' '), it) }
                .filter { p -> cities.none { it.zone == p.zone && it.name == p.name } }
            return (cities + zones.filter { it.zone !in known || cities.isEmpty() }).take(60)
        }

        fun listToJson(list: List<Place>) = Json.write(list.map { mapOf("name" to it.name, "zone" to it.zone) })
        fun listFromJson(s: String?): List<Place> = try {
            (Json.parse(s ?: "[]") as? List<*>)?.mapNotNull { m ->
                val n = m.path("name") as? String ?: return@mapNotNull null
                val z = m.path("zone") as? String ?: return@mapNotNull null
                Place(n, z)
            } ?: emptyList()
        } catch (e: Exception) { emptyList() }

        /** "+6 u", "−1 u 30", "zelfde tijd" compared with [here]. */
        fun offsetText(zone: ZoneId, here: ZoneId, at: Instant): String {
            val diff = zone.rules.getOffset(at).totalSeconds - here.rules.getOffset(at).totalSeconds
            if (diff == 0) return "zelfde tijd"
            val sign = if (diff > 0) "+" else "−"
            val a = Math.abs(diff); val h = a / 3600; val m = (a % 3600) / 60
            return if (m == 0) "$sign$h u" else "$sign$h u $m"
        }
    }
}
