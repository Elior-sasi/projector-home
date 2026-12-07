package il.elior.projectorhome

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.provider.Settings

data class AppItem(
    val key: String,
    val label: String,
    val intent: Intent,
    val banner: Drawable?,
    val icon: Drawable?,
    val color: Int,
    val subtitle: String,
)

object Apps {

    /** הסדר ההתחלתי של המועדפות. אחריהן כל השאר לפי א"ב. */
    private val defaultOrder = listOf(
        "il.co.stingtv.atv",
        "il.net.hot.nexttv",
        "tv.freetv.androidtv",
        "com.netflix.ninja",
        "com.google.android.youtube.tv",
        "com.crunchyroll.crunchyroid",
        "com.disneyplus.mea",
        "com.amazon.amazonvideo.livingroom",
        "org.videolan.vlc",
    )

    private val subtitles = mapOf(
        "il.co.stingtv.atv" to "סדרות, סרטים וערוצים",
        "il.net.hot.nexttv" to "ערוצים, VOD ושידורים חיים",
        "tv.freetv.androidtv" to "ערוצים ותוכן לצפייה",
        "com.netflix.ninja" to "סדרות וסרטים",
        "com.google.android.youtube.tv" to "סרטונים",
        "com.crunchyroll.crunchyroid" to "אנימה",
        "com.disneyplus.mea" to "סרטים וסדרות",
        "com.amazon.amazonvideo.livingroom" to "סרטים וסדרות",
        "org.videolan.vlc" to "נגן קבצים",
        "com.apple.atve.androidtv.appletv" to "סדרות וסרטים",
        "com.wbd.stream" to "סדרות וסרטים",
    )

    const val SETTINGS_KEY = "__settings__"

    fun load(ctx: Context): List<AppItem> {
        val pm = ctx.packageManager
        val self = ctx.packageName
        val seen = HashSet<String>()
        val items = ArrayList<AppItem>()

        fun add(component: ComponentName, leanback: Boolean) {
            val pkg = component.packageName
            if (pkg == self || !seen.add(pkg)) return
            val launch = Intent(Intent.ACTION_MAIN).apply {
                addCategory(if (leanback) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER)
                setComponent(component)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            val info = try { pm.getActivityInfo(component, 0) } catch (e: Exception) { return }
            val label = info.loadLabel(pm).toString().trim()
            val banner = try {
                pm.getActivityBanner(component) ?: pm.getApplicationBanner(pkg)
            } catch (e: Exception) { null }
            val icon = try { info.loadIcon(pm) } catch (e: Exception) { null }
            val color = dominantColor(banner ?: icon)
            items += AppItem(pkg, label, launch, banner, icon, color, subtitles[pkg] ?: "")
        }

        val leanback = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        for (ri in pm.queryIntentActivities(leanback, 0)) {
            add(ComponentName(ri.activityInfo.packageName, ri.activityInfo.name), true)
        }

        val settings = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val settingsItem = AppItem(
            SETTINGS_KEY, ctx.getString(R.string.settings), settings,
            null, ctx.getDrawable(android.R.drawable.ic_menu_manage),
            Color.rgb(70, 74, 84), "המקרן, הרשת והאפליקציות",
        )

        return applyOrder(ctx, items) + settingsItem
    }

    private fun applyOrder(ctx: Context, items: List<AppItem>): List<AppItem> {
        val saved = prefs(ctx).getString("order", null)?.split(",")?.filter { it.isNotBlank() }
        val order = saved ?: defaultOrder
        val rank = order.withIndex().associate { it.value to it.index }
        return items.sortedWith(
            compareBy<AppItem> { rank[it.key] ?: Int.MAX_VALUE }.thenBy { it.label.lowercase() }
        )
    }

    fun saveOrder(ctx: Context, items: List<AppItem>) {
        prefs(ctx).edit()
            .putString("order", items.filter { it.key != SETTINGS_KEY }.joinToString(",") { it.key })
            .apply()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("home", Context.MODE_PRIVATE)

    /** צבע דומיננטי ורווי מתוך הבאנר או האייקון. */
    fun dominantColor(d: Drawable?): Int {
        val fallback = Color.rgb(60, 64, 72)
        if (d == null) return fallback
        val bmp = try { toSmallBitmap(d) } catch (e: Exception) { return fallback }
        val buckets = HashMap<Int, FloatArray>() // hue bucket -> [weight, r, g, b]
        val hsv = FloatArray(3)
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            val p = bmp.getPixel(x, y)
            if (Color.alpha(p) < 200) continue
            Color.colorToHSV(p, hsv)
            if (hsv[2] < 0.15f) continue
            val w = hsv[1] * hsv[1] * hsv[2] + 0.02f
            val b = (hsv[0] / 20f).toInt()
            val acc = buckets.getOrPut(b) { FloatArray(4) }
            acc[0] += w; acc[1] += Color.red(p) * w; acc[2] += Color.green(p) * w; acc[3] += Color.blue(p) * w
        }
        val best = buckets.values.maxByOrNull { it[0] } ?: return fallback
        val c = Color.rgb((best[1] / best[0]).toInt(), (best[2] / best[0]).toInt(), (best[3] / best[0]).toInt())
        Color.colorToHSV(c, hsv)
        if (hsv[1] < 0.12f) return fallback
        hsv[1] = hsv[1].coerceAtLeast(0.55f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.9f)
        return Color.HSVToColor(hsv)
    }

    private fun toSmallBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) {
            return Bitmap.createScaledBitmap(d.bitmap, 32, 18, true)
        }
        val bmp = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, 32, 18)
        d.draw(c)
        return bmp
    }
}
