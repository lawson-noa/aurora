package dev.aurora.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.aurora.alarm.Alarm
import dev.aurora.alarm.Challenge
import dev.aurora.alarm.RingService
import dev.aurora.alarm.Ringing
import dev.aurora.alarm.Store
import dev.aurora.alarm.TimerItem
import java.text.DateFormat
import java.util.Date
import kotlin.math.pow
import kotlin.math.sin

/** The screen you wake up to: a sunrise that fills the room with light, the time, snooze and off. */
class RingActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var sky: SunriseView
    private lateinit var title: TextView
    private lateinit var clock: TextView
    private lateinit var sub: TextView
    private lateinit var buttons: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private var shownMode: Ringing.Mode? = null
    private var shownAgain = false
    private var shownTimers = 0
    private val listener: () -> Unit = { update() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        window.setDecorFitsSystemWindows(false)
        ui = Ui(this)

        val root = FrameLayout(this)
        sky = SunriseView(this)
        root.addView(sky, FrameLayout.LayoutParams(-1, -1))

        val col = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
        title = ui.text("", 18f, 0xFFFFFFFF.toInt(), bold = true).apply { gravity = Gravity.CENTER; letterSpacing = 0.02f }
        clock = ui.text("", 84f, 0xFFFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            letterSpacing = -0.02f
        }
        sub = ui.text("", 16f, 0xFFFFFFFF.toInt()).apply { gravity = Gravity.CENTER; alpha = 0.85f }
        col.addView(title, ui.lp())
        col.addView(clock, ui.lp().apply { topMargin = ui.dp(6) })
        col.addView(sub, ui.lp().apply { topMargin = ui.dp(2) })
        root.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = ui.dp(110) })

        buttons = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(ui.dp(26), 0, ui.dp(26), 0) }
        val blp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = ui.dp(56) }
        root.addView(buttons, blp)
        root.setOnApplyWindowInsetsListener { _, insets ->
            blp.bottomMargin = ui.dp(40) + insets.getInsets(WindowInsets.Type.systemBars()).bottom
            buttons.layoutParams = blp; insets
        }
        setContentView(root)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onResume() {
        super.onResume()
        Ringing.listen(listener)
        update()
        main.post(tick)
    }

    override fun onPause() {
        Ringing.unlisten(listener)
        main.removeCallbacks(tick)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    @SuppressLint("MissingSuperCall", "GestureBackNavigation")
    override fun onBackPressed() {
        // Back doesn't silence an alarm: use the buttons.
        if (Ringing.mode == Ringing.Mode.NONE) finish()
    }

    private val tick = object : Runnable {
        override fun run() {
            frame()
            main.postDelayed(this, 1000)
        }
    }

    /** How far the sunrise is, 0 (night) to 1 (full light). */
    private fun progress(): Float {
        val now = System.currentTimeMillis()
        return when (Ringing.mode) {
            Ringing.Mode.SUNRISE -> {
                val span = (Ringing.sunriseTo - Ringing.sunriseFrom).coerceAtLeast(1)
                ((now - Ringing.sunriseFrom).toFloat() / span).coerceIn(0f, 1f)
            }
            Ringing.Mode.RING -> {
                // Without a sunrise beforehand: light up quickly from dawn to day.
                val a = Ringing.alarm
                if (a != null && a.sunriseMin > 0 && !Ringing.again) 1f
                else (0.55f + (now - Ringing.ringFrom) / 20_000f * 0.45f).coerceIn(0.55f, 1f)
            }
            Ringing.Mode.TIMER -> 0.62f
            Ringing.Mode.NONE -> 0f
        }
    }

    private fun frame() {
        val p = progress()
        sky.progress = p
        clock.text = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
        // The screen itself becomes the light.
        val bright = when (Ringing.mode) {
            Ringing.Mode.SUNRISE -> 0.01f + 0.99f * p.pow(1.6f)
            Ringing.Mode.RING -> maxOf(0.35f, p)
            else -> -1f
        }
        window.attributes = window.attributes.apply { screenBrightness = bright }
        val dark = p > 0.78f
        val c = if (dark) 0xFF2A1606.toInt() else 0xFFFFFFFF.toInt()
        title.setTextColor(c); clock.setTextColor(c); sub.setTextColor(c)
        if (Ringing.mode == Ringing.Mode.TIMER) sub.text = timerText()
    }

    private fun timerText(): String {
        val s = Store.of(this)
        return Ringing.timerIds.mapNotNull { s.timer(it) }.joinToString(" · ") { it.label.ifBlank { TimerItem.format(it.totalMs) } }
    }

    private fun update() {
        val mode = Ringing.mode
        if (mode == Ringing.Mode.NONE) { finish(); return }
        frame()
        if (mode == shownMode && Ringing.again == shownAgain && Ringing.timerIds.size == shownTimers) return
        shownMode = mode; shownAgain = Ringing.again; shownTimers = Ringing.timerIds.size
        val a = Ringing.alarm
        buttons.removeAllViews()
        when (mode) {
            Ringing.Mode.SUNRISE -> {
                title.text = "Zonsopgang"
                sub.text = "Je wekker gaat om ${a?.timeText ?: ""}"
                row(ghost("Licht uit") { RingService.send(this, RingService.ACTION_END_SUNRISE) },
                    ghost("Ik ben al op") { RingService.send(this, RingService.ACTION_SKIP) })
            }
            Ringing.Mode.RING -> {
                title.text = when {
                    Ringing.again -> "Je was nog niet wakker"
                    !a?.label.isNullOrBlank() -> a!!.label
                    else -> "Goedemorgen"
                }
                sub.text = DateFormat.getDateInstance(DateFormat.FULL).format(Date())
                val store = Store.of(this)
                val left = if (a != null && a.maxSnoozes > 0) a.maxSnoozes - store.snoozes(a.id) else -1
                if (left != 0 && a != null) {
                    buttons.addView(big("Snooze · ${a.snoozeMin} min" + if (left > 0) "  ($left over)" else "") {
                        RingService.send(this, RingService.ACTION_SNOOZE)
                    }, ui.lp().apply { bottomMargin = ui.dp(14) })
                }
                val off: () -> Unit = { if (a != null && a.challenge != "none") startChallenge(a) else RingService.send(this, RingService.ACTION_DISMISS) }
                val offLabel = if (a != null && a.challenge != "none") "Uitzetten · ${Challenge.label(a.challenge).lowercase()}" else "Uitzetten"
                val dismiss = if (store.holdToDismiss && a?.challenge == "none") HoldButton(this, ui, "Houd vast om uit te zetten") { off() }
                              else ghost(offLabel) { off() }
                buttons.addView(dismiss, ui.lp(h = ui.dp(64)))
                if (a?.awake == true) buttons.addView(ui.text(if (store.awakeAuto) "Sta op en neem je telefoon mee, dan vervalt de wakker-check." else "Over ${a.awakeAfterMin} min vraagt Aurora of je echt wakker bent.", 13f, 0xCCFFFFFF.toInt()).apply {
                    gravity = Gravity.CENTER; setShadowLayer(6f, 0f, 1f, 0x66000000)
                }, ui.lp().apply { topMargin = ui.dp(14) })
            }
            Ringing.Mode.TIMER -> {
                title.text = if (Ringing.timerIds.size > 1) "${Ringing.timerIds.size} timers klaar" else "Timer klaar"
                sub.text = timerText()
                row(ghost("+1 min") { RingService.send(this, RingService.ACTION_TIMER_ADD) },
                    big("Stop") { RingService.send(this, RingService.ACTION_TIMER_STOP) })
            }
            Ringing.Mode.NONE -> Unit
        }
    }

    // ---------------------------------------------------------------- wake-up challenges

    private var shake: ShakeCounter? = null

    override fun onDestroy() { shake?.stop(); super.onDestroy() }

    private fun startChallenge(a: Alarm) {
        RingService.send(this, RingService.ACTION_QUIET)
        buttons.removeAllViews()
        val rnd = java.util.Random()
        val panel = ui.vertical().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(14))
            background = ui.rounded(0xCC120A06.toInt(), 28)
        }
        val head = ui.text("", 15f, 0xCCFFFFFF.toInt(), bold = true).apply { gravity = Gravity.CENTER }
        panel.addView(head, ui.lp())
        val back = ui.text("Terug", 14f, 0xAAFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(12), 0, 0)
            setOnClickListener { shake?.stop(); shake = null; shownMode = null; update() }
        }
        val done = { shake?.stop(); shake = null; RingService.send(this, RingService.ACTION_DISMISS) }
        when (a.challenge) {
            "math" -> {
                var left = a.challengeCount
                var p = Challenge.math(a.challengeLevel, rnd)
                val q = ui.text("", 40f, 0xFFFFFFFF.toInt(), bold = true).apply { gravity = Gravity.CENTER }
                val ans = ui.text("", 32f, 0xFFFFD27A.toInt()).apply { gravity = Gravity.CENTER; minHeight = ui.dp(44) }
                fun show() { head.text = "Nog $left som" + (if (left == 1) "" else "men"); q.text = p.text + " ="; ans.text = "" }
                show()
                panel.addView(q, ui.lp().apply { topMargin = ui.dp(8) })
                panel.addView(ans, ui.lp())
                val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK")
                for (r in 0 until 4) {
                    val row = ui.horizontal()
                    for (k in keys.subList(r * 3, r * 3 + 3)) {
                        row.addView(ui.text(k, 24f, if (k == "OK") 0xFF2A1606.toInt() else 0xFFFFFFFF.toInt(), bold = true).apply {
                            gravity = Gravity.CENTER
                            background = ui.ripple(ui.rounded(if (k == "OK") 0xF2FFD27A.toInt() else 0x33FFFFFF, 18), 18)
                            setOnClickListener {
                                when (k) {
                                    "⌫" -> ans.text = ans.text.dropLast(1)
                                    "OK" -> {
                                        if (ans.text.toString().toIntOrNull() == p.answer) {
                                            left--
                                            if (left <= 0) done() else { RingService.send(this@RingActivity, RingService.ACTION_QUIET); p = Challenge.math(a.challengeLevel, rnd); show() }
                                        } else {
                                            ans.text = ""; panel.animate().translationX(ui.dpf(12f)).setDuration(60).withEndAction {
                                                panel.animate().translationX(0f).setDuration(120).start() }.start()
                                            p = Challenge.math(a.challengeLevel, rnd); show()
                                        }
                                    }
                                    else -> if (ans.text.length < 6) ans.append(k)
                                }
                            }
                        }, ui.lp(0, ui.dp(58), 1f).apply { setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) })
                    }
                    panel.addView(row, ui.lp())
                }
            }
            "shake" -> {
                val need = Challenge.shakes(a.challengeLevel, a.challengeCount)
                val big = ui.text("0 / $need", 44f, 0xFFFFFFFF.toInt(), bold = true).apply { gravity = Gravity.CENTER }
                head.text = "Schud je telefoon stevig"
                panel.addView(big, ui.lp().apply { topMargin = ui.dp(10); bottomMargin = ui.dp(10) })
                shake = ShakeCounter(this, a.challengeLevel) { n ->
                    big.text = "$n / $need"
                    if (n % 8 == 0) RingService.send(this, RingService.ACTION_QUIET)
                    if (n >= need) done()
                }.also { if (!it.start()) { big.text = "Geen bewegingssensor"; panel.postDelayed({ done() }, 1500) } }
            }
            "type" -> {
                val phrase = Challenge.phrase(rnd)
                head.text = "Typ deze zin over"
                panel.addView(ui.text("“$phrase”", 20f, 0xFFFFFFFF.toInt(), bold = true).apply { gravity = Gravity.CENTER }, ui.lp().apply { topMargin = ui.dp(8) })
                val edit = android.widget.EditText(this).apply {
                    setTextColor(0xFFFFFFFF.toInt()); setHintTextColor(0x88FFFFFF.toInt()); hint = "Typ hier"
                    background = ui.rounded(0x33FFFFFF, 14); setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(x: CharSequence?, a1: Int, b: Int, c: Int) {}
                        override fun onTextChanged(x: CharSequence?, a1: Int, b: Int, c: Int) {}
                        override fun afterTextChanged(e: android.text.Editable?) {
                            if (Challenge.matches(e.toString(), phrase)) done() else if ((e?.length ?: 0) % 10 == 0) RingService.send(this@RingActivity, RingService.ACTION_QUIET)
                        }
                    })
                }
                panel.addView(edit, ui.lp().apply { topMargin = ui.dp(12) })
                edit.requestFocus()
            }
            "tap" -> {
                val need = Challenge.taps(a.challengeLevel, a.challengeCount)
                head.text = "Tik de bewegende bol: 0 / $need"
                val view = TapTargetView(this, a.challengeLevel) { n ->
                    head.text = "Tik de bewegende bol: $n / $need"
                    if (n % 5 == 0) RingService.send(this, RingService.ACTION_QUIET)
                    if (n >= need) done()
                }
                panel.addView(view, ui.lp(h = ui.dp(320)).apply { topMargin = ui.dp(10) })
            }
        }
        panel.addView(back, ui.lp())
        buttons.addView(panel, ui.lp())
    }

    private fun row(a: View, b: View) {
        val r = ui.horizontal()
        r.addView(a, ui.lp(0, ui.dp(60), 1f).apply { marginEnd = ui.dp(12) })
        r.addView(b, ui.lp(0, ui.dp(60), 1f))
        buttons.addView(r, ui.lp())
    }

    private fun big(label: String, onClick: () -> Unit) = ui.text(label, 18f, 0xFF2A1606.toInt(), bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(18))
        background = ui.ripple(ui.rounded(0xF2FFFFFF.toInt(), 32), 32)
        setOnClickListener { onClick() }
    }

    private fun ghost(label: String, onClick: () -> Unit) = ui.text(label, 17f, 0xFFFFFFFF.toInt(), bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16))
        background = ui.ripple(ui.rounded(0x40000000, 32).apply { setStroke(ui.dp(1), 0x66FFFFFF) }, 32)
        setOnClickListener { onClick() }
    }
}

