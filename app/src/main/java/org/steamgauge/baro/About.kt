package org.steamgauge.baro

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.min

/** Looks for a newer version on the web page, only when asked. Nothing is downloaded or installed from here. */
object Updates {
    const val SITE = "https://baro.unclemoke.com/"
    const val SOURCE = "https://github.com/unclemoke/altimeter"
    class Release(val code: Long, val name: String)

    fun parse(json: String): Release? = try {
        val o = JSONObject(json); Release(o.getLong("code"), o.getString("name").take(20))
    } catch (e: Exception) { null }

    /** Blocking; null if it cannot be found out. */
    fun latest(): Release? = try {
        val c = URL(SITE + "version.json").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 10_000; c.useCaches = false
            c.setRequestProperty("User-Agent", "baro-altimeter")
            if (c.responseCode == 200) parse(c.inputStream.bufferedReader().readText()) else null
        } finally { c.disconnect() }
    } catch (e: Exception) { null }

    fun installed(c: Context): Release = c.packageManager.getPackageInfo(c.packageName, 0).let { Release(it.longVersionCode, it.versionName ?: "?") }
}

class AboutDialog(private val a: Activity) : Dialog(a) {
    private val pal = Palette.current
    private val note = Ui.label(a, "", 14f, pal.mark)
    private var busy = false
    private val check = Ui.button(a, "Check for update") { check() }

    private fun open(url: String) = try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: ActivityNotFoundException) { note.text = url }

    private fun check() {
        if (busy) return
        busy = true; note.text = "Checking…"
        thread {
            val new = Updates.latest(); val now = Updates.installed(a)
            a.runOnUiThread {
                busy = false
                note.text = when {
                    new == null -> "Could not check. Try again when online."
                    new.code > now.code -> "Version ${new.name} is available from the website."
                    else -> "You have the latest version."
                }
            }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val m = Ui.dp(a, 18)
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(m, m, m, m); background = Ui.box(a, pal.face, pal.bezelHi)
            addView(Ui.label(a, "Altimeter ${Updates.installed(a).name}", 22f))
            addView(Ui.label(a, "By Michael Kelzenberg, created by Claude Opus 5.6. Free, open-source software.\n\nNot for flying: don't rely on it for navigation or safety.", 14f, pal.dim)
                .apply { setPadding(0, m / 2, 0, m / 2) })
            addView(Ui.row(a, Ui.button(a, "Website") { open(Updates.SITE) }, Ui.button(a, "Source") { open(Updates.SOURCE) }))
            addView(Ui.row(a, check))
            addView(note.apply { minLines = 2; gravity = Gravity.CENTER })
            addView(Ui.row(a, Ui.button(a, "Done") { dismiss() }))
        }
        setContentView(ScrollView(a).apply { addView(col) })
        window!!.setBackgroundDrawable(ColorDrawable(0))
        window!!.setLayout(min(a.resources.displayMetrics.widthPixels - 2 * m, Ui.dp(a, 420)), -2)
    }
}
