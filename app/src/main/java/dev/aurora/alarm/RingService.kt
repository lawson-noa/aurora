package dev.aurora.alarm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.VibratorManager
import android.widget.Toast
import dev.aurora.R
import dev.aurora.ui.RingActivity

/** What is ringing right now, for the ring screen. */
object Ringing {
    enum class Mode { NONE, SUNRISE, RING, TIMER }

    @Volatile var mode = Mode.NONE; internal set
    @Volatile var alarm: Alarm? = null; internal set
    @Volatile var timerIds: List<Int> = emptyList(); internal set
    /** True when the wake-up check failed and the alarm rings again. */
    @Volatile var again = false; internal set
    /** Sunrise: start and the moment the alarm rings. */
    @Volatile var sunriseFrom = 0L; internal set
    @Volatile var sunriseTo = 0L; internal set
    @Volatile var ringFrom = 0L; internal set

    private val listeners = LinkedHashSet<() -> Unit>()
    fun listen(l: () -> Unit) { synchronized(listeners) { listeners += l } }
    fun unlisten(l: () -> Unit) { synchronized(listeners) { listeners -= l } }
    internal fun changed() {
        val ls = synchronized(listeners) { listeners.toList() }
        Handler(Looper.getMainLooper()).post { ls.forEach { it() } }
    }
}

/**
 * Plays the alarm: the sunrise before it, then sound that rises gently, vibration and the
 * flashlight. Runs as a foreground service so Android doesn't stop it while you sleep.
 */
class RingService : Service() {

