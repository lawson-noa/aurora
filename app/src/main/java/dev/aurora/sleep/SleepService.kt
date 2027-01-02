package dev.aurora.sleep

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import dev.aurora.R
import dev.aurora.alarm.Notes
import dev.aurora.alarm.Ringing
import dev.aurora.alarm.Store
import dev.aurora.core.Level
import dev.aurora.core.MotionMeter
import dev.aurora.ui.MainActivity

/**
 * Records movement all night with the accelerometer: one value per second, written to disk every
 * half minute so a crash or reboot costs almost nothing. No microphone, no internet.
 */
class SleepService : Service(), SensorEventListener {
    companion object {
        private const val ID = 4
        private const val ACTION_START = "dev.aurora.sleep.START"
        private const val ACTION_STOP = "dev.aurora.sleep.STOP"
        private const val CHUNK = 30
        private const val EXTRA_AUTO = "auto"
        /** How long after the set time an evening still counts. */
        private const val HOURS = 6

        @Volatile private var current: SleepService? = null

        /** Movement of the last minutes for the live graph, newest last. */
        private val live = ArrayDeque<Float>()
        fun liveLevels(): List<Float> = synchronized(live) { live.toList() }

        private fun intent(ctx: Context) = Intent(ctx, SleepService::class.java).setAction(ACTION_START)
        fun start(ctx: Context) { try { ctx.startForegroundService(intent(ctx)) } catch (e: Exception) { } }
        /** Starts by itself in the evening. Does nothing outside those hours or when you stopped it tonight. */
        fun auto(ctx: Context) {
            val st = Store.of(ctx)
            val s = SleepStore.of(ctx)
            if (!st.sleepAuto || s.recording != 0L || current != null || !hasSensor(ctx)) return
            val now = java.time.ZonedDateTime.now()
            val from = now.minusMinutes(st.sleepFrom.toLong()).toLocalDate().atStartOfDay(now.zone).withHour(st.sleepFrom / 60).withMinute(st.sleepFrom % 60)
            if (java.time.Duration.between(from, now).toMinutes() !in 0..HOURS * 60L || s.endedAt >= from.toInstant().toEpochMilli()) return
            try { ctx.startForegroundService(intent(ctx).putExtra(EXTRA_AUTO, true)) } catch (e: Exception) { }
        }

        fun startPi(ctx: Context): PendingIntent = PendingIntent.getForegroundService(ctx, 41, intent(ctx), PendingIntent.FLAG_IMMUTABLE)

        /** Picks a night up again after a reboot or when Android stopped the app. */
        fun resume(ctx: Context) {
            val s = SleepStore.of(ctx)
            val from = s.recording
            if (from == 0L || current != null) return
            if (System.currentTimeMillis() - from in 0..SleepStore.MAX_MS) start(ctx) else s.finish(0)
        }

        /** Ends the night. [ring] = when the alarm first rang, 0 when stopped by hand. */
        fun finish(ctx: Context, ring: Long) {
            current?.flush()
            SleepStore.of(ctx).finish(ring)
            current?.end()
        }

        /** You turned the alarm off. A measurement you only just started keeps going. */
        fun alarmOff(ctx: Context, ring: Long) {
            val from = SleepStore.of(ctx).recording
            // An alarm in the evening doesn't end a night that Aurora started itself.
            val least = if (SleepStore.of(ctx).auto(from)) 180 else 30
            if (from > 0 && ring - from > least * 60_000L) finish(ctx, ring)
        }

        fun hasSensor(ctx: Context) = ctx.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }

    private val thread = HandlerThread("aurora-sleep").apply { start() }
    private val bg = Handler(thread.looper)
    private var wake: PowerManager.WakeLock? = null
    private var start = 0L
    /** elapsedRealtimeNanos at second 0 of the night. */
    private var zero = 0L
    private val buf = ByteArray(CHUNK)
    private var bufAt = -1
    private var bufLen = 0
    private var ended = false
    private var auto = false
    /** Since when the phone has been left alone, and the moment the notification counts from. */
    private var idleSince = 0L
    private var shown = 0L
    /** For each of the last 30 minutes: seconds the phone was in use. */
    private val use = IntArray(30)
    private var useMinute = -1

