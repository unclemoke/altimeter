package org.steamgauge.baro

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.*
import android.location.*
import android.location.altitude.AltitudeConverter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

object Pressure {
    fun manager(c: Context) = c.getSystemService(SensorManager::class.java)!!
    fun sensor(c: Context): Sensor? = manager(c).getDefaultSensor(Sensor.TYPE_PRESSURE)

    /** Blocking average over about a second. Call off the main thread. */
    fun once(c: Context): Double? {
        val s = sensor(c) ?: return null
        val t = HandlerThread("baro-once").apply { start() }
        val q = LinkedBlockingQueue<Double>()
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { q.add(e.values[0].toDouble()) }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        try {
            manager(c).registerListener(l, s, 100_000, Handler(t.looper))
            val got = ArrayList<Double>()
            while (got.size < 10) got += q.poll(3, TimeUnit.SECONDS) ?: break
            return if (got.isEmpty()) null else got.average().also { State.hPa = it }
        } finally { manager(c).unregisterListener(l); t.quitSafely() }
    }
}

object Gps {
    fun allowed(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Blocking. Runs GPS until [done] (best fix, seconds elapsed, seconds since it last improved) or the time limit. */
    @SuppressLint("MissingPermission")
    fun best(c: Context, maxSec: Int, cancelled: () -> Boolean = { false }, progress: (Location?, Int) -> Unit = { _, _ -> },
             done: (Location, Int, Int) -> Boolean): Location? {
        val lm = c.getSystemService(LocationManager::class.java)
        if (!allowed(c) || !lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return null
        val q = LinkedBlockingQueue<Location>()
        val l = Listener { q.add(it) }
        val main = Handler(Looper.getMainLooper())
        val nmea = OnNmeaMessageListener { s, _ -> geoid(s)?.let { separation = it } }
        val start = SystemClock.elapsedRealtime()
        fun sec() = ((SystemClock.elapsedRealtime() - start) / 1000).toInt()
        var best: Location? = null; var improved = 0
        try {
            separation = null
            if (Build.VERSION.SDK_INT < 34) lm.addNmeaListener(nmea, main)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, l, Looper.getMainLooper())
            while (sec() < maxSec && !cancelled()) {
                val f = q.poll(1, TimeUnit.SECONDS)
                if (f != null && (best == null || score(f) < score(best) - 0.05)) { best = f; improved = sec() }
                progress(best, sec())
                if (best != null && done(best, sec(), sec() - improved)) break
            }
        } finally { lm.removeUpdates(l); lm.removeNmeaListener(nmea) }
        return best
    }
    /** Written out in full: before Android 11 the system calls all four, and a lambda only has the first. */
    private class Listener(val got: (Location) -> Unit) : LocationListener {
        override fun onLocationChanged(l: Location) = got(l)
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
        @Deprecated("Deprecated in Java") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
    }

    /** How far sea level is above the ellipsoid here, metres, as last reported by the receiver itself. Used before Android 14. */
    @Volatile private var separation: Double? = null
    /** That height from a GGA sentence with a fix, otherwise null. */
    fun geoid(nmea: String): Double? {
        val p = nmea.trim().split(','); if (p.size < 13 || !p[0].startsWith("$") || !p[0].endsWith("GGA")) return null
        return if ((p[6].toIntOrNull() ?: 0) > 0 && p[12] == "M") p[11].toDoubleOrNull() else null
    }

    private fun score(l: Location) = if (l.hasVerticalAccuracy()) l.verticalAccuracyMeters else 1000f

    /** Height above mean sea level in metres. Raw GPS altitude is above the ellipsoid. Blocking. */
    fun mslMeters(c: Context, l: Location): Double? {
        if (!l.hasAltitude()) return null
        if (Build.VERSION.SDK_INT < 34) return separation?.let { l.altitude - it }
        if (!l.hasMslAltitude()) try { AltitudeConverter().addMslAltitudeToLocation(c, l) } catch (e: Exception) { return null }
        return if (l.hasMslAltitude()) l.mslAltitudeMeters else null
    }

    /** Coarse position from Wi-Fi or cell, for when GPS cannot see the sky. */
    @SuppressLint("MissingPermission")
    fun coarse(c: Context): Location? {
        val lm = c.getSystemService(LocationManager::class.java)
        if (!allowed(c) || !lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) return null
        val f = CompletableFuture<Location?>()
        val cancel = CancellationSignal()
        val old = Listener { f.complete(it) }
        if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(LocationManager.NETWORK_PROVIDER, cancel, Runnable::run) { f.complete(it) }
        else @Suppress("DEPRECATION") lm.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, old, Looper.getMainLooper())
        return try { f.get(20, TimeUnit.SECONDS) } catch (e: Exception) { cancel.cancel(); null } finally { lm.removeUpdates(old) }
    }
}

