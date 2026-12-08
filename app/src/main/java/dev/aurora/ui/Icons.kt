package dev.aurora.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Iconen als vectorpaden (24×24), zonder afbeeldingsbestanden. */
object Icons {
    private val cache = HashMap<String, Path>()

    val names: List<String> get() = IconData.paths.keys.toList()

    fun path(name: String): Path = synchronized(cache) {
        cache.getOrPut(name) {
            val d = IconData.paths[name] ?: IconData.paths["help"]!!
            SvgPath.parse(d)
        }
    }

    /** Tekent icoon [name] gecentreerd in een vierkant van [size] px rond (cx, cy). */
    fun draw(canvas: Canvas, name: String, cx: Float, cy: Float, size: Float, paint: Paint) {
        val p = path(name)
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(size / 24f, size / 24f)
        canvas.drawPath(p, paint)
        canvas.restore()
    }

    fun drawable(name: String, color: Int, sizePx: Int): Drawable = IconDrawable(name, color, sizePx)

    private class IconDrawable(val name: String, color: Int, val sizePx: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        override fun draw(canvas: Canvas) {
            val b = bounds
            draw(canvas, name, b.exactCenterX(), b.exactCenterY(), minOf(b.width(), b.height()).toFloat(), paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun getIntrinsicWidth() = sizePx
        override fun getIntrinsicHeight() = sizePx
    }
}

/** Doel voor de padlezer; zo kan dezelfde code ook buiten Android getest worden. */
interface PathSink {
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float)
    fun quadTo(x1: Float, y1: Float, x: Float, y: Float)
    fun close()
}

/** Kleine SVG-padlezer (M L H V C S Q T A Z, absoluut en relatief). */
object SvgPath {
    fun parse(d: String): Path {
        val path = Path()
        parseInto(d, object : PathSink {
            override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)
            override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)
            override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = path.cubicTo(x1, y1, x2, y2, x, y)
            override fun quadTo(x1: Float, y1: Float, x: Float, y: Float) = path.quadTo(x1, y1, x, y)
            override fun close() = path.close()
        })
        return path
    }

    fun parseInto(d: String, path: PathSink) {
        val t = Tokenizer(d)
        var cx = 0f; var cy = 0f        // huidig punt
        var sx = 0f; var sy = 0f        // start van subpad
        var lcx = 0f; var lcy = 0f      // laatste controlepunt
        var lastCmd = ' '
        var cmd = ' '
        while (true) {
            val c = t.command()
            if (c != null) cmd = c
            else if (!t.hasNumber() || cmd == ' ' || cmd == 'Z' || cmd == 'z') break
            val rel = cmd.isLowerCase()
            when (cmd.uppercaseChar()) {
                'M' -> {
                    var x = t.num(); var y = t.num()
                    if (rel) { x += cx; y += cy }
                    path.moveTo(x, y); cx = x; cy = y; sx = x; sy = y
                    lcx = cx; lcy = cy
                    lastCmd = cmd
                    cmd = if (rel) 'l' else 'L' // volgende paren zijn lijnen
                    continue
                }
                'L' -> {
                    var x = t.num(); var y = t.num()
                    if (rel) { x += cx; y += cy }
                    path.lineTo(x, y); cx = x; cy = y; lcx = cx; lcy = cy
                }
                'H' -> {
                    var x = t.num(); if (rel) x += cx
                    path.lineTo(x, cy); cx = x; lcx = cx; lcy = cy
                }
                'V' -> {
                    var y = t.num(); if (rel) y += cy
                    path.lineTo(cx, y); cy = y; lcx = cx; lcy = cy
                }
                'C' -> {
                    var x1 = t.num(); var y1 = t.num(); var x2 = t.num(); var y2 = t.num(); var x = t.num(); var y = t.num()
                    if (rel) { x1 += cx; y1 += cy; x2 += cx; y2 += cy; x += cx; y += cy }
                    path.cubicTo(x1, y1, x2, y2, x, y)
                    lcx = x2; lcy = y2; cx = x; cy = y
                }
                'S' -> {
                    var x2 = t.num(); var y2 = t.num(); var x = t.num(); var y = t.num()
                    if (rel) { x2 += cx; y2 += cy; x += cx; y += cy }
                    val prev = lastCmd.uppercaseChar()
                    val x1 = if (prev == 'C' || prev == 'S') 2 * cx - lcx else cx
                    val y1 = if (prev == 'C' || prev == 'S') 2 * cy - lcy else cy
                    path.cubicTo(x1, y1, x2, y2, x, y)
                    lcx = x2; lcy = y2; cx = x; cy = y
                }
                'Q' -> {
                    var x1 = t.num(); var y1 = t.num(); var x = t.num(); var y = t.num()
                    if (rel) { x1 += cx; y1 += cy; x += cx; y += cy }
                    path.quadTo(x1, y1, x, y)
                    lcx = x1; lcy = y1; cx = x; cy = y
                }
                'T' -> {
                    var x = t.num(); var y = t.num()
                    if (rel) { x += cx; y += cy }
                    val prev = lastCmd.uppercaseChar()
                    val x1 = if (prev == 'Q' || prev == 'T') 2 * cx - lcx else cx
                    val y1 = if (prev == 'Q' || prev == 'T') 2 * cy - lcy else cy
                    path.quadTo(x1, y1, x, y)
                    lcx = x1; lcy = y1; cx = x; cy = y
                }
                'A' -> {
                    val rx = t.num(); val ry = t.num(); val rot = t.num()
                    val large = t.flag(); val sweep = t.flag()
                    var x = t.num(); var y = t.num()
                    if (rel) { x += cx; y += cy }
                    arcTo(path, cx, cy, x, y, rx, ry, rot, large, sweep)
                    cx = x; cy = y; lcx = cx; lcy = cy
                }
                'Z' -> {
                    path.close(); cx = sx; cy = sy; lcx = cx; lcy = cy
                }
                else -> break
            }
            lastCmd = cmd
        }
    }

    /** SVG-boog omzetten naar Bézier-curves (W3C-implementatienotities, F.6). */
    private fun arcTo(
        path: PathSink, x0: Float, y0: Float, x: Float, y: Float,
        rxIn: Float, ryIn: Float, angleDeg: Float, large: Boolean, sweep: Boolean,
    ) {
        if (x0 == x && y0 == y) return
        var rx = abs(rxIn).toDouble(); var ry = abs(ryIn).toDouble()
        if (rx == 0.0 || ry == 0.0) { path.lineTo(x, y); return }
        val phi = Math.toRadians(angleDeg.toDouble())
        val cosP = cos(phi); val sinP = sin(phi)
        val dx2 = (x0 - x) / 2.0; val dy2 = (y0 - y) / 2.0
        val x1p = cosP * dx2 + sinP * dy2
        val y1p = -sinP * dx2 + cosP * dy2
        val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
        if (lambda > 1) { val s = sqrt(lambda); rx *= s; ry *= s }
        val num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
        val den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
        var coef = sqrt(maxOf(0.0, num / den))
        if (large == sweep) coef = -coef
        val cxp = coef * (rx * y1p / ry)
        val cyp = coef * (-ry * x1p / rx)
        val cx = cosP * cxp - sinP * cyp + (x0 + x) / 2.0
        val cy = sinP * cxp + cosP * cyp + (y0 + y) / 2.0
        val theta1 = atan2((y1p - cyp) / ry, (x1p - cxp) / rx)
        var dTheta = atan2((-y1p - cyp) / ry, (-x1p - cxp) / rx) - theta1
        if (sweep && dTheta < 0) dTheta += 2 * PI
        if (!sweep && dTheta > 0) dTheta -= 2 * PI

        val segs = ceil(abs(dTheta) / (PI / 2)).toInt().coerceAtLeast(1)
        val delta = dTheta / segs
        val k = 4.0 / 3.0 * tan(delta / 4)
        var th = theta1
        for (i in 0 until segs) {
            val c1 = cos(th); val s1 = sin(th)
            val th2 = th + delta
            val c2 = cos(th2); val s2 = sin(th2)
            // punten op de eenheidsellips
            val p1x = c1 - k * s1; val p1y = s1 + k * c1
            val p2x = c2 + k * s2; val p2y = s2 - k * c2
            fun mapX(ux: Double, uy: Double) = (cx + rx * ux * cosP - ry * uy * sinP).toFloat()
            fun mapY(ux: Double, uy: Double) = (cy + rx * ux * sinP + ry * uy * cosP).toFloat()
            path.cubicTo(mapX(p1x, p1y), mapY(p1x, p1y), mapX(p2x, p2y), mapY(p2x, p2y), mapX(c2, s2), mapY(c2, s2))
            th = th2
        }
    }

    private class Tokenizer(val s: String) {
        var i = 0
        private fun skip() { while (i < s.length && (s[i] == ' ' || s[i] == ',' || s[i] == '\n' || s[i] == '\t')) i++ }
        fun command(): Char? {
            skip()
            if (i < s.length && s[i].isLetter() && s[i] != 'e' && s[i] != 'E') return s[i++]
            return null
        }
        fun peekCommand(): Boolean { skip(); return i < s.length && s[i].isLetter() }
        fun hasNumber(): Boolean {
            skip()
            return i < s.length && (s[i].isDigit() || s[i] == '-' || s[i] == '+' || s[i] == '.')
        }
        fun flag(): Boolean {
            skip()
            val c = s[i]; i++
            return c == '1'
        }
        fun num(): Float {
            skip()
            val start = i
            if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
            var seenDot = false
            var seenExp = false
            while (i < s.length) {
                val c = s[i]
                when {
                    c.isDigit() -> i++
                    c == '.' && !seenDot && !seenExp -> { seenDot = true; i++ }
                    (c == 'e' || c == 'E') && !seenExp -> {
                        seenExp = true; i++
                        if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
                    }
                    else -> break
                }
            }
            return s.substring(start, i).toFloat()
        }
    }
}

/** Hulp voor het omzetten van punten met een matrix. */
internal fun Matrix.mapPoint(x: Float, y: Float): FloatArray {
    val p = floatArrayOf(x, y)
    mapPoints(p)
    return p
}

