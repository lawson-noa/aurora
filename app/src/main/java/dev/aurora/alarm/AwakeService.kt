package dev.aurora.alarm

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
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import dev.aurora.R
import dev.aurora.core.AwakeProof
import dev.aurora.ui.AwakeActivity

/**
 * Runs between turning the alarm off and the "are you awake?" question. Notices by itself that you
 * got up and then drops the question. If this stops for whatever reason, the question simply comes.
 */
class AwakeService : Service(), SensorEventListener {
    companion object {
        private const val ID = 5
        private const val ID_DONE = 6

        fun start(ctx: Context, a: Alarm) {
            try { ctx.startForegroundService(Intent(ctx, AwakeService::class.java).putExtra(Scheduler.EXTRA_ID, a.id)) } catch (e: Exception) { }
        }

        fun openPi(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, 51,
            Intent(ctx, AwakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
    }

    private val main = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var proof = AwakeProof()
    private var id = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground()
        val store = Store.of(this)
        val a = store.alarm(intent?.getIntExtra(Scheduler.EXTRA_ID, -1) ?: -1)
        if (a == null || store.awakePending != a.id) { end(); return START_NOT_STICKY }
        id = a.id
        proof = AwakeProof()
        release()
        val sm = getSystemService(SensorManager::class.java)
        sm.unregisterListener(this)
        if (store.awakeAuto) {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:awake")
                .apply { acquire(a.awakeAfterMin * 60_000L + a.awakeTimeoutSec * 1000L + 30_000) }
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, 20_000, main) }
        }
        main.removeCallbacks(tick)
        main.post(tick)
        return START_NOT_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            // Answered, or the alarm rings again.
            if (Store.of(this@AwakeService).awakePending != id || Ringing.mode == Ringing.Mode.RING) { end(); return }
            proof.unlocked = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
            if (proof.isUp) { up(); return }
            main.postDelayed(this, 1000)
        }
    }

    override fun onSensorChanged(e: SensorEvent) =
        proof.feed(e.timestamp / 1e9, e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun up() {
        ActionReceiver.confirmAwake(this)
        val n = Notification.Builder(this, Notes.CH_EARLY).setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Je bent op").setContentText("Geen wakker-check meer nodig. Goedemorgen!")
            .setTimeoutAfter(20_000).setColor(0xFFFFA26B.toInt()).build()
        try { getSystemService(NotificationManager::class.java).notify(ID_DONE, n) } catch (e: Exception) { }
        end()
    }

    private fun foreground() {
        Notes.channels(this)
        val n = Notification.Builder(this, Notes.CH_EARLY)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Wakker-check volgt")
            .setContentText(if (Store.of(this).awakeAuto) "Loop even rond met je telefoon, dan vervalt hij vanzelf." else "Al op? Handel hem nu af.")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true).setOnlyAlertOnce(true).setColor(0xFFFFA26B.toInt())
            .setContentIntent(openPi(this))
            .addAction(Notification.Action.Builder(null, "Ik ben al op", openPi(this)).build())
            .setForegroundServiceBehavior31()
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        } catch (e: Exception) { }
    }

    private fun Notification.Builder.setForegroundServiceBehavior31() = apply {
        if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }

    private fun release() { wake?.let { if (it.isHeld) it.release() }; wake = null }

    private fun end() {
        main.removeCallbacks(tick)
        getSystemService(SensorManager::class.java).unregisterListener(this)
        release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        getSystemService(SensorManager::class.java).unregisterListener(this)
        release()
        super.onDestroy()
    }
}
