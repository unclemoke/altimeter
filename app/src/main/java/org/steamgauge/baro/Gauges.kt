package org.steamgauge.baro

import android.content.Context
import android.graphics.*
import android.view.*
import kotlin.math.*

/** A dial with a cached background and a needle that glides to its target. */
abstract class GaugeView(c: Context) : View(c) {
    private var dial: Bitmap? = null
    private var key: Any? = null
    private var shown = 0.0
    var target = 0.0
        set(v) { field = v; postInvalidateOnAnimation() }
    private var lastFrame = 0L
    protected val r get() = min(width, height) / 2f * 0.985f

    abstract fun dialKey(): Any
    abstract fun drawDial(c: Canvas)
    abstract fun drawMoving(c: Canvas, v: Double)
    /** Changes smaller than this are not worth another frame. */
    abstract val epsilon: Double

    override fun onDraw(c: Canvas) {
        if (width == 0 || height == 0) return
        val k = listOf(width, height, dialKey())
        if (k != key) {
            dial = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { drawDial(Canvas(it)) }; key = k
        }
        c.drawBitmap(dial!!, 0f, 0f, null)
        val now = System.nanoTime(); val dt = min(0.05, (now - lastFrame) / 1e9); lastFrame = now
        val d = target - shown
        if (abs(d) > epsilon) { shown += d * (1 - exp(-dt * 7)); postInvalidateOnAnimation() } else shown = target
        drawMoving(c, shown)
    }
}

class BaroGauge(c: Context) : GaugeView(c) {
    override val epsilon = 0.00002
    init {
        contentDescription = "Barometer. Tap to change units, long-press for atmospheres."
        setOnClickListener { State.baroUnit = (State.baroUnit + 1) % Painter.UNITS.size }
        setOnLongClickListener { State.baroUnit = 0; true }
    }
    private val unit get() = Painter.UNITS[State.baroUnit]
    override fun dialKey() = listOf(State.baroUnit, State.night)
    override fun drawDial(c: Canvas) = Painter.baroDial(c, width / 2f, height / 2f, r, Palette.current, unit)
    override fun drawMoving(c: Canvas, v: Double) = Painter.baroMoving(c, width / 2f, height / 2f, r, Palette.current, unit, v)
}

class AltGauge(c: Context, private val onQnh: () -> Unit) : GaugeView(c) {
    override val epsilon = 0.2
    init { contentDescription = "Altimeter. Tap the setting window to change QNH." }
    override fun dialKey() = State.night
    override fun drawDial(c: Canvas) = Painter.altDial(c, width / 2f, height / 2f, r, Palette.current)
    /** Figure for the drum, already steadied; it rolls to each new value. */
    var digits = 0.0
        set(v) { if (v != field) { field = v; postInvalidateOnAnimation() } }
    private var rolled = 0.0
    private var lastRoll = 0L
    override fun drawMoving(c: Canvas, v: Double) {
        val now = System.nanoTime(); val dt = min(0.05, (now - lastRoll) / 1e9); lastRoll = now
        if (abs(digits - rolled) > 0.1) { rolled += (digits - rolled) * (1 - exp(-dt * 6)); postInvalidateOnAnimation() } else rolled = digits
        Painter.altMoving(c, width / 2f, height / 2f, r, Palette.current, v, rolled, State.qnh, State.qnhTag)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = (e.x - width / 2f) / r; val y = (e.y - height / 2f) / r
        val hit = x in Painter.WIN_L - 0.1f..0.95f && abs(y) < 0.2f
        if (e.action == MotionEvent.ACTION_UP && hit) performClick()
        return hit
    }
    override fun performClick(): Boolean { super.performClick(); onQnh(); return true }
}

