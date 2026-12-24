package org.steamgauge.baro

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.*
import android.graphics.*
import android.view.*
import android.widget.RemoteViews
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread
import kotlin.math.abs

/** Small altitude drum over other apps. Drag to move, tap to return to the app, long-press to close. */
class OverlayReadout(private val c: Context) {
    private val wm = c.getSystemService(WindowManager::class.java)
    private val dp = c.resources.displayMetrics.density
    private val lp = WindowManager.LayoutParams((123 * dp).toInt(), (44 * dp).toInt(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START; x = State.overlayX; y = State.overlayY }
    private val steady = SteadyDigits()
    private var ft = if (State.hPa > 0) Math.round(State.altFt / 10) * 10.0 else 0.0

    @SuppressLint("ClickableViewAccessibility")
    private val view = object : View(c) {
        private var x0 = 0; private var y0 = 0; private var tx = 0f; private var ty = 0f; private var drag = false; private var closed = false
        private val hold = Runnable { closed = true; State.overlay = false; BaroService.sync(c) }
        override fun onDraw(g: Canvas) {
            val pal = Palette.current; val m = 7 * dp
            g.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 9 * dp, 9 * dp, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.bezelLo })
            Painter.altDrum(g, RectF(m, m, width - 24 * dp, height - m), ft, pal)
            Painter.text(g, "FT", width - 11 * dp, height / 2f, 12 * dp, pal.dim)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { x0 = lp.x; y0 = lp.y; tx = e.rawX; ty = e.rawY; drag = false; closed = false; postDelayed(hold, 700) }
                MotionEvent.ACTION_MOVE -> {
                    if (!drag && abs(e.rawX - tx) + abs(e.rawY - ty) > 10 * dp) { drag = true; removeCallbacks(hold) }
                    if (drag && !closed) { lp.x = x0 + (e.rawX - tx).toInt(); lp.y = y0 + (e.rawY - ty).toInt(); wm.updateViewLayout(this, lp) }
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(hold)
                    if (drag) { State.overlayX = lp.x; State.overlayY = lp.y }
                    else if (!closed) c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
            }
            return true
        }
    }
    fun attach() = wm.addView(view, lp)
    fun detach() = wm.removeView(view)
    fun show(hPa: Double, ns: Long) {
        steady.feed(hPa, ns)
        val v = steady.feet(State.qnh) ?: return
        if (v != ft) { ft = v; view.invalidate() }
    }
}

/** Home-screen altimeter. Updated by the recorder and when the app closes; otherwise Android allows about every 30 min. */
class AltWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        State.init(c)
        val r = goAsync()
        thread { try { Pressure.once(c); push(c) } finally { r.finish() } }
    }
    companion object {
        fun push(c: Context) {
            val m = AppWidgetManager.getInstance(c); val me = ComponentName(c, AltWidget::class.java)
            if (m.getAppWidgetIds(me).isEmpty() || State.hPa <= 0) return
            val s = 420; val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val g = Canvas(b)
            Painter.altDial(g, s / 2f, s / 2f, s * 0.49f, Palette.current)
            Painter.altMoving(g, s / 2f, s / 2f, s * 0.49f, Palette.current, State.altFt, Math.round(State.altFt / 10) * 10.0, State.qnh, State.qnhTag)
            val v = RemoteViews(c.packageName, R.layout.alt_widget)
            v.setImageViewBitmap(R.id.dial, b)
            v.setTextViewText(R.id.time, LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")))
            v.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            m.updateAppWidget(me, v)
        }
    }
}
