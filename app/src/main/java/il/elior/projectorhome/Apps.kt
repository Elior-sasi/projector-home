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
    val logo: Bitmap?,
    val colorless: Boolean = false,
    val isNew: Boolean = false,
)

object Apps {

    /** הסדר ההתחלתי של המועדפות. אחריהן כל השאר לפי א"ב. */
    /** החנות והמשחקים נפתחים מכפתור החנות, לא מהשורות. */
    val STORE = setOf("com.android.vending", "com.google.android.play.games")

    private val defaultOrder = listOf(
        "il.co.stingtv.atv",
        "il.net.hot.nexttv",
        "com.netflix.ninja",
        "com.google.android.youtube.tv",
        "tv.freetv.androidtv",
        "com.disneyplus.mea",
        "com.amazon.amazonvideo.livingroom",
        "com.wbd.stream",
        "com.crunchyroll.crunchyroid",
        "com.apple.atve.androidtv.appletv",
        "com.iqiyi.i18n.tv",
        "com.applicaster.il.ch1",
        "com.google.android.youtube.tvmusic",
        "org.videolan.vlc",
        "com.boost.airplay.receiver",
        "cassian.telegram.ooa.pro",
        "com.alphainventor.filemanager",
        "com.anydesk.anydeskandroid",
        "com.android.vending",
        "com.google.android.play.games",
    )

    private val subtitles = mapOf(
        "il.co.stingtv.atv" to "סדרות, סרטים וערוצים",
        "il.net.hot.nexttv" to "ערוצים, VOD ושידורים חיים",
        "tv.freetv.androidtv" to "ערוצים ותוכן לצפייה",
        "com.netflix.ninja" to "סדרות וסרטים",
        "com.google.android.youtube.tv" to "סרטונים",
        "com.crunchyroll.crunchyroid" to "אנימה",
        "com.disneyplus.mea" to "דיסני, פיקסאר, מארוול ומלחמת הכוכבים",
        "com.amazon.amazonvideo.livingroom" to "סרטים וסדרות של Prime",
        "org.videolan.vlc" to "נגן לקבצי וידאו",
        "com.apple.atve.androidtv.appletv" to "סדרות וסרטים של Apple",
        "com.wbd.stream" to "סדרות וסרטי HBO",
        "com.iqiyi.i18n.tv" to "סדרות ודרמות מאסיה",
        "com.google.android.youtube.tvmusic" to "מוזיקה וקליפים",
        "com.boost.airplay.receiver" to "שיקוף מהאייפון",
        "cassian.telegram.ooa.pro" to "הודעות וסרטונים",
        "com.alphainventor.filemanager" to "קבצים ותיקיות",
        "com.anydesk.anydeskandroid" to "שליטה מרחוק",
        "com.applicaster.il.ch1" to "כאן 11: שידורים חיים, VOD וחדשות",
    )

    const val SETTINGS_KEY = "__settings__"
    val FALLBACK = Color.rgb(60, 64, 72)

    fun load(ctx: Context): List<AppItem> {
        val pm = ctx.packageManager
        val self = ctx.packageName
        val seen = HashSet<String>()
        val items = ArrayList<AppItem>()

        fun add(component: ComponentName, leanback: Boolean) {
            val pkg = component.packageName
            if (pkg == self || pkg in STORE || !seen.add(pkg)) return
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
            // הצבע נשמר בזיכרון לפי גרסת האפליקציה, כדי לא לחשב אותו בכל טעינה
            val ver = try { pm.getPackageInfo(pkg, 0).longVersionCode } catch (e: Exception) { 0L }
            val cp = ctx.getSharedPreferences("colors", Context.MODE_PRIVATE)
            val cached = cp.getString(pkg, null)?.split(":")
            val color = if (cached != null && cached.size == 2 && cached[0] == ver.toString()) cached[1].toInt()
                else dominantColor(banner ?: icon).also { cp.edit().putString(pkg, "$ver:$it").apply() }
            val colorless = color == FALLBACK
            items += AppItem(pkg, label, launch, banner, icon, color, subtitles[pkg] ?: "", null, colorless)
        }

        val leanback = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        for (ri in pm.queryIntentActivities(leanback, 0)) {
            add(ComponentName(ri.activityInfo.packageName, ri.activityInfo.name), true)
        }


        // "חדש": אפליקציה שלא הייתה ברשימה הקודמת ועוד לא נפתחה
        val p = prefs(ctx)
        val keys = items.map { it.key }.toSet()
        val known = p.getStringSet("known", null)
        val result = if (known == null) {
            p.edit().putStringSet("known", keys).apply(); items
        } else items.map { if (it.key !in known) it.copy(isNew = true) else it }
        val ordered = applyOrder(ctx, result)
        return ordered.filter { it.isNew } + ordered.filter { !it.isNew }
    }

    /** האפליקציה נפתחה: התג "חדש" יורד. */
    fun markSeen(ctx: Context, key: String) {
        val p = prefs(ctx)
        val known = (p.getStringSet("known", null) ?: emptySet()).toMutableSet()
        if (known.add(key)) p.edit().putStringSet("known", known).apply()
    }

