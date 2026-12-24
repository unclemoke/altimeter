package org.steamgauge.baro

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.*
import android.widget.*

/** Small helpers so every screen follows the day or night colours. */
object Ui {
    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun insets(v: View, extra: Int = 0) = v.setOnApplyWindowInsetsListener { x, i ->
        if (Build.VERSION.SDK_INT >= 30) {
            val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            x.setPadding(s.left + extra, s.top + extra, s.right + extra, s.bottom + extra)
        } else @Suppress("DEPRECATION") x.setPadding(i.systemWindowInsetLeft + extra, i.systemWindowInsetTop + extra,
            i.systemWindowInsetRight + extra, i.systemWindowInsetBottom + extra)
        i
    }

    /** At night the phone's own bright status and navigation bars are hidden too; swipe from the edge to see them. */
    fun dress(a: Activity, root: View) {
        root.setBackgroundColor(Palette.current.bg)
        if (Build.VERSION.SDK_INT < 30) @Suppress("DEPRECATION") {
            a.window.decorView.systemUiVisibility = if (!State.night) 0 else View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        } else a.window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (State.night) hide(WindowInsets.Type.systemBars()) else show(WindowInsets.Type.systemBars())
        }
    }
    fun box(c: Context, fill: Int, edge: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(c, 8).toFloat(); setStroke(dp(c, 1), edge) }

    fun label(c: Context, s: String, size: Float = 14f, color: Int = Palette.current.mark) =
        TextView(c).apply { text = s; textSize = size; setTextColor(color); typeface = Painter.bold }

    fun button(c: Context, s: String, color: Int = Palette.current.mark, click: () -> Unit) = label(c, s, 15f, color).apply {
        gravity = Gravity.CENTER; minHeight = dp(c, 48); setPadding(dp(c, 4), 0, dp(c, 4), 0)
        background = box(c, Palette.current.panel, Palette.current.bezelHi); isClickable = true; setOnClickListener { click() }
    }
    fun row(c: Context, vararg v: View) = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        v.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4)) }) }
    }
    fun spinner(c: Context, items: List<String>, selected: Int, pick: (Int) -> Unit) = Spinner(c, Spinner.MODE_DROPDOWN).apply {
        val pal = Palette.current
        adapter = object : ArrayAdapter<String>(c, android.R.layout.simple_spinner_item, items) {
            private fun style(v: View) = v.apply { (this as TextView).apply {
                setTextColor(pal.mark); textSize = 15f; typeface = Painter.bold; minHeight = dp(c, 46); gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(c, 12), 0, dp(c, 12), 0) } }
            override fun getView(i: Int, v: View?, p: ViewGroup) = style(super.getView(i, v, p))
            override fun getDropDownView(i: Int, v: View?, p: ViewGroup) = style(super.getView(i, v, p))
        }
        background = box(c, pal.panel, pal.bezelHi); setPadding(0, 0, 0, 0); setPopupBackgroundDrawable(box(c, pal.panel, pal.bezelHi))
        if (items.isNotEmpty()) setSelection(selected, false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) = pick(i)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }
}
