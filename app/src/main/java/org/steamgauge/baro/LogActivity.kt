package org.steamgauge.baro

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.*

class PlotView(c: Context) : View(c) {
    var rows: List<LogRow> = emptyList(); set(v) {
        if (v.size < field.size || v.firstOrNull()?.utcMs != field.firstOrNull()?.utcMs) { mark = -1; zoom.reset() }       // keep the cursor and zoom while a log grows
        times = LongArray(v.size) { local(v[it]) }
        field = v; key = null; pathKey = null; step = Climb.step(v); invalidate()
    }
    /** A log is on its way, so do not claim there is no data. */
    var waiting = false; set(v) { field = v; invalidate() }
    /** Usual time between rows, ms. */
    var step = 0L; private set
    private val zoom = Zoom()
    private var times = LongArray(0)
    private var shown = 0.0..1.0; private var auto = 0.0..1.0
    private var path = Path(); private var reset: List<PointF> = emptyList(); private var pathKey: Any? = null
    private var low = Double.NaN; private var high = Double.NaN
    /** Readings fitted to work out the climb rate. */
    var window = 1; set(v) { field = v; invalidate() }
    private var key: Any? = null
    private var vals = DoubleArray(0)
    private var mark = -1
    private val dp = resources.displayMetrics.density
    private val area get() = RectF(58 * dp, 34 * dp, width - 10 * dp, height - 56 * dp)

