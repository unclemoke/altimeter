package org.steamgauge.baro

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.*

data class Station(
    val id: String, val name: String, val lat: Double, val lon: Double, val elevM: Double?,
    val obsMs: Long, val qnh: Double, val tempC: Double?, val distKm: Double,
)

object Metar {
    private const val MAX_AGE_MS = 90 * 60_000L
    private val inHg = Regex("""\sA(\d{4})\b""")

    fun distKm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val a = Math.toRadians(la1); val b = Math.toRadians(la2)
        val h = sin((b - a) / 2).pow(2) + cos(a) * cos(b) * sin(Math.toRadians(lo2 - lo1) / 2).pow(2)
        return 2 * 6371.0 * asin(sqrt(min(1.0, h)))
    }

    /** Nearest station with a usable, recent altimeter setting. */
    fun nearest(json: String, lat: Double, lon: Double, now: Long): Station? {
        if (json.isBlank()) return null
        val arr = JSONArray(json)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val la = o.optDouble("lat"); val lo = o.optDouble("lon")
            val obs = o.optLong("obsTime") * 1000
            // The raw group is the exact setting in 0.01 inHg; the decoded field is rounded to 0.1 hPa.
            val raw = o.optString("rawOb").substringBefore(" RMK")
            val qnh = inHg.find(raw)?.let { it.groupValues[1].toInt() / 100.0 }
                ?: (o.optDouble("altim") / Atmos.HPA_PER_INHG)
            if (la.isNaN() || lo.isNaN() || qnh.isNaN() || qnh !in 25.0..33.0 || abs(now - obs) > MAX_AGE_MS) null
            else Station(o.optString("icaoId"), o.optString("name"), la, lo,
                o.optDouble("elev").takeUnless { it.isNaN() }, obs, qnh,
                o.optDouble("temp").takeUnless { it.isNaN() }, distKm(lat, lon, la, lo))
        }.minByOrNull { it.distKm }
    }

    /** Whole-degree box around the position, so the exact location is never sent. */
    fun box(lat: Double, lon: Double, margin: Double) = String.format(Locale.US, "%d,%d,%d,%d",
        max(-90, floor(lat - margin).toInt()), max(-180, floor(lon - margin).toInt()),
        min(90, ceil(lat + margin).toInt()), min(180, ceil(lon + margin).toInt()))

    /** Blocking. Widens the search until nothing outside the box could be nearer. */
    fun fetch(lat: Double, lon: Double): Station? {
        var best: Station? = null
        for (margin in doubleArrayOf(0.5, 2.0, 6.0)) {
            best = nearest(get("https://aviationweather.gov/api/data/metar?format=json&bbox=" + box(lat, lon, margin)),
                lat, lon, System.currentTimeMillis()) ?: best
            if (best != null && best.distKm <= margin * 111 * cos(Math.toRadians(lat))) break
        }
        return best
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000; c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "baro-altimeter/1.0")
            return if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else ""
        } finally { c.disconnect() }
    }
}
