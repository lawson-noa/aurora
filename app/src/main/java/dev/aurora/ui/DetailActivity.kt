package dev.aurora.ui

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.aurora.alarm.Store
import dev.aurora.core.Night
import dev.aurora.core.Phase
import dev.aurora.core.Rise
import dev.aurora.sleep.SleepStore

/** One night in full, or how you got up over the last weeks. */
class DetailActivity : Activity() {
    companion object { const val EXTRA_NIGHT = "night" }

    private lateinit var ui: Ui

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val scroll = ScrollView(this).apply { setBackgroundColor(Pal.BG); isFillViewport = true }
        val c = ui.vertical().apply { setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(28)) }
        scroll.addView(c)
        scroll.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(0, b.top, 0, b.bottom); i
        }
        setContentView(scroll)
        val start = intent.getLongExtra(EXTRA_NIGHT, 0)
        if (start == 0L) rise(c) else SleepStore.of(this).night(start)?.let { night(c, it) } ?: finish()
    }

    private fun header(c: LinearLayout, title: String, delete: (() -> Unit)? = null) {
        val h = ui.horizontal().apply { setPadding(0, ui.dp(12), 0, ui.dp(12)) }
        fun button(icon: String, color: Int, click: () -> Unit) = FrameLayout(this).apply {
            background = ui.ripple(null, 22)
            addView(ui.icon(icon, color, 24), FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER))
            setOnClickListener { click() }
        }
        h.addView(button("arrow_back", Pal.TEXT) { finish() }.apply { contentDescription = "Terug" }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))
        h.addView(ui.text(title.replaceFirstChar { it.uppercase() }, 20f, Pal.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, ui.lp(0, weight = 1f).apply { marginStart = ui.dp(6) })
        if (delete != null) h.addView(button("delete", Pal.SUB, delete).apply { contentDescription = "Verwijderen" }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))
        c.addView(h)
    }

    private fun night(c: LinearLayout, n: Night) {
        header(c, SleepText.date(n.start)) {
            Dialogs.confirm(this, "Nacht verwijderen?", "Deze meting is dan weg.", "Verwijderen") { SleepStore.of(this).delete(n.start); finish() }
        }
        val box = ui.vertical().apply { setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(14)); background = ui.rounded(Pal.CARD, 22) }
        if (n.usable) {
            box.addView(ui.text(SleepText.dur(n.sleepMin), 46f, Pal.TEXT).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) })
            box.addView(ui.text((if (n.measured) "geslapen" else "niet aan je telefoon") + ", van ongeveer ${SleepText.time(n.sleepAt)} tot ${SleepText.time(n.wakeAt)}", 14f, Pal.SUB))
        } else SleepText.problem(n.quality)?.let { (t, _) -> box.addView(ui.text(t, 22f, Pal.TEXT, bold = true)) }
        box.addView(NightGraph(this, ui, n), ui.lp(h = ui.dp(170)).apply { topMargin = ui.dp(16) })
        if (n.measured) box.addView(legend(), ui.lp().apply { topMargin = ui.dp(8) })
        c.addView(box, ui.lp().apply { bottomMargin = ui.dp(12) })
        SleepText.problem(n.quality)?.let { (_, why) -> ui.card(c) { info(why, if (n.usable) "info" else "warning", if (n.usable) Pal.ACCENT else Pal.WARN) } }

        if (n.measured) ui.card(c) {
            if (n.down >= 0) row("Telefoon weggelegd", "${SleepText.time(n.start + n.down * 60_000L)}, ${n.from - n.down} min later lag je stil", ui.bubble("hourglass_empty", Pal.ACCENT))
            else row("Tot je stil lag", "${n.latencyMin} min na het starten van de meting", ui.bubble("hourglass_empty", Pal.ACCENT))
            row("Rustig geslapen", part(n, n.quietMin), ui.bubble("bedtime", SleepText.QUIET))
            row("Onrustig geslapen", part(n, n.restlessMin), ui.bubble("nights_stay", SleepText.RESTLESS))
            row("Wakker gelegen", "${n.awakeMin} min" + (if (n.awakenings > 0) " · ${n.awakenings} keer langer dan 3 min" else ""), ui.bubble("light_mode", SleepText.AWAKE))
            row("Bewogen", "${n.moves} keer, %.0f per uur".format(n.movesPerHour), ui.bubble("vibration", Pal.ACCENT))
            if (n.missingMin > 0) row("Niet gemeten", "${n.missingMin} min", ui.bubble("help", Pal.SUB))
        }
        honest(c)
    }

    private fun part(n: Night, min: Int) = "${SleepText.dur(min)} · ${min * 100 / maxOf(1, n.sleepMin)}% van je slaap"

    private fun legend(): View = ui.horizontal().apply {
        for ((p, name) in listOf(Phase.QUIET to "Rustig", Phase.RESTLESS to "Onrustig", Phase.AWAKE to "Wakker")) {
            addView(View(context).apply { background = ui.rounded(SleepText.color(p), 5) }, LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { marginEnd = ui.dp(6) })
            addView(ui.text(name, 12.5f, Pal.SUB), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ui.dp(16) })
        }
    }

    private fun honest(c: LinearLayout) {
        ui.section(c, "Wat dit wel en niet meet")
        ui.card(c) {
            info("Gemeten: elke beweging van je matras, elke seconde. Daaruit volgt wanneer je sliep, onrustig lag of wakker was.", "check_circle", Pal.GOOD)
            info("Niet gemeten: diepe slaap en REM. Die meet je pas echt met hersengolven, dus toont Aurora ze niet.", "close", Pal.SUB)
            info("Stil wakker liggen lijkt op slapen. Slaap je met twee, dan voelt je telefoon ook wat van de ander.", "info", Pal.SUB)
        }
    }

    private fun rise(c: LinearLayout) {
        header(c, "Opstaan")
        val list = Rise.parse(Store.of(this).history, 0).asReversed()
        ui.card(c) {
            info("Groen is tot 12 minuten: één keer snoozen is gewoon oké. Oranje is tot 25 minuten, daarna wordt het rood.", "info", Pal.ACCENT)
        }
        ui.card(c) {
            for (e in list) {
                val col = SleepText.color(Rise.grade(e.minutes))
                row(SleepText.date(e.ring + 6 * 3600_000L).replaceFirstChar { it.uppercase() },
                    "${SleepText.time(e.ring)} → ${SleepText.time(e.up)}" + (if (e.snoozes > 0) " · ${e.snoozes}× snooze" else ""),
                    trailing = ui.badge("%.0f min".format(e.minutes), col))
            }
            if (list.isEmpty()) info("Nog niets te zien.")
        }
    }
}
