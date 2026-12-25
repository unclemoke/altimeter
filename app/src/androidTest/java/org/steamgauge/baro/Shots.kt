package org.steamgauge.baro

import android.app.*
import android.content.*
import android.graphics.*
import android.os.*
import android.view.*
import android.widget.FrameLayout
import java.io.File
import kotlin.math.*

/** Pictures for the web page, made from invented data and separate settings. Nothing from the phone's own logs or position. */
class Shots : Instrumentation() {
    override fun onCreate(b: Bundle?) { super.onCreate(b); start() }
    override fun onStart() {
        val out = StringBuilder(); val c = targetContext; val dir = File(c.getExternalFilesDir(null), "shots").apply { mkdirs() }
        val name = "2026-07-18_09-00-00.csv"; val log = File(Logs.dir(c), name)
        try {
            check(c.getSharedPreferences("state", 0).getString("recording", null) == null) { "recording" }; check(!log.exists())
            State.init(object : ContextWrapper(c) {
                override fun getApplicationContext() = this
                override fun getSharedPreferences(n: String?, m: Int) = c.getSharedPreferences("demo", m)
            })
            State.setAuto(Station("KDEN", "Denver Intl, CO, US", 39.86, -104.67, 1656.0, System.currentTimeMillis() - 14 * 60_000, 30.02, 24.0, 9.3))
            fun save(v: View, w: Int, h: Int, n: String) { val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val g = Canvas(b)
                g.drawColor(Palette.current.bg); repeat(120) { v.draw(g); SystemClock.sleep(12) }; File(dir, "$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            fun fit(v: View, w: Int, h: Int) { v.measure(View.MeasureSpec.makeMeasureSpec(w, 1 shl 30), View.MeasureSpec.makeMeasureSpec(h, 1 shl 30)); v.layout(0, 0, w, h) }
            fun gauges(n: String, w: Int, h: Int, ft: Double, unit: Int) = runOnMainSync {
                State.baroUnit = unit; State.hPa = Atmos.pressureHpa(ft, State.qnh)
                val a = BaroGauge(c); val b = AltGauge(c) {}; val rec = RecIcon(c); val info = IconButton(c, "", Icons::info)
                (if (n == "night") info else rec).visibility = View.INVISIBLE        // one shows at a time, as in the app
                val p = Panel(c, a, b, IconButton(c, "", Icons::theme), IconButton(c, "", Icons::log), IconButton(c, "", Icons::overlay), rec, info)
                p.setBackgroundColor(Palette.current.bg); a.target = State.hPa / Atmos.HPA_PER_ATM; b.target = ft; b.digits = Math.round(ft / 10) * 10.0
                fit(p, w, h); save(p, w, h, n) }
            gauges("day", 1080, 2060, 1242.0, 0)
            State.theme = ThemeMode.NIGHT; gauges("night", 1080, 2060, 1242.0, 1); State.theme = ThemeMode.DAY
            gauges("wide", 2060, 1080, 2480.0, 0)

            // An invented mountain drive: climb to a pass, stop, descend.
            val t0 = java.time.Instant.parse("2026-07-18T15:00:00Z").toEpochMilli(); val rnd = java.util.Random(4); var wob = 0.0
            fun way(m: Double): Double { val pts = listOf(0.0 to 5430.0, 18.0 to 5680.0, 34.0 to 7050.0, 47.0 to 7420.0, 71.0 to 10240.0, 84.0 to 11310.0, 101.0 to 11310.0, 118.0 to 9650.0, 131.0 to 9120.0, 150.0 to 8740.0)
                val i = pts.indexOfLast { it.first <= m }.coerceAtMost(pts.size - 2); val (x, y) = pts[i]; val (u, v) = pts[i + 1]; val f = (m - x) / (u - x); return y + (v - y) * f * f * (3 - 2 * f) }
            log.writeText(Logs.HEADER + "\n" + (0..1800).joinToString("\n") { i -> val m = i / 12.0; wob = wob * 0.97 + rnd.nextGaussian() * 5
                val q = if (m < 63) 30.02 else 30.05; val shift = if (m < 63) 0.0 else 27.0
                Logs.format(LogRow(t0 + i * 5000L, -6 * 3600, way(m) + (if (m in 86.0..100.0) wob / 12 else wob) + 40 * sin(m / 2.3) * (if (m in 84.0..101.0) 0.0 else 1.0) + shift, q)) } + "\n")
            State.intervalSec = 5; State.climbFit = 5
            // The demo log is picked by handing the page a saved state.
            val act = startActivitySync(Intent(c, LogActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            for ((n, u) in listOf("altitude" to 0, "climb" to 3)) {
                runOnMainSync { LogActivity::class.java.getDeclaredField("selected").apply { isAccessible = true }.set(act, name); State.plotUnit = u }
                SystemClock.sleep(300); runOnMainSync { LogActivity::class.java.getDeclaredField("builtFor").apply { isAccessible = true }.set(act, null)
                    LogActivity::class.java.getDeclaredMethod("sync").apply { isAccessible = true }.invoke(act) }
                SystemClock.sleep(1500)
                runOnMainSync { val v = act.findViewById<ViewGroup>(android.R.id.content).getChildAt(0); val pad = Ui.dp(c, 8); v.setPadding(pad, pad, pad, pad); fit(v, 1080, 2060); save(v, 1080, 2060, n); v.requestApplyInsets() }
            }
            var d: Dialog? = null; runOnMainSync { State.baroUnit = 0; d = QnhDialog(act).also { it.show() } }; SystemClock.sleep(700)
            runOnMainSync { val v = d!!.window!!.decorView; save(v, v.width, v.height, "qnh"); d!!.dismiss() }
            var ab: AboutDialog? = null; runOnMainSync { ab = AboutDialog(act).also { it.show() } }; SystemClock.sleep(600)
            runOnMainSync { val v = ab!!.window!!.decorView; save(v, v.width, v.height, "about"); ab!!.dismiss() }
            out.append("ok")
        } catch (e: Throwable) { out.append(e.stackTraceToString()) }
        finally { log.delete(); c.deleteSharedPreferences("demo") }
        finish(Activity.RESULT_OK, Bundle().apply { putString("stream", out.toString()) })
    }
}
