package org.steamgauge.baro

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class LogRow(val utcMs: Long, val offsetSec: Int, val altFt: Double, val qnh: Double) {
    val hPa get() = Atmos.pressureHpa(altFt, qnh)
}

/** Climb rate from a log. Uses pressure altitude (fixed 29.92 setting), so a QNH change leaves no step. */
object Climb {
    /** Lengths of the fitted stretch offered, in readings. Counted in readings since the spacing varies by a second or two. */
    private val WINDOWS = listOf(3, 5, 9, 15, 31, 61)
    /** Longer ones are added for closely spaced rows, up to 10 minutes. */
    fun windows(stepMs: Long) = if (stepMs >= 15_000) WINDOWS else WINDOWS + listOf(151, 301, 601).filter { it * stepMs <= 602_000 }

    /** Usual time between rows, ms. */
    fun step(rows: List<LogRow>): Long =
        if (rows.size < 2) 0 else LongArray(rows.size - 1) { rows[it + 1].utcMs - rows[it].utcMs }.apply { sort() }.let { it[it.size / 2] }
    /** A longer time than this between rows is an interruption. */
    fun gapLimit(rows: List<LogRow>): Long = step(rows).let { if (it == 0L) Long.MAX_VALUE else max(it * 4, 3000) }

    /** Ft/min per row: slope of the best straight line through the [window] readings around it. NaN where they do not all fit. */
    fun fpm(rows: List<LogRow>, window: Int): DoubleArray {
        val out = DoubleArray(rows.size) { Double.NaN }
        val limit = gapLimit(rows); var a = 0
        while (a < rows.size) {
            var b = a + 1; while (b < rows.size && rows[b].utcMs - rows[b - 1].utcMs <= limit) b++
            slope(rows, a, b, window / 2, out); a = b
        }
        return out
    }

    /**
     * Rows [a, b) are one unbroken stretch. The trace stops half a window short of each end, so all of it is equally smooth.
     * Uses running sums, restarted every few thousand rows so that long logs do not lose precision.
     */
    private fun slope(rows: List<LogRow>, a: Int, b: Int, half: Int, out: DoubleArray) {
        val chunk = 4096; var from = a + half
        while (from < b - half) {
            val to = min(from + chunk, b - half); val base = from - half; val n = to + half - base
            val t = DoubleArray(n + 1); val f = DoubleArray(n + 1); val tt = DoubleArray(n + 1); val tf = DoubleArray(n + 1)
            val t0 = rows[base].utcMs; val f0 = Atmos.altitudeFt(rows[base].hPa, Atmos.STD_QNH)
            for (i in 0 until n) {
                val r = rows[base + i]; val x = (r.utcMs - t0) / 60_000.0; val y = Atmos.altitudeFt(r.hPa, Atmos.STD_QNH) - f0
                t[i + 1] = t[i] + x; f[i + 1] = f[i] + y; tt[i + 1] = tt[i] + x * x; tf[i + 1] = tf[i] + x * y
            }
            val w = 2 * half + 1
            for (i in from until to) {
                val lo = i - half - base; val hi = lo + w; val st = t[hi] - t[lo]
                val spread = tt[hi] - tt[lo] - st * st / w
                if (spread > 1e-9) out[i] = (tf[hi] - tf[lo] - st * (f[hi] - f[lo]) / w) / spread
            }
            from = to
        }
    }
}

/** Turns a stream of readings into one averaged row per [stepMs], stamped on whole multiples of it. */
class Ticker(private val stepMs: Long) {
    private var slot = Long.MIN_VALUE
    private val got = ArrayList<Double>()
    /** Returns the time and average of the slot that just ended, if this reading starts a new one. */
    fun add(t: Long, p: Double): Pair<Long, Double>? {
        val s = Math.floorDiv(t, stepMs)
        val out = if (s != slot && got.isNotEmpty()) (slot + 1) * stepMs to got.takeLast(15).average() else null      // last 1.5 s, as for long intervals
        if (s != slot) { got.clear(); slot = s }
        got += p
        return out
    }
}

object Logs {
    const val HEADER = "utc_time,utc_offset,altitude_ft,qnh_inhg"
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

    fun dir(c: Context) = File(c.filesDir, "logs").apply { mkdirs() }
    fun list(c: Context): List<File> = dir(c).listFiles { f -> f.extension == "csv" }!!.sortedByDescending { it.name }
    fun create(c: Context) = File(dir(c), LocalDateTime.now().format(stamp) + ".csv").apply { writeText(HEADER + "\n") }

