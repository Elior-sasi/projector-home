package il.elior.projectorhome

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * ערכת הממשק של Beam: פאנלים, שורת פעולות והודעות, במקום החלונות של Android.
 * הכל בנוי בקוד כדי לשמור על אפליקציה קטנה וקלה.
 */
class Ui(private val activity: Activity, private val content: ViewGroup) {

    private val d = activity.resources.displayMetrics.density
    private val host: FrameLayout = activity.window.decorView as FrameLayout
    private val main = Handler(Looper.getMainLooper())
    private var overlay: FrameLayout? = null
    private var returnFocus: View? = null
    private val heeboR: Typeface = activity.resources.getFont(R.font.heebo_regular)
    private val heeboM: Typeface = activity.resources.getFont(R.font.heebo_medium)
    private val heeboL: Typeface = activity.resources.getFont(R.font.heebo_light)

    val isOpen get() = overlay != null

    fun dp(v: Float) = (v * d).toInt()

    // ---------- רכיבים בסיסיים ----------

    private fun bg(radius: Float, normal: Int, focused: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = radius; setColor(focused) })
        addState(intArrayOf(), GradientDrawable().apply { cornerRadius = radius; setColor(normal) })
    }

    private val textColors = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(Color.rgb(17, 17, 20), Color.WHITE),
    )
    private val subColors = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(Color.rgb(70, 70, 78), Color.argb(170, 255, 255, 255)),
    )

    class Item(
        val icon: Int,
        val label: String,
        var sub: String? = null,
        val on: Boolean = false,
        val onClick: (Item, View) -> Unit,
    )

    /** כרטיס לחיץ: אייקון, כותרת ושורה משנית. */
    private fun card(item: Item, vertical: Boolean): LinearLayout {
        val v = LinearLayout(activity).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (vertical) Gravity.START else Gravity.CENTER_VERTICAL
            isFocusable = true; isClickable = true
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            background = bg(14 * d, if (item.on) Color.argb(60, 255, 255, 255) else Color.argb(22, 255, 255, 255), Color.WHITE)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val icon = ImageView(activity).apply {
            setImageResource(item.icon)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        v.addView(icon, LinearLayout.LayoutParams(dp(26f), dp(26f)).apply {
            if (vertical) bottomMargin = dp(8f) else marginEnd = dp(14f)
        })
        val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
        val title = TextView(activity).apply {
            text = item.label; textAlignment = View.TEXT_ALIGNMENT_VIEW_START; textSize = 18f; typeface = heeboM; setTextColor(Color.WHITE)
        }
        texts.addView(title)
        val sub = TextView(activity).apply {
            textSize = 14f; textAlignment = View.TEXT_ALIGNMENT_VIEW_START; typeface = heeboR; setTextColor(Color.argb(190, 255, 255, 255))
            visibility = if (item.sub.isNullOrEmpty()) View.GONE else View.VISIBLE
            text = item.sub
        }
        texts.addView(sub)
        v.addView(texts)
        v.tag = sub
        // צבעים מפורשים בפוקוס - ניגודיות מלאה על הרקע הלבן
        v.setOnFocusChangeListener { _, f ->
            val fg = if (f) Color.rgb(17, 17, 20) else Color.WHITE
            title.setTextColor(fg); icon.imageTintList = ColorStateList.valueOf(fg)
            sub.setTextColor(if (f) Color.rgb(60, 60, 68) else Color.argb(190, 255, 255, 255))
        }
        v.contentDescription = listOfNotNull(item.label, item.sub).joinToString(", ")
        v.setOnClickListener { item.onClick(item, v) }
        v.setOnKeyListener { _, k, e -> if (k == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { back(); true } else k == KeyEvent.KEYCODE_BACK }
        return v
    }

    /** עדכון השורה המשנית של כרטיס פתוח (למשל "טיימר שינה: 30 דקות"). */
    fun updateSub(cardView: View, item: Item, sub: String) {
        item.sub = sub
        (cardView.tag as? TextView)?.let { it.text = sub; it.visibility = View.VISIBLE }
        cardView.contentDescription = "${item.label}, $sub"
        cardView.announceForAccessibility(sub)
    }

    // ---------- פאנל צדדי ----------

    class Section(val title: String?, val items: List<Item>, val grid: Boolean)

    /** פאנל צדדי בצד שמאל, כמו מרכז בקרה. */
    /** לאן Back מחזיר מפאנל פנימי (למשל מ"מראה" חזרה להגדרות). null = סוגר הכל. */
    private var backTo: (() -> Unit)? = null

    fun back() {
        val b = backTo
        if (b != null) { close(); b() } else close()
    }

    fun panel(header: View?, sections: List<Section>, footer: View? = null, back: (() -> Unit)? = null) {
        close()
        backTo = back
        returnFocus = activity.currentFocus
        val ov = FrameLayout(activity).apply {
            setBackgroundColor(Color.argb(115, 0, 0, 0))
            isClickable = true
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = ColorDrawable(Color.rgb(23, 24, 28))
            setPadding(dp(28f), dp(30f), dp(28f), dp(24f))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            elevation = 30 * d
        }
        header?.let { panel.addView(it) }
        val scroll = ScrollView(activity).apply { isVerticalScrollBarEnabled = false; isFillViewport = false }
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        var first: View? = null
        for (sec in sections) {
            sec.title?.let {
                body.addView(TextView(activity).apply {
                    text = it; textSize = 15f; typeface = heeboR; setTextColor(Color.argb(150, 255, 255, 255))
                    setPadding(dp(4f), dp(14f), dp(4f), dp(8f))
                    isFocusable = false
                })
            }
            if (sec.grid) {
                val grid = GridLayout(activity).apply { columnCount = 2; layoutDirection = View.LAYOUT_DIRECTION_RTL }
                sec.items.forEachIndexed { i, it ->
                    val c = card(it, vertical = true)
                    (c.tag as? TextView)?.apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
                    if (first == null) first = c
                    grid.addView(c, GridLayout.LayoutParams(
                        GridLayout.spec(i / 2), GridLayout.spec(i % 2, 1f),
                    ).apply { width = 0; height = dp(150f); setMargins(dp(5f), dp(5f), dp(5f), dp(5f)) })
                }
                body.addView(grid)
            } else {
                for (it in sec.items) {
                    val c = card(it, vertical = false)
                    if (first == null) first = c
                    body.addView(c, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(5f), dp(5f), dp(5f), dp(5f)) })
                }
            }
        }
        scroll.addView(body)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        footer?.let { panel.addView(it) }
        val w = (activity.resources.displayMetrics.widthPixels * 0.40f).toInt()
        ov.addView(panel, FrameLayout.LayoutParams(w, -1, Gravity.LEFT))
        show(ov)
        panel.translationX = -w.toFloat()
        panel.animate().translationX(0f).setDuration(if (Prefs.motion(activity)) 220 else 0).start()
        first?.requestFocus()
    }

    /** כותרת לפאנל: שעון גדול ושם. */
    fun header(title: String): View {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
            setPadding(dp(4f), 0, dp(4f), dp(10f))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        box.addView(TextView(activity).apply { text = title; textAlignment = View.TEXT_ALIGNMENT_VIEW_START; textSize = 24f; typeface = heeboM; setTextColor(Color.WHITE) },
            LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(android.widget.TextClock(activity).apply {
            format12Hour = "HH:mm"; format24Hour = "HH:mm"; textSize = 30f; typeface = heeboL; setTextColor(Color.WHITE)
        })
        return box
    }

    // ---------- שורת פעולות ליד אריח ----------

    fun actionRow(anchor: View, items: List<Item>) {
        close()
        returnFocus = anchor
        val ov = FrameLayout(activity).apply { setBackgroundColor(Color.argb(70, 0, 0, 0)); isClickable = true }
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        var first: View? = null
        for (it in items) {
            val c = card(it, vertical = false)
            c.setPadding(dp(14f), dp(10f), dp(16f), dp(10f))
            if (first == null) first = c
            row.addView(c, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10f) })
        }
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        val screenW = activity.resources.displayMetrics.widthPixels
        ov.addView(row, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT).apply {
            rightMargin = (screenW - (loc[0] + anchor.width)).coerceAtLeast(dp(20f))
            topMargin = (loc[1] - dp(74f)).coerceAtLeast(dp(20f))
        })
        show(ov)
        first?.requestFocus()
    }

    // ---------- פתיחה וסגירה ----------

    private fun show(ov: FrameLayout) {
        content.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        host.addView(ov, FrameLayout.LayoutParams(-1, -1))
        overlay = ov
        ov.setOnClickListener { close() }
    }

    fun close() {
        val ov = overlay ?: return
        backTo = null
        host.removeView(ov)
        overlay = null
        content.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        returnFocus?.requestFocus()
        returnFocus = null
    }

    // ---------- הודעות ----------

    private var noticeView: View? = null

    /** כרטיס הודעה קטן בפינה, במקום ה-Toast של Android. */
    fun notice(icon: Int, title: String, sub: String? = null, tint: Int = Color.rgb(52, 211, 153)) {
        noticeView?.let { host.removeView(it) }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(14f), dp(22f), dp(14f))
            background = GradientDrawable().apply { cornerRadius = 16 * d; setColor(Color.rgb(28, 29, 34)) }
            elevation = 20 * d
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        card.addView(ImageView(activity).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(tint) },
            LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginEnd = dp(12f) })
        val t = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        t.addView(TextView(activity).apply { text = title; textSize = 17f; typeface = heeboM; setTextColor(Color.WHITE) })
        if (!sub.isNullOrEmpty()) t.addView(TextView(activity).apply { text = sub; textSize = 14f; typeface = heeboR; setTextColor(Color.argb(170, 255, 255, 255)) })
        card.addView(t)
        host.addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(44f); topMargin = dp(96f)
        })
        noticeView = card
        card.alpha = 0f
        card.animate().alpha(1f).setDuration(if (Prefs.motion(activity)) 180 else 0).start()
        content.announceForAccessibility(listOfNotNull(title, sub).joinToString(". "))
        main.postDelayed({
            if (noticeView === card) {
                card.animate().alpha(0f).setDuration(200).withEndAction { host.removeView(card); if (noticeView === card) noticeView = null }.start()
            }
        }, 3500)
    }
}