/** The one place that decides when to use GPS and the network. */
object QnhUpdater {
    private val busy = AtomicBoolean()
    private val pool = Executors.newSingleThreadExecutor()

    private fun online(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    /** Cheap to call often: does nothing unless a check is due. */
    fun poke(c: Context, force: Boolean = false) {
        val wantQnh = !State.manual
        val wantPos = State.theme == ThemeMode.AUTO
        if (!wantQnh && !wantPos || !Gps.allowed(c)) return
        val now = System.currentTimeMillis()
        val period = State.checkMin * 60_000L
        val due = wantQnh && now - State.autoTime >= period || wantPos && now - State.posTime >= period
        // After a failure wait 5 min; a clock set backwards must not block checks.
        if (!force && (!due || now - State.lastTry in 0 until 300_000L)) return
        if (!busy.compareAndSet(false, true)) return
        val wl = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "baro:qnh")
        wl.acquire(180_000)
        pool.execute {
            try { run(c.applicationContext, wantQnh) }
            catch (e: java.io.IOException) {      // the download failed, not GPS: worth another try in a minute
                State.lastTry = System.currentTimeMillis() - 240_000; State.qnhNote = "Download failed, will retry"
            } catch (e: Exception) { State.qnhNote = "Check failed: ${e.javaClass.simpleName}" }
            finally { busy.set(false); if (wl.isHeld) wl.release() }
        }
    }

    private fun run(c: Context, wantQnh: Boolean) {
        if (wantQnh && !online(c)) {      // no internet: leave GPS off, and look again soon since this costs nothing
            State.qnhNote = "No internet, keeping last setting"; return
        }
        State.lastTry = System.currentTimeMillis()
        State.qnhNote = "Checking..."
        // If only the download failed last time, the position is still fresh enough to reuse.
        val reuse = System.currentTimeMillis() - State.posTime < State.checkMin * 60_000L && State.autoTime < State.posTime
        // GPS can take most of a minute indoors, so first get a setting for the last known (or coarse) position.
        if (State.posTime == 0L) Gps.coarse(c)?.let { State.setPos(it.latitude, it.longitude) }
        val la = State.lat; val lo = State.lon
        val quick = if (wantQnh && State.posTime != 0L) Metar.fetch(la, lo) else null
        if (quick != null) State.setAuto(quick)
        var fix: Location? = null
        if (!reuse) {
            fix = Gps.best(c, 45) { l, _, _ -> l.hasVerticalAccuracy() && l.verticalAccuracyMeters <= 6 }
            val at = fix ?: Gps.coarse(c)
            if (at == null) { State.qnhNote = if (quick != null) "No position fix, used last known position" else "No position fix"; return }
            State.setPos(at.latitude, at.longitude)
        }
        if (!wantQnh) { State.qnhNote = ""; return }
        val st = quick?.takeIf { Metar.distKm(la, lo, State.lat, State.lon) < 1 } ?: Metar.fetch(State.lat, State.lon)
        if (st == null) { State.qnhNote = "No airport report available"; return }
        State.setAuto(st); State.qnhNote = ""
        if (fix != null && fix.hasVerticalAccuracy()) {
            val msl = Gps.mslMeters(c, fix); val p = Pressure.once(c)
            if (msl != null && p != null) Logs.addDrift(c, "auto", p, st.qnh, msl, fix.verticalAccuracyMeters.toDouble(), st)
        }
    }
}
