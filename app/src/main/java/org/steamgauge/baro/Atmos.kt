package org.steamgauge.baro

import kotlin.math.*

/** Standard-atmosphere altimetry. Pressures in hPa, altimeter settings in inHg, altitudes in feet. */
object Atmos {
    const val HPA_PER_INHG = 33.86389
    const val HPA_PER_ATM = 1013.25
    const val FT_PER_M = 3.280839895
    const val STD_QNH = 29.92
    private const val K = 145366.45
    private const val N = 0.190284

    fun altitudeFt(hPa: Double, qnhInHg: Double) = K * (1 - (hPa / (qnhInHg * HPA_PER_INHG)).pow(N))
    fun pressureHpa(ft: Double, qnhInHg: Double) = qnhInHg * HPA_PER_INHG * (1 - ft / K).pow(1 / N)
    /** Altimeter setting that makes [hPa] read as [ft]. */
    fun qnhFor(hPa: Double, ft: Double) = hPa / (1 - ft / K).pow(1 / N) / HPA_PER_INHG
}

/** Positions of odometer wheels: wheel 0 is the fastest. Integer part = digit, fraction = roll towards the next. */
object Rollers {
    /** Holds a digit steady near its centre so noise does not leave it hanging between two values. */
    fun settle(v: Double, dead: Double = 0.3): Double {
        val n = floor(v + 0.5)
        val d = v - n
        return n + sign(d) * max(0.0, abs(d) - dead) / (0.5 - dead) * 0.5
    }

    /** [value] is measured in steps of the fastest wheel; wraps in both directions. */
    fun wheels(value: Double, count: Int): DoubleArray {
        val v = wrap(value, 10.0.pow(count))
        val out = DoubleArray(count)
        out[0] = v % 10
        var scale = 10.0
        for (i in 1 until count) {
            out[i] = floor(v / scale) % 10 + max(0.0, out[i - 1] - 9)
            scale *= 10
        }
        return out
    }

    /**
     * Wheels of the altitude drum, in tens of feet. Below zero the outer wheel turns down from 0 to a minus sign (its 9
     * position) and the others count up from zero, so -10 ft reads "-0 010". Pins at -9,990 ft.
     */
    fun altitude(ft: Double): DoubleArray {
        if (ft >= 0) return wheels(ft / 10, 4)
        val tens = min(-ft / 10, 999.0)
        return wheels(tens, 4).also { it[3] = 10 - min(tens, 1.0) }
    }

    fun wrap(v: Double, m: Double): Double { val r = v - floor(v / m) * m; return if (r >= m) 0.0 else r }
}

/**
 * Steady altitude figure for the digit drums: a 5 s filter, then 5 ft of hysteresis around each 10 ft rollover.
 * The filter works on pressure, so a change of altimeter setting still shows at once.
 */
class SteadyDigits {
    private var hPa = Double.NaN; private var lastNs = 0L; private var held = Double.NaN

    fun reset() { hPa = Double.NaN; held = Double.NaN }
    fun feed(p: Double, ns: Long) {
        val dt = (ns - lastNs) / 1e9; lastNs = ns
        hPa = if (hPa.isNaN() || dt !in 0.0..10.0) p else hPa + (p - hPa) * (1 - exp(-dt / 5.0))
    }
    /** Whole tens of feet, or null before the first reading. */
    fun feet(qnh: Double): Double? {
        if (hPa.isNaN()) return null
        val ft = Atmos.altitudeFt(hPa, qnh)
        if (held.isNaN() || abs(ft - held) > 7.5) held = floor(ft / 10 + 0.5) * 10
        return held
    }
}

object Sun {
    /** Solar elevation in degrees, good to a fraction of a degree. */
    fun elevation(lat: Double, lon: Double, epochMs: Long): Double {
        val d = epochMs / 86400000.0 + 2440587.5 - 2451545.0
        fun r(x: Double) = Math.toRadians(x)
        val g = r(357.529 + 0.98560028 * d)
        val l = r(280.459 + 0.98564736 * d + 1.915 * sin(g) + 0.020 * sin(2 * g))
        val e = r(23.439 - 0.00000036 * d)
        val ra = atan2(cos(e) * sin(l), cos(l))
        val dec = asin(sin(e) * sin(l))
        val ha = r((18.697374558 + 24.06570982441908 * d) % 24 * 15 + lon) - ra
        return Math.toDegrees(asin(sin(r(lat)) * sin(dec) + cos(r(lat)) * cos(dec) * cos(ha)))
    }

    /** Dark from civil dusk to civil dawn. */
    fun isNight(lat: Double, lon: Double, epochMs: Long) = elevation(lat, lon, epochMs) < -6
}
