package org.steamgauge.baro

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.hardware.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.Toast
import kotlin.math.exp

class MainActivity : Activity(), SensorEventListener {
    private lateinit var baro: BaroGauge
    private lateinit var alt: AltGauge
    private lateinit var panel: Panel
    private lateinit var rec: RecIcon
    private lateinit var info: IconButton
    private lateinit var buttons: List<View>
    private var smooth = 0.0
    private val steady = SteadyDigits()
    private var lastNs = 0L
    private var wasNight: Boolean? = null
    private var dialog: QnhDialog? = null
    private var about: AboutDialog? = null
    private val ui = Handler(Looper.getMainLooper())
    private val refresh: () -> Unit = { update() }
    private val tick = object : Runnable { override fun run() { QnhUpdater.poke(this@MainActivity); update(); ui.postDelayed(this, 10_000) } }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        State.init(this)
        baro = BaroGauge(this)
        alt = AltGauge(this) { dialog = QnhDialog(this).also { it.show() } }
        rec = RecIcon(this)
        val theme = IconButton(this, "Day, night or automatic display", Icons::theme)
        val log = IconButton(this, "Recording and logs", Icons::log)
        val over = IconButton(this, "Shrink to a small floating readout", Icons::overlay)
        info = IconButton(this, "About, source code and updates", Icons::info)
        info.setOnClickListener { about = AboutDialog(this).also { it.show() } }
        buttons = listOf(theme, log, over, info)
        theme.setOnClickListener {
            State.theme = ThemeMode.entries[(State.theme.ordinal + 1) % 3]
            if (State.theme == ThemeMode.AUTO) { askLocation(); QnhUpdater.poke(this) }
        }
        for (v in listOf(log, rec)) v.setOnClickListener { startActivity(Intent(this, LogActivity::class.java)) }
        over.setOnClickListener { miniaturize() }
        panel = Panel(this, baro, alt, theme, log, over, rec, info)
        setContentView(panel)
        Ui.insets(panel)
        if (Pressure.sensor(this) == null) Toast.makeText(this, "This phone has no barometer", Toast.LENGTH_LONG).show()
        if (b == null && !State.manual) askLocation()
    }

    private fun askLocation() {
        if (!Gps.allowed(this)) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
    }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { QnhUpdater.poke(this) }

    /** Swap the app for the floating readout. Coming back to the app, by any route, removes it again. */
    private fun miniaturize() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow \"display over other apps\", then tap again", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        State.overlay = true
        BaroService.sync(this)
        moveTaskToBack(true)
    }

    override fun onResume() {
        super.onResume()
        State.observers += refresh
        smooth = 0.0; steady.reset()
        Pressure.sensor(this)?.let { Pressure.manager(this).registerListener(this, it, 100_000) }
        val wasMini = State.overlay
        if (wasMini) State.overlay = false
        if (State.recording != null || wasMini) BaroService.sync(this)     // also revives it if the system killed it
        tick.run()
    }
    override fun onPause() {
        super.onPause()
        Pressure.manager(this).unregisterListener(this)
        State.observers -= refresh
        ui.removeCallbacks(tick)
        AltWidget.push(this)
    }
    override fun onDestroy() { dialog?.dismiss(); about?.dismiss(); super.onDestroy() }

    override fun onSensorChanged(e: SensorEvent) {
        val p = e.values[0].toDouble()
        val dt = (e.timestamp - lastNs) / 1e9; lastNs = e.timestamp
        smooth = if (smooth == 0.0 || dt !in 0.0..2.0) p else smooth + (p - smooth) * (1 - exp(-dt / 1.0))
        State.hPa = smooth
        baro.target = smooth / Atmos.HPA_PER_ATM; alt.target = State.altFt
        steady.feed(p, e.timestamp); showDigits()
    }
    private fun showDigits() { steady.feet(State.qnh)?.let { alt.digits = it } }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun update() {
        if (State.hPa > 0) alt.target = State.altFt
        showDigits()
        rec.visibility = if (State.recording != null) View.VISIBLE else View.INVISIBLE
        info.visibility = if (State.recording != null) View.INVISIBLE else View.VISIBLE
        if (wasNight != State.night) { wasNight = State.night; Ui.dress(this, panel) }
        baro.invalidate(); alt.invalidate(); buttons.forEach { it.invalidate() }
        dialog?.takeIf { it.isShowing }?.refresh()
    }
}
