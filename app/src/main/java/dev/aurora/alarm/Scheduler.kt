package dev.aurora.alarm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import dev.aurora.R
import dev.aurora.ui.MainActivity
import java.time.ZonedDateTime

/** Puts alarms, sunrises, lights, snoozes, wake-up checks and timers into Android's AlarmManager. */
object Scheduler {
    const val RING = 0
    const val SUNRISE = 1
    const val LIGHTS = 2
    const val SNOOZE = 3
    const val CHECK = 4
    const val TIMEOUT = 5
    const val TIMER = 6
    const val PRE = 7
    const val BED = 8
    const val NIGHT = 9

    const val EXTRA_ID = "id"
    const val EXTRA_KIND = "kind"

    private fun am(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)

    private fun code(kind: Int, id: Int) = when (kind) {
        TIMER -> 1_000_000 + id
        PRE -> 2_000_000 + id
        BED -> 3_000_000 + id
        NIGHT -> 4_000_000 + id
        else -> id * 8 + kind
    }

    fun pi(ctx: Context, kind: Int, id: Int): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).setAction("dev.aurora.FIRE.$kind.$id")
            .putExtra(EXTRA_ID, id).putExtra(EXTRA_KIND, kind)
        return PendingIntent.getBroadcast(ctx, code(kind, id), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun showApp(ctx: Context) = PendingIntent.getActivity(ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)

    /** Shown as the next alarm in the status bar, and the most reliable kind of alarm on Android. */
    private fun clock(ctx: Context, at: Long, p: PendingIntent) {
        try { am(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(at, showApp(ctx)), p) }
        catch (e: SecurityException) { exact(ctx, at, p) }
    }

    private fun exact(ctx: Context, at: Long, p: PendingIntent) {
        val am = am(ctx)
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
            else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        } catch (e: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p) }
    }

    private fun cancel(ctx: Context, kind: Int, id: Int) { am(ctx).cancel(pi(ctx, kind, id)) }

    /** (Re)plans the next ring, sunrise and lights of one alarm. Snoozes and checks are left alone. */
    fun schedule(ctx: Context, a: Alarm) {
        cancel(ctx, RING, a.id); cancel(ctx, SUNRISE, a.id); cancel(ctx, LIGHTS, a.id); cancel(ctx, PRE, a.id); cancel(ctx, BED, a.id)
        val plan = Schedule.plan(a, ZonedDateTime.now()) ?: run { Notes.cancelEarly(ctx, a.id); return }
        clock(ctx, plan.ring, pi(ctx, RING, a.id))
        val s = Store.of(ctx)
        val now = System.currentTimeMillis()
        if (a.earlyNotice && s.earlyNoticeMin > 0) {
            val at = plan.ring - s.earlyNoticeMin * 60_000L
            if (at > now) { Notes.cancelEarly(ctx, a.id); exact(ctx, at, pi(ctx, PRE, a.id)) } else Notes.early(ctx, a, plan.ring)
        } else Notes.cancelEarly(ctx, a.id)
        if (s.sleepGoalMin > 0) {
            val at = plan.ring - s.sleepGoalMin * 60_000L - 15 * 60_000L
            if (at > now) exact(ctx, at, pi(ctx, BED, a.id))
        }
        plan.sunrise?.let { exact(ctx, it, pi(ctx, SUNRISE, a.id)) }
        plan.lights?.let { exact(ctx, it, pi(ctx, LIGHTS, a.id)) }
    }

    fun scheduleAll(ctx: Context) {
        val s = Store.of(ctx)
        s.alarms.forEach { schedule(ctx, it) }
        val now = System.currentTimeMillis()
        s.timers.filter { it.running }.forEach { exact(ctx, maxOf(it.endAt, now + 1000), pi(ctx, TIMER, it.id)) }
        Notes.timers(ctx)
        night(ctx)
    }

    /** The moment the sleep counter starts by itself, every evening. */
    fun night(ctx: Context) {
        cancel(ctx, NIGHT, 0)
        val s = Store.of(ctx)
        if (!s.sleepAuto) return
        val now = ZonedDateTime.now()
        var at = now.toLocalDate().atTime(s.sleepFrom / 60, s.sleepFrom % 60).atZone(now.zone)
        if (!at.isAfter(now)) at = at.plusDays(1)
        exact(ctx, at.toInstant().toEpochMilli(), pi(ctx, NIGHT, 0))
    }

    /** Everything for an alarm, e.g. when it's deleted. */
    fun cancelAll(ctx: Context, id: Int) { for (k in RING..TIMEOUT) cancel(ctx, k, id); cancel(ctx, PRE, id); cancel(ctx, BED, id); Notes.cancelEarly(ctx, id) }

    fun snooze(ctx: Context, id: Int, minutes: Int) = clock(ctx, System.currentTimeMillis() + minutes * 60_000L, pi(ctx, SNOOZE, id))
    fun cancelSnooze(ctx: Context, id: Int) = cancel(ctx, SNOOZE, id)

    fun awakeCheck(ctx: Context, a: Alarm) = exact(ctx, System.currentTimeMillis() + a.awakeAfterMin * 60_000L, pi(ctx, CHECK, a.id))
    fun awakeTimeout(ctx: Context, a: Alarm) = exact(ctx, System.currentTimeMillis() + a.awakeTimeoutSec * 1000L, pi(ctx, TIMEOUT, a.id))
    fun cancelAwake(ctx: Context, id: Int) { cancel(ctx, CHECK, id); cancel(ctx, TIMEOUT, id) }

    fun timer(ctx: Context, t: TimerItem) {
        cancel(ctx, TIMER, t.id)
        if (t.running) exact(ctx, t.endAt, pi(ctx, TIMER, t.id))
        Notes.timers(ctx)
    }
    fun cancelTimer(ctx: Context, id: Int) { cancel(ctx, TIMER, id); Notes.timers(ctx) }

    fun canExact(ctx: Context) = Build.VERSION.SDK_INT < 31 || am(ctx).canScheduleExactAlarms()
}

