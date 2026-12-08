package il.elior.projectorhome

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * התרעות צבע אדום בעיצוב שלנו.
 * בודק את הנתונים של פיקוד העורף כל 2 שניות (זמינים רק מכתובת בישראל).
 * באזור שנבחר: מסך מלא ל-10 שניות, ואז פס עליון עם ספירה לאחור.
 * זה לא תחליף להתרעה הרשמית.
 */
class RedAlert(private val svc: BeamService) {

    companion object {
        const val URL_ALERTS = "https://www.oref.org.il/warningMessages/alert/alerts.json"
        const val URL_CITIES = "https://www.oref.org.il/Shared/Ajax/GetCitiesMix.aspx?lang=he"
        const val FALLBACK_SECONDS = 90
    }

    /** זמן ההגעה למרחב המוגן לאזור, מהרשימה של פיקוד העורף. אם לא הצלחנו לקרוא - 90. */
    @Volatile private var shelterSeconds = FALLBACK_SECONDS
    @Volatile private var shelterKnown = false

    private fun loadShelterTime(area: String) {
        try {
            val c = URL(URL_CITIES).openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 8000
            c.setRequestProperty("Referer", "https://www.oref.org.il/")
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            val txt = try { c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8) } finally { c.disconnect() }
            val arr = org.json.JSONArray(txt.trim().removePrefix("\uFEFF"))
            val times = (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { (it.optString("label").ifEmpty { it.optString("value") }).startsWith(area) }
                .mapNotNull { it.optInt("migun_time", -1).takeIf { t -> t > 0 } }
            if (times.isNotEmpty()) { shelterSeconds = times.min(); shelterKnown = true }
        } catch (e: Exception) { }
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val audio = svc.getSystemService(AudioManager::class.java)
    @Volatile private var running = false
    private var lastId = ""
    private var view: View? = null
    private var countdownEnd = 0L
    private var focus: AudioFocusRequest? = null

    private fun dp(v: Float) = (v * svc.resources.displayMetrics.density).toInt()
    private val heeboM by lazy { svc.resources.getFont(R.font.heebo_medium) }
    private val heeboR by lazy { svc.resources.getFont(R.font.heebo_regular) }

    fun start() {
        if (running) return
        running = true
        Thread {
            var n = 0
            while (running) {
                if (!shelterKnown && n % 1800 == 0) loadShelterTime(Prefs.alertArea(svc)) // פעם בשעה עד שמצליח
                n++
                try { poll() } catch (e: Exception) { }
                Thread.sleep(2000)
            }
        }.apply { isDaemon = true; name = "red-alert" }.start()
    }

    fun stop() { running = false; main.post { remove() } }

    private fun poll() {
        val area = Prefs.alertArea(svc)
        if (area.isEmpty()) return
        val c = URL(URL_ALERTS).openConnection() as HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = 3000
        c.setRequestProperty("Referer", "https://www.oref.org.il/")
        c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        val body = try { c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8) } finally { c.disconnect() }
        val txt = body.trim().removePrefix("﻿").trim()
        if (txt.isEmpty()) return
        val o = JSONObject(txt)
        val id = o.optString("id")
        if (id.isEmpty() || id == lastId) return
        val data = o.optJSONArray("data") ?: return
        val mine = (0 until data.length()).map { data.getString(it) }.filter { matches(it, area) }
        if (mine.isEmpty()) return
        lastId = id
        val title = o.optString("title")
        main.post { handle(title, mine.joinToString(", "), test = false) }
    }

    private fun matches(name: String, area: String) =
        name.startsWith(area) || (area == "ירושלים" && name.contains("עטרות"))

    /** בדיקה מהגדרות: מציג התרעה מדומה, עם הכיתוב "בדיקה". */
    fun test() = main.post { handle("ירי רקטות וטילים", "ירושלים - בדיקה", test = true) }

    private fun handle(title: String, where: String, test: Boolean) {
        when {
            title.contains("הסתיים") -> { remove(); card(Color.rgb(30, 90, 55), R.drawable.ic_check, "האירוע הסתיים", "אפשר לצאת מהמרחב המוגן", 8000) }
            title.contains("בדקות הקרובות") || title.contains("מקדימה") ->
                card(Color.rgb(58, 42, 6), R.drawable.ic_alert, "התרעה מקדימה · $where", "ייתכן שתישמע אזעקה בדקות הקרובות", 60_000)
            else -> red(title.ifEmpty { "צבע אדום" }, where, test)
        }
    }

    // ---------- צבע אדום: מסך מלא, ואחרי 10 שניות פס עליון ----------

