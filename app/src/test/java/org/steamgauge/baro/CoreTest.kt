package org.steamgauge.baro

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class CoreTest {
    @Test fun standardAtmosphere() {
        assertEquals(0.0, Atmos.altitudeFt(1013.25, 29.92126), 1.0)
        assertEquals(5000.0, Atmos.altitudeFt(843.07, 29.92126), 8.0)
        assertEquals(10000.0, Atmos.altitudeFt(696.82, 29.92126), 12.0)
    }
    @Test fun inversesRoundTripIncludingBelowSeaLevel() {
        for (ft in listOf(-1300.0, -10.0, 0.0, 777.0, 14000.0)) for (q in listOf(28.5, 29.92, 30.9)) {
            val p = Atmos.pressureHpa(ft, q)
            assertEquals(ft, Atmos.altitudeFt(p, q), 1e-6)
            assertEquals(q, Atmos.qnhFor(p, ft), 1e-9)
        }
    }
    private fun shown(ft: Double) = Rollers.altitude(ft).reversed().map { it.toInt() }
    @Test fun altitudeDrumShowsMinusBelowSeaLevel() {
        assertEquals(listOf(0, 0, 0, 0), shown(0.0))
        assertEquals(listOf(0, 0, 0, 0), shown(-0.0))
        assertEquals(listOf(9, 0, 0, 1), shown(-10.0))      // outer 9 is drawn as a minus sign: -0 010
        assertEquals(listOf(9, 1, 1, 4), shown(-1140.0))    // -1 140
        assertEquals(listOf(9, 9, 9, 9), shown(-12000.0))   // pinned at -9 990
        assertArrayEquals(doubleArrayOf(0.5, 0.0, 0.0, 9.5), Rollers.altitude(-5.0), 1e-9)      // half way through the turn
        assertEquals(listOf(1, 2, 3, 4), shown(12340.0))
    }
    @Test fun carryMovesHigherWheelsTogether() {
        val w = Rollers.wheels(1999.5, 4)
        assertArrayEquals(doubleArrayOf(9.5, 9.5, 9.5, 1.5), w, 1e-9)
        assertArrayEquals(doubleArrayOf(9.5, 9.5, 9.5, 9.5), Rollers.wheels(-0.5, 4), 1e-9)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0, 0.0), Rollers.wheels(-1e-13, 4), 1e-9)
    }
    @Test fun digitsHoldThroughNoiseButFollowRealChange() {
        val s = SteadyDigits(); var ns = 0L; val rnd = java.util.Random(1)
        fun run(ft: Double, noise: Double, sec: Int): Set<Double> {
            val seen = LinkedHashSet<Double>()
            repeat(sec * 10) { ns += 100_000_000; s.feed(Atmos.pressureHpa(ft + rnd.nextGaussian() * noise, 29.92), ns); seen += s.feet(29.92)!! }
            return seen
        }
        run(740.0, 0.0, 1)
        assertEquals(setOf(740.0), run(745.0, 4.0, 120))     // parked right on the rollover, noisy
        run(760.0, 2.0, 30); assertEquals(760.0, s.feet(29.92)!!, 0.0)
        assertEquals(setOf(760.0), run(755.0, 4.0, 120))
        assertTrue(s.feet(30.12)!! > 900)                    // setting change is immediate
    }
    @Test fun sun() {
        // Greenwich, 2024 solstices: noon elevation is 90 - lat +/- 23.44
        assertEquals(61.96, Sun.elevation(51.48, 0.0, Instant.parse("2024-06-20T12:02:00Z").toEpochMilli()), 0.2)
        assertEquals(15.08, Sun.elevation(51.48, 0.0, Instant.parse("2024-12-21T11:58:00Z").toEpochMilli()), 0.2)
        assertTrue(Sun.isNight(40.0, -105.0, Instant.parse("2024-12-21T06:00:00Z").toEpochMilli()))
        assertFalse(Sun.isNight(40.0, -105.0, Instant.parse("2024-12-21T19:00:00Z").toEpochMilli()))
    }
    @Test fun metar() {
        val now = 1798000500_000L
        val j = """[{"icaoId":"FAR","obsTime":1798000000,"altim":1000,"lat":41,"lon":-105,"rawOb":"METAR FAR Q1000"},
          {"icaoId":"OLD","obsTime":1797900000,"altim":1000,"lat":40,"lon":-105,"rawOb":"METAR OLD A2950"},
          {"icaoId":"NOALT","obsTime":1798000000,"lat":40,"lon":-105,"rawOb":"METAR NOALT"},
          {"icaoId":"NEAR","obsTime":1798000000,"altim":1006.9,"lat":40.1,"lon":-105,"elev":1600,"rawOb":"METAR NEAR 10SM M11/M15 A2973 RMK AO2 A1111"}]"""
        val s = Metar.nearest(j, 40.0, -105.0, now)!!
        assertEquals("NEAR", s.id); assertEquals(29.73, s.qnh, 1e-9); assertNull(s.tempC)
        assertEquals("39,-106,41,-104", Metar.box(40.0, -105.0, 0.5))
        assertNull(Metar.nearest("[]", 0.0, 0.0, now)); assertNull(Metar.nearest("", 0.0, 0.0, now))
    }
    /** Steady climb of [rate] ft/min at 30 s, with QNH changing part way. */
    private fun climb(n: Int, rate: Double, from: Long = 0, noise: Double = 0.0): List<LogRow> {
        val rnd = java.util.Random(2)
        return List(n) { i ->
            val p = Atmos.pressureHpa(700 + rate * i / 2 + rnd.nextGaussian() * noise, Atmos.STD_QNH); val q = if (i < n / 2) 30.13 else 30.40
            LogRow(from + i * 30_000L, 0, Atmos.altitudeFt(p, q), q)
        }
    }
    @Test fun climbRateIgnoresQnhChangesAndStopsHalfAWindowShort() {
        for (w in listOf(3, 5, 15)) Climb.fpm(climb(40, 35.0), w).forEachIndexed { i, x ->
            if (i in w / 2 until 40 - w / 2) assertEquals(35.0, x, 0.01) else assertTrue(x.isNaN()) }
    }
    @Test fun climbTraceIsNeverSplitHoweverShortTheLog() {
        for (n in 1..80) for (w in Climb.windows(30_000)) {
            val v = Climb.fpm(climb(n, 35.0), w); val ok = v.indices.filter { !v[it].isNaN() }
            if (ok.isNotEmpty()) assertEquals("n=$n w=$w", ok.size, ok.last() - ok.first() + 1)
            assertEquals("n=$n w=$w", if (n >= w) n - w + 1 else 0, ok.size)
        }
    }
    @Test fun squeezeShowsAtItsOwnTimeInTheClimbRate() {
        val r = List(601) { LogRow(it * 1000L, 0, if (it == 300) 1000.0 else 700.0, Atmos.STD_QNH) }
        val v = Climb.fpm(r, 151)
        assertEquals(0.0, v[300], 1e-6); assertEquals(-v[280], v[320], 1e-6)                 // centred on the event
        assertEquals(0.0, v[200], 1e-6); assertEquals(0.0, v[400], 1e-6)
        for (i in 226..374) assertTrue(kotlin.math.abs(v[i] - v[i - 1]) < 6)                   // no jumps, where 300 ft came and went
    }
    @Test fun climbRateStaysExactInLongFastLogs() {
        val r = List(200_000) { LogRow(it * 100L, 0, 700 + it * 100 / 60_000.0 * 35, Atmos.STD_QNH) }
        for (w in listOf(3, 601)) Climb.fpm(r, w).forEachIndexed { i, x -> if (!x.isNaN()) assertEquals("w=$w i=$i", 35.0, x, 0.01) }
    }
    @Test fun climbRateDoesNotBridgeInterruptions() {
        val up = climb(20, 50.0); val down = climb(20, -20.0, from = 5 * 3600_000L)
        val v = Climb.fpm(up + down, 9)
        for (i in 4 until 16) { assertEquals(50.0, v[i], 0.01); assertEquals(-20.0, v[20 + i], 0.01) }
        for (i in listOf(0, 3, 16, 23, 36, 39)) assertTrue(v[i].isNaN())
    }
    @Test fun averagingCleansUpClimbRate() {
        val r = climb(200, 0.0, noise = 3.0)
        fun rough(w: Int) = Climb.fpm(r, w).let { a -> val v = a.filter { !it.isNaN() }; kotlin.math.sqrt(v.sumOf { it * it } / v.size) }
        assertTrue(rough(9) < rough(3) / 4)
    }
    @Test fun climbRateNeedsEnoughData() {
        assertEquals(0, Climb.fpm(emptyList(), 5).size)
        assertTrue(Climb.fpm(climb(1, 10.0), 3)[0].isNaN())
        assertTrue(Climb.fpm(climb(4, 10.0), 61).all { it.isNaN() })
    }
    @Test fun fastRowsKeepMilliseconds() {
        val s = Logs.format(LogRow(1798000500_100L, 0, 5.0, 29.92), true)
        assertTrue(s, s.contains(":00.100Z,")); assertEquals(1798000500_100L, Logs.parse(s)!!.utcMs)
        assertTrue(Logs.format(LogRow(1798000500_000L, 0, 5.0, 29.92), true).contains(".000Z,"))
    }
    @Test fun tickerGivesOneRowPerSlot() {
        val k = Ticker(2000); val out = (0 until 100).mapNotNull { i -> k.add(10_050L + i * 100, i.toDouble()) }
        assertEquals(listOf(12_000L, 14_000L, 16_000L, 18_000L), out.map { it.first })
        assertEquals((5..19).average(), out[0].second, 1e-9)          // last 1.5 s of the slot
    }
    @Test fun fastLogsDoNotBreakOnJitterAndOfferLongerAverages() {
        assertEquals(3000L, Climb.gapLimit(List(5) { LogRow(it * 100L, 0, 0.0, 29.92) }))
        assertEquals(601, Climb.windows(100).last()); assertEquals(601, Climb.windows(1000).last()); assertEquals(61, Climb.windows(30_000).last())
    }
    @Test fun logRowsRoundTrip() {
        val r = Logs.parse(Logs.format(LogRow(1798000500_000L, -7 * 3600, -12.3, 29.73)))!!
        assertEquals(1798000500_000L, r.utcMs); assertEquals(-25200, r.offsetSec)
        assertEquals(-12.3, r.altFt, 1e-9); assertEquals(29.73, r.qnh, 1e-9)
        assertTrue(Logs.format(LogRow(0, 0, 1.0, 29.92)).contains(",+00:00,"))
        assertNull(Logs.parse(Logs.HEADER)); assertNull(Logs.parse("2026-12-23T04:35:00Z,-07:"))
    }

    @Test fun zoomKeepsTheTouchedPointAndStaysInTheLog() {
        val z = Zoom(); z.time(0.0, 100.0, 0.25, 0.25, 2.0, 1.0)
        assertEquals(12.5, z.time!!.start, 1e-9); assertEquals(62.5, z.time!!.endInclusive, 1e-9)
        z.time(0.0, 100.0, 0.2, 0.9, 1.0, 1.0)                       // drag far right: stops at the start of the log
        assertEquals(0.0, z.time!!.start, 1e-9); assertEquals(50.0, z.time!!.endInclusive, 1e-9)
        z.time(0.0, 100.0, 0.5, 0.5, 1e6, 1.0); assertEquals(1.0, z.time!!.endInclusive - z.time!!.start, 1e-9)
    }
    @Test fun zoomingFullyOutReturnsToAutoscale() {
        val z = Zoom(); val auto = 700.0..800.0
        z.value(auto, auto, 0.5, 0.7, 1.0, 2.0); assertNull(z.value)
        z.value(auto, auto, 0.5, 0.5, 2.0, 2.0); assertEquals(725.0, z.value!!.start, 1e-9)
        z.value(z.value!!, auto, 0.5, 0.5, 0.4, 2.0); assertNull(z.value)
        z.value(auto, auto, 0.5, 0.5, 2.0, 2.0); z.time(0.0, 100.0, 0.5, 0.5, 2.0, 1.0); assertNotNull(z.time)
        z.time(0.0, 100.0, 0.5, 0.5, 0.4, 1.0); assertNull(z.time); assertNull(z.value)
    }

    @Test fun quickTimeAgreesWithTheStandardParser() {
        val rnd = java.util.Random(1)
        repeat(200_000) { val i = Instant.ofEpochMilli((rnd.nextDouble() * 4e12).toLong()); val ms = i.toEpochMilli()
            val s = if (it % 2 == 0) i.toString() else Instant.ofEpochSecond(ms / 1000).toString()
            if (s.length == 20 || s.length == 24) assertEquals(s, Instant.parse(s).toEpochMilli(), Logs.quickTime(s)) }
        for (s in listOf("2028-02-29T00:00:00Z", "2027-02-28T23:59:59.999Z", "2000-12-31T12:00:00Z")) assertEquals(Instant.parse(s).toEpochMilli(), Logs.quickTime(s))
        for (s in listOf("", "utc_time", "2027-02-29T00:00:00Z", "2027-00-10T00:00:00Z", "2027-01-00T00:00:00Z", "2027-01-01T24:00:00Z", "2027-01-0xT00:00:00Z", "2027-01-01T00:00:00")) assertNull(s, Logs.quickTime(s))
    }

    private val rowA = "2027-01-01T10:00:00Z,-08:00,100.0,29.92"; private val rowB = "2027-01-01T10:03:00Z,-08:00,101.0,29.92"
    @Test fun damagedRowsAreCleanedForExport() {
        val gap = "\u0000".repeat(41)
        for (s in listOf(Logs.HEADER, rowA)) assertEquals(s, Logs.clean(s))
        assertEquals(rowB, Logs.clean(gap + rowB)); assertEquals(101.0, Logs.parse(gap + rowB)!!.altFt, 0.0)
        for (s in listOf("", gap, rowA.take(30), rowA.take(30) + rowB, gap + rowB.take(20))) assertNull(s, Logs.clean(s))
    }
    @Test fun recordingContinuesCleanlyAfterASuddenRestart() {
        val f = java.io.File.createTempFile("log", ".csv"); val whole = Logs.HEADER + "\n" + rowA + "\n"
        try {
            for (tail in listOf("", "\u0000".repeat(41), "\u0000".repeat(20000), rowB.take(25))) {
                f.writeText(whole + tail); Logs.mend(f); Logs.append(f, rowB, true)
                assertEquals(whole + rowB + "\n", f.readText())
            }
            for (s in listOf("", "\u0000".repeat(30), "utc_ti")) { f.writeText(s); Logs.mend(f); assertEquals(Logs.HEADER + "\n", f.readText()) }
            f.delete(); Logs.mend(f); assertEquals(Logs.HEADER + "\n", f.readText())
        } finally { f.delete() }
    }

    @Test fun geoidHeightComesFromGgaSentencesWithAFix() {
        assertEquals(-33.9, Gps.geoid("\$GNGGA,123519.00,4807.038,N,01131.000,E,1,08,0.9,545.4,M,-33.9,M,,*47\r\n")!!, 1e-9)
        assertNull(Gps.geoid("\$GPGGA,123519.00,,,,,0,00,99.9,,M,,M,,*47"))
        assertNull(Gps.geoid("\$GPRMC,123519,A,4807.038,N,01131.000,E,022.4,084.4,230394,003.1,W*6A")); assertNull(Gps.geoid(""))
    }

    @Test fun updateFileIsReadAndRubbishIsIgnored() {
        val r = Updates.parse("""{"code": 4, "name": "1.3"}""")!!; assertEquals(4L, r.code); assertEquals("1.3", r.name)
        for (s in listOf("", "<html></html>", "{}", """{"code":"x","name":"1"}""")) assertNull(s, Updates.parse(s))
    }
}