    override fun onBind(intent: Intent?): IBinder? = null

    private val meter = MotionMeter { s, rms -> second(s, rms) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val store = SleepStore.of(this)
        if (intent?.action == ACTION_STOP) { finish(this, 0); if (current == null) stopSelf(); return START_NOT_STICKY }
        if (current === this) { foreground(); return START_STICKY }
        if (store.recording == 0L && intent?.action == ACTION_START) store.begin(System.currentTimeMillis(), intent.getBooleanExtra(EXTRA_AUTO, false))
        start = store.recording
        auto = store.auto(start)
        idleSince = System.currentTimeMillis(); shown = idleSince
        foreground()
        if (start == 0L) { ended = true; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        current = this
        synchronized(buf) { ended = false; bufLen = 0 }
        synchronized(live) { live.clear() }
        val since = System.currentTimeMillis() - start
        zero = SystemClock.elapsedRealtimeNanos() - since * 1_000_000L
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:sleep")
            .apply { acquire((SleepStore.MAX_MS - since).coerceAtLeast(60_000)) }
        val sm = getSystemService(SensorManager::class.java)
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (acc == null || !sm.registerListener(this, acc, 100_000, 1_000_000, bg)) { finish(this, 0); return START_NOT_STICKY }
        return START_STICKY
    }

    override fun onSensorChanged(e: SensorEvent) =
        meter.feed((e.timestamp - zero) / 1e9, e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Unlocked with the screen on: you're awake, whatever the mattress does. */
    private fun inUse() = Ringing.mode == Ringing.Mode.NONE && getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun second(s: Int, rms: Double) {
        if (s < 0) return
        val used = inUse()
        synchronized(live) { live.addLast(rms.toFloat()); while (live.size > 90) live.removeFirst() }
        synchronized(buf) {
            if (ended) return
            if (bufLen > 0 && s != bufAt + bufLen) flush()
            if (bufLen == 0) bufAt = s
            buf[bufLen++] = (if (used) Level.IN_USE else Level.encode(rms)).toByte()
            if (bufLen == CHUNK) flush()
        }
        val now = System.currentTimeMillis()
        if (used) idleSince = now
        // Put down for half a minute: the counter in the notification starts from that moment.
        else if (auto && idleSince != shown && now - idleSince > 30_000) { shown = idleSince; foreground() }
        val m = s / 60
        if (m != useMinute) { useMinute = m; use[m % 30] = 0 }
        if (used) use[m % 30]++
        // No alarm today? Then the night ends by itself once you're really using the phone.
        if (s >= 3 * 3600 && use.count { it >= 30 } >= 20) finish(this, 0)
        else if (s * 1000L >= SleepStore.MAX_MS) finish(this, 0)
    }

    private fun flush() = synchronized(buf) {
        if (bufLen > 0) SleepStore.of(this).write(start, bufAt, buf, bufLen)
        bufLen = 0
    }

    private fun end() {
        synchronized(buf) { ended = true }
        getSystemService(SensorManager::class.java).unregisterListener(this)
        wake?.let { if (it.isHeld) it.release() }
        if (current === this) current = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun foreground() {
        Notes.channels(this)
        val open = PendingIntent.getActivity(this, 42, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.SLEEP)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 43, Intent(this, SleepService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, Notes.CH_SLEEP)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(if (auto) "Slaapteller" else "Slaap wordt gemeten")
            .setContentText(if (auto) "Telt sinds je je telefoon weglegde." else "Leg je telefoon op je matras, naast je kussen.")
            .setWhen(if (auto) shown else if (start > 0) start else System.currentTimeMillis()).setShowWhen(true).setUsesChronometer(true)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setColor(0xFFFFA26B.toInt())
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stoppen", stop).build())
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        } catch (e: Exception) { getSystemService(NotificationManager::class.java).notify(ID, n) }
    }

    override fun onDestroy() {
        // Android stopped us: keep what we have, START_STICKY continues the same night.
        flush()
        getSystemService(SensorManager::class.java).unregisterListener(this)
        if (current === this) current = null
        wake?.let { if (it.isHeld) it.release() }
        thread.quitSafely()
        super.onDestroy()
    }
}
