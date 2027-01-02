package dev.aurora.sleep

import android.content.Context
import dev.aurora.core.Night
import dev.aurora.core.SleepAnalysis
import java.io.File
import java.io.RandomAccessFile

/** The raw movement of each night, one byte per second, in the app's own private folder. Never leaves the phone. */
class SleepStore private constructor(ctx: Context) {
    companion object {
        private const val KEEP = 120
        const val MAX_MS = 14 * 3600_000L
        @Volatile private var inst: SleepStore? = null
        fun of(ctx: Context) = inst ?: synchronized(this) { inst ?: SleepStore(ctx.applicationContext).also { inst = it } }
    }

    private val dir = File(ctx.filesDir, "sleep").apply { mkdirs() }
    private val sp = ctx.getSharedPreferences("aurora_sleep", Context.MODE_PRIVATE)
    private val cache = HashMap<Long, Night>()

    /** Start of the night being recorded, or 0. */
    var recording: Long
        get() = sp.getLong("recording", 0)
        set(v) = sp.edit().putLong("recording", v).commit().let { }

    /** Started by itself, so the evening before you put the phone down doesn't count. */
    fun auto(start: Long) = sp.getBoolean("auto_$start", false)
    fun begin(start: Long, auto: Boolean) { sp.edit().putLong("recording", start).putBoolean("auto_$start", auto).commit() }
    /** When the last night ended, so one you stopped yourself doesn't start again the same evening. */
    val endedAt: Long get() = sp.getLong("ended", 0)

    private fun file(start: Long) = File(dir, "$start.slp")

    /** Writes [n] seconds from second [at]. Seconds that were skipped stay 0: not measured. */
    fun write(start: Long, at: Int, bytes: ByteArray, n: Int) {
        try { RandomAccessFile(file(start), "rw").use { it.seek(at.toLong()); it.write(bytes, 0, n) } } catch (e: Exception) { }
    }

    /** Closes the current night. [ring] = first ring of the alarm, 0 when stopped by hand. */
    @Synchronized fun finish(ring: Long) {
        val start = recording
        if (start == 0L) return
        sp.edit().putLong("ring_$start", ring).putLong("recording", 0).putLong("ended", System.currentTimeMillis()).commit()
        cache.remove(start)
        starts().drop(KEEP).forEach { delete(it) }
    }

    /** Finished nights, newest first. */
    fun starts(): List<Long> = (dir.list() ?: emptyArray()).mapNotNull { it.removeSuffix(".slp").toLongOrNull() }
        .filter { it != recording }.sortedDescending()

    @Synchronized fun night(start: Long): Night? = cache[start] ?: try {
        SleepAnalysis.analyse(start, file(start).readBytes(), sp.getLong("ring_$start", 0), auto(start)).also { cache[start] = it }
    } catch (e: Exception) { null }

    /** The night so far, while it is still being recorded. */
    fun sofar(): Night? { val s = recording; return if (s == 0L) null else try { SleepAnalysis.analyse(s, file(s).readBytes(), 0, auto(s)) } catch (e: Exception) { null } }

    @Synchronized fun delete(start: Long) { file(start).delete(); sp.edit().remove("ring_$start").remove("auto_$start").apply(); cache.remove(start) }
}