    companion object {
        const val MODE_SUNRISE = "sunrise"
        const val MODE_RING = "ring"
        const val MODE_AGAIN = "again"
        const val MODE_TIMER = "timer"

        const val ACTION_START = "dev.aurora.ring.START"
        const val ACTION_DISMISS = "dev.aurora.ring.DISMISS"
        const val ACTION_SNOOZE = "dev.aurora.ring.SNOOZE"
        /** During the sunrise: stop the light but keep the alarm. */
        const val ACTION_END_SUNRISE = "dev.aurora.ring.END_SUNRISE"
        /** During the sunrise: you're already up, skip this alarm. */
        const val ACTION_SKIP = "dev.aurora.ring.SKIP"
        const val ACTION_TIMER_STOP = "dev.aurora.ring.TIMER_STOP"
        const val ACTION_TIMER_ADD = "dev.aurora.ring.TIMER_ADD"
        /** Preview from the editor: rings this (unsaved) alarm for real. */
        const val ACTION_PREVIEW = "dev.aurora.ring.PREVIEW"
        /** While you solve the wake-up challenge the sound goes soft for a while. */
        const val ACTION_QUIET = "dev.aurora.ring.QUIET"

        fun start(ctx: Context, mode: String, id: Int) {
            val i = Intent(ctx, RingService::class.java).setAction(ACTION_START).putExtra("mode", mode).putExtra(Scheduler.EXTRA_ID, id)
            try { ctx.startForegroundService(i) } catch (e: Exception) { }
        }

        fun send(ctx: Context, action: String) {
            try { ctx.startService(Intent(ctx, RingService::class.java).setAction(action)) } catch (e: Exception) { }
        }

        fun preview(ctx: Context, a: Alarm) {
            val i = Intent(ctx, RingService::class.java).setAction(ACTION_PREVIEW).putExtra("alarm", Alarm.listToJson(listOf(a)))
            ctx.startForegroundService(i)
        }

        private fun servicePi(ctx: Context, action: String, code: Int) =
            PendingIntent.getService(ctx, code, Intent(ctx, RingService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var wake: PowerManager.WakeLock? = null
    private var restoreAlarmVolume = -1
    private var torchId: String? = null
    private var torchMax = 1
    private var torchOn = false
    private var preview = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = Store.of(this)
        Notes.channels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires startForeground soon after startForegroundService, whatever happens next.
        if ((intent?.action == ACTION_START || intent?.action == ACTION_PREVIEW) && Ringing.mode == Ringing.Mode.NONE) placeholder()
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getIntExtra(Scheduler.EXTRA_ID, -1)
                when (intent.getStringExtra("mode")) {
                    MODE_SUNRISE -> store.alarm(id)?.let { sunrise(it) } ?: stopIfIdle()
                    MODE_RING -> store.alarm(id)?.let { ring(it, again = false) } ?: stopIfIdle()
                    MODE_AGAIN -> store.alarm(id)?.let { ring(it, again = true) } ?: stopIfIdle()
                    MODE_TIMER -> timer(id)
                    else -> stopIfIdle()
                }
            }
            ACTION_PREVIEW -> {
                val a = Alarm.listFromJson(intent.getStringExtra("alarm")).firstOrNull()
                if (a != null) { preview = true; ring(a, again = false) } else stopIfIdle()
            }
            ACTION_DISMISS -> dismiss()
            ACTION_QUIET -> quiet()
            ACTION_SNOOZE -> snooze()
            ACTION_END_SUNRISE -> endSunrise(skip = false)
            ACTION_SKIP -> endSunrise(skip = true)
            ACTION_TIMER_STOP -> stopTimers(addMinute = false)
            ACTION_TIMER_ADD -> stopTimers(addMinute = true)
            else -> stopIfIdle()
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- sunrise

    private fun sunrise(a: Alarm) {
        if (Ringing.mode == Ringing.Mode.RING || Ringing.mode == Ringing.Mode.TIMER) return
        val now = System.currentTimeMillis()
        val ringAt = now + a.sunriseMin * 60_000L
        Ringing.alarm = a; Ringing.again = false
        Ringing.sunriseFrom = now; Ringing.sunriseTo = ringAt
        Ringing.mode = Ringing.Mode.SUNRISE
        foreground("Zonsopgang", "Je wekker gaat om ${a.timeText}", sunrise = true)
        hold(a.sunriseMin * 60_000L + 15 * 60_000L)
        if (a.torch) rampTorch(a.sunriseMin * 60_000L)
        Ringing.changed()
    }

    private fun endSunrise(skip: Boolean) {
        val a = Ringing.alarm
        if (Ringing.mode != Ringing.Mode.SUNRISE || a == null) { stopIfIdle(); return }
        if (skip) {
            // Skip this occurrence: the next ring moves to the one after.
            val updated = (store.alarm(a.id) ?: a).let {
                if (it.repeating) it.copy(skipUntil = Ringing.sunriseTo + 60_000) else it.copy(enabled = false)
            }
            store.save(updated); Scheduler.schedule(this, updated)
            dev.aurora.sleep.SleepService.alarmOff(this, System.currentTimeMillis())
            Toast.makeText(this, "Wekker van ${a.timeText} overgeslagen", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    // ---------------------------------------------------------------- ringing

    private fun ring(a: Alarm, again: Boolean) {
        if (Ringing.mode == Ringing.Mode.RING) stopOutputs(keepTorch = false)
        val hadSunrise = Ringing.mode == Ringing.Mode.SUNRISE && Ringing.alarm?.id == a.id
        Ringing.alarm = a; Ringing.again = again
        Ringing.ringFrom = System.currentTimeMillis()
        Ringing.mode = Ringing.Mode.RING
        foreground(if (again) "Je was nog niet wakker" else a.label.ifBlank { "Wekker" }, a.timeText, sunrise = false)
        hold(store.autoSnoozeMin * 60_000L + 60_000L)
        playSound(a.sound, if (again) 30 else a.rampSec, a.volumePct)
        if (a.vibrate) vibrate()
        if (a.torch) { if (!hadSunrise || !torchOn) rampTorch(maxOf(a.rampSec, 5) * 1000L) }
        main.removeCallbacks(autoSnooze)
        main.postDelayed(autoSnooze, store.autoSnoozeMin * 60_000L)
        Ringing.changed()
    }

    private val autoSnooze = Runnable {
        // Nobody reacted: snooze by itself, so it doesn't ring forever.
        if (Ringing.mode == Ringing.Mode.RING) snooze(force = true)
    }

    private fun dismiss() {
        val a = Ringing.alarm
        if (Ringing.mode == Ringing.Mode.SUNRISE) { endSunrise(skip = true); return }
        if (Ringing.mode != Ringing.Mode.RING || a == null) { stopIfIdle(); return }
        if (!preview) {
            Scheduler.cancelSnooze(this, a.id)
            val now = System.currentTimeMillis()
            val first = store.firstRing.takeIf { it in (now - 6 * 3600_000L)..now } ?: Ringing.ringFrom
            store.logWake(first, now, store.snoozes(a.id))
            dev.aurora.sleep.SleepService.alarmOff(this, first)
            store.setSnoozes(a.id, 0)
            if (a.awake) {
                store.awakePending = a.id
                Scheduler.awakeCheck(this, a)
                AwakeService.start(this, a)
            }
        }
        finish()
    }

    private var quietUntil = 0L
    private val unquiet = Runnable { try { player?.setVolume(1f, 1f) } catch (e: Exception) { } }

    private fun quiet() {
        if (Ringing.mode != Ringing.Mode.RING) return
        quietUntil = System.currentTimeMillis() + 30_000
        try { player?.setVolume(0.06f, 0.06f) } catch (e: Exception) { }
        main.removeCallbacks(unquiet)
        main.postDelayed(unquiet, 30_000)
    }

    private fun snooze(force: Boolean = false) {
        val a = Ringing.alarm
        if (Ringing.mode != Ringing.Mode.RING || a == null) { stopIfIdle(); return }
        if (preview) { finish(); return }
        val used = store.snoozes(a.id)
        if (!force && a.maxSnoozes > 0 && used >= a.maxSnoozes) {
            Toast.makeText(this, "Geen snooze meer: tijd om op te staan", Toast.LENGTH_LONG).show()
            return
        }
        store.setSnoozes(a.id, used + 1)
        Scheduler.snooze(this, a.id, a.snoozeMin)
        Toast.makeText(this, "Snooze: nog ${a.snoozeMin} minuten", Toast.LENGTH_SHORT).show()
        finish()
    }

    // ---------------------------------------------------------------- timers

    private fun timer(id: Int) {
        val t = store.timer(id) ?: run { stopIfIdle(); return }
        if (Ringing.mode == Ringing.Mode.RING) {
            // An alarm is ringing: the timer waits a minute.
            store.saveTimer(t.copy(endAt = System.currentTimeMillis() + 60_000)); Scheduler.timer(this, store.timer(id)!!); return
        }
        store.saveTimer(t.copy(endAt = 0, remainingMs = 0))
        Notes.timers(this)
        Ringing.timerIds = (Ringing.timerIds + id).distinct()
        if (Ringing.mode == Ringing.Mode.TIMER) { Ringing.changed(); return }
        if (Ringing.mode == Ringing.Mode.SUNRISE) stopOutputs(keepTorch = false)
        Ringing.mode = Ringing.Mode.TIMER
        Ringing.ringFrom = System.currentTimeMillis()
        foreground("Timer klaar", t.label.ifBlank { TimerItem.format(t.totalMs) }, sunrise = false)
        hold(5 * 60_000L)
        playSound("", 3, 0)
        vibrate()
        main.removeCallbacks(timerTimeout)
        main.postDelayed(timerTimeout, 3 * 60_000L)
        Ringing.changed()
    }

    private val timerTimeout = Runnable { if (Ringing.mode == Ringing.Mode.TIMER) stopTimers(addMinute = false) }

    private fun stopTimers(addMinute: Boolean) {
        if (Ringing.mode != Ringing.Mode.TIMER) { stopIfIdle(); return }
        val now = System.currentTimeMillis()
        for (id in Ringing.timerIds) {
            val t = store.timer(id) ?: continue
            if (addMinute) { val n = t.copy(endAt = now + 60_000, remainingMs = 60_000); store.saveTimer(n); Scheduler.timer(this, n) }
            else { val n = t.reset(); store.saveTimer(n); Scheduler.timer(this, n) }
        }
        Ringing.timerIds = emptyList()
        finish()
    }

    // ---------------------------------------------------------------- outputs

    private fun foreground(title: String, text: String, sunrise: Boolean) {
        val screen = PendingIntent.getActivity(this, 11, Intent(this, RingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(this, Notes.CH_RING)
            .setSmallIcon(if (Ringing.mode == Ringing.Mode.TIMER) R.drawable.ic_stat_timer else R.drawable.ic_stat_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setColor(0xFFFFA26B.toInt())
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
        when (Ringing.mode) {
            Ringing.Mode.SUNRISE -> {
                b.addAction(Notification.Action.Builder(null, "Licht uit", servicePi(this, ACTION_END_SUNRISE, 21)).build())
                b.addAction(Notification.Action.Builder(null, "Ik ben al op", servicePi(this, ACTION_SKIP, 22)).build())
            }
            Ringing.Mode.TIMER -> {
                b.addAction(Notification.Action.Builder(null, "+1 min", servicePi(this, ACTION_TIMER_ADD, 23)).build())
                b.addAction(Notification.Action.Builder(null, "Stop", servicePi(this, ACTION_TIMER_STOP, 24)).build())
            }
            else -> {
                b.addAction(Notification.Action.Builder(null, "Snooze", servicePi(this, ACTION_SNOOZE, 25)).build())
                b.addAction(Notification.Action.Builder(null, "Uit", servicePi(this, ACTION_DISMISS, 26)).build())
            }
        }
        val n = b.build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(Notes.ID_RING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(Notes.ID_RING, n)
        } catch (e: Exception) {
            getSystemService(NotificationManager::class.java).notify(Notes.ID_RING, n)
        }
        // On an unlocked, lit screen Android shows a heads-up instead of the full screen: open it ourselves.
        try { startActivity(Intent(this, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
    }

    private fun placeholder() {
        val n = Notification.Builder(this, Notes.CH_RING).setSmallIcon(R.drawable.ic_stat_alarm).setContentTitle("Aurora").build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(Notes.ID_RING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(Notes.ID_RING, n)
        } catch (e: Exception) { }
    }

    private fun hold(ms: Long) {
        if (wake?.isHeld == true) wake?.release()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:ring").apply { acquire(ms) }
    }

    private fun soundUri(s: String): Uri? = when {
        s == "silent" -> null
        s.isNotBlank() -> Uri.parse(s)
        else -> RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
    }

    private fun inCall(): Boolean {
        val m = getSystemService(AudioManager::class.java).mode
        return m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_CALL_SCREENING
    }

    private var tone: android.media.ToneGenerator? = null
    private var pending: Triple<String, Int, Int>? = null

    /**
     * Sound at the alarm's own volume, rising from soft to full over [rampSec].
     * During a phone call a soft beep plays in your ear instead; the full alarm starts when the call ends.
     */
    private fun playSound(sound: String, rampSec: Int, volumePct: Int) {
        if (inCall() && !store.fullDuringCall) {
            pending = Triple(sound, rampSec, volumePct)
            main.post(callBeep)
            return
        }
        pending = null
        val uri = soundUri(sound) ?: return
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val am = getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val current = am.getStreamVolume(AudioManager.STREAM_ALARM)
        // The alarm's own volume; a muted alarm volume is the classic way to oversleep, so never ring at zero.
        val wanted = when {
            volumePct > 0 -> (max * volumePct / 100f).toInt().coerceIn(1, max)
            current == 0 -> (max * 0.7f).toInt().coerceAtLeast(1)
            else -> current
        }
        if (wanted != current) {
            if (restoreAlarmVolume < 0) restoreAlarmVolume = current
            try { am.setStreamVolume(AudioManager.STREAM_ALARM, wanted, 0) } catch (e: Exception) { }
        }
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attrs).build().also { am.requestAudioFocus(it) }
        fun tryPlay(u: Uri): MediaPlayer? = try {
            MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(this@RingService, u)
                isLooping = true
                prepare()
            }
        } catch (e: Exception) { null }
        val mp = tryPlay(uri) ?: soundUri("")?.let { tryPlay(it) } ?: return
        player = mp
        if (inCall()) {
            // In a call Android would play the alarm quietly in the earpiece: send it to the loudspeaker.
            try {
                if (Build.VERSION.SDK_INT >= 31) am.availableCommunicationDevices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { mp.setPreferredDevice(it) }
            } catch (e: Exception) { }
        }
        // Starts clearly audible (25%) and reaches full volume after rampSec.
        val from = 0.25f
        val begin = System.currentTimeMillis()
        val v0 = if (rampSec <= 0) 1f else from
        mp.setVolume(v0, v0)
        mp.start()
        if (rampSec > 0) main.post(object : Runnable {
            override fun run() {
                val p = player ?: return
                val f = ((System.currentTimeMillis() - begin) / (rampSec * 1000f)).coerceIn(0f, 1f)
                val v = if (System.currentTimeMillis() < quietUntil) 0.06f else from + (1f - from) * f
                try { p.setVolume(v, v) } catch (e: Exception) { return }
                if (f < 1f) main.postDelayed(this, 250)
            }
        })
    }

    /** In a call: beep softly every few seconds, and switch to the real alarm when the call is over. */
    private val callBeep = object : Runnable {
        override fun run() {
            val p = pending ?: return
            if (Ringing.mode == Ringing.Mode.NONE) return
            if (!inCall() || store.fullDuringCall) {
                tone?.release(); tone = null
                playSound(p.first, p.second, p.third)
                return
            }
            try {
                if (tone == null) tone = android.media.ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80)
                tone?.startTone(android.media.ToneGenerator.TONE_SUP_CALL_WAITING, 600)
            } catch (e: Exception) { }
            main.postDelayed(this, 4000)
        }
    }

    private fun vibrate() {
        try {
            val v = getSystemService(VibratorManager::class.java).defaultVibrator
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            @Suppress("DEPRECATION")
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400, 600, 1400), 0), attrs)
        } catch (e: Exception) { }
    }

    private fun findTorch(): String? {
        val cm = getSystemService(CameraManager::class.java) ?: return null
        return try {
            cm.cameraIdList.firstOrNull { id ->
                val c = cm.getCameraCharacteristics(id)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }?.also { id ->
                torchMax = if (Build.VERSION.SDK_INT >= 33)
                    cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1 else 1
            }
        } catch (e: Exception) { null }
    }

    /** Flashlight from its weakest to its brightest level (S24: many steps) over [ms]. */
    private fun rampTorch(ms: Long) {
        val id = torchId ?: findTorch()?.also { torchId = it } ?: return
        val cm = getSystemService(CameraManager::class.java)
        val from = System.currentTimeMillis()
        main.removeCallbacks(torchStep)
        torchStep = object : Runnable {
            var last = -1
            override fun run() {
                if (Ringing.mode == Ringing.Mode.NONE) return
                val f = ((System.currentTimeMillis() - from).toFloat() / ms).coerceIn(0f, 1f)
                try {
                    if (torchMax > 1 && Build.VERSION.SDK_INT >= 33) {
                        val level = (1 + (torchMax - 1) * f * f).toInt().coerceIn(1, torchMax)
                        if (level != last) { cm.turnOnTorchWithStrengthLevel(id, level); last = level }
                    } else if (!torchOn) cm.setTorchMode(id, true)
                    torchOn = true
                } catch (e: Exception) { return }
                if (f < 1f) main.postDelayed(this, 1000)
            }
        }
        main.post(torchStep)
    }

    private var torchStep: Runnable = Runnable { }

    private fun torchOff() {
        main.removeCallbacks(torchStep)
        val id = torchId ?: return
        if (torchOn) try { getSystemService(CameraManager::class.java).setTorchMode(id, false) } catch (e: Exception) { }
        torchOn = false
    }

    private fun stopOutputs(keepTorch: Boolean) {
        main.removeCallbacksAndMessages(null)
        pending = null
        try { tone?.release() } catch (e: Exception) { }
        tone = null
        try { player?.stop() } catch (e: Exception) { }
        try { player?.release() } catch (e: Exception) { }
        player = null
        val am = getSystemService(AudioManager::class.java)
        focus?.let { am.abandonAudioFocusRequest(it) }; focus = null
        if (restoreAlarmVolume >= 0) { try { am.setStreamVolume(AudioManager.STREAM_ALARM, restoreAlarmVolume, 0) } catch (e: Exception) { }; restoreAlarmVolume = -1 }
        try { getSystemService(VibratorManager::class.java).defaultVibrator.cancel() } catch (e: Exception) { }
        if (!keepTorch) torchOff()
    }

    private fun finish() {
        quietUntil = 0; main.removeCallbacks(unquiet)
        stopOutputs(keepTorch = false)
        Ringing.mode = Ringing.Mode.NONE
        Ringing.alarm = null; Ringing.again = false; Ringing.timerIds = emptyList()
        Ringing.changed()
        preview = false
        if (wake?.isHeld == true) wake?.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopIfIdle() { if (Ringing.mode == Ringing.Mode.NONE) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } }

    override fun onDestroy() {
        stopOutputs(keepTorch = false)
        if (wake?.isHeld == true) wake?.release()
        if (Ringing.mode != Ringing.Mode.NONE) { Ringing.mode = Ringing.Mode.NONE; Ringing.changed() }
        super.onDestroy()
    }
}
