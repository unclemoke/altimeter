package org.steamgauge.baro

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.*
import android.os.*
import java.io.File
import java.util.TimeZone

/**
 * Runs while recording and/or while the floating readout is shown.
 *
 * Recording wakes the phone for a moment at each interval, averages about 1.5 s of readings, writes a row and lets it
 * sleep again. The sensor advertises a buffer that should fill during sleep, but on the phone this was tested on most of those
 * readings never arrive, so it is not relied on.
 *
 * Below 15 s, too short for alarms, it keeps the phone awake and records from a continuous stream instead.
 */
class BaroService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var work: Handler
    private lateinit var wake: PowerManager.WakeLock
    private val sm by lazy { Pressure.manager(this) }
    private val burst = ArrayList<Double>()
    private var tickNs = 0L
    private var file: File? = null
    private var overlay: OverlayReadout? = null
    private var overlayLive = false
    @Volatile private var logging = false

    override fun onBind(i: Intent?) = null

    private val logListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (e.timestamp < tickNs) return                 // left over from before the phone woke
            burst += e.values[0].toDouble()
            if (burst.size >= 15) finishBurst()
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    private val timeout = Runnable { finishBurst() }

    /** Runs on the work thread, holding the wake lock until the row is written. */
    private fun sample() {
        if (!logging || State.intervalSec < STREAM_BELOW) return
        wake.acquire(15_000)
        work.removeCallbacks(timeout); sm.unregisterListener(logListener)
        burst.clear(); tickNs = SystemClock.elapsedRealtimeNanos()
        sm.registerListener(logListener, Pressure.sensor(this), 100_000, work)
        work.postDelayed(timeout, 5000)
        schedule()
        QnhUpdater.poke(this)
    }
    private fun finishBurst() {
        work.removeCallbacks(timeout); sm.unregisterListener(logListener)
        try {
            if (logging && burst.isNotEmpty()) { row(System.currentTimeMillis(), burst.average()) }
        } finally { burst.clear(); if (wake.isHeld) wake.release() }
    }
    private lateinit var streamWake: PowerManager.WakeLock
    private var ticker: Ticker? = null                       // null while streaming means every reading becomes a row
    private var streamPoke = 0L; private var lastChanged = 0L; private var lastShown = 0L; private var lastSync = 0L
    private val streamListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (!logging) return
            val up = SystemClock.elapsedRealtime(); val late = up - e.timestamp / 1_000_000
            val t = System.currentTimeMillis() - if (late in 0..5000) late else 0
            val p = e.values[0].toDouble(); val k = ticker
            if (k == null) row(t, p, true) else k.add(t, p)?.let { (at, mean) -> row(at, mean) }
            if (up - streamPoke > 10_000) { streamPoke = up; QnhUpdater.poke(this@BaroService) }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    @SuppressLint("WakelockTimeout")                         // held for as long as the user keeps recording
    private fun startStream() {
        val step = State.intervalSec
        ticker = if (step == 0) null else Ticker(step * 1000L)
        streamWake.acquire()
        sm.registerListener(streamListener, Pressure.sensor(this), if (step == 0) SensorManager.SENSOR_DELAY_FASTEST else 100_000, work)
    }
    private fun stopStream() { sm.unregisterListener(streamListener); if (streamWake.isHeld) streamWake.release() }

    private var lastPoke = 0L
    private val overlayListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            State.hPa = e.values[0].toDouble(); overlay?.show(State.hPa, e.timestamp)
            val now = SystemClock.elapsedRealtime()                 // keep QNH fresh whenever the readout is on screen
            if (now - lastPoke > 10_000) { lastPoke = now; QnhUpdater.poke(this@BaroService) }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                TICK -> { wake.acquire(15_000); work.post { sample() } }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> syncOverlay()
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")         // older versions have no such flag
    override fun onCreate() {
        super.onCreate()
        State.init(this)
        thread = HandlerThread("baro").apply { start() }
        work = Handler(thread.looper)
        val pm = getSystemService(PowerManager::class.java)
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "baro:log").apply { setReferenceCounted(false) }
        streamWake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "baro:stream").apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Altitude", NotificationManager.IMPORTANCE_LOW))
        val events = IntentFilter(TICK).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, events, RECEIVER_NOT_EXPORTED) else registerReceiver(receiver, events)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == STOP_LOG) State.recording = null
        goForeground()
        syncLogging(); syncOverlay()
        if (State.recording == null && !State.overlay) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        return START_STICKY
    }

    private fun goForeground() {
        val special = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            startForeground(1, notification(), if (Gps.allowed(this)) special or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else special)
        } catch (e: SecurityException) {   // restarted by the system in the background: record without GPS
            startForeground(1, notification(), special)
        }
    }

    private fun syncLogging() {
        val name = State.recording
        if (name != null && !logging) {
            val f = File(Logs.dir(this), name)
            Logs.mend(f)
            file = f
            logging = true
            if (State.intervalSec < STREAM_BELOW) startStream() else work.post { sample() }
        } else if (name == null && logging) {
            getSystemService(AlarmManager::class.java).cancel(tick())
            logging = false
            stopStream()
        }
    }

    private fun row(t: Long, hPa: Double, millis: Boolean = false) {
        State.hPa = hPa
        val qnh = State.qnh
        val up = SystemClock.elapsedRealtime()               // rows can come 10 times a second; the displays and the flash need not
        val sync = up - lastSync >= 9_000; if (sync) lastSync = up
        file?.let { Logs.append(it, Logs.format(LogRow(t, TimeZone.getDefault().getOffset(t) / 1000, Atmos.altitudeFt(hPa, qnh), qnh), millis), sync) }
        if (up - lastShown >= 9_000) { lastShown = up; getSystemService(NotificationManager::class.java).notify(1, notification()); AltWidget.push(this) }
        if (up - lastChanged >= 900) { lastChanged = up; State.changed() }
    }

    private fun tick() = PendingIntent.getBroadcast(this, 0, Intent(TICK).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE)
    /** Aligned to the clock, so rows fall on whole intervals. */
    private fun schedule() {
        val step = State.intervalSec * 1000L; var wait = step - System.currentTimeMillis() % step
        if (wait < 6000) wait += step                            // Android will not set alarms closer than 5 s
        getSystemService(AlarmManager::class.java).setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + wait, tick())
    }

    private fun syncOverlay() {
        val on = State.overlay && android.provider.Settings.canDrawOverlays(this)
        if (on && overlay == null) overlay = OverlayReadout(this).also { it.attach() }
        if (!on) { overlay?.detach(); overlay = null }
        val live = on && getSystemService(PowerManager::class.java).isInteractive
        if (live && !overlayLive) sm.registerListener(overlayListener, Pressure.sensor(this), 500_000, Handler(mainLooper))
        if (!live && overlayLive) sm.unregisterListener(overlayListener)
        overlayLive = live
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(open).setShowWhen(false)
            .setContentTitle(if (State.hPa > 0) "%,.0f ft".format(State.altFt) else "Altimeter")
            .setContentText((if (State.recording != null) if (State.intervalSec == 0) "Recording at full speed" else "Recording every ${State.intervalSec} s" else "Floating readout on") +
                "   QNH %.2f".format(State.qnh))
        if (State.recording != null) b.addAction(Notification.Action.Builder(null, "Stop recording",
            PendingIntent.getService(this, 1, Intent(this, BaroService::class.java).setAction(STOP_LOG), PendingIntent.FLAG_IMMUTABLE)).build())
        return b.build()
    }

    override fun onDestroy() {
        getSystemService(AlarmManager::class.java).cancel(tick())
        unregisterReceiver(receiver)
        stopStream(); sm.unregisterListener(logListener); sm.unregisterListener(overlayListener)
        overlay?.detach(); if (wake.isHeld) wake.release()
        thread.quitSafely()
        super.onDestroy()
    }

    companion object {
        private const val TICK = "org.steamgauge.baro.TICK"
        private const val STOP_LOG = "org.steamgauge.baro.STOP_LOG"
        private const val STREAM_BELOW = 15
        private const val CHANNEL = "altitude"
        /** Call after changing State.recording or State.overlay, from a visible screen or [Resume]. */
        fun sync(c: Context) { c.startForegroundService(Intent(c, BaroService::class.java)) }
    }
}

/** Carries on with an unfinished recording after the phone restarts or the app is updated. */
class Resume : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        State.init(c)
        if (State.recording != null) BaroService.sync(c)
    }
}