    private fun red(kind: String, where: String, test: Boolean) {
        remove()
        countdownEnd = System.currentTimeMillis() + shelterSeconds * 1000L
        pauseMedia()
        sound(test)
        val full = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(122, 15, 20))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        full.addView(ImageView(svc).apply { setImageResource(R.drawable.ic_alert); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(dp(72f), dp(72f)))
        full.addView(text(if (test) "צבע אדום (בדיקה)" else "צבע אדום", 46f, Color.WHITE, heeboM))
        full.addView(text(kind, 24f, Color.rgb(255, 217, 217), heeboR))
        full.addView(text(where, 34f, Color.WHITE, heeboM).apply { setPadding(0, dp(18f), 0, 0) })
        val num = text("$shelterSeconds", 64f, Color.WHITE, heeboM)
        full.addView(num)
        full.addView(text("היכנסו למרחב המוגן", 26f, Color.WHITE, heeboR))
        show(full, full = true)
        full.announceForAccessibility("צבע אדום. $where. היכנסו למרחב המוגן")
        val tick = object : Runnable {
            override fun run() {
                if (view !== full) return
                num.text = "${secondsLeft()}"
                main.postDelayed(this, 500)
            }
        }
        main.post(tick)
        main.postDelayed({ if (view === full) banner(where, test) }, 10_000)
    }

    private fun banner(where: String, test: Boolean) {
        remove(keepFocus = true)
        val bar = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(179, 20, 27))
            setPadding(dp(28f), dp(14f), dp(28f), dp(14f))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        bar.addView(ImageView(svc).apply { setImageResource(R.drawable.ic_alert); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginEnd = dp(14f) })
        val texts = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text((if (test) "צבע אדום (בדיקה) · " else "צבע אדום · ") + where, 22f, Color.WHITE, heeboM).apply { gravity = Gravity.START })
        val sub = text("היכנסו למרחב המוגן", 16f, Color.rgb(255, 217, 217), heeboR).apply { gravity = Gravity.START }
        texts.addView(sub)
        bar.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val num = text("${secondsLeft()}", 26f, Color.rgb(179, 20, 27), heeboM).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        }
        bar.addView(num, LinearLayout.LayoutParams(dp(58f), dp(58f)))
        show(bar, full = false)
        val tick = object : Runnable {
            override fun run() {
                if (view !== bar) return
                val s = secondsLeft()
                if (s > 0) { num.text = "$s"; main.postDelayed(this, 500) }
                else {
                    num.visibility = View.GONE
                    sub.text = "הישארו במרחב המוגן עד הודעה מפיקוד העורף"
                    releaseFocus()
                    main.postDelayed({ if (view === bar) remove() }, 10 * 60_000L)
                }
            }
        }
        main.post(tick)
    }

    /** כרטיס קטן בפינה: התרעה מקדימה או סיום אירוע. */
    private fun card(bg: Int, icon: Int, title: String, sub: String, ms: Long) {
        if (view != null && countdownEnd > System.currentTimeMillis()) return // לא מסתירים אזעקה פעילה
        remove()
        val c = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22f), dp(16f), dp(22f), dp(16f))
            background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(bg); setStroke(dp(2f), Color.argb(160, 255, 200, 80)) }
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        c.addView(ImageView(svc).apply { setImageResource(icon); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(14f) })
        val t = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        t.addView(text(title, 20f, Color.WHITE, heeboM).apply { gravity = Gravity.START })
        t.addView(text(sub, 16f, Color.rgb(240, 225, 190), heeboR).apply { gravity = Gravity.START })
        c.addView(t)
        show(c, full = false, corner = true)
        c.announceForAccessibility("$title. $sub")
        main.postDelayed({ if (view === c) remove() }, ms)
    }

    // ---------- כלים ----------

    private fun secondsLeft() = ((countdownEnd - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0).toInt()

    private fun text(s: String, size: Float, color: Int, tf: android.graphics.Typeface) = TextView(svc).apply {
        text = s; textSize = size; setTextColor(color); typeface = tf; gravity = Gravity.CENTER
    }

    private fun show(v: View, full: Boolean, corner: Boolean = false) {
        val lp = WindowManager.LayoutParams(
            -1, if (full) -1 else -2,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP
            if (corner) { width = -2; gravity = Gravity.TOP or Gravity.LEFT; x = dp(40f); y = dp(36f) }
        }
        try { wm.addView(v, lp); view = v } catch (e: Exception) { }
    }

    private fun remove(keepFocus: Boolean = false) {
        view?.let { try { wm.removeView(it) } catch (e: Exception) { } }
        view = null
        if (!keepFocus) releaseFocus()
    }

    /** עוצר את מה שמתנגן (סרט, סדרה) כדי שישמעו את האזעקה. */
    private fun pauseMedia() {
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attrs).build()
        try { audio.requestAudioFocus(f); focus = f } catch (e: Exception) { }
    }

    private fun releaseFocus() {
        focus?.let { try { audio.abandonAudioFocusRequest(it) } catch (e: Exception) { } }
        focus = null
    }

    private fun sound(test: Boolean) {
        Thread {
            try {
                val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
                repeat(if (test) 1 else 3) {
                    tg.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 2500)
                    Thread.sleep(2800)
                }
                tg.release()
            } catch (e: Exception) { }
        }.start()
    }
}
