package il.elior.projectorhome

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Shader
import android.icu.text.DateFormat
import android.icu.util.Calendar
import android.icu.util.HebrewCalendar
import android.icu.util.ULocale
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * שומר מסך בעיצוב של מסך הבית: אור רך מפינה בצבע של אפליקציה, הלוגו שלה עמום מאוד ברקע,
 * ושעון גדול ב-Heebo. כל 3 דקות האור עובר בהדרגה לאפליקציה הבאה ולפינה אחרת.
 * בין המעברים לא מצויר כלום - כמעט בלי עבודת מעבד.
 */
class BeamDream : DreamService() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var dateView: TextView
    private val dateTick = object : Runnable {
        override fun run() { dateView.text = dateText(this@BeamDream); main.postDelayed(this, 60_000L) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false
        val d = resources.displayMetrics.density

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.rgb(14, 15, 18))
        root.addView(DustGlow(this), FrameLayout.LayoutParams(-1, -1))

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.RIGHT }
        box.addView(TextClock(this).apply {
            format12Hour = "HH:mm"; format24Hour = "HH:mm"; gravity = Gravity.RIGHT
            textSize = 96f; setTextColor(Color.WHITE); typeface = resources.getFont(R.font.heebo_light)
            includeFontPadding = false
        })
        dateView = TextView(this).apply {
            textSize = 24f; setTextColor(Color.argb(215, 255, 255, 255)); gravity = Gravity.RIGHT
            typeface = resources.getFont(R.font.heebo_regular); textDirection = View.TEXT_DIRECTION_RTL
        }
        box.addView(dateView)
        root.addView(box, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.RIGHT).apply {
            rightMargin = (60 * d).toInt(); bottomMargin = (56 * d).toInt()
        })
        setContentView(root)
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); main.post(dateTick) }
    override fun onDreamingStopped() { main.removeCallbacksAndMessages(null); super.onDreamingStopped() }

    companion object {
        /** התאריך לפי הבחירה: לועזי, עברי או שניהם. */
        fun dateText(c: Context): String {
            val now = java.util.Date()
            val greg = java.text.SimpleDateFormat("EEEE, d בMMMM", java.util.Locale("iw", "IL")).format(now)
            val hebLoc = ULocale("he_IL@calendar=hebrew;numbers=hebr")
            val heb = try {
                DateFormat.getInstanceForSkeleton(HebrewCalendar(), "dMMMMy", hebLoc).format(now)
            } catch (e: Exception) { "" }
            val day = java.text.SimpleDateFormat("EEEE", java.util.Locale("iw", "IL")).format(now)
            return when (Prefs.dreamDate(c)) {
                1 -> greg
                2 -> if (heb.isEmpty()) greg else "$day, $heb"
                else -> if (heb.isEmpty()) greg else "$day · $heb · ${java.text.SimpleDateFormat("d.M.yyyy", java.util.Locale.US).format(now)}"
            }
        }
    }
}

/**
 * האור של מסך הבית, חי: מגיע מהפינה העליונה, זז מעט, מחליף צבע לאט
 * (טורקיז, ירוק-ים, סגול, כתום), וגרגירי אבק מרחפים בתוכו. כ-24 פריימים בשנייה.
 */
private class DustGlow(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val start = android.os.SystemClock.uptimeMillis()
    private val cols = intArrayOf(Color.rgb(20, 150, 190), Color.rgb(60, 190, 170), Color.rgb(110, 110, 230), Color.rgb(200, 120, 70))
    private val rnd = java.util.Random()
    private val n = 80
    private val ang = FloatArray(n) { (Math.PI * (0.45 + rnd.nextFloat() * 0.6)).toFloat() }
    private val rad = FloatArray(n) { rnd.nextFloat() }
    private val size = FloatArray(n) { rnd.nextFloat() * 1.7f + 0.4f }
    private val speed = FloatArray(n) { rnd.nextFloat() * 0.5f + 0.2f }
    private val phase = FloatArray(n) { rnd.nextFloat() * 6f }
    private val reduce = android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    private fun mix(a: Int, b: Int, f: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())

    override fun onDraw(canvas: Canvas) {
        val t = (android.os.SystemClock.uptimeMillis() - start) / 1000f
        val w = width.toFloat(); val h = height.toFloat(); val d = resources.displayMetrics.density
        // צבע: כל צבע כדקה, מעבר רך
        val k = (t / 60f) % cols.size; val i = k.toInt(); var fr = k - i; fr = fr * fr * (3 - 2 * fr)
        val c = mix(cols[i], cols[(i + 1) % cols.size], fr)
        val ox = w * 0.86f + kotlin.math.sin(t / 9f) * 30 * d; val oy = -10 * d
        paint.shader = RadialGradient(ox, oy, w * 0.8f,
            intArrayOf(Color.argb(150, Color.red(c), Color.green(c), Color.blue(c)), Color.argb(38, Color.red(c), Color.green(c), Color.blue(c)), Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        for (j in 0 until n) {
            if (!reduce) { rad[j] += 0.0006f * speed[j] * 1.4f; if (rad[j] > 1f) rad[j] = 0.02f }
            val r = rad[j] * w * 0.75f
            val px = ox + kotlin.math.cos(ang[j]) * r + kotlin.math.sin(t * 0.7f + phase[j]) * 5 * d
            val py = oy + kotlin.math.sin(ang[j]) * r
            dot.alpha = ((1 - rad[j]) * (0.3f + size[j] / 3f) * 255).toInt().coerceIn(0, 255)
            canvas.drawCircle(px, py, size[j] * d, dot)
        }
        if (!reduce) postInvalidateDelayed(42)
    }
}
