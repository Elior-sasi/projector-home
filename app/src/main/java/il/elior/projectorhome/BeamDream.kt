package il.elior.projectorhome

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.service.dreams.DreamService
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import kotlin.math.cos
import kotlin.math.sin

/** שומר מסך קליל: כתם אור רך שנע לאט על שחור, ושעון שזז מעט כל דקה. */
class BeamDream : DreamService() {

    private var clockBox: LinearLayout? = null
    private val tick = object : Runnable {
        override fun run() {
            clockBox?.let { box ->
                val d = resources.displayMetrics.density
                box.translationX = ((Math.random() - 0.5) * 60 * d).toFloat()
                box.translationY = ((Math.random() - 0.5) * 40 * d).toFloat()
            }
            clockBox?.postDelayed(this, 60_000)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        root.addView(GlowView(this), FrameLayout.LayoutParams(-1, -1))

        val heebo = resources.getFont(R.font.heebo_light)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.RIGHT
        }
        box.addView(TextClock(this).apply {
            format12Hour = "HH:mm"; format24Hour = "HH:mm"
            textSize = 88f; setTextColor(Color.WHITE); typeface = heebo
        })
        box.addView(TextClock(this).apply {
            format12Hour = "EEEE, d בMMMM"; format24Hour = "EEEE, d בMMMM"
            textSize = 22f; setTextColor(Color.argb(170, 255, 255, 255))
            typeface = resources.getFont(R.font.heebo_regular)
        })
        val d = resources.displayMetrics.density
        root.addView(box, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.RIGHT).apply {
            rightMargin = (90 * d).toInt(); bottomMargin = (80 * d).toInt()
        })
        clockBox = box
        setContentView(root)
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); clockBox?.post(tick) }
    override fun onDreamingStopped() { clockBox?.removeCallbacks(tick); super.onDreamingStopped() }
}

/** האור הנודד. מצויר כ-20 פעמים בשנייה כדי לחסוך במעבד. */
private class GlowView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private val start = SystemClock.uptimeMillis()
    private val hsv = floatArrayOf(210f, 0.55f, 0.85f)

    override fun onDraw(canvas: Canvas) {
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w * (0.5f + 0.32f * sin(t / 47f))
        val cy = h * (0.42f + 0.22f * cos(t / 61f))
        hsv[0] = (210f + t * 0.6f) % 360f
        val c = Color.HSVToColor(hsv)
        val g = RadialGradient(cx, cy, w * 0.45f,
            intArrayOf(Color.argb(95, Color.red(c), Color.green(c), Color.blue(c)), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        m.reset(); m.setScale(1f, 0.75f, cx, cy); g.setLocalMatrix(m)
        paint.shader = g
        canvas.drawRect(0f, 0f, w, h, paint)
        postInvalidateDelayed(50)
    }
}
