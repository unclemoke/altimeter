package org.steamgauge.baro

/** The part of a plot being looked at. A null range follows the data (autoscale). */
class Zoom {
    var time: ClosedFloatingPointRange<Double>? = null; private set
    var value: ClosedFloatingPointRange<Double>? = null; private set
    fun reset() { time = null; value = null }
    fun resetValue() { value = null }

    /** Range [a]..[b] after the point at fraction [from] moves to fraction [to] while everything grows by [scale]. */
    private fun moved(a: Double, b: Double, from: Double, to: Double, scale: Double, least: Double): ClosedFloatingPointRange<Double> {
        val span = maxOf((b - a) / scale, least); val lo = a + from * (b - a) - to * span; return lo..lo + span
    }
    private fun shift(r: ClosedFloatingPointRange<Double>, by: Double) = r.start + by..r.endInclusive + by

    /** Never leaves the log. Pinching out to the whole log puts both axes back on autoscale. */
    fun time(all0: Double, all1: Double, from: Double, to: Double, scale: Double, least: Double) {
        val r = moved(time?.start ?: all0, time?.endInclusive ?: all1, from, to, scale, least)
        if (r.endInclusive - r.start >= (all1 - all0) * 0.999) { if (scale < 1) reset() else time = null; return }
        time = if (r.start < all0) shift(r, all0 - r.start) else if (r.endInclusive > all1) shift(r, all1 - r.endInclusive) else r
    }

    /** [shown] is what is on screen, [auto] what autoscale would show. Dragging alone does not leave autoscale. */
    fun value(shown: ClosedFloatingPointRange<Double>, auto: ClosedFloatingPointRange<Double>, from: Double, to: Double, scale: Double, least: Double) {
        if (value == null && scale <= 1) return
        val now = value ?: shown
        val r = moved(now.start, now.endInclusive, from, to, scale, least)
        if (scale < 1 && r.endInclusive - r.start >= auto.endInclusive - auto.start) { value = null; return }
        val mid = (r.start + r.endInclusive) / 2                                    // keep the data within reach
        value = shift(r, mid.coerceIn(auto.start, auto.endInclusive) - mid)
    }
}