/** Fires when AlarmManager wakes us up. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getIntExtra(Scheduler.EXTRA_ID, -1)
        val kind = intent.getIntExtra(Scheduler.EXTRA_KIND, -1)
        val store = Store.of(ctx)
        when (kind) {
            Scheduler.NIGHT -> { dev.aurora.sleep.SleepService.auto(ctx); Scheduler.night(ctx) }
            Scheduler.PRE -> {
                val a = store.alarm(id) ?: return
                Schedule.next(a, ZonedDateTime.now())?.let { Notes.early(ctx, a, it.toInstant().toEpochMilli()) }
            }
            Scheduler.BED -> {
                val a = store.alarm(id) ?: return
                // Only for the alarm that actually rings first.
                val first = Schedule.nextOf(store.alarms, ZonedDateTime.now()) ?: return
                if (first.first.id == id) Notes.bedtime(ctx, a, first.second.toInstant().toEpochMilli(), store.sleepGoalMin)
            }
            Scheduler.RING -> {
                val a = store.alarm(id) ?: return
                Notes.cancelEarly(ctx, id)
                store.setSnoozes(id, 0)
                store.firstRing = System.currentTimeMillis()
                if (store.awakePending == id) store.awakePending = -1
                Scheduler.cancelAwake(ctx, id)
                Notes.cancelAwake(ctx)
                RingService.start(ctx, RingService.MODE_RING, id)
                // Plan the next one: repeating alarms move on, one-time alarms switch off.
                val after = if (a.repeating) a.copy(skipUntil = 0) else a.copy(enabled = false, skipUntil = 0)
                store.save(after)
                Scheduler.schedule(ctx, after)
            }
            Scheduler.SNOOZE -> RingService.start(ctx, RingService.MODE_RING, id)
            Scheduler.SUNRISE -> RingService.start(ctx, RingService.MODE_SUNRISE, id)
            Scheduler.LIGHTS -> {
                val a = store.alarm(id) ?: return
                if (!store.haConfigured || a.lightsEntities.isEmpty()) return
                LightService.start(ctx, id)
            }
            Scheduler.CHECK -> {
                val a = store.alarm(id) ?: return
                if (store.awakePending != id) return
                Notes.awake(ctx, a)
                Scheduler.awakeTimeout(ctx, a)
            }
            Scheduler.TIMEOUT -> {
                if (store.awakePending != id) return
                Notes.cancelAwake(ctx)
                store.awakePending = -1
                RingService.start(ctx, RingService.MODE_AGAIN, id)
            }
            Scheduler.TIMER -> RingService.start(ctx, RingService.MODE_TIMER, id)
        }
    }
}

/** Buttons in notifications that don't need the ring screen. */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val AWAKE_OK = "dev.aurora.AWAKE_OK"
        const val TIMER_PAUSE = "dev.aurora.TIMER_PAUSE"
        const val TIMER_CANCEL = "dev.aurora.TIMER_CANCEL"
        const val SKIP_NEXT = "dev.aurora.SKIP_NEXT"

        /** Woke up early: skip just the next ring of this alarm. */
        fun skipNext(ctx: Context, id: Int) {
            val s = Store.of(ctx)
            val a = s.alarm(id) ?: return
            val next = Schedule.next(a, ZonedDateTime.now()) ?: return
            val n = if (a.repeating) a.copy(skipUntil = next.toInstant().toEpochMilli()) else a.copy(enabled = false)
            s.save(n); Scheduler.cancelAll(ctx, id); Scheduler.schedule(ctx, n)
            Notes.cancelEarly(ctx, id)
        }

        fun pi(ctx: Context, action: String, id: Int): PendingIntent = PendingIntent.getBroadcast(ctx, (action.hashCode() and 0xFFFF) * 1000 + id,
            Intent(ctx, ActionReceiver::class.java).setAction(action).putExtra(Scheduler.EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /** You answered the wake-up check. */
        fun confirmAwake(ctx: Context) {
            val s = Store.of(ctx)
            val id = s.awakePending
            s.awakePending = -1
            if (id >= 0) Scheduler.cancelAwake(ctx, id)
            Notes.cancelAwake(ctx)
        }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getIntExtra(Scheduler.EXTRA_ID, -1)
        val s = Store.of(ctx)
        when (intent.action) {
            AWAKE_OK -> confirmAwake(ctx)
            SKIP_NEXT -> skipNext(ctx, id)
            TIMER_PAUSE -> s.timer(id)?.let { t ->
                val n = if (t.running) t.pause(System.currentTimeMillis()) else t.start(System.currentTimeMillis())
                s.saveTimer(n); Scheduler.timer(ctx, n)
            }
            TIMER_CANCEL -> { s.deleteTimer(id); Scheduler.cancelTimer(ctx, id) }
        }
    }
}

