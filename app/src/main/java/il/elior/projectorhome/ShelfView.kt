package il.elior.projectorhome

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** המדף העליון: "תמונה" גדולה בצבע של האפליקציה הנבחרת, עם מעבר רך בין צבעים. */
class ShelfView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private var color = Color.rgb(60, 64, 72)
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val floor = Color.rgb(15, 15, 18)

    fun setColor(target: Int) {
        if (target == color) return
        animator?.cancel()
        animator = ValueAnimator.ofObject(ArgbEvaluator(), color, target).apply {
            duration = 380
            addUpdateListener { color = it.animatedValue as Int; invalidate() }
            start()
        }
    }

    private fun mix(c: Int, toward: Int, t: Float): Int {
        val r = Color.red(c) + (Color.red(toward) - Color.red(c)) * t
        val g = Color.green(c) + (Color.green(toward) - Color.green(c)) * t
        val b = Color.blue(c) + (Color.blue(toward) - Color.blue(c)) * t
        return Color.rgb(r.toInt(), g.toInt(), b.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height * 0.66f
        canvas.drawColor(floor)

        paint.shader = null
        paint.color = mix(color, Color.BLACK, 0.72f)
        canvas.drawRect(0f, 0f, w, h, paint)

        paint.color = mix(color, Color.BLACK, 0.48f)
        path.reset()
        path.moveTo(w * 0.35f, 0f); path.lineTo(w, 0f); path.lineTo(w, h * 0.85f); path.lineTo(w * 0.6f, h * 0.6f); path.close()
        canvas.drawPath(path, paint)

        paint.color = color; paint.alpha = 90
        canvas.drawCircle(w * 0.25f, h * 0.4f, w * 0.13f, paint)
        paint.alpha = 255

        paint.shader = LinearGradient(0f, h * 0.55f, 0f, h, Color.TRANSPARENT, floor, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, h * 0.55f, w, h + 1, paint)
        paint.shader = null
    }
}
