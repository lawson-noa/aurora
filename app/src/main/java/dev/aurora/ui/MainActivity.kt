package dev.aurora.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.content.res.ColorStateList
import android.graphics.Color
import dev.aurora.alarm.ActionReceiver
import dev.aurora.alarm.Alarm
import dev.aurora.alarm.Challenge
import dev.aurora.alarm.Lights
import dev.aurora.alarm.Place
import dev.aurora.alarm.Schedule
import dev.aurora.alarm.Scheduler
import dev.aurora.alarm.Store
import dev.aurora.alarm.TimerItem
import dev.aurora.core.Night
import dev.aurora.core.Rise
import dev.aurora.sleep.SleepService
import dev.aurora.sleep.SleepStore
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        const val EXTRA_TAB = "tab"
        const val SLEEP = 1
        const val TIMERS = 2
        const val WORLD = 3
        const val SETTINGS = 4
    }

    private lateinit var ui: Ui
    private lateinit var store: Store
    private lateinit var body: FrameLayout
    private lateinit var nav: LinearLayout
    private var tab = 0
    private val main = Handler(Looper.getMainLooper())
    private val tabs = listOf("Wekkers" to "alarm", "Slaap" to "bedtime", "Timers" to "timer", "Wereldklok" to "public", "Instellingen" to "settings")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        store = Store.of(this)
        tab = savedInstanceState?.getInt(EXTRA_TAB) ?: intent.getIntExtra(EXTRA_TAB, 0)
        setContentView(shell())
        Scheduler.scheduleAll(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra(EXTRA_TAB)) showTab(intent.getIntExtra(EXTRA_TAB, 0))
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt(EXTRA_TAB, tab) }

    override fun onResume() { super.onResume(); SleepService.resume(this); SleepService.auto(this); Scheduler.night(this); showTab(tab, keepScroll = true); main.post(tick) }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }

    private val tick = object : Runnable {
        override fun run() { ui.refresh(); main.postDelayed(this, 1000) }
    }

    // ---------------------------------------------------------------- shell

    private fun shell(): View {
        val root = ui.vertical().apply { setBackgroundColor(Pal.BG) }
        body = FrameLayout(this)
        root.addView(body, ui.lp(h = 0, weight = 1f))
        nav = ui.horizontal().apply { setBackgroundColor(0xFF111216.toInt()); setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8)) }
        tabs.forEachIndexed { i, (title, _) ->
            val item = ui.vertical().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                addView(FrameLayout(this@MainActivity), LinearLayout.LayoutParams(ui.dp(58), ui.dp(32)))
                addView(ui.text(title, 11.5f, Pal.SUB, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1 }, ui.lp().apply { topMargin = ui.dp(4) })
                setOnClickListener { showTab(i) }
            }
            nav.addView(item, ui.lp(0, weight = 1f))
        }
        root.addView(nav)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(0, b.top, 0, 0)
            nav.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8) + b.bottom)
            insets
        }
        return root
    }

    private fun showTab(i: Int, keepScroll: Boolean = false) {
        val old = (body.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        tab = i
        for (k in 0 until nav.childCount) {
            val item = nav.getChildAt(k) as LinearLayout
            val on = k == i
            (item.getChildAt(0) as FrameLayout).apply {
                removeAllViews()
                background = if (on) ui.rounded(Pal.ACCENT.alpha(0x2A), 16) else null
                addView(ui.icon(tabs[k].second, if (on) Pal.ACCENT else Pal.SUB, 22), FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER))
            }
            (item.getChildAt(1) as TextView).setTextColor(if (on) Pal.TEXT else Pal.SUB)
        }
        ui.clearBinders()
        body.removeAllViews()
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val c = ui.vertical().apply { setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(28)) }
        scroll.addView(c)
        body.addView(scroll)
        when (i) {
            0 -> buildAlarms(c)
            SLEEP -> buildSleep(c)
            TIMERS -> buildTimers(c)
            WORLD -> buildWorld(c)
            else -> buildSettings(c)
        }
        if (keepScroll) scroll.post { scroll.scrollTo(0, old) }
    }

    private fun header(c: LinearLayout, title: String, action: Pair<String, () -> Unit>? = null) {
        val h = ui.horizontal().apply { setPadding(ui.dp(8), ui.dp(16), ui.dp(4), ui.dp(8)) }
        h.addView(ui.text(title, 30f, Pal.TEXT, bold = true), ui.lp(0, weight = 1f))
        if (action != null) h.addView(FrameLayout(this).apply {
            background = ui.ripple(ui.rounded(Pal.ACCENT, 24), 24)
            addView(ui.icon(action.first, 0xFF2A1A00.toInt(), 24), FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER))
            setOnClickListener { action.second() }
        }, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
        c.addView(h)
    }

    // ---------------------------------------------------------------- alarms

    private fun buildAlarms(c: LinearLayout) {
        header(c, "Wekkers", "add" to { startActivity(Intent(this, AlarmActivity::class.java)) })

        // Next alarm
        val hero = ui.vertical().apply {
            setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(20))
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF3B1F4A.toInt(), 0xFFC2452D.toInt(), 0xFFFF8A3D.toInt())).apply { cornerRadius = ui.dpf(26f) }
        }
        val heroTop = ui.text("", 13.5f, 0xE6FFFFFF.toInt(), bold = true).apply { letterSpacing = 0.06f }
        val heroTime = ui.text("", 46f, Color.WHITE).apply { typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) }
        val heroSub = ui.text("", 14.5f, 0xE6FFFFFF.toInt())
        hero.addView(heroTop); hero.addView(heroTime); hero.addView(heroSub)
        c.addView(hero, ui.lp().apply { bottomMargin = ui.dp(12) })
        ui.bind {
            val now = ZonedDateTime.now()
            val next = Schedule.nextOf(store.alarms, now)
            if (next == null) {
                heroTop.text = "VOLGENDE WEKKER"; heroTime.text = "Geen"; heroSub.text = "Zet een wekker aan of maak er een met +"
            } else {
                val (a, t) = next
                heroTop.text = "VOLGENDE WEKKER · " + Schedule.dayWord(t, now).uppercase()
                heroTime.text = a.timeText
                val sleepMin = ((t.toInstant().toEpochMilli() - System.currentTimeMillis()) / 60_000).toInt()
                val cycles = sleepMin / 90
                heroSub.text = Schedule.until(System.currentTimeMillis(), t.toInstant().toEpochMilli()).replaceFirstChar { it.uppercase() } +
                    (if (a.label.isNotBlank()) " · ${a.label}" else "") +
                    (if (sleepMin in 60..(14 * 60)) "\nNu slapen: ${Dialogs.minutes(sleepMin)}, $cycles slaapcycli" +
                        (if (store.sleepGoalMin > 0) " · bedtijd " + t.minusMinutes(store.sleepGoalMin.toLong()).toLocalTime().toString().take(5) else "") else "")
            }
        }
        hero.setOnClickListener {
            val next = Schedule.nextOf(store.alarms, ZonedDateTime.now()) ?: return@setOnClickListener
            alarmMenu(next.first)
        }

        // Upcoming holiday that quiets alarms
        val today = java.time.LocalDate.now()
        val (hDate, hName) = dev.aurora.alarm.Holidays.next(today)
        if (java.time.temporal.ChronoUnit.DAYS.between(today, hDate) <= 7 && store.alarms.any { it.enabled && it.repeating }) ui.card(c) {
            val skipping = store.alarms.any { it.enabled && it.repeating && it.skipHolidays }
            info("${hName} op ${Schedule.dayWord(hDate.atStartOfDay(ZonedDateTime.now().zone), ZonedDateTime.now())} (${hDate.dayOfMonth}/${hDate.monthValue}). " +
                if (skipping) "Wekkers met 'Feestdagen overslaan' blijven dan stil." else "Zet 'Feestdagen overslaan' aan in een wekker om dan uit te slapen.", "celebration", Pal.ACCENT)
        }

        if (store.awakePending >= 0) ui.card(c) {
            info(if (store.awakeAuto) "Wakker-check volgt. Loop even rond of gebruik je telefoon, dan vervalt hij vanzelf." else "Wakker-check volgt.", "verified", Pal.ACCENT)
            buttons("Ik ben al op" to { startActivity(Intent(this@MainActivity, AwakeActivity::class.java)) })
        }

        if (!Setup.allOk(this)) ui.card(c) {
            row("Je wekker is nog niet helemaal betrouwbaar", "Tik om de laatste rechten te geven", ui.bubble("warning", Pal.WARN)) { showTab(SETTINGS) }
        }

        val alarms = store.alarms
        if (alarms.isEmpty()) {
            ui.card(c) { info("Nog geen wekkers. Tik op + om je eerste wekker te maken, met zonsopgang, lampen en wakker-check.", "alarm_add", Pal.ACCENT) }
        }
        for (a in alarms) alarmCard(c, a)
        wakeStats(c)
    }

    private fun alarmCard(c: LinearLayout, a: Alarm) {
        val box = ui.horizontal().apply {
            setPadding(ui.dp(20), ui.dp(16), ui.dp(14), ui.dp(16))
            background = ui.ripple(ui.rounded(Pal.CARD, 22), 22)
            setOnClickListener { startActivity(Intent(this@MainActivity, AlarmActivity::class.java).putExtra(AlarmActivity.EXTRA_ID, a.id)) }
            setOnLongClickListener { alarmMenu(a); true }
        }
        val texts = ui.vertical()
        texts.addView(ui.text(a.timeText, 40f, if (a.enabled) Pal.TEXT else Pal.SUB).apply {
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
        })
        val skipped = a.enabled && a.skipUntil > System.currentTimeMillis()
        val line = listOfNotNull(a.label.takeIf { it.isNotBlank() }, Schedule.daysText(a.days),
            if (skipped) "volgende overgeslagen" else null).joinToString(" · ")
        texts.addView(ui.text(line, 13.5f, Pal.SUB))
        val feats = ui.horizontal().apply { setPadding(0, ui.dp(8), 0, 0) }
        fun feat(icon: String, on: Boolean) { if (on) feats.addView(ui.icon(icon, if (a.enabled) Pal.ACCENT else Pal.SUB, 16), LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)).apply { marginEnd = ui.dp(10) }) }
        feat("wb_twilight", a.sunriseMin > 0); feat("flashlight_on", a.torch); feat("lightbulb", a.lights && a.lightsEntities.isNotEmpty())
        feat("verified", a.awake); feat("vibration", a.vibrate); feat("calculate", a.challenge != "none"); feat("celebration", a.skipHolidays)
        if (feats.childCount > 0) texts.addView(feats)
        box.addView(texts, ui.lp(0, weight = 1f))
        val sw = Switch(this).apply {
            isChecked = a.enabled
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Color.WHITE, 0xFFBDBDC6.toInt()))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Pal.ACCENT, 0xFF3A3A44.toInt()))
            setOnCheckedChangeListener { _, on ->
                val n = (store.alarm(a.id) ?: a).copy(enabled = on, skipUntil = 0)
                store.save(n); Scheduler.schedule(this@MainActivity, n)
                if (on) Schedule.next(n, ZonedDateTime.now())?.let {
                    Toast.makeText(this@MainActivity, "Wekker gaat " + Schedule.until(System.currentTimeMillis(), it.toInstant().toEpochMilli()), Toast.LENGTH_SHORT).show()
                }
                main.postDelayed({ showTab(0, keepScroll = true) }, 250)
            }
        }
        box.addView(sw)
        c.addView(box, ui.lp().apply { bottomMargin = ui.dp(10) })
    }

    /** Long-press menu: skip once, take a nap, duplicate, delete. */
    private fun alarmMenu(a: Alarm) {
        val opts = mutableListOf<Pair<String, Int>>()
        if (a.enabled && a.repeating) opts += (if (a.skipUntil > System.currentTimeMillis()) "Overslaan ongedaan maken" else "Volgende keer overslaan") to 0
        if (a.enabled && !a.repeating) opts += "Uitzetten" to 0
        opts += "Dupliceren" to 1
        opts += "Testen" to 2
        opts += "Verwijderen" to 3
        Dialogs.choose(this, "${a.timeText} ${a.label}".trim(), opts, -1) { which ->
            when (which) {
                0 -> {
                    if (a.skipUntil > System.currentTimeMillis()) { val n = a.copy(skipUntil = 0); store.save(n); Scheduler.schedule(this, n) }
                    else dev.aurora.alarm.ActionReceiver.skipNext(this, a.id)
                    showTab(0, keepScroll = true)
                }
                1 -> { val n = a.copy(id = store.newAlarmId(), enabled = false, skipUntil = 0); store.save(n); showTab(0, keepScroll = true) }
                2 -> dev.aurora.alarm.RingService.preview(this, a.copy(sunriseMin = 0))
                3 -> Dialogs.confirm(this, "Wekker verwijderen?", "${a.timeText} ${a.label}".trim(), "Verwijderen") {
                    store.delete(a.id); Scheduler.cancelAll(this, a.id); showTab(0, keepScroll = true)
                }
            }
        }
    }

    /** How you've been getting up: last two weeks of dismissals. */
    private fun wakeStats(c: LinearLayout) {
        val h = Rise.parse(store.history, System.currentTimeMillis() - 14 * 86_400_000L).takeLast(14)
        if (h.isEmpty()) return
        val avgUp = h.map { it.minutes }.average()
        val avgSnooze = h.map { it.snoozes }.average()
        val last = h.last()
        val open = { startActivity(Intent(this, DetailActivity::class.java)) }
        ui.section(c, "Opstaan", "Je laatste ${h.size} keer wakker worden (14 dagen)")
        ui.card(c) {
            row("Laatste keer: %.0f min".format(last.minutes), Rise.word(last.minutes) + " · wekker ${SleepText.time(last.ring)}, uitgezet ${SleepText.time(last.up)}",
                ui.bubble("timer", SleepText.color(Rise.grade(last.minutes))), onClick = open)
            row("Gemiddeld %.0f min".format(avgUp), Rise.word(avgUp) + " · %.1f snooze per keer".format(avgSnooze),
                ui.bubble("snooze", SleepText.color(Rise.grade(avgUp))), onClick = open)
            val graph = ui.horizontal().apply { gravity = Gravity.BOTTOM; setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(14)); setOnClickListener { open() } }
            // At least half an hour high, so a normal morning doesn't look like a peak.
            val top = h.maxOf { it.minutes }.coerceAtLeast(30.0)
            h.forEach { e ->
                val col = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
                col.addView(ui.text("%.0f".format(e.minutes), 10.5f, Pal.SUB).apply { gravity = Gravity.CENTER })
                col.addView(View(this@MainActivity).apply { background = ui.rounded(SleepText.color(Rise.grade(e.minutes)), 4) },
                    LinearLayout.LayoutParams(ui.dp(14), (ui.dp(60) * (e.minutes / top).coerceIn(0.06, 1.0)).toInt()).apply { topMargin = ui.dp(3) })
                graph.addView(col, ui.lp(0, weight = 1f))
            }
            custom(graph)
        }
    }

    // ---------------------------------------------------------------- sleep

    private fun buildSleep(c: LinearLayout) {
        header(c, "Slaap")
        val sleep = SleepStore.of(this)
        val from = sleep.recording
        val hero = ui.vertical().apply {
            setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(20))
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF17301F.toInt(), 0xFF4A1626.toInt(), 0xFF8C5A1E.toInt())).apply { cornerRadius = ui.dpf(26f) }
        }
        fun light(s: String, size: Float) = ui.text(s, size, Color.WHITE).apply { typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) }
        if (from > 0) {
            val auto = sleep.auto(from)
            val sofar = if (auto) sleep.sofar()?.takeIf { it.usable } else null
            hero.addView(ui.text(if (!auto) "METING LOOPT SINDS ${SleepText.time(from)}" else if (sofar != null) "TOT NU TOE" else "SLAAPTELLER STAAT KLAAR", 13f, 0xE6FFFFFF.toInt(), bold = true).apply { letterSpacing = 0.06f })
            val time = light("", 46f)
            hero.addView(time)
            val live = LiveGraph(this, ui) { SleepService.liveLevels() }
            hero.addView(live, ui.lp(h = ui.dp(64)).apply { topMargin = ui.dp(6) })
            hero.addView(ui.text(if (sofar != null) "Van ${SleepText.time(sofar.sleepAt)} tot ${SleepText.time(sofar.wakeAt)}" + (if (sofar.measured) "." else ", geschat.") + " Je wekker stopt de teller, of tik hieronder als je op bent."
                else if (auto) "Leg je telefoon weg en hij telt vanzelf. Op je matras meet hij echt, op je nachtkastje schat hij." else "Dit voelt je telefoon nu. Klop op je matras: zie je de lijn springen, dan ligt hij goed.", 13.5f, 0xE6FFFFFF.toInt()), ui.lp().apply { topMargin = ui.dp(8); bottomMargin = ui.dp(14) })
            hero.addView(ui.pill(if (sofar != null) "Ik ben op" else "Stoppen", filled = true) { SleepService.finish(this, 0); showTab(SLEEP) })
            ui.bind {
                time.text = if (sofar != null) SleepText.dur(sofar.sleepMin) else if (auto) "Slaap wel" else SleepText.dur(((System.currentTimeMillis() - from) / 60_000).toInt().coerceAtLeast(0))
                live.invalidate()
                // Your alarm or a long time awake can end it while this screen is open.
                if (sleep.recording == 0L) main.post { if (tab == SLEEP) showTab(SLEEP) }
            }
        } else {
            hero.addView(ui.text(if (store.sleepAuto) "BEGINT VANZELF OM %02d:%02d".format(store.sleepFrom / 60, store.sleepFrom % 60) else "VANNACHT METEN", 13f, 0xE6FFFFFF.toInt(), bold = true).apply { letterSpacing = 0.06f })
            hero.addView(light("Slaap wel", 38f))
            hero.addView(ui.text((if (store.sleepAuto) "Je hoeft niets te doen. Wil je echt meten in plaats van schatten? " else "") + "Leg je telefoon op je matras naast je kussen, scherm naar beneden en liefst aan de lader. Niet onder je kussen of deken: dan wordt hij te warm. Je wekker stopt de meting vanzelf.", 13.5f, 0xE6FFFFFF.toInt()),
                ui.lp().apply { topMargin = ui.dp(6); bottomMargin = ui.dp(14) })
            hero.addView(ui.pill(if (store.sleepAuto) "Nu al beginnen" else "Ik ga slapen", filled = true) {
                if (!SleepService.hasSensor(this)) Toast.makeText(this, "Deze telefoon heeft geen bewegingssensor.", Toast.LENGTH_LONG).show()
                else { SleepService.start(this); main.postDelayed({ if (tab == SLEEP) showTab(SLEEP) }, 400) }
            })
        }
        c.addView(hero, ui.lp().apply { bottomMargin = ui.dp(12) })

        ui.card(c) {
            switch("Elke nacht vanzelf", "Telt vanaf je laatste aanraking tot je wekker of tot je je telefoon weer gebruikt", { store.sleepAuto }) { store.sleepAuto = it; Scheduler.night(this@MainActivity); showTab(SLEEP, true) }
            if (store.sleepAuto) row("Vanaf %02d:%02d".format(store.sleepFrom / 60, store.sleepFrom % 60), "Vóór dit uur telt niets als slaap", ui.bubble("schedule", Pal.ACCENT)) {
                android.app.TimePickerDialog(this@MainActivity, Dialogs.theme(), { _, h, mi -> store.sleepFrom = h * 60 + mi; Scheduler.night(this@MainActivity); SleepService.auto(this@MainActivity); showTab(SLEEP, true) }, store.sleepFrom / 60, store.sleepFrom % 60, true).show()
            }
        }

        val nights = sleep.starts().take(30).mapNotNull { sleep.night(it) }
        if (nights.isEmpty()) {
            ui.card(c) {
                info("Aurora meet de bewegingen van je matras, elke seconde, en rekent daar je slaap uit. Ligt hij ergens anders, dan telt hij hoelang je hem niet aanraakte en staat erbij dat het geschat is.", "info", Pal.ACCENT)
                info("Alles blijft op je telefoon. Geen microfoon, geen internet.", "verified", Pal.GOOD)
            }
            return
        }
        fun open(n: Night) = startActivity(Intent(this, DetailActivity::class.java).putExtra(DetailActivity.EXTRA_NIGHT, n.start))

        val n = nights.first()
        val box = ui.vertical().apply {
            setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(12))
            background = ui.ripple(ui.rounded(Pal.CARD, 22), 22)
            setOnClickListener { open(n) }
        }
        box.addView(ui.text("LAATSTE NACHT · " + SleepText.date(n.start).uppercase(), 12.5f, Pal.ACCENT, bold = true).apply { letterSpacing = 0.06f })
        if (n.usable) {
            box.addView(ui.text(SleepText.dur(n.sleepMin), 40f, Pal.TEXT).apply { typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) })
            box.addView(ui.text("${SleepText.time(n.sleepAt)} tot ${SleepText.time(n.wakeAt)}" + if (n.measured) " · ${n.awakeMin} min wakker · ${n.moves}× bewogen" else " · geschat, telefoon niet op je matras", 13.5f, Pal.SUB))
            if (n.measured) SleepText.problem(n.quality)?.let { (t, _) -> box.addView(ui.text(t, 13.5f, Pal.WARN)) }
        } else SleepText.problem(n.quality)?.let { (t, why) ->
            box.addView(ui.text(t, 20f, Pal.TEXT, bold = true), ui.lp().apply { topMargin = ui.dp(4) })
            box.addView(ui.text(why, 13.5f, Pal.SUB))
        }
        box.addView(NightGraph(this, ui, n), ui.lp(h = ui.dp(110)).apply { topMargin = ui.dp(12) })
        c.addView(box, ui.lp().apply { bottomMargin = ui.dp(12) })

        val good = nights.filter { it.usable }.take(7)
        if (good.size >= 2) ui.card(c) {
            val avg = good.map { it.sleepMin }.average().toInt()
            row("Gemiddeld ${SleepText.dur(avg)}", "Je laatste ${good.size} nachten" + (if (store.sleepGoalMin > 0) " · doel ${Dialogs.minutes(store.sleepGoalMin)}" else ""),
                ui.bubble("bedtime", if (store.sleepGoalMin == 0 || avg >= store.sleepGoalMin - 30) SleepText.QUIET else SleepText.RESTLESS))
        }
        if (nights.size > 1) {
            ui.section(c, "Vorige nachten")
            ui.card(c) {
                for (o in nights.drop(1)) row(SleepText.date(o.start).replaceFirstChar { it.uppercase() },
                    if (o.usable) "${SleepText.dur(o.sleepMin)} · ${SleepText.time(o.sleepAt)} tot ${SleepText.time(o.wakeAt)}" + (if (o.measured) "" else " · geschat") else SleepText.problem(o.quality)?.first,
                    ui.bubble("bedtime", if (o.usable) SleepText.QUIET else Pal.SUB)) { open(o) }
            }
        }
    }

    // ---------------------------------------------------------------- timers

    private fun buildTimers(c: LinearLayout) {
        header(c, "Timers", "add" to { customTimer() })

        val chips = ui.horizontal()
        for (m in store.recentTimers.sorted()) {
            chips.addView(ui.chip(Dialogs.minutes(m), false) { startTimer(m * 60_000L, "") }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ui.dp(8) })
        }
        c.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, ui.lp().apply { bottomMargin = ui.dp(14) })

        val timers = store.timers
        if (timers.isEmpty()) ui.card(c) { info("Tik op een tijd hierboven of op + voor een eigen timer. Je kunt er meerdere tegelijk laten lopen.", "hourglass_empty", Pal.ACCENT) }
        for (t in timers) timerCard(c, t.id)
    }

    private fun timerCard(c: LinearLayout, id: Int) {
        val box = ui.vertical().apply { setPadding(ui.dp(20), ui.dp(18), ui.dp(16), ui.dp(14)); background = ui.rounded(Pal.CARD, 22) }
        val label = ui.text("", 14f, Pal.SUB, bold = true)
        val time = ui.text("", 48f, Pal.TEXT).apply { typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) }
        val bar = ProgressLine(this, ui)
        box.addView(label); box.addView(time); box.addView(bar, ui.lp(h = ui.dp(6)).apply { topMargin = ui.dp(6); bottomMargin = ui.dp(12) })
        val row = ui.horizontal()
        val toggle = ui.pill("", filled = true) {
            val t = store.timer(id) ?: return@pill
            val now = System.currentTimeMillis()
            val n = if (t.running) t.pause(now) else t.start(now)
            store.saveTimer(n); Scheduler.timer(this, n); ui.refresh()
        }
        row.addView(toggle, ui.lp(0, weight = 1.4f).apply { marginEnd = ui.dp(8) })
        row.addView(ui.pill("+1 min") {
            val t = store.timer(id) ?: return@pill
            val n = t.plus(60_000, System.currentTimeMillis()); store.saveTimer(n); Scheduler.timer(this, n); ui.refresh()
        }, ui.lp(0, weight = 1f).apply { marginEnd = ui.dp(8) })
        row.addView(ui.pill("Reset") {
            val t = store.timer(id) ?: return@pill
            val n = t.reset(); store.saveTimer(n); Scheduler.timer(this, n); ui.refresh()
        }, ui.lp(0, weight = 1f).apply { marginEnd = ui.dp(8) })
        row.addView(FrameLayout(this).apply {
            background = ui.ripple(ui.rounded(Pal.BAD.alpha(0x1F), 14), 14)
            addView(ui.icon("delete", Pal.BAD, 20), FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER))
            setOnClickListener { store.deleteTimer(id); Scheduler.cancelTimer(this@MainActivity, id); showTab(TIMERS, keepScroll = true) }
        }, LinearLayout.LayoutParams(ui.dp(46), ui.dp(44)))
        box.addView(row)
        c.addView(box, ui.lp().apply { bottomMargin = ui.dp(10) })
        ui.bind {
            val t = store.timer(id) ?: return@bind
            val now = System.currentTimeMillis()
            label.text = (t.label.ifBlank { "Timer" } + " · " + TimerItem.format(t.totalMs)).uppercase()
            time.text = TimerItem.format(t.left(now))
            time.setTextColor(if (t.running) Pal.TEXT else Pal.SUB)
            bar.fraction = if (t.totalMs > 0) 1f - t.left(now).toFloat() / t.totalMs else 1f
            toggle.text = when { t.running -> "Pauze"; t.left(now) == t.totalMs -> "Start"; else -> "Verder" }
        }
    }

    private fun startTimer(ms: Long, label: String) {
        val t = TimerItem(store.newTimerId(), label, ms).start(System.currentTimeMillis())
        store.saveTimer(t); Scheduler.timer(this, t)
        if (ms % 60_000 == 0L) store.recentTimers = listOf((ms / 60_000).toInt()) + store.recentTimers
        showTab(TIMERS, keepScroll = true)
    }

    private fun customTimer() {
        fun picker(max: Int, v: Int) = NumberPicker(this).apply { minValue = 0; maxValue = max; value = v; setFormatter { "%02d".format(it) } }
        val h = picker(23, 0); val m = picker(59, 10); val s = picker(59, 0)
        val row = ui.horizontal().apply { gravity = Gravity.CENTER }
        listOf(h to "u", m to "min", s to "s").forEach { (p, u) ->
            row.addView(p); row.addView(ui.text(u, 14f, Pal.SUB).apply { setPadding(ui.dp(4), 0, ui.dp(12), 0) })
        }
        val label = EditText(this).apply { hint = "Naam (optioneel)"; setTextColor(Pal.TEXT); setHintTextColor(Pal.SUB); setSingleLine() }
        val box = ui.vertical().apply { setPadding(ui.dp(20), ui.dp(10), ui.dp(20), 0); addView(row); addView(label) }
        AlertDialog.Builder(this, Dialogs.theme()).setTitle("Nieuwe timer").setView(box)
            .setPositiveButton("Start") { _, _ ->
                val ms = ((h.value * 3600L) + m.value * 60L + s.value) * 1000L
                if (ms > 0) startTimer(ms, label.text.toString().trim())
            }.setNegativeButton("Annuleren", null).show()
    }

    // ---------------------------------------------------------------- world clock

    private fun buildWorld(c: LinearLayout) {
        header(c, "Wereldklok", "add" to { addPlace() })
        val here = ZoneId.systemDefault()
        val fmt = DateTimeFormatter.ofPattern("HH:mm")
        val dayFmt = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale("nl"))

        val local = ui.vertical().apply { setPadding(ui.dp(22), ui.dp(18), ui.dp(22), ui.dp(18)); background = ui.rounded(Pal.CARD, 24) }
        val lt = ui.text("", 52f, Pal.TEXT).apply { typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) }
        val ld = ui.text("", 14f, Pal.SUB)
        local.addView(ui.text("HIER · " + here.id.substringAfterLast('/').replace('_', ' ').uppercase(), 12.5f, Pal.ACCENT, bold = true).apply { letterSpacing = 0.06f })
        local.addView(lt); local.addView(ld)
        c.addView(local, ui.lp().apply { bottomMargin = ui.dp(12) })
        ui.bind { val n = ZonedDateTime.now(here); lt.text = n.format(fmt); ld.text = n.format(dayFmt) }

        val places = store.places
        if (places.isEmpty()) ui.card(c) { info("Tik op + om een stad toe te voegen.", "public", Pal.ACCENT) }
        for (p in places) {
            val z = p.zoneId() ?: continue
            val box = ui.horizontal().apply {
                setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16))
                background = ui.ripple(ui.rounded(Pal.CARD, 22), 22)
                setOnLongClickListener {
                    Dialogs.confirm(this@MainActivity, "${p.name} verwijderen?", "Uit je wereldklok halen.", "Verwijderen") {
                        store.places = store.places.filter { it != p }; showTab(WORLD, keepScroll = true)
                    }; true
                }
            }
            val texts = ui.vertical()
            texts.addView(ui.text(p.name, 17f, Pal.TEXT, bold = true))
            val info = ui.text("", 13.5f, Pal.SUB)
            texts.addView(info)
            box.addView(texts, ui.lp(0, weight = 1f))
            val time = ui.text("", 34f, Pal.TEXT).apply { typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) }
            box.addView(time)
            c.addView(box, ui.lp().apply { bottomMargin = ui.dp(10) })
            ui.bind {
                val now = Instant.now()
                val there = now.atZone(z); val mine = now.atZone(here)
                time.text = there.format(fmt)
                val dd = there.toLocalDate().compareTo(mine.toLocalDate())
                val day = when { dd > 0 -> "Morgen"; dd < 0 -> "Gisteren"; else -> "Vandaag" }
                val night = there.hour < 7 || there.hour >= 22
                info.text = "$day · ${Place.offsetText(z, here, now)}" + if (night) " · nacht" else ""
            }
        }
        if (places.isNotEmpty()) c.addView(ui.text("Houd een stad ingedrukt om ze te verwijderen.", 12.5f, Pal.SUB).apply { gravity = Gravity.CENTER }, ui.lp().apply { topMargin = ui.dp(6) })
    }

    private fun addPlace() {
        val all = ZoneId.getAvailableZoneIds()
        val box = ui.vertical().apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        val search = EditText(this).apply { hint = "Zoek een stad of land"; setTextColor(Pal.TEXT); setHintTextColor(Pal.SUB); setSingleLine() }
        val list = ui.vertical()
        box.addView(search)
        box.addView(ScrollView(this).apply { addView(list) }, ui.lp(h = ui.dp(340)))
        val dialog = AlertDialog.Builder(this, Dialogs.theme()).setTitle("Stad toevoegen").setView(box).setNegativeButton("Sluiten", null).create()
        fun fill(q: String) {
            list.removeAllViews()
            val now = Instant.now()
            for (p in Place.search(q, all)) {
                val z = p.zoneId() ?: continue
                list.addView(ui.horizontal().apply {
                    setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(12))
                    background = ui.ripple(null, 10)
                    addView(ui.text(p.name, 15.5f, Pal.TEXT), ui.lp(0, weight = 1f))
                    addView(ui.text(now.atZone(z).format(DateTimeFormatter.ofPattern("HH:mm")), 14f, Pal.SUB))
                    setOnClickListener {
                        if (store.places.none { it.zone == p.zone && it.name == p.name }) store.places = store.places + p
                        dialog.dismiss(); showTab(WORLD, keepScroll = true)
                    }
                })
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { fill(s.toString()) }
        })
        fill("")
        dialog.show()
    }

    // ---------------------------------------------------------------- settings

    private fun buildSettings(c: LinearLayout) {
        header(c, "Instellingen")

        ui.section(c, "Betrouwbaarheid", "Een wekker mag nooit stil blijven. Zet alles op groen.")
        ui.card(c) {
            for (item in Setup.items(this@MainActivity)) {
                row(item.title, if (item.ok) "In orde" else item.why, ui.bubble(if (item.ok) "check_circle" else "warning", if (item.ok) Pal.GOOD else Pal.WARN),
                    onClick = if (item.ok) null else ({ item.fix(this@MainActivity) }))
            }
        }

        ui.section(c, "Standaard voor nieuwe wekkers")
        ui.card(c) {
            row("Snooze", Dialogs.minutes(store.defSnoozeMin), ui.bubble("snooze", Pal.ACCENT)) {
                Dialogs.choose(this@MainActivity, "Snooze", listOf(1, 3, 5, 9, 10, 15, 20, 30).map { Dialogs.minutes(it) to it }, store.defSnoozeMin) { store.defSnoozeMin = it; showTab(SETTINGS, true) }
            }
            row("Volume langzaam opbouwen", if (store.defRampSec == 0) "Uit" else Dialogs.seconds(store.defRampSec), ui.bubble("volume_up", Pal.ACCENT)) {
                Dialogs.choose(this@MainActivity, "Volume opbouwen", listOf("Uit" to 0, "30 s" to 30, "1 min" to 60, "2 min" to 120, "5 min" to 300), store.defRampSec) { store.defRampSec = it; showTab(SETTINGS, true) }
            }
            switch("Trillen", "Standaard aan voor nieuwe wekkers", { store.defVibrate }) { store.defVibrate = it }
            switch("Wakker-check", "Na het uitzetten vraagt Aurora of je echt wakker bent", { store.defAwake }) { store.defAwake = it }
            switch("Zelf merken dat je op bent", "Loop je rond of gebruik je je telefoon, dan vervalt de wakker-check", { store.awakeAuto }) { store.awakeAuto = it }
            row("Wakker-check na", Dialogs.minutes(store.defAwakeAfterMin), ui.bubble("verified", Pal.ACCENT)) {
                Dialogs.choose(this@MainActivity, "Vraag na", listOf(1, 2, 3, 5, 10, 15, 20).map { Dialogs.minutes(it) to it }, store.defAwakeAfterMin) { store.defAwakeAfterMin = it; showTab(SETTINGS, true) }
            }
            row("Tijd om te antwoorden", Dialogs.seconds(store.defAwakeTimeoutSec), ui.bubble("schedule", Pal.ACCENT)) {
                Dialogs.choose(this@MainActivity, "Tijd om te antwoorden", listOf(20, 30, 60, 90, 120, 180).map { Dialogs.seconds(it) to it }, store.defAwakeTimeoutSec) { store.defAwakeTimeoutSec = it; showTab(SETTINGS, true) }
            }
        }

        ui.section(c, "Slapen", "Een seintje als het bedtijd is, en je volgende wekker vooraf uitzetten als je al wakker bent.")
        ui.card(c) {
            row("Slaapdoel en bedtijd-seintje", if (store.sleepGoalMin == 0) "Uit" else "${Dialogs.minutes(store.sleepGoalMin)} · seintje 15 min voor bedtijd", ui.bubble("bedtime", Pal.ACCENT)) {
                Dialogs.choose(this@MainActivity, "Slaapdoel", listOf("Uit" to 0) + listOf(360, 390, 420, 450, 480, 510, 540).map { Dialogs.minutes(it) to it }, store.sleepGoalMin) {
                    store.sleepGoalMin = it; Scheduler.scheduleAll(this@MainActivity); showTab(SETTINGS, true)
                }
            }
            row("'Al wakker?'-melding", if (store.earlyNoticeMin == 0) "Uit" else "${Dialogs.minutes(store.earlyNoticeMin)} voor je wekker, met 'Nu uitzetten'", ui.bubble("notifications", Pal.ACCENT)) {
                Dialogs.choose(this@MainActivity, "Melding vooraf", listOf("Uit" to 0, "15 min" to 15, "30 min" to 30, "1 u" to 60, "2 u" to 120), store.earlyNoticeMin) {
                    store.earlyNoticeMin = it; Scheduler.scheduleAll(this@MainActivity); showTab(SETTINGS, true)
                }
            }
            row("Standaard uitzet-opdracht", Challenge.label(store.defChallenge), ui.bubble("calculate", Pal.ACCENT)) {
                Dialogs.choose(this@MainActivity, "Uitzet-opdracht", Challenge.KINDS.map { Challenge.label(it) to it }, store.defChallenge) { store.defChallenge = it; showTab(SETTINGS, true) }
            }
        }

        ui.section(c, "Tijdens het rinkelen")
        ui.card(c) {
            switch("Volledige wekker tijdens een telefoongesprek", "Speelt luid via de luidspreker, zoals Sleep. Uit: een zachte pieptoon in je oor", { store.fullDuringCall }) { store.fullDuringCall = it }
            switch("Ingedrukt houden om uit te zetten", "Zo zet je hem niet half slapend per ongeluk uit", { store.holdToDismiss }) { store.holdToDismiss = it }
            row("Vanzelf snoozen na", Dialogs.minutes(store.autoSnoozeMin), ui.bubble("update", Pal.ACCENT)) {
                Dialogs.choose(this@MainActivity, "Vanzelf snoozen na", listOf(3, 5, 10, 15, 20, 30).map { Dialogs.minutes(it) to it }, store.autoSnoozeMin) { store.autoSnoozeMin = it; showTab(SETTINGS, true) }
            }
        }

        ui.section(c, "Home Assistant", "Voor lampen die langzaam aangaan voor je wekker.")
        ui.card(c) {
            row("Adres", store.haUrl.ifBlank { "Niet ingesteld, bv. home.doxima.be" }, ui.bubble("link", if (store.haUrl.isBlank()) Pal.WARN else Pal.ACCENT)) {
                Dialogs.text(this@MainActivity, "Home Assistant-adres", store.haUrl, "home.doxima.be", uri = true) { store.haUrl = it; showTab(SETTINGS, true) }
            }
            row("Toegangstoken", if (store.haConfigured || store.haToken.isNotBlank()) "Versleuteld opgeslagen" else "Niet ingesteld", ui.bubble("key", if (store.haToken.isBlank()) Pal.WARN else Pal.ACCENT)) {
                Dialogs.text(this@MainActivity, "Long-lived access token", "", "Plak de token", secret = true) { store.haToken = it; showTab(SETTINGS, true) }
            }
            info("Maak de token in Home Assistant: je profiel → Beveiliging → Langdurige toegangstokens. Je kunt dezelfde token als bij Doxa gebruiken, of een aparte.", "info")
            buttons("Verbinding testen" to { testHa() })
        }

        ui.section(c, "Over")
        ui.card(c) {
            val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
            info("Aurora $v\nGeen account, geen reclame, geen trackers. Praat alleen met je eigen Home Assistant, en enkel als je lampen gebruikt.", "wb_twilight", Pal.ACCENT)
        }
    }

    private fun testHa() {
        if (store.haUrl.isBlank() || store.haToken.isBlank()) { Toast.makeText(this, "Vul eerst het adres en de token in.", Toast.LENGTH_SHORT).show(); return }
        Toast.makeText(this, "Verbinden…", Toast.LENGTH_SHORT).show()
        Thread {
            val (lights, err) = Lights.list(store.haUrl, store.haToken)
            if (err == null) store.lightNames = lights.associate { it.id to it.name }
            runOnUiThread {
                AlertDialog.Builder(this, Dialogs.theme())
                    .setTitle(if (err == null) "Verbonden" else "Werkt nog niet")
                    .setMessage(err ?: if (lights.isEmpty()) "Verbonden, maar Home Assistant heeft geen lampen." else "${lights.size} lampen gevonden: " + lights.joinToString { it.name })
                    .setPositiveButton("OK", null).show()
            }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        showTab(tab, keepScroll = true)
    }
}

/** Thin rounded progress line. */
class ProgressLine(ctx: android.content.Context, private val ui: Ui) : View(ctx) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Pal.CARD_HI }
    private val fg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Pal.ACCENT }
    override fun onDraw(c: android.graphics.Canvas) {
        val r = height / 2f
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, bg)
        if (fraction > 0f) c.drawRoundRect(0f, 0f, maxOf(height.toFloat(), width * fraction), height.toFloat(), r, r, fg)
    }
}