/** After a reboot, a time change or an update, every alarm is planned again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) { Scheduler.scheduleAll(ctx); dev.aurora.sleep.SleepService.resume(ctx); dev.aurora.sleep.SleepService.auto(ctx) }
}

/** Notifications: ringing, the wake-up check and running timers. */
object Notes {
    const val CH_RING = "ring"
    const val CH_AWAKE = "awake"
    const val CH_TIMERS = "timers"
    const val CH_LIGHTS = "lights"
    const val CH_EARLY = "early"
    const val CH_SLEEP = "sleep"
    private const val ID_EARLY_BASE = 500
    private const val ID_BED = 3
    const val ID_RING = 1
    const val ID_AWAKE = 2
    private const val ID_TIMER_BASE = 100

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH_RING) == null) nm.createNotificationChannel(
            NotificationChannel(CH_RING, "Wekker en timer", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Laat het belscherm zien. Het geluid speelt Aurora zelf."
                setSound(null, null); enableVibration(false); setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        if (nm.getNotificationChannel(CH_AWAKE) == null) nm.createNotificationChannel(
            NotificationChannel(CH_AWAKE, "Ben je echt wakker?", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "De controle na het uitzetten van je wekker"
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                enableVibration(true); vibrationPattern = longArrayOf(0, 400, 200, 400)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        if (nm.getNotificationChannel(CH_LIGHTS) == null) nm.createNotificationChannel(
            NotificationChannel(CH_LIGHTS, "Lampen", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        if (nm.getNotificationChannel(CH_SLEEP) == null) nm.createNotificationChannel(
            NotificationChannel(CH_SLEEP, "Slaapmeting", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        if (nm.getNotificationChannel(CH_EARLY) == null) nm.createNotificationChannel(
            NotificationChannel(CH_EARLY, "Komende wekker en bedtijd", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Al wakker? Zet je volgende wekker vooraf uit. En een seintje als het bedtijd is."
                setShowBadge(false)
            })
        if (nm.getNotificationChannel(CH_TIMERS) == null) nm.createNotificationChannel(
            NotificationChannel(CH_TIMERS, "Lopende timers", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    fun awake(ctx: Context, a: Alarm) {
        channels(ctx)
        val ok = ActionReceiver.pi(ctx, ActionReceiver.AWAKE_OK, a.id)
        val n = Notification.Builder(ctx, CH_AWAKE)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Ben je echt wakker?")
            .setContentText("Tik binnen ${a.awakeTimeoutSec} seconden, anders gaat je wekker opnieuw af.")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(ok)
            .setAutoCancel(true)
            .setWhen(System.currentTimeMillis() + a.awakeTimeoutSec * 1000L)
            .setUsesChronometer(true).setChronometerCountDown(true)
            .setColor(0xFFFFA26B.toInt())
            .addAction(Notification.Action.Builder(null, "Ja, ik ben wakker", ok).build())
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(ID_AWAKE, n) } catch (e: Exception) { }
    }

    fun cancelAwake(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(ID_AWAKE)

    /** "Wekker om 07:00 — Nu uitzetten", for when you're already up. */
    fun early(ctx: Context, a: Alarm, ringAt: Long) {
        if (!a.earlyNotice || ringAt <= System.currentTimeMillis()) return
        channels(ctx)
        val n = Notification.Builder(ctx, CH_EARLY)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Wekker om ${a.timeText}" + if (a.label.isNotBlank()) " · ${a.label}" else "")
            .setContentText("Al wakker? Zet hem nu uit.")
            .setWhen(ringAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            .setTimeoutAfter(ringAt - System.currentTimeMillis())
            .setColor(0xFFFFA26B.toInt())
            .setContentIntent(showAppPi(ctx))
            .addAction(Notification.Action.Builder(null, "Nu uitzetten", ActionReceiver.pi(ctx, ActionReceiver.SKIP_NEXT, a.id)).build())
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(ID_EARLY_BASE + a.id, n) } catch (e: Exception) { }
    }

    fun cancelEarly(ctx: Context, id: Int) = ctx.getSystemService(NotificationManager::class.java).cancel(ID_EARLY_BASE + id)

    /** Bedtime: going to sleep in 15 minutes gives you your sleep goal. */
    fun bedtime(ctx: Context, a: Alarm, ringAt: Long, goalMin: Int) {
        channels(ctx)
        val n = Notification.Builder(ctx, CH_EARLY)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Bijna bedtijd")
            .setContentText("Slaap over 15 min en je haalt ${goalMin / 60} u${if (goalMin % 60 > 0) " ${goalMin % 60}" else ""} slaap voor je wekker van ${a.timeText}.")
            .setTimeoutAfter(60 * 60_000L)
            .setColor(0xFF8B7CF6.toInt())
            .setContentIntent(showAppPi(ctx))
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Slaap meten", dev.aurora.sleep.SleepService.startPi(ctx)).build())
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(ID_BED, n) } catch (e: Exception) { }
    }

    private fun showAppPi(ctx: Context) = PendingIntent.getActivity(ctx, 6,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)

    /** One quiet notification per running or paused timer, with a live countdown. */
    fun timers(ctx: Context) {
        channels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val list = Store.of(ctx).timers
        val ids = list.map { ID_TIMER_BASE + it.id }.toSet()
        nm.activeNotifications.filter { it.id >= ID_TIMER_BASE && it.id !in ids }.forEach { nm.cancel(it.id) }
        val open = PendingIntent.getActivity(ctx, 5, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TIMERS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val now = System.currentTimeMillis()
        for (t in list) {
            if (!t.running && t.remainingMs == t.totalMs) { nm.cancel(ID_TIMER_BASE + t.id); continue }
            val b = Notification.Builder(ctx, CH_TIMERS)
                .setSmallIcon(R.drawable.ic_stat_timer)
                .setContentTitle(t.label.ifBlank { "Timer " + TimerItem.format(t.totalMs) })
                .setContentIntent(open)
                .setOngoing(t.running)
                .setOnlyAlertOnce(true)
                .setColor(0xFFFFA26B.toInt())
                .addAction(Notification.Action.Builder(null, if (t.running) "Pauze" else "Verder", ActionReceiver.pi(ctx, ActionReceiver.TIMER_PAUSE, t.id)).build())
                .addAction(Notification.Action.Builder(null, "Stop", ActionReceiver.pi(ctx, ActionReceiver.TIMER_CANCEL, t.id)).build())
            if (t.running) b.setWhen(t.endAt).setUsesChronometer(true).setChronometerCountDown(true).setShowWhen(true)
            else b.setContentText("Gepauzeerd · nog ${TimerItem.format(t.left(now))}").setShowWhen(false)
            try { nm.notify(ID_TIMER_BASE + t.id, b.build()) } catch (e: Exception) { }
        }
    }
}
