package dev.aurora.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

object Pal {
    const val BG = 0xFF0C0D10.toInt()
    const val CARD = 0xFF16171C.toInt()
    const val CARD_HI = 0xFF1F2027.toInt()
    const val TEXT = 0xFFF2F3F6.toInt()
    const val SUB = 0xFF9A9DA8.toInt()
    const val DIVIDER = 0x12FFFFFF
    const val ACCENT = 0xFFFFA26B.toInt()   // sunrise
    const val GOOD = 0xFF5BD68A.toInt()
    const val WARN = 0xFFFFB454.toInt()
    const val BAD = 0xFFFF6B6B.toInt()

    fun score(s: Int) = when {
        s >= 80 -> GOOD
        s >= 50 -> WARN
        else -> BAD
    }
}

fun Int.alpha(a: Int): Int = (this and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

/** Small building kit for the screens: cards with rows, pills, chips. */
class Ui(val a: Activity) {
    private val density = a.resources.displayMetrics.density
    fun dp(v: Int) = (v * density).toInt()
    fun dpf(v: Float) = v * density

    private val binders = ArrayList<() -> Unit>()
    fun bind(f: () -> Unit) { binders += f; f() }
    fun refresh() = binders.toList().forEach { it() }
    fun clearBinders() = binders.clear()

    fun text(s: CharSequence, sizeSp: Float = 15f, color: Int = Pal.TEXT, bold: Boolean = false): TextView =
        TextView(a).apply {
            text = s; textSize = sizeSp; setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(0f, 1.12f)
        }

    fun vertical() = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    fun horizontal() = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dpf(radiusDp.toFloat()) }

    fun ripple(content: Drawable?, radiusDp: Int = 0): RippleDrawable {
        val mask: Drawable = if (radiusDp > 0) rounded(Color.WHITE, radiusDp) else ColorDrawable(Color.WHITE)
        return RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), content, mask)
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight)

    fun icon(name: String, color: Int, sizeDp: Int = 22): ImageView = ImageView(a).apply {
        setImageDrawable(Icons.drawable(name, color, dp(sizeDp)))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** Icon in a soft rounded square. */
    fun bubble(name: String, color: Int, sizeDp: Int = 38): FrameLayout = FrameLayout(a).apply {
        background = rounded(color.alpha(0x26), 12)
        addView(icon(name, color, 20), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    fun section(parent: LinearLayout, title: String, subtitle: String? = null) {
        parent.addView(text(title.uppercase(), 12.5f, Pal.SUB, bold = true).apply { letterSpacing = 0.08f },
            lp().apply { setMargins(dp(8), dp(22), dp(8), dp(if (subtitle == null) 8 else 2)) })
        if (subtitle != null) parent.addView(text(subtitle, 13f, Pal.SUB), lp().apply { setMargins(dp(8), 0, dp(8), dp(10)) })
    }

    fun card(parent: LinearLayout, build: Card.() -> Unit): LinearLayout {
        val box = vertical().apply { background = rounded(Pal.CARD, 22); clipToOutline = true }
        parent.addView(box, lp().apply { setMargins(0, 0, 0, dp(12)) })
        Card(box).build()
        return box
    }

    inner class Card(val box: LinearLayout) {
        private var count = 0

        fun add(v: View): View {
            if (count > 0) box.addView(View(a).apply { setBackgroundColor(Pal.DIVIDER) }, lp(h = 1).apply { setMargins(dp(18), 0, dp(18), 0) })
            box.addView(v, lp()); count++
            return v
        }

        /** Generic row: optional leading view, title, summary and trailing view. */
        fun row(title: CharSequence, summary: CharSequence? = null, leading: View? = null, trailing: View? = null, onClick: (() -> Unit)? = null): View {
            val row = horizontal().apply { setPadding(dp(18), dp(13), dp(16), dp(13)); minimumHeight = dp(56) }
            if (leading != null) {
                row.addView(leading, (leading.layoutParams as? LinearLayout.LayoutParams ?: lp(ViewGroup.LayoutParams.WRAP_CONTENT)).apply { marginEnd = dp(14) })
            }
            val texts = vertical()
            texts.addView(text(title, 15.5f, Pal.TEXT, bold = true))
            if (!summary.isNullOrEmpty()) texts.addView(text(summary, 13.5f, Pal.SUB))
            row.addView(texts, lp(0, weight = 1f))
            if (trailing != null) row.addView(trailing)
            if (onClick != null) {
                if (trailing == null) row.addView(icon("chevron_right", Pal.SUB, 20))
                row.background = ripple(null)
                row.setOnClickListener { onClick() }
            }
            return add(row)
        }

        fun switch(title: String, summary: String?, get: () -> Boolean, set: (Boolean) -> Unit): View {
            val sw = Switch(a).apply {
                isChecked = get()
                thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Color.WHITE, 0xFFBDBDC6.toInt()))
                trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Pal.ACCENT, 0xFF3A3A44.toInt()))
                setOnCheckedChangeListener { _, v -> set(v) }
            }
            val v = row(title, summary, trailing = sw)
            v.background = ripple(null)
            v.setOnClickListener { sw.toggle() }
            return v
        }

        fun info(s: CharSequence, iconName: String = "info", color: Int = Pal.SUB): View {
            val row = horizontal().apply { setPadding(dp(18), dp(14), dp(18), dp(14)); gravity = Gravity.TOP }
            row.addView(icon(iconName, color, 18), LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(12); topMargin = dp(2) })
            row.addView(text(s, 13.5f, Pal.SUB), lp(0, weight = 1f))
            return add(row)
        }

        fun buttons(vararg items: Pair<String, () -> Unit>): View {
            val row = horizontal().apply { setPadding(dp(14), dp(12), dp(14), dp(12)) }
            items.forEachIndexed { i, (label, click) ->
                row.addView(pill(label, onClick = click), lp(0, weight = 1f).apply { if (i > 0) marginStart = dp(8) })
            }
            return add(row)
        }

        fun custom(v: View) = add(v)
    }

    fun pill(label: String, filled: Boolean = false, onClick: () -> Unit): TextView =
        text(label, 14f, if (filled) 0xFF2A1A00.toInt() else Pal.ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = ripple(rounded(if (filled) Pal.ACCENT else Pal.ACCENT.alpha(0x1F), 14), 14)
            setOnClickListener { onClick() }
        }

    /** Small rounded label, e.g. a risk score. */
    fun badge(label: String, color: Int): TextView = text(label, 13f, color, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = rounded(color.alpha(0x26), 10)
        minWidth = dp(40)
    }

    /** Filter chip that can be on or off. */
    fun chip(label: String, on: Boolean, onClick: () -> Unit): TextView = text(label, 13.5f, if (on) 0xFF2A1A00.toInt() else Pal.TEXT, bold = true).apply {
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = ripple(rounded(if (on) Pal.ACCENT else Pal.CARD_HI, 18), 18)
        setOnClickListener { onClick() }
    }
}

