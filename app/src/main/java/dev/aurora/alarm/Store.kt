package dev.aurora.alarm

import android.content.Context
import android.content.SharedPreferences
import dev.aurora.core.SecretBox

/** Everything Aurora keeps on the phone. */
class Store private constructor(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("aurora", Context.MODE_PRIVATE)

    companion object {
        @Volatile private var inst: Store? = null
        fun of(ctx: Context) = inst ?: synchronized(this) { inst ?: Store(ctx.applicationContext).also { inst = it } }
    }

    // ---------- alarms ----------

    @get:Synchronized @set:Synchronized
    var alarms: List<Alarm>
        get() = Alarm.listFromJson(sp.getString("alarms", null))
        set(v) = sp.edit().putString("alarms", Alarm.listToJson(v.sortedWith(compareBy({ it.hour }, { it.minute })))).commit().let { }

    fun alarm(id: Int) = alarms.firstOrNull { it.id == id }

    @Synchronized fun save(a: Alarm) { alarms = alarms.filter { it.id != a.id } + a }
    @Synchronized fun delete(id: Int) { alarms = alarms.filter { it.id != id } }
    fun newAlarmId() = (alarms.maxOfOrNull { it.id } ?: 0) + 1

    /** A new alarm with the defaults from Settings. */
    fun newAlarm(): Alarm = Alarm(
        id = newAlarmId(), rampSec = defRampSec, snoozeMin = defSnoozeMin, vibrate = defVibrate,
        awake = defAwake, awakeAfterMin = defAwakeAfterMin, awakeTimeoutSec = defAwakeTimeoutSec,
        challenge = defChallenge,
    )

    // ---------- per-alarm runtime state ----------

    fun snoozes(id: Int) = sp.getInt("snoozes_$id", 0)
    fun setSnoozes(id: Int, n: Int) = sp.edit().putInt("snoozes_$id", n).apply()

    /** Alarm whose "are you awake?" check is waiting for an answer, or -1. */
    var awakePending: Int
        get() = sp.getInt("awake_pending", -1)
        set(v) = sp.edit().putInt("awake_pending", v).commit().let { }

    /** Measure every night without being asked, from [sleepFrom] (minutes after midnight). */
    var sleepAuto: Boolean get() = sp.getBoolean("sleep_auto", true); set(v) = sp.edit().putBoolean("sleep_auto", v).apply()
    var sleepFrom: Int get() = sp.getInt("sleep_from", 21 * 60); set(v) = sp.edit().putInt("sleep_from", v).apply()

    /** Notice by yourself that the user is up (walking, using the phone) and skip the check. */
    var awakeAuto: Boolean get() = sp.getBoolean("awake_auto", true); set(v) = sp.edit().putBoolean("awake_auto", v).apply()

    // ---------- timers ----------

    @get:Synchronized @set:Synchronized
    var timers: List<TimerItem>
        get() = TimerItem.listFromJson(sp.getString("timers", null))
        set(v) = sp.edit().putString("timers", TimerItem.listToJson(v)).commit().let { }

    fun timer(id: Int) = timers.firstOrNull { it.id == id }
    @Synchronized fun saveTimer(t: TimerItem) { timers = timers.map { if (it.id == t.id) t else it }.let { if (it.none { x -> x.id == t.id }) it + t else it } }
    @Synchronized fun deleteTimer(id: Int) { timers = timers.filter { it.id != id } }
    fun newTimerId() = (timers.maxOfOrNull { it.id } ?: 0) + 1

    /** Recently used timer lengths in minutes, for quick buttons. */
    var recentTimers: List<Int>
        get() = sp.getString("recent_timers", "1,3,5,10,15,30")!!.split(',').mapNotNull { it.toIntOrNull() }
        set(v) = sp.edit().putString("recent_timers", v.distinct().take(6).joinToString(",")).apply()

    // ---------- world clock ----------

    var places: List<Place>
        get() = sp.getString("places", null)?.let { Place.listFromJson(it) }
            ?: listOf(Place("New York", "America/New_York"), Place("Tokio", "Asia/Tokyo"))
        set(v) = sp.edit().putString("places", Place.listToJson(v)).apply()

    // ---------- defaults for new alarms ----------

    var defSnoozeMin: Int get() = sp.getInt("def_snooze", 9); set(v) = sp.edit().putInt("def_snooze", v).apply()
    var defRampSec: Int get() = sp.getInt("def_ramp", 60); set(v) = sp.edit().putInt("def_ramp", v).apply()
    var defVibrate: Boolean get() = sp.getBoolean("def_vibrate", true); set(v) = sp.edit().putBoolean("def_vibrate", v).apply()
    var defAwake: Boolean get() = sp.getBoolean("def_awake", true); set(v) = sp.edit().putBoolean("def_awake", v).apply()
    var defAwakeAfterMin: Int get() = sp.getInt("def_awake_after", 5); set(v) = sp.edit().putInt("def_awake_after", v).apply()
    var defAwakeTimeoutSec: Int get() = sp.getInt("def_awake_timeout", 60); set(v) = sp.edit().putInt("def_awake_timeout", v).apply()
    /** Minutes of ringing before Aurora snoozes by itself. */
    var autoSnoozeMin: Int get() = sp.getInt("auto_snooze", 10); set(v) = sp.edit().putInt("auto_snooze", v).apply()
    /** Hold the dismiss button instead of tapping it, so you can't turn it off half asleep. */
    /** Minutes before an alarm that "Al wakker? Nu uitzetten" appears. 0 = never. */
    var earlyNoticeMin: Int get() = sp.getInt("early_notice", 60); set(v) = sp.edit().putInt("early_notice", v).apply()
    /** Sleep goal in minutes for the bedtime reminder. 0 = off. */
    var sleepGoalMin: Int get() = sp.getInt("sleep_goal", 0); set(v) = sp.edit().putInt("sleep_goal", v).apply()
    /** Default wake-up challenge for new alarms. */
    var defChallenge: String get() = sp.getString("def_challenge", "none") ?: "none"; set(v) = sp.edit().putString("def_challenge", v).apply()
    /** Wake-up history: epoch ms of each dismiss, "ring|dismiss|snoozes" lines, newest last. */
    var history: List<String>
        get() = (sp.getString("history", "") ?: "").split('\n').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("history", v.takeLast(60).joinToString("\n")).apply()
    var firstRing: Long get() = sp.getLong("first_ring", 0); set(v) = sp.edit().putLong("first_ring", v).apply()
    fun logWake(ring: Long, dismiss: Long, snoozes: Int) { history = history + "$ring|$dismiss|$snoozes" }

    var holdToDismiss: Boolean get() = sp.getBoolean("hold_dismiss", true); set(v) = sp.edit().putBoolean("hold_dismiss", v).apply()

    /** Ring the full alarm during a phone call (like Sleep as Android) instead of a soft beep. */
    var fullDuringCall: Boolean get() = sp.getBoolean("full_in_call", true); set(v) = sp.edit().putBoolean("full_in_call", v).apply()

    // ---------- Home Assistant ----------

    /** What the lights did last time, for the editor. */
    var lightsStatus: String get() = sp.getString("lights_status", "") ?: ""; set(v) = sp.edit().putString("lights_status", v).apply()

    var haUrl: String get() = sp.getString("ha_url", "") ?: ""; set(v) = sp.edit().putString("ha_url", v.trim()).apply()
    var haToken: String
        get() = sp.getString("ha_token", null)?.let { SecretBox.decrypt(it) } ?: ""
        set(v) = sp.edit().putString("ha_token", if (v.isBlank()) null else SecretBox.encrypt(v.trim())).apply()
    val haConfigured get() = haUrl.isNotBlank() && sp.getString("ha_token", null) != null

    /** Names of lights, cached from Home Assistant, for showing them without a connection. */
    var lightNames: Map<String, String>
        get() = sp.getString("light_names", "")!!.split('\n').mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        set(v) = sp.edit().putString("light_names", v.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
}