    private fun applyOrder(ctx: Context, items: List<AppItem>): List<AppItem> {
        // סידור חדש פעם אחת (גרסת סידור 2): מחליף את הסדר השמור, המוסתרות נשארות
        if (prefs(ctx).getInt("order_rev", 1) < 2) prefs(ctx).edit().remove("order").putInt("order_rev", 2).apply()
        val saved = prefs(ctx).getString("order", null)?.split(",")?.filter { it.isNotBlank() }
        val order = saved ?: defaultOrder
        val rank = order.withIndex().associate { it.value to it.index }
        return items.sortedWith(
            compareBy<AppItem> { rank[it.key] ?: Int.MAX_VALUE }.thenBy { it.label.lowercase() }
        )
    }

    fun saveOrder(ctx: Context, items: List<AppItem>) {
        // שומרים גם את המקום של האפליקציות המוסתרות, כדי שיחזרו לאותו מקום
        val visible = items.map { it.key }
        val old = prefs(ctx).getString("order", null)?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
        val merged = visible + old.filter { it !in visible }
        prefs(ctx).edit().putString("order", merged.joinToString(",")).apply()
    }

    fun hidden(ctx: Context): Set<String> = prefs(ctx).getStringSet("hidden", emptySet()) ?: emptySet()

    fun setHidden(ctx: Context, key: String, hide: Boolean) {
        val set = hidden(ctx).toMutableSet()
        if (hide) set.add(key) else set.remove(key)
        prefs(ctx).edit().putStringSet("hidden", set).apply()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("home", Context.MODE_PRIVATE)

    /** צבע דומיננטי ורווי מתוך הבאנר או האייקון. */
    fun dominantColor(d: Drawable?): Int {
        val fallback = FALLBACK
        if (d == null) return fallback
        val bmp = try { toSmallBitmap(d) } catch (e: Exception) { return fallback }
        val buckets = HashMap<Int, FloatArray>() // hue bucket -> [weight, r, g, b]
        val hsv = FloatArray(3)
        var total = 0; var colorful = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            val p = bmp.getPixel(x, y)
            if (Color.alpha(p) < 200) continue
            Color.colorToHSV(p, hsv)
            total++
            // רק פיקסלים צבעוניים קובעים את הצבע, גם אם הם פרט קטן בלוגו
            if (hsv[1] <= 0.35f || hsv[2] <= 0.3f) continue
            colorful++
            val w = hsv[1] * hsv[1] * hsv[2] + 0.02f
            val b = (hsv[0] / 20f).toInt()
            val acc = buckets.getOrPut(b) { FloatArray(4) }
            acc[0] += w; acc[1] += Color.red(p) * w; acc[2] += Color.green(p) * w; acc[3] += Color.blue(p) * w
        }
        // אם רק חלק קטן מהבאנר צבעוני (למשל לוגו קטן בצבעי קשת על רקע אפור), זו אפליקציה "בלי צבע"
        // אין בכלל צבע (שחור/לבן/אפור נקי): הילה לבנה
        if (total == 0 || colorful < 4) return fallback
        val best = buckets.values.maxByOrNull { it[0] } ?: return fallback
        val c = Color.rgb((best[1] / best[0]).toInt(), (best[2] / best[0]).toInt(), (best[3] / best[0]).toInt())
        Color.colorToHSV(c, hsv)
        if (hsv[1] < 0.12f) return fallback
        hsv[1] = hsv[1].coerceAtLeast(0.55f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.9f)
        return Color.HSVToColor(hsv)
    }

    /**
     * הופך באנר ל"צללית" לבנה של הלוגו בלבד: כל פיקסל ששונה מצבע הרקע של הבאנר
     * נשאר, והרקע נעלם. כך הלוגו הענק ברקע לא נראה כמו ריבוע.
     */
    fun logoMask(orig: Drawable?, isBanner: Boolean, targetH: Int): Bitmap? {
        if (orig == null || targetH <= 0) return null
        val d = orig.constantState?.newDrawable()?.mutate() ?: orig
        if (d is BitmapDrawable) d.isFilterBitmap = true
        // נבנה ישר בגודל שבו הוא מוצג, כדי שהקצוות יהיו חדים ולא מפוקסלים
        val h = targetH
        val w = if (isBanner) h * 16 / 9 else h
        val src = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                val c = Canvas(it); d.setBounds(0, 0, w, h); d.draw(c)
            }
        } catch (e: Throwable) { return null }
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        src.recycle()
        val corners = intArrayOf(px[0], px[w - 1], px[(h - 1) * w], px[h * w - 1], px[2 * w + 2])
        val bg = corners.groupBy { it }.maxByOrNull { it.value.size }!!.key
        val bgOpaque = Color.alpha(bg) > 200
        val out = ByteArray(w * h)
        var kept = 0
        for (i in px.indices) {
            val p = px[i]
            val a = Color.alpha(p)
            val diff = if (bgOpaque) {
                (Math.abs(Color.red(p) - Color.red(bg)) + Math.abs(Color.green(p) - Color.green(bg)) +
                    Math.abs(Color.blue(p) - Color.blue(bg))) / 3f / 255f * (a / 255f)
            } else a / 255f
            // מעבר חלק (smoothstep) במקום חיתוך חד
            val t = ((diff - 0.06f) / 0.24f).coerceIn(0f, 1f)
            val m = t * t * (3 - 2 * t)
            if (m > 0.5f) kept++
            out[i] = (m * 255).toInt().toByte()
        }
        if (kept < px.size / 200) return null
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        mask.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(out))
        return mask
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
