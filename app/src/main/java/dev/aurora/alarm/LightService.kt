package dev.aurora.alarm

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import dev.aurora.R

/**
 * Turns the lights on as a slow sunrise: from 1% up to the chosen brightness, in small steps,
 * over the minutes before the alarm. Lamps that were already on are left alone.
 */
class LightService : Service() {
    companion object {
        private const val ID = 3
        private const val ACTION_STOP = "dev.aurora.lights.STOP"

        /** Test from the editor: the real step-by-step ramp, squeezed into [seconds]. */
        fun test(ctx: Context, a: Alarm, seconds: Int) {
            try {
                ctx.startForegroundService(Intent(ctx, LightService::class.java)
                    .putExtra("alarm", Alarm.listToJson(listOf(a))).putExtra("seconds", seconds))
            } catch (e: Exception) { }
        }

        fun start(ctx: Context, alarmId: Int) {
            try { ctx.startForegroundService(Intent(ctx, LightService::class.java).putExtra(Scheduler.EXTRA_ID, alarmId)) } catch (e: Exception) { }
        }
    }

    private val thread = HandlerThread("aurora-lights").apply { start() }
    private val bg = Handler(thread.looper)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notes.channels(this)
        val stop = PendingIntent.getService(this, 31, Intent(this, LightService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, Notes.CH_LIGHTS)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Lampen gaan langzaam aan")
            .setContentText("Zachte zonsopgang voor je wekker")
            .setColor(0xFFFFA26B.toInt())
            .addAction(Notification.Action.Builder(null, "Stoppen", stop).build())
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, n)
        } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }

        if (intent?.action == ACTION_STOP) { done(); return START_NOT_STICKY }
        val store = Store.of(this)
        val test = intent?.getStringExtra("alarm")?.let { Alarm.listFromJson(it).firstOrNull() }
        val a = test ?: store.alarm(intent?.getIntExtra(Scheduler.EXTRA_ID, -1) ?: -1)
        if (a == null || a.lightsEntities.isEmpty() || !store.haConfigured) { done(); return START_NOT_STICKY }

        bg.removeCallbacksAndMessages(null)
        val totalMs = if (test != null) intent!!.getIntExtra("seconds", 60) * 1000L else a.lightsMin * 60_000L
        wake?.let { if (it.isHeld) it.release() }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:lights").apply { acquire(totalMs + 120_000) }
        val stepMs = if (test != null) 3000L else Lights.stepSec(a.lightsMin * 60) * 1000L
        val from = System.currentTimeMillis()
        val base = store.haUrl; val token = store.haToken

        bg.post(object : Runnable {
            var lamps: List<String>? = null
            override fun run() {
                if (lamps == null) {
                    // Only lamps that are off: if you already switched one on, Aurora won't change it.
                    val (all, err) = Lights.list(base, token)
                    if (err != null) { status("Geen verbinding", err); done(); return }
                    // In a test, lamps that are on are dimmed to 1% first so you see the whole sunrise.
                    lamps = if (test != null) a.lightsEntities else a.lightsEntities.filter { id -> all.none { it.id == id && it.on } }
                    if (lamps!!.isEmpty()) { status("Lampen stonden al aan", "Aurora laat ze met rust."); done(); return }
                }
                val f = ((System.currentTimeMillis() - from).toFloat() / totalMs.coerceAtLeast(1)).coerceIn(0f, 1f)
                val pct = Lights.rampPct(a.lightsPct, f)
                val err = Lights.turnOn(base, token, lamps!!, pct, 0)
                if (err != null) { status("Lampen reageren niet", err); done(); return }
                status("Lampen op $pct%", "Gaan langzaam naar ${a.lightsPct}%")
                if (f >= 1f) { status("Lampen staan op ${a.lightsPct}%", "Zonsopgang klaar"); done() } else bg.postDelayed(this, stepMs)
            }
        })
        return START_NOT_STICKY
    }

    /** Shows progress or the error in the notification, and keeps it for the editor. */
    private fun status(title: String, text: String) {
        Store.of(this).lightsStatus = "$title · $text"
        val n = Notification.Builder(this, Notes.CH_LIGHTS)
            .setSmallIcon(R.drawable.ic_stat_alarm).setContentTitle(title).setContentText(text)
            .setOnlyAlertOnce(true).setColor(0xFFFFA26B.toInt()).build()
        try { getSystemService(android.app.NotificationManager::class.java).notify(ID, n) } catch (e: Exception) { }
    }

    private fun done() {
        bg.removeCallbacksAndMessages(null)
        wake?.let { if (it.isHeld) it.release() }
        // Keep the last message visible a moment when something went wrong.
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onDestroy() {
        bg.removeCallbacksAndMessages(null)
        thread.quitSafely()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
