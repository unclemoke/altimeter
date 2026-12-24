package org.steamgauge.baro

import android.graphics.*
import kotlin.math.*

class Palette(val bg: Int, val face: Int, val faceEdge: Int, val mark: Int, val dim: Int, val needle: Int, val red: Int,
              val bezelHi: Int, val bezelLo: Int, val drum: Int, val panel: Int) {
    companion object {
        val DAY = Palette(0xFF0B0C0E.toInt(), 0xFF1A1C20.toInt(), 0xFF0E0F11.toInt(), 0xFFF2F0E6.toInt(), 0xFF9A988E.toInt(),
            0xFFF7F5EC.toInt(), 0xFFE5322D.toInt(), 0xFF6A6E74.toInt(), 0xFF1E2023.toInt(), 0xFF040404.toInt(), 0xFF23262B.toInt())
        val NIGHT = Palette(0xFF030100.toInt(), 0xFF0C0602.toInt(), 0xFF050200.toInt(), 0xFFA05A18.toInt(), 0xFF5E3210.toInt(),
            0xFFB0651C.toInt(), 0xFF9C1C10.toInt(), 0xFF2E1809.toInt(), 0xFF0E0703.toInt(), 0xFF020100.toInt(), 0xFF1A0D05.toInt())
        val current get() = if (State.night) NIGHT else DAY
    }
}

class BaroUnit(val name: String, val perAtm: Double, val decimals: Int, val major: Double, val minor: Double)

/** Draws both instruments on any Canvas, so the app, floating readout and widget share one look. */
object Painter {
    val UNITS = listOf(BaroUnit("ATM", 1.0, 3, 0.1, 0.02), BaroUnit("PSI", 14.695949, 2, 1.0, 0.2),
        BaroUnit("IN HG", 29.921256, 2, 2.0, 0.5), BaroUnit("HPA", 1013.25, 0, 100.0, 20.0), BaroUnit("MM HG", 760.0, 0, 100.0, 20.0))
    private const val LO = 0.4; private const val HI = 1.2; private const val SWEEP = 270.0
    val bold: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    // Altimeter setting window, as fractions of the radius from the centre
    const val WIN_L = 0.36f; const val WIN_R = 0.72f; const val WIN_H = 0.085f

    private fun fill(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c }
    private fun line(c: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; strokeWidth = w; style = Paint.Style.STROKE }
    private fun px(cx: Float, r: Float, deg: Double) = cx + r * sin(Math.toRadians(deg)).toFloat()
    private fun py(cy: Float, r: Float, deg: Double) = cy - r * cos(Math.toRadians(deg)).toFloat()
    private fun baroAngle(atm: Double) = -SWEEP / 2 + (atm.coerceIn(LO - 0.02, HI + 0.02) - LO) / (HI - LO) * SWEEP

    fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, spacing: Float = 0f) {
        val p = fill(color).apply { textSize = size; textAlign = Paint.Align.CENTER; typeface = bold; letterSpacing = spacing }
        c.drawText(s, x, y - (p.ascent() + p.descent()) / 2, p)
    }
    private fun tick(c: Canvas, cx: Float, cy: Float, r0: Float, r1: Float, deg: Double, p: Paint) =
        c.drawLine(px(cx, r0, deg), py(cy, r0, deg), px(cx, r1, deg), py(cy, r1, deg), p)

    private fun housing(c: Canvas, cx: Float, cy: Float, r: Float, pal: Palette) {
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, pal.bezelHi, pal.bezelLo, Shader.TileMode.CLAMP) })
        c.drawCircle(cx, cy, r * 0.945f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, pal.bezelLo, pal.bezelHi, Shader.TileMode.CLAMP) })
        c.drawCircle(cx, cy, r * 0.92f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, cy - r * 0.2f, r * 1.1f, pal.face, pal.faceEdge, Shader.TileMode.CLAMP) })
        for (a in doubleArrayOf(45.0, 135.0, 225.0, 315.0)) {        // slotted screws in the bezel
            val x = px(cx, r * 0.968f, a); val y = py(cy, r * 0.968f, a); val s = r * 0.024f
            c.drawCircle(x, y, s, fill(pal.bezelLo)); c.drawCircle(x, y, s * 0.82f, fill(pal.bezelHi))
            val t = Math.toRadians(a * 1.7); val dx = (cos(t) * s * 0.75).toFloat(); val dy = (sin(t) * s * 0.75).toFloat()
            c.drawLine(x - dx, y - dy, x + dx, y + dy, line(pal.bezelLo, s * 0.35f))
        }
    }

    /**
     * Rolling digit drum. [pos] has the fastest wheel first. The fastest wheel may carry two digits ([lastLabel]),
     * and is then two cells wide so that all digits are evenly spaced.
     * [dotAfter] leaves a gap after that many wheels counted from the left, with a decimal point in it if [point].
     */
    fun drum(c: Canvas, box: RectF, pos: DoubleArray, pal: Palette, ink: Int = pal.needle, dotAfter: Int = 0,
             lastWide: Boolean = false, point: Boolean = true, firstLabel: (Int) -> String = { "$it" }, lastLabel: (Int) -> String = { "$it" }) {
        val h = box.height(); val pad = h * 0.08f
        c.drawRoundRect(RectF(box.left - pad, box.top - pad, box.right + pad, box.bottom + pad), pad * 1.5f, pad * 1.5f, fill(pal.bezelHi))
        c.drawRoundRect(RectF(box.left - pad / 2, box.top - pad / 2, box.right + pad / 2, box.bottom + pad / 2), pad, pad, fill(pal.drum))
        val n = pos.size
        val units = n + (if (lastWide) 1f else 0f) + (if (dotAfter > 0) 0.3f else 0f)
        val w = box.width() / units
        val p = fill(ink).apply { textSize = h * 0.86f; typeface = bold; textAlign = Paint.Align.CENTER }
        val room = w * 0.92f / p.measureText("0"); if (room < 1) p.textSize *= room
        val base = -(p.ascent() + p.descent()) / 2
        var x = box.left; var dot = 0f
        for (i in 0 until n) {
            val last = i == n - 1; val ww = if (last && lastWide) w * 2 else w
            val v = pos[n - 1 - i]
            c.save(); c.clipRect(x + w * 0.02f, box.top, x + ww - w * 0.02f, box.bottom)
            c.drawColor(pal.panel)
            val f = floor(v).toInt()
            for (k in f - 1..f + 2) {                                // larger digits come down from above
                val d = ((k % 10) + 10) % 10
                val s = if (last) lastLabel(d) else if (i == 0) firstLabel(d) else "$d"
                val y = box.centerY() - ((k - v) * h * 0.95).toFloat() + base
                s.forEachIndexed { j, ch -> c.drawText("$ch", x + ww * (j + 0.5f) / s.length, y, p) }
            }
            c.restore(); x += ww
            if (i + 1 == dotAfter) { dot = x + w * 0.15f; x += w * 0.3f }
        }
        val dark = pal.drum; val clear = dark and 0xFFFFFF          // cylinder shading
        c.drawRect(box, Paint().apply { shader = LinearGradient(0f, box.top, 0f, box.bottom,
            intArrayOf(dark, clear, clear, dark), floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP) })
        if (dotAfter > 0 && point) c.drawCircle(dot, box.bottom - h * 0.2f, h * 0.065f, fill(ink))
    }

    /** Altitude in tens of feet, with a minus sign on the outer wheel below sea level. */
    fun altDrum(c: Canvas, box: RectF, ft: Double, pal: Palette) = drum(c, box, Rollers.altitude(ft), pal, dotAfter = 2, point = false,
        lastWide = true, firstLabel = { if (ft < 0 && it == 9) "\u2212" else "$it" }) { "${it}0" }

    /** The MK maker's mark, 181 x 57 units, traced from the artwork so it stays sharp and takes the night colours. */
    private val MAKER = arrayOf(
        floatArrayOf(10f, 12f, 41.3f, 12f, 58.15f, 49f, 75f, 12f, 106.1f, 12f, 106.1f, 69f, 89.2f, 69f, 89.5f, 27f, 86.7f, 27f, 65.4f, 69f, 50.9f, 69f,
            29.6f, 27f, 26.6f, 27f, 27f, 69f, 10f, 69f),
        floatArrayOf(113f, 12f, 130.2f, 12f, 130.2f, 33f, 139.7f, 33f, 162f, 12f, 188.7f, 12f, 155.7f, 40.8f, 191f, 69f, 165f, 69f, 139.7f, 48f, 130.2f, 48f,
            130.2f, 69f, 113f, 69f))
    private fun maker(c: Canvas, cx: Float, cy: Float, height: Float, color: Int) {
        val k = height / 57f; val p = Path()
        for (g in MAKER) { for (i in g.indices step 2) { val x = cx + (g[i] - 100.5f) * k; val y = cy + (g[i + 1] - 40.5f) * k
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }; p.close() }
        c.drawPath(p, fill(color))
    }

    // ---------------------------------------------------------------- barometer
    fun baroDial(c: Canvas, cx: Float, cy: Float, r: Float, pal: Palette, unit: BaroUnit) {
        housing(c, cx, cy, r, pal)
        val first = ceil(LO * unit.perAtm / unit.minor - 1e-6).toInt(); val last = floor(HI * unit.perAtm / unit.minor + 1e-6).toInt()
        val per = (unit.major / unit.minor).roundToInt()
        for (i in first..last) {
            val v = i * unit.minor; val a = baroAngle(v / unit.perAtm)
            if (i % per == 0) {
                tick(c, cx, cy, r * 0.77f, r * 0.89f, a, line(pal.mark, r * 0.016f))
                val s = if (unit.decimals == 3) "%.1f".format(v) else "%.0f".format(v)
                text(c, s, px(cx, r * 0.655f, a), py(cy, r * 0.655f, a), r * if (unit.name == "PSI") 0.095f else 0.115f, pal.mark)
            } else tick(c, cx, cy, r * 0.83f, r * 0.89f, a, line(pal.dim, r * 0.008f))
        }
        c.drawArc(cx - r * 0.89f, cy - r * 0.89f, cx + r * 0.89f, cy + r * 0.89f, (-SWEEP / 2 - 90).toFloat(), SWEEP.toFloat(), false, line(pal.dim, r * 0.006f))
        val red = baroAngle(0.6)
        tick(c, cx, cy, r * 0.75f, r * 0.915f, red, line(pal.red, r * 0.034f))
        val one = baroAngle(1.0)                                     // 1 ATM: heavy bar with an inward arrowhead
        tick(c, cx, cy, r * 0.80f, r * 0.915f, one, line(pal.mark, r * 0.04f))
        c.drawPath(Path().apply {
            moveTo(px(cx, r * 0.735f, one), py(cy, r * 0.735f, one))
            lineTo(px(cx, r * 0.815f, one - 4), py(cy, r * 0.815f, one - 4)); lineTo(px(cx, r * 0.815f, one + 4), py(cy, r * 0.815f, one + 4)); close()
        }, fill(pal.mark))
        if (unit.perAtm != 1.0) {                                    // on the bezel, following the rim
            c.save(); c.rotate(one.toFloat(), cx, cy); text(c, "1 ATM", cx, cy - r * 0.96f, r * 0.062f, pal.mark, 0.08f); c.restore()
        }
        maker(c, cx, cy - r * 0.475f, r * 0.072f, pal.mark)
        text(c, "BAROMETER", cx, cy - r * 0.36f, r * 0.075f, pal.dim, 0.12f)
        text(c, unit.name, cx, cy + r * 0.69f, r * 0.095f, pal.mark, 0.1f)
    }

    fun baroMoving(c: Canvas, cx: Float, cy: Float, r: Float, pal: Palette, unit: BaroUnit, atm: Double) {
        val v = atm * unit.perAtm
        needle(c, cx, cy, r, baroAngle(atm), 0.80f, 0.028f, pal, tail = 0.2f)
        drum(c, RectF(cx - r * 0.29f, cy + r * 0.38f, cx + r * 0.29f, cy + r * 0.58f),
            Rollers.wheels(Rollers.settle(v * 10.0.pow(unit.decimals)), 4), pal, dotAfter = if (unit.decimals == 0) 0 else 4 - unit.decimals)
        hub(c, cx, cy, r, pal)
    }

    // ---------------------------------------------------------------- altimeter
    fun altDial(c: Canvas, cx: Float, cy: Float, r: Float, pal: Palette) {
        housing(c, cx, cy, r, pal)
        for (i in 0 until 50) {
            val a = i * 7.2
            if (i % 5 == 0) {
                tick(c, cx, cy, r * 0.79f, r * 0.89f, a, line(pal.mark, r * 0.02f))
                text(c, "${i / 5}", px(cx, r * 0.67f, a), py(cy, r * 0.67f, a), r * 0.17f, pal.mark)
            } else tick(c, cx, cy, r * 0.835f, r * 0.89f, a, line(pal.mark, r * 0.009f))
        }
        text(c, "ALT", cx, cy - r * 0.40f, r * 0.10f, pal.mark, 0.15f)
        text(c, "FEET MSL", cx, cy - r * 0.30f, r * 0.058f, pal.dim, 0.1f)
    }

    fun altMoving(c: Canvas, cx: Float, cy: Float, r: Float, pal: Palette, ft: Double, digitsFt: Double, qnh: Double, tag: String) {
        val v = Rollers.wrap(ft, 100000.0)
        // 10,000 ft: thin stem with a triangle riding the rim
        val a = v / 100000 * 360
        tick(c, cx, cy, 0f, r * 0.80f, a, line(pal.needle, r * 0.012f))
        c.drawPath(Path().apply {
            moveTo(px(cx, r * 0.78f, a), py(cy, r * 0.78f, a))
            lineTo(px(cx, r * 0.90f, a - 4.5), py(cy, r * 0.90f, a - 4.5)); lineTo(px(cx, r * 0.90f, a + 4.5), py(cy, r * 0.90f, a + 4.5)); close()
        }, fill(pal.needle))
        needle(c, cx, cy, r, v / 10000 * 360, 0.50f, 0.055f, pal, tail = 0.12f)
        needle(c, cx, cy, r, v / 1000 * 360, 0.84f, 0.026f, pal, tail = 0.2f)
        // Drawn over the needles, which pass behind the windows, so the figures are never hidden
        altDrum(c, RectF(cx - r * 0.367f, cy + r * 0.22f, cx + r * 0.367f, cy + r * 0.43f), digitsFt, pal)
        val ink = if (tag == "MAN") pal.red else pal.needle
        drum(c, RectF(cx + r * WIN_L, cy - r * WIN_H * 0.8f, cx + r * WIN_R, cy + r * WIN_H * 0.8f),
            Rollers.wheels((qnh * 100).roundToInt().toDouble(), 4), pal, ink, dotAfter = 2)
        text(c, tag, cx + r * (WIN_L + WIN_R) / 2, cy + r * 0.125f, r * 0.05f, if (tag == "AUTO") pal.dim else pal.red, 0.1f)
        hub(c, cx, cy, r, pal)
    }

    private fun needle(c: Canvas, cx: Float, cy: Float, r: Float, deg: Double, len: Float, w: Float, pal: Palette, tail: Float) {
        c.save(); c.rotate(deg.toFloat(), cx, cy)
        val shape = Path().apply {
            moveTo(cx, cy - r * len); lineTo(cx + r * w, cy - r * (len - w * 2.2f)); lineTo(cx + r * w * 0.6f, cy + r * tail)
            lineTo(cx - r * w * 0.6f, cy + r * tail); lineTo(cx - r * w, cy - r * (len - w * 2.2f)); close()
        }
        c.drawPath(shape, line(0x99000000.toInt(), r * 0.014f)); c.drawPath(shape, fill(pal.needle))
        c.restore()
    }
    private fun hub(c: Canvas, cx: Float, cy: Float, r: Float, pal: Palette) {
        c.drawCircle(cx, cy, r * 0.062f, fill(pal.bezelLo)); c.drawCircle(cx, cy, r * 0.045f, fill(pal.bezelHi))
    }
}
