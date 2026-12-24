package org.steamgauge.baro

import android.app.*
import android.graphics.*
import android.os.*
import android.view.*
import android.view.MotionEvent.*
import java.io.File

/** Drives the plot off screen with made-up touches, so it works with the phone locked. Pictures go to cache/probe. */
class Probe : Instrumentation() {
    override fun onCreate(b: Bundle?) { super.onCreate(b); start() }
    override fun onStart() {
        val out = StringBuilder()
        try {
            val dir = File(targetContext.cacheDir, "probe").apply { mkdirs() }
            val f = Logs.list(targetContext).maxBy { it.length() }; val rows = Logs.read(f)
            runOnMainSync {
                State.init(targetContext); val p = PlotView(targetContext); p.rows = rows
                val w = 1032; val h = 1500; p.measure(View.MeasureSpec.makeMeasureSpec(w, 1 shl 30), View.MeasureSpec.makeMeasureSpec(h, 1 shl 30)); p.layout(0, 0, w, h)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
                fun shot(n: String?): Long { val s = System.nanoTime(); c.drawColor(Color.BLACK); p.draw(c); val ms = (System.nanoTime() - s) / 1000000
                    if (n != null) { File(dir, "$n.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) } }; return ms }
                fun send(a: Int, vararg xy: Float) { val n = xy.size / 2
                    val e = MotionEvent.obtain(0, SystemClock.uptimeMillis(), a, n, Array(n) { i -> MotionEvent.PointerProperties().apply { id = i } },
                        Array(n) { i -> MotionEvent.PointerCoords().apply { x = xy[2 * i]; y = xy[2 * i + 1] } }, 0, 0, 1f, 1f, 0, 0, 0, 0)
                    p.dispatchTouchEvent(e); e.recycle() }
                /** Fingers go from [a] to [b] (x0,y0,x1,y1); returns the slowest frame. */
                fun two(a: FloatArray, b: FloatArray): Long { var worst = 0L
                    send(ACTION_DOWN, a[0], a[1]); send(ACTION_POINTER_DOWN or (1 shl 8), *a)
                    for (k in 1..10) { send(ACTION_MOVE, *FloatArray(4) { a[it] + (b[it] - a[it]) * k / 10 }); worst = maxOf(worst, shot(null)) }
                    send(ACTION_POINTER_UP or (1 shl 8), *b); send(ACTION_UP, b[0], b[1]); return worst }
                shot(null); out.append("rows ${rows.size}\n")
                shot("0start")
                send(ACTION_DOWN, 600f, 700f); send(ACTION_UP, 600f, 700f); shot("1cursor")
                val acr = floatArrayOf(500f, 700f, 700f, 710f); val wide = floatArrayOf(200f, 700f, 1000f, 710f)
                repeat(3) { out.append("pinch across, slowest frame ${two(acr, wide)} ms\n") }; shot("2across")
                out.append("pan ${two(floatArrayOf(400f, 700f, 600f, 700f), floatArrayOf(700f, 700f, 900f, 700f))} ms\n"); shot("3pan")
                two(floatArrayOf(600f, 600f, 610f, 800f), floatArrayOf(600f, 300f, 610f, 1200f)); shot("4down")
                repeat(8) { two(acr, wide) }; shot("5limit")
                repeat(12) { two(wide, acr) }; shot("6out")
            }
            var ms = SystemClock.elapsedRealtime(); f.useLines { l -> l.forEach { try { java.time.Instant.parse(it.substringBefore(',')) } catch (e: Exception) { } } }
            out.append("standard date parser alone ${SystemClock.elapsedRealtime() - ms} ms\n")
            ms = SystemClock.elapsedRealtime(); val again = Logs.read(f); out.append("whole read ${SystemClock.elapsedRealtime() - ms} ms, ${again.size} rows\n")
            // The real log page; it opens on the newest log.
            val act = startActivitySync(android.content.Intent(targetContext, LogActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            for (n in listOf("a", "b", "c", "d")) { SystemClock.sleep(if (n == "a") 250 else 700); runOnMainSync {
                val r = act.window.decorView; val b = Bitmap.createBitmap(r.width, r.height, Bitmap.Config.ARGB_8888); r.draw(Canvas(b))
                File(dir, "page_$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } } }
            out.append("ok")
        } catch (e: Throwable) { out.append(e.stackTraceToString()) }
        finish(Activity.RESULT_OK, Bundle().apply { putString("stream", out.toString()) })
    }
}
