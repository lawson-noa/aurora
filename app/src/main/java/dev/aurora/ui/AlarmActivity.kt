package dev.aurora.ui

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import dev.aurora.alarm.Alarm
import dev.aurora.alarm.Challenge
import dev.aurora.alarm.LightService
import dev.aurora.alarm.Lights
import dev.aurora.alarm.RingService
import dev.aurora.alarm.Schedule
import dev.aurora.alarm.Scheduler
import dev.aurora.alarm.Store
import java.time.DayOfWeek
import java.time.ZonedDateTime

/** Create or edit one alarm. */
class AlarmActivity : Activity() {
    companion object {
        const val EXTRA_ID = "id"
        private const val REQ_SOUND = 4
    }

    private lateinit var ui: Ui
    private lateinit var store: Store
    private lateinit var content: LinearLayout
    private lateinit var a: Alarm
    private var isNew = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        store = Store.of(this)
        val id = intent.getIntExtra(EXTRA_ID, -1)
        val existing = if (id >= 0) store.alarm(id) else null
        isNew = existing == null
        a = savedInstanceState?.getString("alarm")?.let { Alarm.listFromJson(it).firstOrNull() } ?: existing ?: store.newAlarm()

        val root = ui.vertical().apply { setBackgroundColor(Pal.BG) }
        val bar = ui.horizontal().apply { setPadding(ui.dp(6), ui.dp(8), ui.dp(12), ui.dp(4)) }
        bar.addView(FrameLayout(this).apply {
            addView(ui.icon("close", Pal.TEXT, 24), FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER))
            background = ui.ripple(null, 22); setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))
        bar.addView(ui.text(if (isNew) "Nieuwe wekker" else "Wekker", 20f, Pal.TEXT, bold = true), ui.lp(0, weight = 1f).apply { marginStart = ui.dp(6) })
        bar.addView(ui.pill("Opslaan", filled = true) { save() })
        root.addView(bar)

        val scroll = ScrollView(this)
        content = ui.vertical().apply { setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(32)) }
        scroll.addView(content)
        root.addView(scroll, ui.lp(h = 0, weight = 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(0, b.top, 0, b.bottom); insets
        }
        setContentView(root)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("alarm", Alarm.listToJson(listOf(a)))
    }

    private fun set(n: Alarm) { a = n; render() }

    private fun render() {
        ui.clearBinders()
        content.removeAllViews()
        val c = content

        // Time
        val time = ui.text(a.timeText, 76f, Pal.TEXT).apply {
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            setPadding(0, ui.dp(10), 0, 0)
            background = ui.ripple(null, 20)
            setOnClickListener {
                TimePickerDialog(this@AlarmActivity, Dialogs.theme(), { _, h, m -> set(a.copy(hour = h, minute = m, skipUntil = 0)) }, a.hour, a.minute, true).show()
            }
        }
        c.addView(time, ui.lp())
        val until = ui.text("", 14f, Pal.SUB).apply { gravity = Gravity.CENTER }
        c.addView(until, ui.lp().apply { bottomMargin = ui.dp(14) })
        Schedule.next(a.copy(enabled = true), ZonedDateTime.now())?.let {
            until.text = "Gaat " + Schedule.dayWord(it, ZonedDateTime.now()) + " af, " + Schedule.until(System.currentTimeMillis(), it.toInstant().toEpochMilli())
        }

        // Days
        val days = ui.horizontal().apply { gravity = Gravity.CENTER }
        for (d in DayOfWeek.values()) {
            val on = Schedule.isOn(a.days, d)
            days.addView(ui.text(Schedule.short(d).take(2), 14f, if (on) 0xFF2A1A00.toInt() else Pal.TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                background = ui.ripple(ui.rounded(if (on) Pal.ACCENT else Pal.CARD_HI, 22), 22)
                setOnClickListener { set(a.copy(days = a.days xor (1 shl (d.value - 1)), skipUntil = 0)) }
            }, LinearLayout.LayoutParams(0, ui.dp(42), 1f).apply { marginEnd = if (d != DayOfWeek.SUNDAY) ui.dp(6) else 0 })
        }
        c.addView(days, ui.lp())
        val quick = ui.horizontal().apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(10), 0, 0) }
        listOf("Eenmalig" to 0, "Werkdagen" to 0x1F, "Weekend" to 0x60, "Elke dag" to 0x7F).forEach { (l, v) ->
            quick.addView(ui.chip(l, a.days == v) { set(a.copy(days = v, skipUntil = 0)) }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ui.dp(6) })
        }
        c.addView(quick, ui.lp())

        ui.section(c, "Wekker")
        ui.card(c) {
            row("Naam", a.label.ifBlank { "Geen" }, ui.bubble("label", Pal.ACCENT)) {
                Dialogs.text(this@AlarmActivity, "Naam", a.label, "Bv. School, Werk, Training") { set(a.copy(label = it.trim())) }
            }
            row("Geluid", when (a.sound) { "" -> "Standaard wekkergeluid"; "silent" -> "Stil (enkel licht en trillen)"; else -> a.soundName.ifBlank { "Eigen geluid" } },
                ui.bubble("music_note", Pal.ACCENT)) { pickSound() }
            row("Volume", if (a.volumePct == 0) "Zoals je telefoon nu staat" else "${a.volumePct}% (zet je wekkervolume hier tijdelijk op)", ui.bubble("volume_up", Pal.ACCENT)) {
                Dialogs.choose(this@AlarmActivity, "Volume", listOf("Zoals je telefoon" to 0) + listOf(50, 60, 70, 80, 85, 90, 100).map { "$it%" to it }, a.volumePct) { set(a.copy(volumePct = it)) }
            }
            row("Volume langzaam opbouwen", if (a.rampSec == 0) "Uit: meteen vol" else "Van zacht naar vol in ${Dialogs.seconds(a.rampSec)}", ui.bubble("tune", Pal.ACCENT)) {
                Dialogs.choose(this@AlarmActivity, "Volume opbouwen", listOf("Uit" to 0, "30 s" to 30, "1 min" to 60, "2 min" to 120, "3 min" to 180, "5 min" to 300), a.rampSec) { set(a.copy(rampSec = it)) }
            }
            switch("Trillen", null, { a.vibrate }) { a = a.copy(vibrate = it) }
            if (a.repeating) switch("Feestdagen overslaan", "Stil op Belgische feestdagen (Paasmaandag, 1 mei, 21 juli…)", { a.skipHolidays }) { set(a.copy(skipHolidays = it)) }
            switch("'Al wakker?'-melding", "Vooraf een melding met 'Nu uitzetten'", { a.earlyNotice }) { a = a.copy(earlyNotice = it) }
            row("Snooze", Dialogs.minutes(a.snoozeMin) + if (a.maxSnoozes > 0) " · max ${a.maxSnoozes}×" else " · onbeperkt", ui.bubble("snooze", Pal.ACCENT)) {
                Dialogs.choose(this@AlarmActivity, "Snooze-tijd", listOf(1, 3, 5, 9, 10, 15, 20, 30).map { Dialogs.minutes(it) to it }, a.snoozeMin) { m ->
                    Dialogs.choose(this@AlarmActivity, "Hoe vaak?", listOf("Onbeperkt" to 0, "1 keer" to 1, "2 keer" to 2, "3 keer" to 3, "5 keer" to 5), a.maxSnoozes) {
                        set(a.copy(snoozeMin = m, maxSnoozes = it))
                    }
                }
            }
        }

        ui.section(c, "Uitzetten", "Een kleine opdracht voor je de wekker kunt uitzetten. Het geluid wordt zachter zolang je bezig bent. Snoozen blijft gewoon kunnen.")
        ui.card(c) {
            row("Opdracht", Challenge.label(a.challenge), ui.bubble("calculate", if (a.challenge != "none") Pal.ACCENT else Pal.SUB)) {
                Dialogs.choose(this@AlarmActivity, "Opdracht", Challenge.KINDS.map { Challenge.label(it) to it }, a.challenge) { set(a.copy(challenge = it)) }
            }
            if (a.challenge != "none") {
                row("Moeilijkheid", listOf("Makkelijk", "Normaal", "Pittig")[a.challengeLevel - 1], ui.bubble("tune", Pal.ACCENT)) {
                    Dialogs.choose(this@AlarmActivity, "Moeilijkheid", listOf("Makkelijk" to 1, "Normaal" to 2, "Pittig" to 3), a.challengeLevel) { set(a.copy(challengeLevel = it)) }
                }
                if (a.challenge != "type") row("Hoeveel", when (a.challenge) {
                    "math" -> "${a.challengeCount} sommen"
                    "shake" -> "${Challenge.shakes(a.challengeLevel, a.challengeCount)} keer schudden"
                    else -> "${Challenge.taps(a.challengeLevel, a.challengeCount)} bollen"
                }, ui.bubble("repeat", Pal.ACCENT)) {
                    Dialogs.choose(this@AlarmActivity, "Hoeveel", listOf(1, 2, 3, 4, 5, 7, 10).map { "${it}×" to it }, a.challengeCount) { set(a.copy(challengeCount = it)) }
                }
            }
        }

        ui.section(c, "Zonsopgang", "Je scherm kleurt van nacht naar daglicht en wordt steeds feller, zodat je zacht wakker wordt.")
        ui.card(c) {
            row("Zonsopgang op je scherm", if (a.sunriseMin == 0) "Uit" else "Begint ${Dialogs.minutes(a.sunriseMin)} voor de wekker", ui.bubble("wb_twilight", if (a.sunriseMin > 0) Pal.ACCENT else Pal.SUB)) {
                Dialogs.choose(this@AlarmActivity, "Zonsopgang", listOf("Uit" to 0, "5 min" to 5, "10 min" to 10, "15 min" to 15, "20 min" to 20, "30 min" to 30, "45 min" to 45), a.sunriseMin) { set(a.copy(sunriseMin = it)) }
            }
            switch("Zaklamp mee laten opkomen", if (a.sunriseMin > 0) "Van zwak naar fel tijdens de zonsopgang. Leg je telefoon met de camera naar boven." else "Van zwak naar fel terwijl de wekker afgaat", { a.torch }) { set(a.copy(torch = it)) }
        }

        ui.section(c, "Slimme lampen", "Via je Home Assistant: je lampen gaan langzaam aan voor je wekker.")
        ui.card(c) {
            if (!store.haConfigured) {
                info("Stel eerst Home Assistant in (Instellingen → Home Assistant).", "lightbulb")
                buttons("Naar instellingen" to { startActivity(Intent(this@AlarmActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.SETTINGS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)) })
            } else {
                switch("Lampen aan voor de wekker", null, { a.lights }) { set(a.copy(lights = it)) }
                if (a.lights) {
                    val names = store.lightNames
                    row("Welke lampen", if (a.lightsEntities.isEmpty()) "Kies lampen" else a.lightsEntities.joinToString { names[it] ?: it.removePrefix("light.") },
                        ui.bubble("lightbulb", if (a.lightsEntities.isEmpty()) Pal.WARN else Pal.ACCENT)) { pickLights() }
                    row("Helderheid", "${a.lightsPct}%", ui.bubble("light_mode", Pal.ACCENT)) {
                        Dialogs.choose(this@AlarmActivity, "Helderheid", listOf(5, 10, 15, 20, 30, 40, 50, 60, 70, 80, 100).map { "$it%" to it }, a.lightsPct) { set(a.copy(lightsPct = it)) }
                    }
                    row("Begint", "${Dialogs.minutes(a.lightsMin)} voor de wekker, van 1% naar ${a.lightsPct}%", ui.bubble("schedule", Pal.ACCENT)) {
                        Dialogs.choose(this@AlarmActivity, "Lampen beginnen", listOf(1, 5, 10, 15, 20, 30, 45, 60).map { Dialogs.minutes(it) + " vooraf" to it }, a.lightsMin) { set(a.copy(lightsMin = it)) }
                    }
                    if (store.lightsStatus.isNotBlank()) info("Laatste keer: " + store.lightsStatus, "info")
                    buttons("Test: zonsopgang in 1 minuut" to { testLights() })
                }
            }
        }

        ui.section(c, "Wakker-check", "Sta je op met je telefoon bij je, dan vervalt de check vanzelf. Anders vraagt Aurora of je wakker bent. Reageer je niet, dan gaat je wekker opnieuw af.")
        ui.card(c) {
            switch("Ben je echt wakker?", null, { a.awake }) { set(a.copy(awake = it)) }
            if (a.awake) {
                row("Vraag na", Dialogs.minutes(a.awakeAfterMin) + " na het uitzetten", ui.bubble("verified", Pal.ACCENT)) {
                    Dialogs.choose(this@AlarmActivity, "Vraag na", listOf(1, 2, 3, 5, 10, 15, 20, 30).map { Dialogs.minutes(it) to it }, a.awakeAfterMin) { set(a.copy(awakeAfterMin = it)) }
                }
                row("Tijd om te antwoorden", Dialogs.seconds(a.awakeTimeoutSec), ui.bubble("schedule", Pal.ACCENT)) {
                    Dialogs.choose(this@AlarmActivity, "Tijd om te antwoorden", listOf(20, 30, 60, 90, 120, 180).map { Dialogs.seconds(it) to it }, a.awakeTimeoutSec) { set(a.copy(awakeTimeoutSec = it)) }
                }
            }
        }

        ui.section(c, "Uitproberen")
        ui.card(c) {
            info("Laat de wekker nu afgaan om geluid, licht en knoppen te testen. Een test start geen wakker-check.", "play_arrow")
            buttons("Test wekker" to { RingService.preview(this@AlarmActivity, a.copy(sunriseMin = 0)) })
        }

        if (!isNew) {
            c.addView(ui.pill("Wekker verwijderen") {
                Dialogs.confirm(this, "Wekker verwijderen?", "${a.timeText} ${a.label}".trim(), "Verwijderen") {
                    store.delete(a.id); Scheduler.cancelAll(this, a.id); finish()
                }
            }.apply { setTextColor(Pal.BAD); background = ui.ripple(ui.rounded(Pal.BAD.alpha(0x1F), 14), 14) }, ui.lp().apply { topMargin = ui.dp(8) })
        }
    }

    private fun save() {
        val n = a.copy(enabled = true)
        store.save(n)
        Scheduler.schedule(this, n)
        Schedule.next(n, ZonedDateTime.now())?.let {
            Toast.makeText(this, "Wekker gaat " + Schedule.until(System.currentTimeMillis(), it.toInstant().toEpochMilli()), Toast.LENGTH_SHORT).show()
        }
        if (!Setup.allOk(this)) Toast.makeText(this, "Let op: geef Aurora de laatste rechten in Instellingen.", Toast.LENGTH_LONG).show()
        finish()
    }

    private fun pickSound() {
        val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Wekkergeluid")
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, when (a.sound) { "" -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM); "silent" -> null; else -> Uri.parse(a.sound) })
        try { startActivityForResult(i, REQ_SOUND) } catch (e: Exception) { Toast.makeText(this, "Geen geluidskiezer gevonden.", Toast.LENGTH_SHORT).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SOUND || resultCode != RESULT_OK) return
        @Suppress("DEPRECATION")
        val uri = data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        val def = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        a = when {
            uri == null -> a.copy(sound = "silent", soundName = "")
            uri == def -> a.copy(sound = "", soundName = "")
            else -> a.copy(sound = uri.toString(), soundName = try { RingtoneManager.getRingtone(this, uri)?.getTitle(this) ?: "" } catch (e: Exception) { "" })
        }
        render()
    }

    private fun pickLights() {
        Toast.makeText(this, "Lampen ophalen…", Toast.LENGTH_SHORT).show()
        Thread {
            val (lights, err) = Lights.list(store.haUrl, store.haToken)
            if (err == null) store.lightNames = lights.associate { it.id to it.name }
            runOnUiThread {
                if (err != null) { Toast.makeText(this, err, Toast.LENGTH_LONG).show(); return@runOnUiThread }
                if (lights.isEmpty()) { Toast.makeText(this, "Home Assistant heeft geen lampen.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                Dialogs.chooseMany(this, "Welke lampen", lights.map { it.name to it.id }, a.lightsEntities.toSet()) { set(a.copy(lightsEntities = it)) }
            }
        }.start()
    }

    private fun testLights() {
        if (a.lightsEntities.isEmpty()) { Toast.makeText(this, "Kies eerst lampen.", Toast.LENGTH_SHORT).show(); return }
        LightService.test(this, a, 60)
        Toast.makeText(this, "Je lampen gaan nu in 1 minuut van 1% naar ${a.lightsPct}%. Volg het in je meldingen.", Toast.LENGTH_LONG).show()
    }
}