    private val fine = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).withZone(ZoneOffset.UTC)

    /** Whole seconds, or milliseconds when [millis]. */
    fun format(r: LogRow, millis: Boolean = false) = String.format(Locale.US, "%s,%s,%.1f,%.2f",
        if (millis) fine.format(Instant.ofEpochMilli(r.utcMs)) else Instant.ofEpochMilli(r.utcMs / 1000 * 1000),
        ZoneOffset.ofTotalSeconds(r.offsetSec).id.replace("Z", "+00:00"), r.altFt, r.qnh)

    /** Reads "2026-12-24T15:09:30Z" or "...30.695Z", much quicker than Instant.parse; null for any other shape. */
    internal fun quickTime(s: String): Long? {
        if ((s.length != 20 && s.length != 24) || s.last() != 'Z' || s[4] != '-' || s[7] != '-' || s[10] != 'T' || s[13] != ':' || s[16] != ':') return null
        var bad = false
        fun n(a: Int, b: Int): Int { var v = 0; for (i in a until b) { val d = s[i] - '0'; if (d !in 0..9) bad = true; v = v * 10 + d }; return v }
        val y = n(0, 4); val mo = n(5, 7); val d = n(8, 10); val h = n(11, 13); val mi = n(14, 16); val sec = n(17, 19)
        val ms = if (s.length == 24) { if (s[19] != '.') return null; n(20, 23) } else 0
        if (bad || mo !in 1..12 || d !in 1..28 && d > YearMonth.of(y, mo).lengthOfMonth() || d < 1 || h > 23 || mi > 59 || sec > 59) return null
        val yy = if (mo > 2) y else y - 1; val era = Math.floorDiv(yy, 400); val yoe = yy - era * 400          // days since 1970, March-based year
        val doy = (153 * (if (mo > 2) mo - 3 else mo + 9) + 2) / 5 + d - 1
        val days = era * 146097L + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719468
        return ((days * 24 + h) * 60 + mi) * 60_000L + sec * 1000 + ms
    }

    fun parse(line: String): LogRow? = try {
        val p = line.trimStart('\u0000').split(',')
        LogRow(quickTime(p[0]) ?: Instant.parse(p[0]).toEpochMilli(), ZoneOffset.of(p[1]).totalSeconds, p[2].toDouble(), p[3].toDouble())
    } catch (e: Exception) { null }   // header, or a row cut short by a dead battery

    /** Adds a row. With [sync] it waits until everything so far is on the flash, so a sudden restart cannot take it. */
    fun append(f: File, row: String, sync: Boolean) = FileOutputStream(f, true).use {
        it.write((row + "\n").toByteArray())
        if (sync) try { it.fd.sync() } catch (e: IOException) {}       // still written, only not confirmed
    }

    /** Before adding to a file: cuts off whatever a sudden restart left after the last whole row, and writes the header if there is none. */
    fun mend(f: File) = RandomAccessFile(f, "rw").use { r ->
        var end = r.length(); val b = ByteArray(8192)
        while (end > 0) {
            val from = max(0L, end - b.size); val n = (end - from).toInt()
            r.seek(from); r.readFully(b, 0, n)
            var i = n - 1; while (i >= 0 && b[i] != '\n'.code.toByte()) i--
            end = from + i + 1
            if (i >= 0) break
        }
        if (end < r.length()) r.setLength(end)
        if (end == 0L) { r.seek(0); r.write((HEADER + "\n").toByteArray()) }
    }

    /** A line as it should be exported: without the zero bytes a sudden restart can leave, or null if it is not a whole row. */
    fun clean(line: String): String? {
        val s = line.trimStart('\u0000')
        return if (s == HEADER || s.length == line.length && s.count { it == ',' } == 3 || parse(s) != null) s else null
    }

    fun read(f: File) = f.useLines { s -> s.mapNotNull(::parse).toList() }

    // --- GPS against barometer, one row per GPS fix
    fun driftFile(c: Context) = File(c.filesDir, "gps_vs_baro.csv")

    fun addDrift(c: Context, source: String, hPa: Double, qnh: Double, gpsMslM: Double, vAccM: Double, st: Station?) {
        val f = driftFile(c)
        if (!f.exists()) f.writeText("utc_time,source,pressure_hpa,qnh_inhg,baro_altitude_ft,gps_msl_ft,gps_vert_accuracy_ft," +
            "baro_minus_gps_ft,station,station_distance_km,station_elev_ft,station_temp_c\n")
        val baro = Atmos.altitudeFt(hPa, qnh); val gps = gpsMslM * Atmos.FT_PER_M
        f.appendText(String.format(Locale.US, "%s,%s,%.2f,%.2f,%.1f,%.1f,%.1f,%.1f,%s,%s,%s,%s\n",
            Instant.ofEpochMilli(System.currentTimeMillis() / 1000 * 1000), source, hPa, qnh, baro, gps,
            vAccM * Atmos.FT_PER_M, baro - gps, st?.id ?: "", st?.let { "%.1f".format(Locale.US, it.distKm) } ?: "",
            st?.elevM?.let { "%.0f".format(Locale.US, it * Atmos.FT_PER_M) } ?: "", st?.tempC ?: ""))
    }
}
