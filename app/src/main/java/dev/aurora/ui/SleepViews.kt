package dev.aurora.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import dev.aurora.core.Night
import dev.aurora.core.Phase
import dev.aurora.core.Quality
import dev.aurora.core.Rise
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Words and colours for a night. */
object SleepText {
    const val QUIET = 0xFF3FA877.toInt()     // green
    const val RESTLESS = 0xFFE3B04B.toInt()  // gold
    const val AWAKE = 0xFFC2415F.toInt()     // bordeaux

    private val hm = DateTimeFormatter.ofPattern("HH:mm")
    private val day = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale("nl"))
    fun time(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(hm)
    /** A night is named after the evening it began; past midnight still belongs to the day before. */
    fun date(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).minusHours(6).format(day)
    fun dur(min: Int) = "${min / 60} u ${"%02d".format(min % 60)}"

    fun color(p: Phase) = when (p) { Phase.QUIET -> QUIET; Phase.RESTLESS -> RESTLESS; Phase.AWAKE -> AWAKE; Phase.MISSING -> Pal.CARD_HI }
    fun color(g: Rise.Grade) = when (g) { Rise.Grade.GOOD -> Pal.GOOD; Rise.Grade.SLOW -> Pal.WARN; Rise.Grade.LATE -> Pal.BAD }

    /** Why there is no result, instead of a made-up one. */
    fun problem(q: Quality): Pair<String, String>? = when (q) {
        Quality.GOOD -> null
        Quality.GAPS -> "Niet volledig" to "Een deel van de nacht is niet gemeten. Dat deel telt niet mee."
        Quality.SHORT -> "Te kort om iets te zeggen" to "Er is minder dan een uur gemeten."
        Quality.ESTIMATE -> "Geschat" to "Je telefoon lag niet op je matras. Dit is de tijd dat je hem niet aanraakte, tot je wekker of tot je hem weer gebruikte. Je echte slaap is meestal iets korter."
        Quality.NO_SLEEP -> "Geen slaap gemeten" to "Er was de hele tijd te veel beweging."
    }
}

/** The night from left to right: bar height is how much you moved, colour is what that means. */
class NightGraph(ctx: Context, private val ui: Ui, private val night: Night) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.SUB; textSize = 11f * ctx.resources.displayMetrics.scaledDensity }

    override fun onDraw(c: Canvas) {
        // A night that started by itself also holds the evening: leave most of that out.
        val lo = if (night.down >= 0 && night.hasSleep) maxOf(0, night.down - 20) else 0
        val hi = if (night.down >= 0 && night.hasSleep) minOf(night.phases.size, night.to + 20) else night.phases.size
        val total = hi - lo
        if (total <= 0) return
        val begin = night.start + lo * 60_000L
        val h = height - ui.dpf(20f)
        val bars = (width / ui.dpf(5f)).toInt().coerceIn(1, total)
        val bw = width.toFloat() / bars
        for (i in 0 until bars) {
            val a = lo + i * total / bars
            val b = maxOf(a + 1, lo + (i + 1) * total / bars)
            val part = night.phases.subList(a, b)
            val phase = listOf(Phase.AWAKE, Phase.RESTLESS, Phase.QUIET).firstOrNull { x -> part.count { it == x } * (if (x == Phase.AWAKE) 5 else 3) >= part.size } ?: Phase.MISSING
            val peak = (a until b).maxOf { night.moving[it] } / 60f
            val f = 0.12f + 0.88f * Math.sqrt(peak.toDouble()).toFloat()
            // No real measurement: grey, so it never looks like good sleep.
            p.color = if (night.measured) SleepText.color(phase) else if (night.usable && a in night.from until night.to) Pal.ACCENT.alpha(0xB0) else Pal.SUB.alpha(0x80)
            c.drawRoundRect(i * bw, h * (1 - f), (i + 1) * bw - ui.dpf(1.5f), h, ui.dpf(1.5f), ui.dpf(1.5f), p)
        }
        // Whole hours underneath.
        val every = if (total > 420) 2 else 1
        val zone = ZoneId.systemDefault()
        var t = Instant.ofEpochMilli(begin).atZone(zone).withMinute(0).withSecond(0).withNano(0).plusHours(1)
        while (true) {
            val m = (t.toInstant().toEpochMilli() - begin) / 60_000f
            if (m > total) break
            val s = "%02d".format(t.hour)
            val tw = label.measureText(s)
            if (t.hour % every == 0) c.drawText(s, (m / total * width - tw / 2).coerceIn(0f, width - tw), height - ui.dpf(3f), label)
            t = t.plusHours(1)
        }
    }
}

/** What the sensor feels right now. Tap the mattress and you see it. */
class LiveGraph(ctx: Context, private val ui: Ui, private val levels: () -> List<Float>) : View(ctx) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ui.dpf(2f); color = 0xFFFFFFFF.toInt(); strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        fill.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x66FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val v = levels()
        if (v.size < 2) return
        val h = height.toFloat()
        // Log scale: 0.005 (still) to 2 m/s² (turning over).
        fun y(x: Float) = h - ui.dpf(2f) - (Math.log(maxOf(x, 0.005f) / 0.005) / Math.log(400.0)).coerceIn(0.0, 1.0).toFloat() * (h - ui.dpf(6f))
        val step = width / 89f
        val x0 = width - (v.size - 1) * step
        val path = Path()
        v.forEachIndexed { i, f -> if (i == 0) path.moveTo(x0, y(f)) else path.lineTo(x0 + i * step, y(f)) }
        val area = Path(path).apply { lineTo(width.toFloat(), h); lineTo(x0, h); close() }
        c.drawPath(area, fill); c.drawPath(path, line)
    }
}