/** הגדרות של Beam עצמו. */
object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("home", Context.MODE_PRIVATE)
    fun motion(c: Context) = p(c).getBoolean("motion", true)
    fun setMotion(c: Context, v: Boolean) = p(c).edit().putBoolean("motion", v).apply()
    /** 0 = חלשה, 1 = רגילה, 2 = חזקה */
    fun glow(c: Context) = p(c).getInt("glow", 1)
    fun setGlow(c: Context, v: Int) = p(c).edit().putInt("glow", v).apply()
    // נקרא כמספר כלשהו: אחרי שחזור מגיבוי הערך יכול להישמר כ-Int
    fun sleepAt(c: Context) = (p(c).all["sleepAt"] as? Number)?.toLong() ?: 0L
    fun setSleepAt(c: Context, v: Long) = p(c).edit().putLong("sleepAt", v).apply()
    fun dnd(c: Context) = p(c).getBoolean("dnd", false)
    fun setDnd(c: Context, v: Boolean) = p(c).edit().putBoolean("dnd", v).apply()
    /** אפליקציה שנפתחת כשהמקרן נדלק. ריק = כבוי */
    fun startApp(c: Context) = p(c).getString("startApp", "") ?: ""
    fun setStartApp(c: Context, v: String) = p(c).edit().putString("startApp", v).apply()
    /** אזור התרעות צבע אדום (תחילת שם האזור בפיקוד העורף). ריק = כבוי */
    fun alertArea(c: Context) = p(c).getString("alertArea", "ירושלים") ?: ""
    fun setAlertArea(c: Context, v: String) = p(c).edit().putString("alertArea", v).apply()
    /** תאריך בשומר המסך: 0 שניהם, 1 לועזי, 2 עברי */
    fun dreamDate(c: Context) = p(c).getInt("dreamDate", 0)
    fun setDreamDate(c: Context, v: Int) = p(c).edit().putInt("dreamDate", v).apply()
    fun autoClean(c: Context) = p(c).getBoolean("autoClean", true)
    fun setAutoClean(c: Context, v: Boolean) = p(c).edit().putBoolean("autoClean", v).apply()
}
