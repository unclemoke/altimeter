package org.steamgauge.baro

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.os.*
import android.view.*
import android.widget.*
import kotlin.concurrent.thread
import kotlin.math.*

/** Oversized 4-digit setting drum. Drag a digit, or tap above or below its centre. */
class QnhPicker(c: Context, private val onSet: (Double) -> Unit) : View(c) {
    private var hundredths = 2992
    private var wheel = -1; private var downY = 0f; private var baseY = 0f; private var roll = 0.0; private var moved = false
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private val box get() = RectF(width * 0.06f, height * 0.14f, width * 0.94f, height * 0.86f)
    init { contentDescription = "Altimeter setting. Drag a digit, or tap above or below it." }

    fun set(qnh: Double) { if (wheel < 0) { hundredths = (qnh * 100).roundToInt(); invalidate() } }

    override fun onDraw(c: Canvas) {
        val pal = Palette.current
        val pos = Rollers.wheels(hundredths.toDouble(), 4)
        if (wheel >= 0) pos[wheel] = Rollers.wrap(pos[wheel] + roll, 10.0)
        Painter.drum(c, box, pos, pal, if (State.manual) pal.red else pal.needle, dotAfter = 2)
    }
    private fun step(n: Int) {
        val v = hundredths + n * 10.0.pow(wheel).toInt()
        if (v in 2500..3299) { hundredths = v; onSet(v / 100.0) }
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                var x = (e.x - box.left) / (box.width() / 4.3f); if (x > 2.15f) x -= 0.3f
                wheel = 3 - x.toInt().coerceIn(0, 3); downY = e.y; baseY = e.y; roll = 0.0; moved = false
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && abs(e.y - downY) > slop) { moved = true; baseY = e.y }
                if (moved) {
                    val h = box.height() * 0.6f
                    roll = ((e.y - baseY) / h).toDouble()
                    while (roll > 0.5) { step(1); baseY += h; roll -= 1 }
                    while (roll < -0.5) { step(-1); baseY -= h; roll += 1 }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> { if (!moved) { step(if (e.y < box.centerY()) 1 else -1); performClick() }; end() }
            MotionEvent.ACTION_CANCEL -> end()
        }
        return true
    }
    private fun end() { wheel = -1; roll = 0.0; invalidate() }
    override fun performClick(): Boolean { super.performClick(); return true }
}

class QnhDialog(private val a: Activity) : Dialog(a) {
    private val pal = Palette.current
    private val picker = QnhPicker(a) { State.manualQnh = it; if (!State.manual) State.manual = true }
    private val auto = radio("Auto", pal.mark); private val man = radio("Manual", pal.red)
    private val info = Ui.label(a, "", 14f, pal.dim)
    private val reset = Ui.button(a, "Reset 29.92") { stopCal(); State.manualQnh = Atmos.STD_QNH }
    private val cal = Ui.button(a, "GPS cal") { if (calStop == null) startCal() else stopCal() }
    private val check = Ui.button(a, "Check now") { QnhUpdater.poke(a, force = true) }
    private val period = Ui.button(a, "") { State.checkMin = if (State.checkMin == 30) 15 else 30 }
    private val manualRow = Ui.row(a, reset, cal); private val autoRow = Ui.row(a, check, period)
    private var calStop: Array<Boolean>? = null
    private var calNote = ""
    private val ui = Handler(Looper.getMainLooper())

