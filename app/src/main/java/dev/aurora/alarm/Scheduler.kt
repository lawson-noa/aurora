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

    const val EXTRA_ID = "id"
    const val EXTRA_KIND = "kind"

    private fun am(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)

    private fun code(kind: Int, id: Int) = if (kind == TIMER) 1_000_000 + id else id * 8 + kind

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
        cancel(ctx, RING, a.id); cancel(ctx, SUNRISE, a.id); cancel(ctx, LIGHTS, a.id)
        val plan = Schedule.plan(a, ZonedDateTime.now()) ?: return
        clock(ctx, plan.ring, pi(ctx, RING, a.id))
        plan.sunrise?.let { exact(ctx, it, pi(ctx, SUNRISE, a.id)) }
        plan.lights?.let { exact(ctx, it, pi(ctx, LIGHTS, a.id)) }
    }

    fun scheduleAll(ctx: Context) {
        val s = Store.of(ctx)
        s.alarms.forEach { schedule(ctx, it) }
        val now = System.currentTimeMillis()
        s.timers.filter { it.running }.forEach { exact(ctx, maxOf(it.endAt, now + 1000), pi(ctx, TIMER, it.id)) }
        Notes.timers(ctx)
    }

    /** Everything for an alarm, e.g. when it's deleted. */
    fun cancelAll(ctx: Context, id: Int) { for (k in RING..TIMEOUT) cancel(ctx, k, id) }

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
            Scheduler.RING -> {
                val a = store.alarm(id) ?: return
                store.setSnoozes(id, 0)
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
    override fun onReceive(ctx: Context, intent: Intent) { Scheduler.scheduleAll(ctx) }
}

/** Notifications: ringing, the wake-up check and running timers. */
object Notes {
    const val CH_RING = "ring"
    const val CH_AWAKE = "awake"
    const val CH_TIMERS = "timers"
    const val CH_LIGHTS = "lights"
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

    /** One quiet notification per running or paused timer, with a live countdown. */
    fun timers(ctx: Context) {
        channels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val list = Store.of(ctx).timers
        val ids = list.map { ID_TIMER_BASE + it.id }.toSet()
        nm.activeNotifications.filter { it.id >= ID_TIMER_BASE && it.id !in ids }.forEach { nm.cancel(it.id) }
        val open = PendingIntent.getActivity(ctx, 5, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, 1)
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
