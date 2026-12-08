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
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var glow: DreamGlow
    private lateinit var clockBox: LinearLayout
    private lateinit var dateView: TextView
    private var apps: List<AppItem> = emptyList()
    private var index = 0
    private var corner = 0

    private val next = object : Runnable {
        override fun run() { step(); main.postDelayed(this, 3 * 60_000L) }
    }
    private val dateTick = object : Runnable {
        override fun run() { dateView.text = dateText(this@BeamDream); main.postDelayed(this, 60_000L) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.rgb(14, 15, 18))
        glow = DreamGlow(this)
        root.addView(glow, FrameLayout.LayoutParams(-1, -1))

        clockBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        clockBox.addView(TextClock(this).apply {
            format12Hour = "HH:mm"; format24Hour = "HH:mm"
            textSize = 96f; setTextColor(Color.WHITE); typeface = resources.getFont(R.font.heebo_light)
            includeFontPadding = false
        })
        dateView = TextView(this).apply {
            textSize = 24f; setTextColor(Color.argb(190, 255, 255, 255))
            typeface = resources.getFont(R.font.heebo_regular); textDirection = View.TEXT_DIRECTION_RTL
        }
        clockBox.addView(dateView)
        root.addView(clockBox, FrameLayout.LayoutParams(-2, -2))
        setContentView(root)

        io.execute {
            val list = try { Apps.load(this) } catch (e: Exception) { emptyList() }
            main.post { apps = list; step() }
        }
    }

    /** האפליקציה הבאה, בפינה הבאה (עם כיוון השעון). */
    private fun step() {
        val d = resources.displayMetrics.density
        corner = (corner + 1) % 4
        val app = apps.getOrNull(index % maxOf(apps.size, 1))
        index++
        val color = app?.color ?: Color.rgb(20, 150, 190)
        val glowRight = corner == 0 || corner == 3
        val glowTop = corner == 0 || corner == 1
        // השעון באותו צד של האור, בגובה ההפוך; הלוגו בצד השני
        val lp = clockBox.layoutParams as FrameLayout.LayoutParams
        lp.gravity = (if (glowRight) Gravity.RIGHT else Gravity.LEFT) or (if (glowTop) Gravity.BOTTOM else Gravity.TOP)
        lp.setMargins((90 * d).toInt(), (80 * d).toInt(), (90 * d).toInt(), (80 * d).toInt())
        (clockBox.getChildAt(0) as TextView).gravity = if (glowRight) Gravity.RIGHT else Gravity.LEFT
        dateView.gravity = if (glowRight) Gravity.RIGHT else Gravity.LEFT
        clockBox.gravity = if (glowRight) Gravity.RIGHT else Gravity.LEFT
        clockBox.animate().alpha(0f).setDuration(700).withEndAction {
            clockBox.layoutParams = lp
            clockBox.animate().alpha(1f).setDuration(900).start()
        }.start()
        io.execute {
            val logo = app?.let { Apps.logoMask(it.banner ?: it.icon, it.banner != null, (glow.height * 0.42f).toInt().coerceAtLeast(1)) }
            main.post { glow.go(color, glowRight, glowTop, logo) }
        }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        main.post(dateTick)
        main.postDelayed(next, 3 * 60_000L)
    }

    override fun onDreamingStopped() {
        main.removeCallbacksAndMessages(null)
        super.onDreamingStopped()
    }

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

/** האור והלוגו. מצויר רק בזמן מעבר (4 שניות), אחר כך נשאר סטטי. */
private class DreamGlow(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val logoPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val m = Matrix()
    private var fromColor = Color.rgb(20, 150, 190); private var toColor = fromColor
    private var fromX = 0.88f; private var fromY = 0f; private var toX = 0.88f; private var toY = 0f
    private var oldLogo: Bitmap? = null; private var logo: Bitmap? = null
    private var logoRight = false; private var oldLogoRight = false
    private var t = 1f

    fun go(color: Int, right: Boolean, top: Boolean, newLogo: Bitmap?) {
        fromColor = mix(fromColor, toColor, t); toColor = color
        fromX = fromX + (toX - fromX) * t; fromY = fromY + (toY - fromY) * t
        toX = if (right) 0.88f else 0.12f; toY = if (top) 0f else 1f
        oldLogo = logo; oldLogoRight = logoRight
        logo = newLogo; logoRight = !right
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 4000
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun mix(a: Int, b: Int, f: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val c = mix(fromColor, toColor, t)
        val cx = w * (fromX + (toX - fromX) * t); val cy = h * (fromY + (toY - fromY) * t)
        val g = RadialGradient(cx, cy, w * 0.55f,
            intArrayOf(Color.argb(150, Color.red(c), Color.green(c), Color.blue(c)), Color.argb(28, Color.red(c), Color.green(c), Color.blue(c)), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        m.reset(); m.setScale(1f, 0.8f, cx, cy); g.setLocalMatrix(m)
        paint.shader = g
        canvas.drawRect(0f, 0f, w, h, paint)
        val light = mix(c, Color.WHITE, 0.35f)
        drawLogo(canvas, oldLogo, oldLogoRight, (1f - t), light)
        drawLogo(canvas, logo, logoRight, t, light)
    }

    private fun drawLogo(canvas: Canvas, b: Bitmap?, right: Boolean, a: Float, color: Int) {
        if (b == null || a <= 0f) return
        logoPaint.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        logoPaint.alpha = (255 * 0.06f * a).toInt()
        val x = if (right) width - b.width - width * 0.06f else width * 0.06f
        val y = (height - b.height) / 2f
        canvas.drawBitmap(b, x, y, logoPaint)
    }
}
