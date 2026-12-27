package dev.aurora.ui

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.LinearLayout
import android.widget.Toast
import dev.aurora.alarm.ActionReceiver
import dev.aurora.alarm.Challenge
import dev.aurora.alarm.Store

/** Already up? Two easy sums settle the wake-up check right away, also from the lock screen. */
class AwakeActivity : Activity() {
    private val rnd = java.util.Random()
    private var left = 2
    private var p = Challenge.math(1, rnd)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        if (Store.of(this).awakePending < 0) { finish(); return }
        val ui = Ui(this)
        val c = ui.vertical().apply { setBackgroundColor(Pal.BG); gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM; setPadding(ui.dp(24), ui.dp(60), ui.dp(24), ui.dp(56)) }
        fun center(s: String, size: Float, color: Int, bold: Boolean = false) = ui.text(s, size, color, bold).apply { gravity = Gravity.CENTER }
        c.addView(center("Al op?", 30f, Pal.TEXT, true), ui.lp())
        c.addView(center("Twee sommen en de wakker-check vervalt.", 15f, Pal.SUB), ui.lp().apply { topMargin = ui.dp(6); bottomMargin = ui.dp(36) })
        val q = center("", 44f, Pal.TEXT, true)
        val ans = center("", 36f, Pal.ACCENT).apply { minHeight = ui.dp(56) }
        fun show() { q.text = p.text; ans.text = "" }
        show()
        c.addView(q, ui.lp())
        c.addView(ans, ui.lp().apply { bottomMargin = ui.dp(20) })
        for (r in listOf("123", "456", "789", "⌫0✓")) {
            val row = ui.horizontal()
            for (k in r) row.addView(ui.text(k.toString(), 26f, if (k == '✓') 0xFF2A1A00.toInt() else Pal.TEXT, true).apply {
                gravity = Gravity.CENTER
                contentDescription = when (k) { '✓' -> "OK"; '⌫' -> "Wissen"; else -> k.toString() }
                background = ui.ripple(ui.rounded(if (k == '✓') Pal.ACCENT else Pal.CARD_HI, 20), 20)
                setOnClickListener {
                    when (k) {
                        '⌫' -> ans.text = ans.text.dropLast(1)
                        '✓' -> {
                            if (ans.text.toString().toIntOrNull() == p.answer) left--
                            else { performHapticFeedback(HapticFeedbackConstants.REJECT); Toast.makeText(context, "Nog eens proberen", Toast.LENGTH_SHORT).show() }
                            if (left <= 0) done() else { p = Challenge.math(1, rnd); show() }
                        }
                        else -> if (ans.text.length < 4) ans.append(k.toString())
                    }
                }
            }, LinearLayout.LayoutParams(0, ui.dp(68), 1f).apply { setMargins(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5)) })
            c.addView(row, ui.lp())
        }
        setContentView(c)
    }

    private fun done() {
        ActionReceiver.confirmAwake(this)
        Toast.makeText(this, "Goedemorgen! Geen wakker-check meer.", Toast.LENGTH_SHORT).show()
        finish()
    }
}