    private fun radio(s: String, color: Int) = RadioButton(a).apply {
        id = View.generateViewId(); text = s; textSize = 18f; typeface = Painter.bold; minHeight = Ui.dp(a, 48)
        val on = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(color, pal.dim))
        setTextColor(on); buttonTintList = on
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val group = RadioGroup(a).apply { orientation = RadioGroup.HORIZONTAL; gravity = Gravity.CENTER
            addView(auto, RadioGroup.LayoutParams(0, -2, 1f)); addView(man, RadioGroup.LayoutParams(0, -2, 1f)) }
        // Switching to manual by hand starts from the value now in use
        man.setOnClickListener { if (!State.manual) { State.manualQnh = State.autoQnh; State.manual = true } }
        auto.setOnClickListener { stopCal(); State.manual = false; QnhUpdater.poke(a) }
        val m = Ui.dp(a, 18)
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(m, m, m, m); background = Ui.box(a, pal.face, pal.bezelHi)
            addView(Ui.label(a, "ALTIMETER SETTING   IN HG", 14f, pal.dim).apply { gravity = Gravity.CENTER })
            addView(picker, LinearLayout.LayoutParams(-1, Ui.dp(a, 130)))
            addView(group); addView(info.apply { minLines = 3 }); addView(manualRow); addView(autoRow)
            addView(Ui.row(a, Ui.button(a, "Done") { dismiss() }))
        }
        setContentView(ScrollView(a).apply { addView(col) })
        window!!.setBackgroundDrawable(ColorDrawable(0))
        val s = a.resources.displayMetrics
        window!!.setLayout(min(s.widthPixels - 2 * m, Ui.dp(a, 420)), -2)
        setOnDismissListener { stopCal() }
        refresh()
    }

    fun refresh() {
        picker.set(State.qnh); picker.invalidate()
        auto.isChecked = !State.manual; man.isChecked = State.manual
        manualRow.visibility = if (State.manual) View.VISIBLE else View.GONE
        autoRow.visibility = if (State.manual) View.GONE else View.VISIBLE
        period.text = "Every ${State.checkMin} min"
        cal.text = if (calStop == null) "GPS cal" else "Cancel cal"
        info.text = if (State.manual) calNote.ifEmpty { "Fixed until you change it." }
        else {
            val age = if (State.autoTime == 0L) "No report yet, using standard 29.92"
            else "${State.autoStation}, reported ${(System.currentTimeMillis() - State.autoObs) / 60000} min ago"
            if (!Gps.allowed(a)) "Location permission is needed to find the nearest airport" else (age + "\n" + State.qnhNote).trim()
        }
    }

    private fun stopCal() { calStop?.set(0, true); calStop = null; calNote = ""; a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    private fun startCal() {
        if (!Gps.allowed(a)) {
            a.requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 1); return
        }
        val stop = arrayOf(false); calStop = stop
        a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        calNote = "Waiting for GPS. Needs open sky."; refresh()
        val app = a.applicationContext
        thread {
            fun post(f: () -> Unit) = ui.post { if (!stop[0]) { f(); refresh() } }
            val fix = Gps.best(app, 150, { stop[0] }, { l, s ->
                val acc = l?.takeIf { it.hasVerticalAccuracy() }?.let { "best so far ±%.0f ft".format(it.verticalAccuracyMeters * Atmos.FT_PER_M) }
                post { calNote = "GPS ${s} s, ${acc ?: "no fix yet, needs open sky"}" }
            }) { l, s, idle -> l.hasVerticalAccuracy() && s >= 15 && (l.verticalAccuracyMeters <= 2 || idle >= 30) }
            val msl = fix?.let { Gps.mslMeters(app, it) }
            val p = if (msl != null && !stop[0]) Pressure.once(app) else null
            val q = if (msl != null && p != null) Atmos.qnhFor(p, msl * Atmos.FT_PER_M) else null
            val acc = fix?.takeIf { it.hasVerticalAccuracy() }?.verticalAccuracyMeters
            post {
                calStop = null; a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                calNote = when {
                    q == null || acc == null -> "No usable GPS altitude. Try again under open sky."
                    q !in 25.0..32.99 -> "GPS altitude gave an impossible setting (%.2f), ignored.".format(q)
                    else -> {
                        Logs.addDrift(app, "gps_cal", p!!, State.qnh, msl!!, acc.toDouble(), null)
                        State.manualQnh = (q * 100).roundToInt() / 100.0
                        "Set from GPS: %.0f ft ±%.0f ft".format(msl * Atmos.FT_PER_M, acc * Atmos.FT_PER_M)
                    }
                }
            }
        }
    }
}