/** Round bezel button with a drawn icon. */
class IconButton(c: Context, label: String, private val icon: (Canvas, Float, Float, Float, Palette) -> Unit) : View(c) {
    init { contentDescription = label; isClickable = true }
    override fun onDraw(c: Canvas) {
        val pal = Palette.current; val cx = width / 2f; val cy = height / 2f; val r = min(cx, cy) * 0.94f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = pal.bezelHi; c.drawCircle(cx, cy, r, p)
        p.color = if (isPressed) pal.bezelLo else pal.panel; c.drawCircle(cx, cy, r * 0.92f, p)
        icon(c, cx, cy, r, pal)
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
}

object Icons {
    private fun stroke(c: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c; style = Paint.Style.STROKE; strokeWidth = w; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private fun fill(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c }

    fun theme(c: Canvas, x: Float, y: Float, r: Float, p: Palette) {
        val cy = y - r * 0.18f; val s = r * 0.26f
        fun sun() {
            c.drawCircle(x, cy, s * 0.75f, fill(p.mark))
            for (i in 0 until 8) { val a = i * PI / 4
                c.drawLine(x + (cos(a) * s * 1.1).toFloat(), cy + (sin(a) * s * 1.1).toFloat(), x + (cos(a) * s * 1.5).toFloat(), cy + (sin(a) * s * 1.5).toFloat(), stroke(p.mark, r * 0.055f)) }
        }
        fun moon() {
            val m = Path().apply { addCircle(x, cy, s * 1.2f, Path.Direction.CW) }
            m.op(Path().apply { addCircle(x + s * 0.65f, cy - s * 0.35f, s, Path.Direction.CW) }, Path.Op.DIFFERENCE)
            c.drawPath(m, fill(p.mark))
        }
        when (State.theme) {
            ThemeMode.DAY -> sun()
            ThemeMode.NIGHT -> moon()
            ThemeMode.AUTO -> if (State.night) moon() else sun()
        }
        Painter.text(c, State.theme.name, x, y + r * 0.5f, r * 0.29f, if (State.theme == ThemeMode.AUTO) p.mark else p.dim, 0.05f)
    }
    fun log(c: Canvas, x: Float, y: Float, r: Float, p: Palette) {
        val s = r * 0.42f; val cy = y - r * 0.14f
        c.drawPath(Path().apply { moveTo(x - s, cy - s * 0.8f); lineTo(x - s, cy + s * 0.7f); lineTo(x + s, cy + s * 0.7f) }, stroke(p.dim, r * 0.06f))
        c.drawPath(Path().apply { moveTo(x - s * 0.75f, cy + s * 0.4f); lineTo(x - s * 0.25f, cy - s * 0.3f); lineTo(x + s * 0.15f, cy); lineTo(x + s * 0.8f, cy - s * 0.8f) },
            stroke(p.mark, r * 0.08f))
        Painter.text(c, "LOG", x, y + r * 0.5f, r * 0.29f, p.dim, 0.05f)
    }
    fun info(c: Canvas, x: Float, y: Float, r: Float, p: Palette) {
        c.drawCircle(x, y - r * 0.42f, r * 0.11f, fill(p.mark))
        c.drawLine(x, y - r * 0.1f, x, y + r * 0.45f, stroke(p.mark, r * 0.17f))
    }
    fun overlay(c: Canvas, x: Float, y: Float, r: Float, p: Palette) {
        val s = r * 0.5f
        c.drawRoundRect(x - s, y - s * 0.8f, x + s, y + s * 0.8f, s * 0.2f, s * 0.2f, stroke(p.dim, r * 0.07f))
        val b = fill(p.mark)
        c.drawRoundRect(x - s * 0.05f, y - s * 0.55f, x + s * 0.75f, y, s * 0.12f, s * 0.12f, b)
    }
}

/** Blinking tape-recorder dot, visible only while recording. Tapping it opens the log page. */
class RecIcon(c: Context) : View(c) {
    init { contentDescription = "Recording. Tap for the log page." }
    override fun onDraw(c: Canvas) {
        val pal = Palette.current; val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.red }
        val on = System.currentTimeMillis() / 700 % 2 == 0L
        if (!on) p.alpha = 90
        c.drawCircle(width / 2f, height * 0.38f, height * 0.2f, p)
        Painter.text(c, "REC", width / 2f, height * 0.8f, height * 0.24f, pal.red, 0.05f)
        if (isShown) postInvalidateDelayed(700)
    }
}

/** Two dials over/under or side by side, with buttons tucked into the gaps between the circles. [rec] and [info] share a corner; show one. */
class Panel(c: Context, private val baro: View, private val alt: View, private val theme: View, private val log: View,
            private val overlay: View, private val rec: View, private val info: View) : ViewGroup(c) {
    init { listOf(baro, alt, theme, log, overlay, rec, info).forEach { addView(it) } }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
    private fun put(v: View, cx: Int, cy: Int, size: Int) {
        val m = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY); v.measure(m, m)
        v.layout(cx - size / 2, cy - size / 2, cx - size / 2 + size, cy - size / 2 + size)
    }
    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val pl = paddingLeft; val pt = paddingTop; val w = r - l - pl - paddingRight; val h = b - t - pt - paddingBottom
        val dp = resources.displayMetrics.density; val big = (62 * dp).toInt(); val small = (46 * dp).toInt()
        val cx = pl + w / 2; val cy = pt + h / 2
        if (h >= w) {
            val d = min(w, h / 2); val half = d / 2
            put(baro, cx, cy - half, d); put(alt, cx, cy + half, d)
            put(theme, cx - half + big / 2, cy, big); put(log, cx + half - big / 2, cy, big)
            val y = cy - d + small / 2
            put(overlay, cx - half + small / 2, y, small); put(rec, cx + half - small / 2, y, small)
            put(info, cx + half - small / 2, y, small)
        } else {
            val d = min(h, w / 2); val half = d / 2
            put(baro, cx - half, cy, d); put(alt, cx + half, cy, d)
            put(theme, cx, cy - half + big / 2, big); put(log, cx, cy + half - big / 2, big)
            val y = cy - half + small / 2
            put(overlay, cx - d + small / 2, y, small); put(rec, cx + d - small / 2, y, small)
            put(info, cx + d - small / 2, y, small)
        }
    }
}