    /** One value per row in the chosen unit; NaN where a climb rate cannot be worked out. */
    private fun values(): DoubleArray {
        val u = State.plotUnit; val k = listOf(u, if (u == 3) window else 0)
        if (k != key) { if ((key as? List<*>)?.get(0) != u) zoom.resetValue(); key = k; vals = when (u) {
            0 -> DoubleArray(rows.size) { rows[it].altFt }
            1 -> DoubleArray(rows.size) { rows[it].altFt / Atmos.FT_PER_M }
            2 -> DoubleArray(rows.size) { rows[it].hPa / Atmos.HPA_PER_ATM }
            else -> Climb.fpm(rows, window)
        }
            low = Double.NaN; high = Double.NaN
            for (x in vals) if (!x.isNaN()) { if (!(x >= low)) low = x; if (!(x <= high)) high = x }
        }
        return vals
    }
    /** Local time as recorded: UTC shifted by the offset stored with the row. */
    private fun local(r: LogRow) = r.utcMs + r.offsetSec * 1000L
    private fun end(t0: Long) = max(times.last(), t0 + 10_000)
    /** Least height of the value axis on autoscale, so noise is not blown up to full height. */
    private fun least() = when (State.plotUnit) { 0 -> 50.0; 1 -> 15.0; 2 -> 0.002; else -> 20.0 }
    private fun fmt(ms: Long, p: String) = DateTimeFormatter.ofPattern(p, Locale.US).format(Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC))
    private fun nice(span: Double, n: Int): Double {
        val raw = span / n; val m = 10.0.pow(floor(log10(raw))); return m * listOf(1.0, 2.0, 5.0, 10.0).first { it * m >= raw * 0.999 }
    }

    override fun onDraw(c: Canvas) {
        val pal = Palette.current; val a = area
        if (rows.isEmpty()) { if (!waiting) Painter.text(c, "No data in this log yet", width / 2f, height / 2f, 16 * dp, pal.dim); return }
        val v = values(); val climb = State.plotUnit == 3
        if (low.isNaN()) { Painter.text(c, "Recording too short for this long a fit", width / 2f, height / 2f, 15 * dp, pal.dim); return }
        val all0 = times.first(); val t0 = zoom.time?.start?.toLong() ?: all0; val t1 = zoom.time?.endInclusive?.toLong() ?: end(all0)
        // Rows on screen, with one more either side so the line runs off the edges.
        var first = 0; while (first < times.lastIndex && times[first + 1] < t0) first++
        var last = times.lastIndex; while (last > first && times[last - 1] > t1) last--
        var low = Double.NaN; var high = Double.NaN
        for (i in first..last) { val x = v[i]; if (!x.isNaN() && times[i] in t0..t1) { if (!(x >= low)) low = x; if (!(x <= high)) high = x } }
        if (low.isNaN()) { low = this.low; high = this.high }
        var lo = if (climb) min(low, 0.0) else low; var hi = if (climb) max(high, 0.0) else high
        val least = least()
        if (hi - lo < least) { val m = (hi + lo) / 2; lo = m - least / 2; hi = m + least / 2 }
        val lines = (a.height() / (26 * dp)).toInt().coerceIn(1, 6)
        var sy = nice(hi - lo, lines); lo = floor(lo / sy) * sy; hi = ceil(hi / sy) * sy; auto = lo..hi
        zoom.value?.let { lo = it.start; hi = it.endInclusive; sy = nice(hi - lo, lines) }
        shown = lo..hi
        fun px(t: Long) = a.left + ((t - t0).toDouble() / (t1 - t0) * a.width()).toFloat()
        fun py(v: Double) = a.bottom - ((v - lo) / (hi - lo) * a.height()).toFloat()

        val grid = Paint().apply { color = pal.panel; strokeWidth = dp }
        val level = Paint().apply { color = pal.dim; strokeWidth = 1.5f * dp }
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.dim; textSize = 12 * dp; typeface = Painter.bold; textAlign = Paint.Align.RIGHT }
        val dec = if (sy >= 1) 0 else -floor(log10(sy)).toInt()
        for (i in ceil(lo / sy - 1e-6).toLong()..floor(hi / sy + 1e-6).toLong()) {
            val g = i * sy; val zero = abs(g) < sy / 1000; val yy = py(g)
            c.drawLine(a.left, yy, a.right, yy, if (climb && zero) level else grid); c.drawText("%,.${dec}f".format(if (zero) 0.0 else g), a.left - 6 * dp, yy + 4 * dp, txt)
        }
        val steps = longArrayOf(1, 2, 5, 10, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400, 172800, 604800).map { it * 1000 }
        val most = max(2, (a.width() / (62 * dp)).toInt())
        val st = steps.firstOrNull { (t1 - t0) / it < most } ?: steps.last()
        txt.textAlign = Paint.Align.CENTER
        var t = (t0 + st - 1) / st * st
        while (t <= t1) {
            c.drawLine(px(t), a.top, px(t), a.bottom, grid)
            c.drawText(fmt(t, if (st >= 86_400_000L) "MMM d" else if (st < 60_000) "HH:mm:ss" else "HH:mm"), px(t).coerceIn(a.left + 14 * dp, a.right - 16 * dp), a.bottom + 16 * dp, txt); t += st
        }
        c.drawText(fmt(t0, "EEE MMM d yyyy") + (if (fmt(t0, "D") != fmt(t1, "D")) " to " + fmt(t1, "EEE MMM d") else "") + ", local time", a.centerX(), a.bottom + 33 * dp, txt)

        // The line breaks where recording was interrupted and, for altitude, where QNH changed. Pressure does not depend on QNH.
        // Kept between frames, since a fast log has tens of thousands of rows.
        val pk = listOf(key, width, height, t0, t1, shown)
        if (pk != pathKey) {
        pathKey = pk; val limit = Climb.gapLimit(rows); val reset = ArrayList<PointF>()
        val path = Path(); var pen = false
        // With several rows per pixel column, draw each column's full extent: nothing is averaged away and it stays quick.
        val dense = last - first > 2 * a.width(); var col = 0; var n = 0; var colX = 0f; var top = 0f; var bot = 0f; var end = 0f
        fun flush() { if (n > 1) { path.lineTo(colX, top); path.lineTo(colX, bot); path.lineTo(colX, end) }; n = 0 }
        for (i in first..last) {
            if (v[i].isNaN()) { flush(); pen = false; continue }
            val x = px(times[i]); val yy = py(v[i])
            val newQnh = State.plotUnit < 2 && i > 0 && rows[i].qnh != rows[i - 1].qnh
            if (newQnh && times[i] in t0..t1 && v[i] in lo..hi) reset += PointF(x, yy)
            val cut = !pen || newQnh || rows[i].utcMs - rows[i - 1].utcMs > limit
            if (dense && !cut && x.toInt() == col) { top = min(top, yy); bot = max(bot, yy); end = yy; n++; continue }
            flush()
            if (cut) path.moveTo(x, yy) else path.lineTo(x, yy)
            col = x.toInt(); colX = x; top = yy; bot = yy; end = yy; n = 1; pen = true
        }
        flush(); this.path = path; this.reset = reset
        }
        c.save(); c.clipRect(a.left - 2 * dp, a.top - 2 * dp, a.right + 2 * dp, a.bottom + 2 * dp)
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.needle; style = Paint.Style.STROKE; strokeWidth = 2 * dp; strokeJoin = Paint.Join.ROUND })
        if (rows.size == 1) c.drawCircle(px(t0), py(v[0]), 4 * dp, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.needle })
        c.restore()

        reset.forEach { diamond(c, it.x, it.y, pal) }
        if (reset.isNotEmpty()) {
            val s = "first reading after a QNH change"; val half = txt.measureText(s) / 2
            c.drawText(s, a.centerX() + 8 * dp, a.bottom + 50 * dp, txt); diamond(c, a.centerX() - half - 2 * dp, a.bottom + 46 * dp, pal)
        }

        val num = when (State.plotUnit) { 2 -> "%.4f"; 3 -> if (high - low < 20) "%+.1f" else "%+,.0f"; else -> "%,.0f" }; val u = listOf("ft", "m", "atm", "ft/min")[State.plotUnit]
        val head = if (mark in rows.indices && !v[mark].isNaN() && times[mark] in t0..t1) {
            val r = rows[mark]; val x = px(local(r))
            c.drawLine(x, a.top, x, a.bottom, Paint().apply { color = pal.red; strokeWidth = dp })
            if (v[mark] in lo..hi) c.drawCircle(x, py(v[mark]), 4 * dp, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.red })
            fmt(local(r), if (step < 1000) "HH:mm:ss.S" else "HH:mm:ss") + "   " + num.format(v[mark]) + " $u" + if (climb) "" else "   QNH %.2f".format(r.qnh)
        } else "low ${num.format(low)}   high ${num.format(high)} $u"
        Painter.text(c, head, width / 2f, 15 * dp, 15 * dp, pal.mark)
    }

    private fun diamond(c: Canvas, x: Float, y: Float, pal: Palette) {
        val s = 5 * dp; val p = Path().apply { moveTo(x, y - s); lineTo(x + s, y); lineTo(x, y + s); lineTo(x - s, y); close() }
        c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.bg })
        c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.red; style = Paint.Style.STROKE; strokeWidth = 1.5f * dp })
    }

    private var twoFingers = false
    private var before = -1
    /** Middle of the first two fingers, then how far apart they are across and down. */
    private var held = FloatArray(4)
    private fun grab(e: MotionEvent, lifting: Int) {
        val p = (0 until e.pointerCount).filter { it != lifting }; if (p.size < 2) return
        val (i, j) = p; held = floatArrayOf((e.getX(i) + e.getX(j)) / 2, (e.getY(i) + e.getY(j)) / 2, abs(e.getX(i) - e.getX(j)), abs(e.getY(i) - e.getY(j)))
    }

    /** One finger moves the cursor; two pan and zoom. */
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (rows.isEmpty()) return false
        val a = area; val all0 = times.first(); val all1 = end(all0)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { twoFingers = false; before = mark }
            MotionEvent.ACTION_POINTER_DOWN -> { if (!twoFingers) { twoFingers = true; mark = before; invalidate() }; grab(e, -1) }     // the first finger was not a cursor after all
            MotionEvent.ACTION_POINTER_UP -> grab(e, e.actionIndex)
        }
        if (twoFingers) {
            if (e.actionMasked != MotionEvent.ACTION_MOVE || e.pointerCount < 2 || a.width() <= 0 || a.height() <= 0) return true
            val o = held.copyOf(); grab(e, -1)
            // A pinch mostly along one axis leaves the other alone.
            fun scale(was: Float, now: Float, across: Float) = if (min(was, now) > 40 * dp && now > across / 2) (now / was).toDouble() else 1.0
            val sx = scale(o[2], held[2], held[3]); val sy = scale(o[3], held[3], held[2])
            fun fx(x: Float) = ((x - a.left) / a.width()).toDouble()
            fun fy(y: Float) = ((a.bottom - y) / a.height()).toDouble()
            zoom.value(shown, auto, fy(o[1]), fy(held[1]), sy, least() / 25)
            zoom.time(all0.toDouble(), all1.toDouble(), fx(o[0]), fx(held[0]), sx, max(3000.0, step * 5.0))
            invalidate(); return true
        }
        val t0 = zoom.time?.start?.toLong() ?: all0; val t1 = zoom.time?.endInclusive?.toLong() ?: all1
        val t = t0 + ((e.x - a.left) / a.width() * (t1 - t0)).toLong()
        var near = 0; var best = Long.MAX_VALUE
        for (i in times.indices) { val d = abs(times[i] - t); if (d < best) { best = d; near = i } }
        mark = near; invalidate()
        return true
    }
}

class LogActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var plot: PlotView
    private lateinit var stage: FrameLayout
    private lateinit var busy: LinearLayout
    private var plotted: String? = null
    private val showBusy = Runnable { plot.alpha = 0.25f; busy.visibility = View.VISIBLE }
    private var files: List<File> = emptyList()
    private var selected: String? = null
    private var export: View? = null
    private var avgLabel: TextView? = null
    private var avgBar: SeekBar? = null
    private var windows = Climb.windows(0)
    private var loading = false
    private var again = false
    private var nextLoad = 0L
    private var pending: File? = null
    private var builtFor: Any? = null
    private val refresh: () -> Unit = { sync() }
    private val intervals = listOf(0, 1, 2, 5, 10, 15, 30, 60, 120, 300)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        State.init(this)
        root = LinearLayout(this)
        plot = PlotView(this)
        busy = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        stage = FrameLayout(this).apply { addView(plot, FrameLayout.LayoutParams(-1, -1)); addView(busy, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)) }
        selected = b?.getString("sel") ?: State.recording
        pending = b?.getString("pending")?.let { File(it) }
        setContentView(root); Ui.insets(root, Ui.dp(this, 8))
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("sel", selected); o.putString("pending", pending?.path) }
    override fun onResume() { super.onResume(); State.observers += refresh; builtFor = null; sync() }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); builtFor = null; sync() }
    override fun onPause() { super.onPause(); State.observers -= refresh }

    /** Rebuild the controls when something they show has changed; otherwise just reload the plot. */
    private fun sync() {
        files = Logs.list(this)
        val key = listOf(files.map { it.name }, State.recording, State.night, State.plotUnit)
        val rebuilt = key != builtFor
        if (rebuilt) { builtFor = key; build() }
        load(rebuilt)
    }

    private fun build() {
        val pal = Palette.current; val recording = State.recording != null
        // Upright: controls above and below the plot. Sideways: controls in a column, so the plot keeps the full height.
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        Ui.dress(this, root); root.removeAllViews(); (stage.parent as? ViewGroup)?.removeView(stage)
        dressBusy(pal)
        root.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val side = if (wide) LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } else root
        if (wide) root.addView(ScrollView(this).apply { addView(side) }, LinearLayout.LayoutParams(Ui.dp(this, 310), -1))
        if (files.none { it.name == selected }) selected = files.firstOrNull()?.name
        val interval = Ui.spinner(this, intervals.map { if (it == 0) "Max" else "$it s" }, max(0, intervals.indexOf(State.intervalSec))) {
            if (State.intervalSec != intervals[it]) State.intervalSec = intervals[it] }.apply { isEnabled = !recording; alpha = if (recording) 0.5f else 1f }
        side.addView(Ui.row(this, Ui.button(this, "Back") { finish() }, interval,
            Ui.button(this, if (recording) "■  Stop" else "●  Record", pal.red) { toggle() }))
        val rec = State.recording
        val picker = Ui.spinner(this, if (files.isEmpty()) listOf("No logs yet") else files.map { title(it) + if (it.name == rec) "  (recording)" else "" },
            max(0, files.indexOfFirst { it.name == selected })) { i -> files.getOrNull(i)?.let { if (it.name != selected) { selected = it.name; load() } } }
        side.addView(Ui.row(this, picker))
        val units = listOf("Feet", "Meters", "ATM", "Ft/min").mapIndexed { i, s ->
            Ui.button(this, s, if (State.plotUnit == i) pal.mark else pal.dim) { State.plotUnit = i }.apply {
                if (State.plotUnit == i) background = Ui.box(context, pal.bezelLo, pal.mark) } }
        side.addView(Ui.row(this, *units.toTypedArray()))
        avgLabel = null; avgBar = null
        if (State.plotUnit == 3) {
            avgLabel = Ui.label(this, "", 14f, pal.dim)
            val bar = SeekBar(this).apply {
                contentDescription = "Readings fitted for climb rate"
                progressTintList = ColorStateList.valueOf(pal.mark); thumbTintList = ColorStateList.valueOf(pal.mark)
                progressBackgroundTintList = ColorStateList.valueOf(pal.dim); minimumHeight = Ui.dp(context, 48)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, i: Int, user: Boolean) { if (user) { plot.window = windows[i]; showAverage() } }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) { State.climbFit = s.progress }
                })
            }
            avgBar = bar; side.addView(Ui.row(this, avgLabel!!, bar)); setWindows()
        }
        root.addView(stage, if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f))
        export = Ui.button(this, "Export CSV") { files.find { it.name == selected }?.let(::save) }.apply { visibility = View.GONE }
        val drift = Logs.driftFile(this)
        val bottom = arrayListOf(export!!)
        if (drift.exists()) bottom += Ui.button(this, "GPS vs baro CSV", pal.dim) { save(drift) }
        side.addView(Ui.row(this, *bottom.toTypedArray()))
    }

    private fun dressBusy(pal: Palette) {
        val pad = Ui.dp(this, 12); busy.removeAllViews(); busy.setPadding(pad, pad, pad * 3 / 2, pad); busy.background = Ui.box(this, pal.bezelLo, pal.mark)
        busy.addView(ProgressBar(this).apply { indeterminateTintList = ColorStateList.valueOf(pal.mark) }, LinearLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28)))
        busy.addView(Ui.label(this, "Loading log…", 16f, pal.mark).apply { setPadding(pad, 0, 0, 0) })
    }
    /** Shown only when a different log is on its way, and not for ones that open at once. */
    private fun setBusy(on: Boolean) {
        if (on == plot.waiting) return
        plot.waiting = on; stage.removeCallbacks(showBusy)
        if (on) stage.postDelayed(showBusy, 150) else { busy.visibility = View.GONE; plot.alpha = 1f }
    }

    /** Closely spaced logs offer longer averages. */
    private fun setWindows() {
        windows = Climb.windows(plot.step); val i = State.climbFit.coerceIn(0, windows.lastIndex)
        avgBar?.max = windows.lastIndex; avgBar?.progress = i; plot.window = windows[i]; showAverage()
    }
    private fun showAverage() {
        val n = plot.window; val sec = plot.step * n / 1000.0
        avgLabel?.text = when {
            sec < 10 -> "Fit over $n (%.1f s)".format(sec)
            sec < 90 -> "Fit over $n (%.0f s)".format(sec)
            else -> "Fit over $n (%.1f min)".format(sec / 60)
        }
    }

    private fun title(f: File) = f.nameWithoutExtension.split('_').let { p -> if (p.size == 2) p[0] + "  " + p[1].replace('-', ':') else f.name }

    /** Reads the selected log. A fast log being recorded asks for this every second, so unless [force]d big files wait their turn. */
    private fun load(force: Boolean = true) {
        val f = files.find { it.name == selected } ?: run { plot.rows = emptyList(); plotted = null; setBusy(false); return }
        if (f.name != plotted) setBusy(true)
        if (loading) { again = again || force; return }
        if (!force && SystemClock.elapsedRealtime() < nextLoad) return
        loading = true; val began = SystemClock.elapsedRealtime()
        thread { val r = Logs.read(f); runOnUiThread { loading = false; val now = SystemClock.elapsedRealtime(); nextLoad = now + (now - began) * 4
          if (again) { again = false; load() }
          if (selected == f.name) {
            plotted = f.name; setBusy(false)
            if (r.size != plot.rows.size || r.firstOrNull()?.utcMs != plot.rows.firstOrNull()?.utcMs) plot.rows = r
            if (Climb.windows(plot.step) != windows) setWindows()
            plot.invalidate(); showAverage(); export?.visibility = if (r.isEmpty()) View.GONE else View.VISIBLE } } }
    }

    private fun toggle() {
        if (State.recording != null) State.recording = null
        else {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            selected = Logs.create(this).name
            State.recording = selected
        }
        BaroService.sync(this)
    }

    private fun save(f: File) {
        pending = f
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv")
            .putExtra(Intent.EXTRA_TITLE, if (f.name.startsWith("gps")) f.name else "altitude_" + f.name), 3)
    }
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return; val f = pending ?: return
        val ok = try { contentResolver.openOutputStream(uri, "wt")!!.use { o ->
            if (f == Logs.driftFile(this)) f.inputStream().use { it.copyTo(o) }
            else o.bufferedWriter().let { w -> f.forEachLine { l -> Logs.clean(l)?.let { w.write(it); w.write("\n") } }; w.flush() }
        }; true } catch (e: Exception) { false }
        Toast.makeText(this, if (ok) "Exported" else "Export failed", Toast.LENGTH_SHORT).show()
    }
}
