package dev.aurora.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import dev.aurora.alarm.Scheduler

/** Small dialogs shared by the screens. */
object Dialogs {
    fun theme() = android.R.style.Theme_DeviceDefault_Dialog_Alert

    fun <T> choose(a: Activity, title: String, options: List<Pair<String, T>>, current: T, pick: (T) -> Unit) {
        val idx = options.indexOfFirst { it.second == current }
        AlertDialog.Builder(a, theme()).setTitle(title)
            .setSingleChoiceItems(options.map { it.first }.toTypedArray(), idx) { d, i -> pick(options[i].second); d.dismiss() }
            .setNegativeButton("Annuleren", null).show()
    }

    fun <T> chooseMany(a: Activity, title: String, options: List<Pair<String, T>>, current: Set<T>, pick: (List<T>) -> Unit) {
        val checked = BooleanArray(options.size) { options[it].second in current }
        AlertDialog.Builder(a, theme()).setTitle(title)
            .setMultiChoiceItems(options.map { it.first }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("OK") { _, _ -> pick(options.filterIndexed { i, _ -> checked[i] }.map { it.second }) }
            .setNegativeButton("Annuleren", null).show()
    }

    fun text(a: Activity, title: String, value: String, hint: String, secret: Boolean = false, uri: Boolean = false, save: (String) -> Unit) {
        val ui = Ui(a)
        val e = EditText(a).apply {
            setText(value); this.hint = hint; setSingleLine()
            setTextColor(Pal.TEXT); setHintTextColor(Pal.SUB)
            inputType = when {
                secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                uri -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            setSelection(text.length)
        }
        AlertDialog.Builder(a, theme()).setTitle(title)
            .setView(FrameLayout(a).apply { setPadding(ui.dp(22), ui.dp(8), ui.dp(22), 0); addView(e) })
            .setPositiveButton("Opslaan") { _, _ -> save(e.text.toString()) }
            .setNegativeButton("Annuleren", null).show()
    }

    fun confirm(a: Activity, title: String, msg: String, yes: String, action: () -> Unit) {
        AlertDialog.Builder(a, theme()).setTitle(title).setMessage(msg)
            .setPositiveButton(yes) { _, _ -> action() }.setNegativeButton("Annuleren", null).show()
    }

    fun minutes(m: Int) = if (m < 60) "$m min" else if (m % 60 == 0) "${m / 60} u" else "${m / 60} u ${m % 60} min"
    fun seconds(s: Int) = if (s < 60) "$s s" else if (s % 60 == 0) "${s / 60} min" else "${s / 60} min ${s % 60} s"
}

/** What Android must allow so an alarm can't silently fail. */
object Setup {
    data class Item(val title: String, val why: String, val ok: Boolean, val fix: (Activity) -> Unit)

    fun items(ctx: Context): List<Item> {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val pm = ctx.getSystemService(PowerManager::class.java)
        val pkg = Uri.parse("package:${ctx.packageName}")
        return listOf(
            Item("Meldingen", "Nodig voor het belscherm, de wakker-check en timers",
                Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                if (Build.VERSION.SDK_INT >= 33) it.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
            },
            Item("Belscherm op vergrendelscherm", "Zonder dit zie je enkel een melding als je wekker afgaat",
                Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()) {
                open(it, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg))
            },
            Item("Exacte wekkers", "Zodat je wekker op de minuut afgaat",
                Scheduler.canExact(ctx)) { open(it, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg)) },
            Item("Batterijbeperking uit", "Samsung legt apps soms in diepe slaap. Dan kan een wekker te laat komen",
                pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                @Suppress("BatteryLife")
                open(it, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg))
            },
        )
    }

    fun allOk(ctx: Context) = items(ctx).all { it.ok }

    fun open(a: Activity, i: Intent) {
        try { a.startActivity(i) } catch (e: Exception) {
            try { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}"))) }
            catch (e2: Exception) { Toast.makeText(a, "Dit scherm bestaat niet op je telefoon.", Toast.LENGTH_SHORT).show() }
        }
    }
}
