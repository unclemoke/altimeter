package org.steamgauge.baro

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

enum class ThemeMode { DAY, NIGHT, AUTO }

/** Settings and last known values, shared by the screens, the service and the widget. */
@SuppressLint("StaticFieldLeak")
object State {
    lateinit var app: Context; private set
    private lateinit var sp: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    val observers = CopyOnWriteArraySet<() -> Unit>()

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        sp = app.getSharedPreferences("state", Context.MODE_PRIVATE)
    }
    fun changed() { main.post { observers.forEach { it() } } }
    private fun put(f: SharedPreferences.Editor.() -> Unit) { sp.edit().apply(f).apply(); changed() }
    private fun dbl(k: String, d: Double) = sp.getString(k, null)?.toDoubleOrNull() ?: d

    var manual get() = sp.getBoolean("manual", false); set(v) = put { putBoolean("manual", v) }
    var manualQnh get() = dbl("manualQnh", Atmos.STD_QNH); set(v) = put { putString("manualQnh", v.toString()) }
    var checkMin get() = sp.getInt("checkMin", 30); set(v) = put { putInt("checkMin", v) }
    var theme get() = ThemeMode.entries[sp.getInt("theme", 0)]; set(v) = put { putInt("theme", v.ordinal) }
    var baroUnit get() = sp.getInt("baroUnit", 0); set(v) = put { putInt("baroUnit", v) }
    /** Seconds between log rows; 0 records every reading the sensor delivers. */
    var intervalSec get() = sp.getInt("interval", 60); set(v) = put { putInt("interval", v) }
    var plotUnit get() = sp.getInt("plotUnit", 0); set(v) = put { putInt("plotUnit", v) }
    /** Index into [Climb.windows]. */
    var climbFit get() = sp.getInt("climbFit", 2); set(v) = put { putInt("climbFit", v) }
    /** File being recorded, or null. */
    var recording: String? get() = sp.getString("recording", null); set(v) = put { putString("recording", v) }
    var overlay get() = sp.getBoolean("overlay", false); set(v) = put { putBoolean("overlay", v) }
    var overlayX get() = sp.getInt("ox", 40); set(v) = sp.edit().putInt("ox", v).apply()
    var overlayY get() = sp.getInt("oy", 200); set(v) = sp.edit().putInt("oy", v).apply()
    var qnhNote: String get() = sp.getString("note", "")!!; set(v) = put { putString("note", v) }
    var lastTry get() = sp.getLong("lastTry", 0); set(v) = sp.edit().putLong("lastTry", v).apply()

    // Automatic setting and where it came from
    val autoTime get() = sp.getLong("autoTime", 0)
    val autoObs get() = sp.getLong("autoObs", 0)
    val autoStation get() = sp.getString("autoStation", "")!!
    val autoQnh get() = dbl("autoQnh", Atmos.STD_QNH)
    fun setAuto(s: Station) = put {
        putString("autoQnh", s.qnh.toString()); putLong("autoTime", System.currentTimeMillis()); putLong("autoObs", s.obsMs)
        putString("autoStation", "${s.id}  ${s.name}\n${"%.0f".format(s.distKm / 1.852)} nm away")
    }

    // Last position
    val posTime get() = sp.getLong("posTime", 0)
    val lat get() = dbl("lat", 0.0)
    val lon get() = dbl("lon", 0.0)
    fun setPos(la: Double, lo: Double) = put {
        putString("lat", la.toString()); putString("lon", lo.toString()); putLong("posTime", System.currentTimeMillis())
    }

    val qnh get() = if (manual) manualQnh else autoQnh
    /** "MAN", "AUTO", "OLD" once the report is over 3 h old, or "STD" when none has ever been received. */
    val qnhTag get() = when {
        manual -> "MAN"
        autoTime == 0L -> "STD"
        System.currentTimeMillis() - autoObs > 3 * 3600_000L -> "OLD"
        else -> "AUTO"
    }
    val night get() = when (theme) {
        ThemeMode.DAY -> false
        ThemeMode.NIGHT -> true
        ThemeMode.AUTO -> posTime != 0L && Sun.isNight(lat, lon, System.currentTimeMillis())
    }

    @Volatile var hPa = 0.0
    val altFt get() = Atmos.altitudeFt(hPa, qnh)
}
