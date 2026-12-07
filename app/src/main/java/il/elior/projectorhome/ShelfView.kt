package il.elior.projectorhome

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * המדף העליון: אור רך בצבע האפליקציה שנשפך מהפינה העליונה,
 * ומאחוריו הלוגו של האפליקציה בענק ובשקיפות.
 */
class ShelfView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private val floor = Color.rgb(15, 15, 18)
    private var color = Color.rgb(60, 64, 72)
    private var logo: Bitmap? = null
    private var oldLogo: Bitmap? = null
    private var fade = 1f
    private var colorAnim: ValueAnimator? = null
    private var fadeAnim: ValueAnimator? = null
    private var zoomAnim: ValueAnimator? = null
    private var zoom = 1f
    private var oldZoom = 1f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private val dst = RectF()

    fun show(target: Int, newLogo: Bitmap?) {
        if (target != color) {
            colorAnim?.cancel()
            colorAnim = ValueAnimator.ofObject(ArgbEvaluator(), color, target).apply {
                duration = 380
                addUpdateListener { color = it.animatedValue as Int; invalidate() }
                start()
            }
        }
        if (newLogo !== logo) {
            fadeAnim?.cancel()
            oldLogo = logo
            logo = newLogo
            fade = 0f
            oldZoom = zoom
            fadeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 700
                addUpdateListener { fade = it.animatedValue as Float; invalidate() }
                start()
            }
            // הלוגו נכנס ומתקרב לאט, כמו פתיח של סרט
            zoomAnim?.cancel()
            zoom = 1f
            zoomAnim = ValueAnimator.ofFloat(1f, 1.12f).apply {
                duration = 6000
                interpolator = android.view.animation.DecelerateInterpolator(1.6f)
                addUpdateListener { zoom = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }

    private fun withAlpha(c: Int, a: Float) = Color.argb((a * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    private fun dark(c: Int, t: Float): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv); hsv[2] *= t
        return Color.HSVToColor(hsv)
    }

    private fun light(c: Int): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
        hsv[1] *= 0.55f; hsv[2] = 1f
        return Color.HSVToColor(hsv)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(floor)

        // אור רך מהפינה העליונה (אליפסה: רחבה לרוחב, נמוכה לגובה)
        val cx = w * 0.85f
        val r = w * 0.8f
        val g = RadialGradient(
            cx, 0f, r,
            intArrayOf(withAlpha(color, 0.72f), withAlpha(dark(color, 0.55f), 0.34f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        matrix.reset(); matrix.setScale(1f, 0.85f, cx, 0f); g.setLocalMatrix(matrix)
        glowPaint.shader = g
        canvas.drawRect(0f, 0f, w, h, glowPaint)

        // לוגו ענק ומעומעם, בצד הנגדי לכותרת
        val tint = light(color)
        oldLogo?.let { drawLogo(canvas, it, (1f - fade) * 0.22f, tint, w, h, oldZoom) }
        logo?.let { drawLogo(canvas, it, fade * 0.22f, tint, w, h, zoom) }
    }

    private fun drawLogo(canvas: Canvas, bmp: Bitmap, alpha: Float, tint: Int, w: Float, h: Float, z: Float) {
        if (alpha <= 0.001f) return
        val targetH = h * 0.62f * z
        val targetW = targetH * bmp.width / bmp.height
        val left = -w * 0.03f
        val top = h * 0.0f
        dst.set(left, top, left + targetW, top + targetH)
        logoPaint.alpha = (alpha * 255).toInt()
        logoPaint.colorFilter = android.graphics.PorterDuffColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(bmp, null, dst, logoPaint)
    }
}
