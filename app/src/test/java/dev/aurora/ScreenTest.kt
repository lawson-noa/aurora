package dev.aurora

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.aurora.alarm.Store
import dev.aurora.sleep.SleepService
import dev.aurora.sleep.SleepStore
import dev.aurora.ui.DetailActivity
import dev.aurora.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Draws the sleep and getting-up screens with made-up nights. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nl-w360dp-h780dp-xhdpi")
class ScreenTest {
    private val out = File("build/renders").apply { mkdirs() }
    private val app get() = RuntimeEnvironment.getApplication()

    private fun shot(a: Activity, name: String, height: Int): String {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val v = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        repeat(2) {
            v.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, 720, height)
        }
        val b = Bitmap.createBitmap(720, height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return texts(v).joinToString("|")
    }

    private fun texts(v: View): List<String> = if (v is android.widget.TextView) listOf(v.text.toString()) else
        (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } } ?: emptyList()

    private fun main(tab: Int) = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(MainActivity.EXTRA_TAB, tab)).setup().get()
    private fun at(daysAgo: Long, h: Int, m: Int) = LocalDate.now().minusDays(daysAgo).atTime(h, m).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun record(start: Long, raw: ByteArray) {
        val s = SleepStore.of(app)
        s.recording = start; s.write(start, 0, raw, raw.size); s.finish(0)
    }

    @Test fun screens() {
        assertTrue(shot(main(MainActivity.SLEEP), "1_slaap_leeg", 1560).contains("Nu al beginnen"))

        record(at(4, 23, 10), FakeNight.raw(470, listOf(0..14, 300..310), seed = 3))
        record(at(3, 23, 30), FakeNight.raw(460, listOf(0..1), turns = false, seed = 4))
        record(at(2, 23, 20), FakeNight.raw(450, listOf(0..24, 120..128, 260..290), seed = 5))
        val last = at(1, 23, 5)
        record(last, FakeNight.raw(485, listOf(0..17, 210..221, 478..484), seed = 6))
        assertTrue(shot(main(MainActivity.SLEEP), "2_slaap", 1900).contains("LAATSTE NACHT"))
        val d = Robolectric.buildActivity(DetailActivity::class.java, Intent().putExtra(DetailActivity.EXTRA_NIGHT, last)).setup().get()
        assertTrue(shot(d, "3_nacht", 2100).contains("Wakker gelegen"))
        val bad = Robolectric.buildActivity(DetailActivity::class.java, Intent().putExtra(DetailActivity.EXTRA_NIGHT, at(3, 23, 30))).setup().get()
        assertTrue(shot(bad, "4_nachtkastje", 1560).contains("niet aan je telefoon"))

        val mins = listOf(9, 2, 10, 19, 9, 31, 9)
        Store.of(app).history = mins.mapIndexed { i, m -> val r = at(7L - i, 7, 0); "$r|${r + m * 60_000L + 5000}|${m / 9}" }
        assertTrue(shot(main(0), "5_opstaan", 1700).contains("Prima"))
        shot(Robolectric.buildActivity(DetailActivity::class.java).setup().get(), "6_opstaan_detail", 1560)
    }

    @Test fun countsEveryNightByItself() {
        val s = SleepStore.of(app); val st = Store.of(app)
        Shadows.shadowOf(app.getSystemService(android.hardware.SensorManager::class.java)).addSensor(org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_ACCELEROMETER))
        fun started() = Shadows.shadowOf(app).let { a -> generateSequence { a.nextStartedService }.any { it.getBooleanExtra("auto", false) } }
        val now = java.time.LocalTime.now(); started()
        st.sleepFrom = (now.hour * 60 + now.minute + 1440 - 60) % 1440; s.recording = 0
        if (s.endedAt < System.currentTimeMillis() - 3600_000L) { SleepService.auto(app); assertTrue(started()) }
        st.sleepFrom = (now.hour * 60 + now.minute + 60) % 1440; SleepService.auto(app); org.junit.Assert.assertFalse(started())
        // Stopped tonight: stays off. Switched off: never.
        st.sleepFrom = (now.hour * 60 + now.minute + 1440 - 60) % 1440; s.begin(System.currentTimeMillis() - 1000, true); s.finish(0); SleepService.auto(app); org.junit.Assert.assertFalse(started())
        dev.aurora.alarm.Scheduler.night(app); val am = Shadows.shadowOf(app.getSystemService(android.app.AlarmManager::class.java)); assertTrue(am.scheduledAlarms.isNotEmpty())

        val from = System.currentTimeMillis() - 600 * 60_000L; val raw = FakeNight.raw(600, emptyList(), turns = false)
        for (i in 0 until 100 * 60) raw[i] = dev.aurora.core.Level.IN_USE.toByte(); for (i in 590 * 60 until 600 * 60) raw[i] = dev.aurora.core.Level.IN_USE.toByte()
        s.begin(from, true); s.write(from, 0, raw, raw.size)
        // An alarm in the evening leaves it running.
        SleepService.alarmOff(app, from + 60 * 60_000L); assertTrue(s.recording > 0)
        assertTrue(shot(main(MainActivity.SLEEP), "a_tot_nu_toe", 1700).let { "Ik ben op" in it && "8 u 1" in it })
        SleepService.finish(app, 0); val n = s.night(from)!!; assertEquals(100, n.from); assertEquals(590, n.to)
        assertTrue(shot(main(MainActivity.SLEEP), "b_geschat", 1700).contains("geschat"))
        shot(Robolectric.buildActivity(DetailActivity::class.java, Intent().putExtra(DetailActivity.EXTRA_NIGHT, from)).setup().get(), "c_geschat_nacht", 1560)
        s.delete(from)
    }

    @Test fun gettingUpCancelsTheAwakeCheck() {
        val store = Store.of(app); val sm = Shadows.shadowOf(app.getSystemService(android.hardware.SensorManager::class.java))
        val acc = org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_ACCELEROMETER); sm.addSensor(acc)
        Shadows.shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(true)
        val a = dev.aurora.alarm.Alarm(1); store.save(a); store.awakePending = 1
        val main = Shadows.shadowOf(Looper.getMainLooper())
        val svc = Robolectric.buildService(dev.aurora.alarm.AwakeService::class.java, Intent().putExtra("id", 1)).create().startCommand(0, 1).get()
        fun run(walk: Boolean, from: Int) {
            for (i in from until from + 1000) { val t = i / 50.0; val up = if (walk) 2.5 * Math.sin(t * 2 * Math.PI * 1.8) else 0.0
                svc.onSensorChanged(org.robolectric.shadows.SensorEventBuilder.newBuilder().setSensor(acc).setTimestamp((t * 1e9).toLong() + 1)
                    .setValues(floatArrayOf(0f, 0f, (9.81 + up).toFloat())).build()) }
            main.idleFor(java.time.Duration.ofSeconds(2))
        }
        run(false, 0); assertEquals(1, store.awakePending)
        assertTrue(shot(main(0), "8_check_volgt", 1560).contains("Ik ben al op"))
        shot(Robolectric.buildActivity(dev.aurora.ui.AwakeActivity::class.java).setup().get(), "9_al_op", 1560)
        run(true, 1000); assertEquals(-1, store.awakePending)
        store.delete(1)
    }

    @Test fun serviceWritesWhatTheSensorFeels() {
        Shadows.shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(true)
        val acc = org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_ACCELEROMETER)
        Shadows.shadowOf(app.getSystemService(android.hardware.SensorManager::class.java)).addSensor(acc)
        val c = Robolectric.buildService(SleepService::class.java, Intent().setAction("dev.aurora.sleep.START")).create()
        val zero = android.os.SystemClock.elapsedRealtimeNanos()
        c.startCommand(0, 1)
        val s = SleepStore.of(app); val from = s.recording
        assertTrue(from > 0)
        val r = java.util.Random(1)
        for (i in 0 until 90 * 600) {
            // Every ten minutes a movement of five seconds.
            val a = if (i % 6000 in 3000 until 3050) 0.8 else 0.02
            c.get().onSensorChanged(org.robolectric.shadows.SensorEventBuilder.newBuilder().setSensor(acc).setTimestamp(zero + i * 100_000_000L)
                .setValues(floatArrayOf((r.nextGaussian() * a).toFloat(), (r.nextGaussian() * a).toFloat(), 9.81f + (r.nextGaussian() * a).toFloat())).build())
        }
        SleepService.alarmOff(app, from + 90 * 60_000L)
        assertEquals(0L, s.recording)
        val n = s.night(from)!!
        assertTrue("minutes ${n.phases.size}", n.phases.size in 89..90)
        assertTrue("moves ${n.moves}", n.moves in 8..10)
        assertTrue(n.usable); assertEquals(0, n.missingMin)
        s.delete(from)
    }

    @Test fun serviceRecordsAndAlarmStopsIt() {
        val s = SleepStore.of(app)
        val c = Robolectric.buildService(SleepService::class.java, Intent().setAction("dev.aurora.sleep.START")).create()
        // Without a sensor there is no measurement, and nothing keeps running.
        c.startCommand(0, 1)
        assertEquals(0L, s.recording)
        s.recording = System.currentTimeMillis() - 8 * 3600_000L
        SleepService.alarmOff(app, System.currentTimeMillis())
        assertEquals(0L, s.recording)
        s.recording = System.currentTimeMillis() - 5 * 60_000L
        SleepService.alarmOff(app, System.currentTimeMillis())
        assertTrue(s.recording > 0)
        assertTrue(shot(main(MainActivity.SLEEP), "7_meting_loopt", 1560).contains("Stoppen"))
        s.finish(0)
    }
}