/** Sky from night to day, with a sun that rises and glows. */
class SunriseView(ctx: Context) : View(ctx) {
    var progress = 0f
        set(v) { field = v; invalidate() }
    private var t = 0f
    private val sky = Paint()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sun = Paint(Paint.ANTI_ALIAS_FLAG)
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 4000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float * 6.2832f; invalidate() }
    }

    // top, bottom colours at each stage of the sunrise
    private val stops = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
    private val tops = intArrayOf(0xFF05060B.toInt(), 0xFF1A1030.toInt(), 0xFF3B1F4A.toInt(), 0xFF9A5A78.toInt(), 0xFFFFE2BC.toInt())
    private val bottoms = intArrayOf(0xFF0B0D1A.toInt(), 0xFF5A1E2A.toInt(), 0xFFC2452D.toInt(), 0xFFFF8A3D.toInt(), 0xFFFFF6E6.toInt())

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    private fun mix(a: Int, b: Int, f: Float): Int {
        fun ch(s: Int) = s and 0xFF
        val r = ch(a shr 16) + ((ch(b shr 16) - ch(a shr 16)) * f)
        val g = ch(a shr 8) + ((ch(b shr 8) - ch(a shr 8)) * f)
        val bl = ch(a) + ((ch(b) - ch(a)) * f)
        return (0xFF shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or bl.toInt()
    }

    private fun at(colors: IntArray, p: Float): Int {
        val i = stops.indexOfLast { it <= p }.coerceIn(0, stops.size - 2)
        val f = ((p - stops[i]) / (stops[i + 1] - stops[i])).coerceIn(0f, 1f)
        return mix(colors[i], colors[i + 1], f)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val p = progress.coerceIn(0f, 1f)
        sky.shader = LinearGradient(0f, 0f, 0f, h, at(tops, p), at(bottoms, p), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, sky)
        // The sun climbs from below the screen to two thirds up.
        val cy = h * (1.18f - 0.52f * p)
        val r = w * (0.22f + 0.10f * p) * (1f + 0.015f * sin(t))
        val sunColor = mix(0xFFFF5A2E.toInt(), 0xFFFFF3D6.toInt(), p)
        glow.shader = RadialGradient(w / 2, cy, r * 3.2f, intArrayOf((sunColor and 0x00FFFFFF) or 0x88000000.toInt(), sunColor and 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        c.drawCircle(w / 2, cy, r * 3.2f, glow)
        sun.shader = RadialGradient(w / 2, cy - r * 0.2f, r * 1.2f, intArrayOf(0xFFFFFBF0.toInt(), sunColor), null, Shader.TileMode.CLAMP)
        c.drawCircle(w / 2, cy, r, sun)
    }
}

/** A button you hold for a moment, so a half-asleep tap doesn't silence the alarm. */
@SuppressLint("ViewConstructor")
class HoldButton(ctx: Context, private val ui: Ui, private val label: String, private val onDone: () -> Unit) : View(ctx) {
    private var f = 0f
    private var holding = false
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ui.dpf(1f); color = 0x88FFFFFF.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ui.dpf(17f); textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1200; interpolator = LinearInterpolator()
        addUpdateListener { f = it.animatedValue as Float; invalidate(); if (f >= 1f && holding) { holding = false; performHapticFeedback(HAPTIC_FEEDBACK_ENABLED); onDone() } }
    }

    override fun onDraw(c: Canvas) {
        val r = height / 2f
        val rect = RectF(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(rect, r, r, bg)
        c.save(); c.clipRect(0f, 0f, width * f, height.toFloat()); c.drawRoundRect(rect, r, r, fill); c.restore()
        c.drawRoundRect(rect, r, r, border)
        textPaint.color = if (f > 0.5f) 0xFF2A1606.toInt() else 0xFFFFFFFF.toInt()
        c.drawText(label, width / 2f, height / 2f - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { holding = true; anim.start() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (f < 1f) { holding = false; anim.cancel(); ValueAnimator.ofFloat(f, 0f).apply { duration = 200; addUpdateListener { f = it.animatedValue as Float; invalidate() } }.start() }
            }
        }
        return true
    }
}

/** Counts firm shakes with the accelerometer. */
class ShakeCounter(ctx: Context, level: Int, private val onCount: (Int) -> Unit) : android.hardware.SensorEventListener {
    private val sm = ctx.getSystemService(android.hardware.SensorManager::class.java)
    private val threshold = when (level) { 1 -> 13f; 2 -> 16f; else -> 19f }
    private var n = 0
    private var last = 0L

    fun start(): Boolean {
        val s = sm?.getDefaultSensor(android.hardware.Sensor.TYPE_LINEAR_ACCELERATION)
            ?: sm?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return false
        return sm.registerListener(this, s, android.hardware.SensorManager.SENSOR_DELAY_GAME)
    }
    fun stop() { sm?.unregisterListener(this) }

    override fun onSensorChanged(e: android.hardware.SensorEvent) {
        val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
        var g = Math.sqrt((x * x + y * y + z * z).toDouble()).toFloat()
        if (e.sensor.type == android.hardware.Sensor.TYPE_ACCELEROMETER) g = Math.abs(g - 9.81f) + 4f
        val now = System.currentTimeMillis()
        if (g > threshold && now - last > 220) { last = now; n++; onCount(n) }
    }
    override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
}

/** A glowing ball that drifts around; tap it to score. Faster on harder levels. */
@SuppressLint("ViewConstructor")
class TapTargetView(ctx: Context, level: Int, private val onHit: (Int) -> Unit) : View(ctx) {
    private val rnd = java.util.Random()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val speed = when (level) { 1 -> 3.5f; 2 -> 6f; else -> 9f } * resources.displayMetrics.density
    private val r = when (level) { 1 -> 42f; 2 -> 34f; else -> 26f } * resources.displayMetrics.density
    private var x = -1f; private var y = 0f; private var vx = speed; private var vy = speed * 0.7f
    private var hits = 0
    private var flash = 0f

    private val loop = object : Runnable {
        override fun run() {
            if (width > 0) {
                if (x < 0) { x = width / 2f; y = height / 2f }
                x += vx; y += vy
                if (x < r || x > width - r) { vx = -vx; x = x.coerceIn(r, width - r) }
                if (y < r || y > height - r) { vy = -vy; y = y.coerceIn(r, height - r) }
                if (rnd.nextInt(40) == 0) { val a = rnd.nextFloat() * 6.283f; vx = speed * kotlin.math.cos(a); vy = speed * kotlin.math.sin(a) }
                flash = (flash - 0.08f).coerceAtLeast(0f)
                invalidate()
            }
            postOnAnimation(this)
        }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); postOnAnimation(loop) }
    override fun onDetachedFromWindow() { removeCallbacks(loop); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        if (x < 0) return
        paint.shader = RadialGradient(x, y, r * 2.4f, intArrayOf(0x88FFB45A.toInt(), 0x00FFB45A), null, Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r * 2.4f, paint)
        paint.shader = RadialGradient(x, y - r * 0.3f, r * 1.2f, intArrayOf(0xFFFFFBF0.toInt(), if (flash > 0) 0xFF7CFFB0.toInt() else 0xFFFF8A3D.toInt()), null, Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val dx = e.x - x; val dy = e.y - y
            if (dx * dx + dy * dy < (r * 1.35f) * (r * 1.35f)) {
                hits++; flash = 1f
                x = r + rnd.nextFloat() * (width - 2 * r); y = r + rnd.nextFloat() * (height - 2 * r)
                performHapticFeedback(HAPTIC_FEEDBACK_ENABLED)
                onHit(hits)
            }
        }
        return true
    }
}
