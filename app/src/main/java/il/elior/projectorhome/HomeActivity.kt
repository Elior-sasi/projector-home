package il.elior.projectorhome

import android.app.Activity
import android.app.SearchManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class HomeActivity : Activity() {

    companion object { const val PER_ROW = 4 }

    private class Slot(val root: View) {
        val ring: FrameLayout = root.findViewById(R.id.ring)
        val card: FrameLayout = root.findViewById(R.id.card)
        val banner: ImageView = root.findViewById(R.id.banner)
        val icon: ImageView = root.findViewById(R.id.icon)
        val fallbackName: TextView = root.findViewById(R.id.fallbackName)
        val shine: View = root.findViewById(R.id.shine)
        val glow: View = root.findViewById(R.id.glow)
    }

    private lateinit var shelf: ShelfView
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var slotsBox: LinearLayout
    private val slots = ArrayList<Slot>()

    private var items: MutableList<AppItem> = ArrayList()
    private var page = 0
    private var movingIndex = -1
    private var lastFocusedKey: String? = null

    /** לוגואים ברזולוציה מלאה: נבנים רק לאפליקציה שעומדים עליה, ונשמרים 4 אחרונים. */
    private val logoCache = object : LinkedHashMap<String, android.graphics.Bitmap?>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, android.graphics.Bitmap?>) = size > 4
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val density by lazy { resources.displayMetrics.density }

    private val packagesChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = reload()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        shelf = findViewById(R.id.shelf)
        title = findViewById(R.id.title)
        subtitle = findViewById(R.id.subtitle)
        slotsBox = findViewById(R.id.slots)

        val inflater = LayoutInflater.from(this)
        repeat(PER_ROW) { col ->
            val v = inflater.inflate(R.layout.tile, slotsBox, false)
            slotsBox.addView(v)
            val s = Slot(v)
            setupSlot(s, col)
            slots += s
        }
        setupNav()

        registerReceiver(packagesChanged, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        reload()
        // בדיקת עדכון דקה אחרי העלייה, כשהרשת כבר מחוברת
        main.postDelayed({ checkUpdate() }, 60_000L)
    }

    override fun onDestroy() {
        unregisterReceiver(packagesChanged)
        io.shutdown()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (movingIndex >= 0) endMove()
        checkUpdate()
        main.removeCallbacks(periodicCheck)
        main.postDelayed(periodicCheck, 30 * 60_000L)
    }

    override fun onPause() {
        main.removeCallbacks(periodicCheck)
        super.onPause()
    }

    /** בדיקה כל 30 דקות כל עוד מסך הבית פתוח */
    private val periodicCheck = object : Runnable {
        override fun run() { checkUpdate(); main.postDelayed(this, 30 * 60_000L) }
    }

    private var installing = false

    /** עדכון אוטומטי: כשיש גרסה חדשה היא יורדת ומותקנת לבד. אם המערכת דורשת אישור, יופיע חלון. */
    private fun checkUpdate() {
        if (installing) return
        io.execute {
            val v = Updater.checkForUpdate(this) ?: run {
                main.post { findViewById<View>(R.id.navUpdate).visibility = View.GONE }
                return@execute
            }
            main.post {
                findViewById<View>(R.id.navUpdate).visibility = View.VISIBLE
                Toast.makeText(this, R.string.updating, Toast.LENGTH_LONG).show()
            }
            installing = true
            try { Updater.downloadAndInstall(this) } catch (e: Exception) { installing = false }
        }
    }

    // ---------- נתונים ----------

    private fun reload() {
        io.execute {
            val hidden = Apps.hidden(this)
            val loaded = Apps.load(this).filter { it.key !in hidden }
            main.post {
                items = loaded.toMutableList()
                val idx = items.indexOfFirst { it.key == lastFocusedKey }.coerceAtLeast(0)
                showPage(idx / PER_ROW, focusCol = idx % PER_ROW)
            }
        }
    }

    private val pageCount get() = (items.size + PER_ROW - 1) / PER_ROW

    // ---------- שורה אחת של 4 ----------

    private fun setupSlot(s: Slot, col: Int) {
        val r = 10 * density
        s.card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, r)
        }
        s.card.clipToOutline = true
        s.shine.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(30, 255, 255, 255), Color.TRANSPARENT),
        )
        s.ring.setOnFocusChangeListener { _, has ->
            applyFocus(s, has, animate = true)
            if (has) itemAt(col)?.let { onFocusItem(it) }
        }
        s.ring.setOnClickListener {
            if (movingIndex >= 0) endMove() else itemAt(col)?.let { open(it) }
        }
        s.ring.setOnLongClickListener {
            val idx = page * PER_ROW + col
            if (idx < items.size) showAppMenu(idx)
            true
        }
        s.ring.setOnKeyListener { _, keyCode, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (movingIndex >= 0) return@setOnKeyListener moveKey(keyCode)
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (page < pageCount - 1) showPage(page + 1, col, animateDir = 1)
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (page > 0) { showPage(page - 1, col, animateDir = -1); true }
                    else { findViewById<View>(R.id.navHome).requestFocus(); true }
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    // גלילה: בקצה השורה ממשיכים לשורה הבאה/הקודמת
                    val rtl = slotsBox.layoutDirection == View.LAYOUT_DIRECTION_RTL
                    val forward = (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) == rtl
                    val next = col + if (forward) 1 else -1
                    when {
                        next in 0 until PER_ROW && itemAt(next) != null -> false
                        forward && page < pageCount - 1 -> { showPage(page + 1, 0, animateDir = 1); true }
                        !forward && page > 0 -> { showPage(page - 1, PER_ROW - 1, animateDir = -1); true }
                        else -> true
                    }
                }
                else -> false
            }
        }
    }

    private fun itemAt(col: Int): AppItem? = items.getOrNull(page * PER_ROW + col)

    private fun showPage(newPage: Int, focusCol: Int, animateDir: Int = 0) {
        page = newPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val bind = {
            for (col in 0 until PER_ROW) bindSlot(slots[col], itemAt(col))
            var c = focusCol
            while (c > 0 && itemAt(c) == null) c--
            slots[c].ring.requestFocus()
            itemAt(c)?.let { onFocusItem(it) }
            if (pageCount > 1) slotsBox.announceForAccessibility(getString(R.string.row_a11y, page + 1, pageCount))
        }
        if (animateDir == 0) { bind(); return }
        val dy = 24 * density * animateDir
        slotsBox.animate().alpha(0f).translationY(-dy).setDuration(110).withEndAction {
            bind()
            slotsBox.translationY = dy
            slotsBox.animate().alpha(1f).translationY(0f).setDuration(160).start()
        }.start()
    }

    private fun bindSlot(s: Slot, item: AppItem?) {
        if (item == null) {
            s.root.visibility = View.INVISIBLE
            s.ring.isFocusable = false
            return
        }
        s.root.visibility = View.VISIBLE
        s.ring.isFocusable = true
        s.card.setBackgroundColor(darker(item.color))
        // הזוהר: צל מובנה של Android בצבע האפליקציה. המערכת מציירת אותו רך, בלי טשטוש ידני
        val hsv = FloatArray(3); Color.colorToHSV(item.color, hsv)
        // אפליקציה בלי צבע (לבן/אפור/שחור) מקבלת הילה לבנה, לא כחולה
        val gc = if (item.colorless) Color.WHITE else { hsv[2] = 1f; hsv[1] = hsv[1].coerceAtLeast(0.6f); Color.HSVToColor(hsv) }
        s.card.outlineSpotShadowColor = Color.TRANSPARENT
        s.card.outlineAmbientShadowColor = gc
        s.glow.background = null
        if (item.banner != null) {
            s.banner.setImageDrawable(item.banner); s.banner.visibility = View.VISIBLE
            s.icon.visibility = View.GONE; s.fallbackName.visibility = View.GONE
        } else {
            s.banner.visibility = View.GONE
            s.icon.setImageDrawable(item.icon); s.icon.visibility = View.VISIBLE
            s.fallbackName.text = item.label; s.fallbackName.visibility = View.VISIBLE
        }
        val desc = if (item.subtitle.isEmpty()) item.label else "${item.label}, ${item.subtitle}"
        s.ring.contentDescription = desc
        applyFocus(s, s.ring.isFocused, animate = false)
    }


    /** א': הנבחר גדל, מקבל צל עמוק וזוהר רך בצבע שלו מתחתיו. השאר מעומעמים. בלי קווים. */
    private fun applyFocus(s: Slot, focused: Boolean, animate: Boolean) {
        val moving = focused && movingIndex >= 0
        val scale = if (focused) (if (moving) 1.16f else 1.12f) else 1f
        val alpha = if (focused) 1f else 0.35f
        s.ring.background = null
        s.card.elevation = if (focused) 24 * density else 0f
        s.ring.translationZ = if (focused) 8 * density else 0f
        if (animate) {
            s.ring.animate().scaleX(scale).scaleY(scale).alpha(alpha).setDuration(180).start()
            s.shine.animate().alpha(if (focused) 1f else 0f).setDuration(180).start()
        } else {
            s.ring.scaleX = scale; s.ring.scaleY = scale; s.ring.alpha = alpha
            s.shine.alpha = if (focused) 1f else 0f
        }
    }

    private fun onFocusItem(item: AppItem) {
        if (lastFocusedKey == item.key && title.text.isNotEmpty()) return
        lastFocusedKey = item.key
        val cached = logoCache[item.key]
        shelf.show(item.color, cached)
        if (cached == null && !logoCache.containsKey(item.key)) {
            val targetH = (shelf.height * 0.62f).toInt()
            io.execute {
                val bmp = Apps.logoMask(item.banner ?: item.icon, item.banner != null, targetH)
                main.post {
                    logoCache[item.key] = bmp
                    if (lastFocusedKey == item.key) shelf.show(item.color, bmp)
                }
            }
        }
        // מעבר רך של הכותרת
        val block = findViewById<View>(R.id.titleBlock)
        block.animate().cancel()
        block.animate().alpha(0f).setDuration(90).withEndAction {
            title.text = item.label
            subtitle.text = item.subtitle
            subtitle.visibility = if (item.subtitle.isEmpty()) View.GONE else View.VISIBLE
            block.animate().alpha(1f).setDuration(180).start()
        }.start()
    }

    private fun open(item: AppItem) {
        try { startActivity(item.intent) }
        catch (e: Exception) { Toast.makeText(this, "לא הצלחתי לפתוח את ${item.label}", Toast.LENGTH_SHORT).show() }
    }

    // ---------- פס עליון ----------

    private fun setupNav() {
        findViewById<View>(R.id.navHome).setOnClickListener { showPage(0, 0) }
        findViewById<View>(R.id.navApps).setOnClickListener { showAppsMenu() }
        findViewById<View>(R.id.navUpdate).setOnClickListener {
            Toast.makeText(this, R.string.updating, Toast.LENGTH_LONG).show()
            io.execute {
                try { Updater.downloadAndInstall(this) }
                catch (e: Exception) { main.post { Toast.makeText(this, "העדכון לא הצליח", Toast.LENGTH_LONG).show() } }
            }
        }
        findViewById<View>(R.id.navSearch).setOnClickListener { openSearch() }
        findViewById<View>(R.id.navSettings).setOnClickListener { showSettingsMenu() }
        // כפתורי אייקון: השם מופיע לידם רק כשעומדים עליהם
        listOf(R.id.navSearch, R.id.navSettings).forEach { id ->
            val v = findViewById<TextView>(id)
            v.setOnFocusChangeListener { _, has ->
                v.text = if (has) "  " + v.contentDescription else ""
            }
        }
        // מהפס העליון, למטה חוזר לשורה
        listOf(R.id.navHome, R.id.navApps, R.id.navSearch, R.id.navUpdate, R.id.navSettings).forEach { id ->
            findViewById<View>(id).setOnKeyListener { _, keyCode, e ->
                if (e.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    slots[0].ring.requestFocus(); true
                } else false
            }
        }
    }

    private fun openSearch() {
        val tries = listOf(
            Intent(SearchManager.INTENT_ACTION_GLOBAL_SEARCH),
            Intent(Intent.ACTION_ASSIST),
            Intent(Intent.ACTION_SEARCH_LONG_PRESS),
        )
        for (i in tries) {
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
        Toast.makeText(this, R.string.no_search, Toast.LENGTH_SHORT).show()
    }

    // ---------- תפריטים ----------

    private fun dialog() = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    /** לחיצה ארוכה על אפליקציה: הזזה, הסתרה, מידע. */
    private fun showAppMenu(idx: Int) {
        val item = items[idx]
        dialog().setTitle(item.label)
            .setItems(arrayOf(getString(R.string.menu_move), getString(R.string.menu_hide), getString(R.string.menu_info))) { _, which ->
                when (which) {
                    0 -> startMove(idx)
                    1 -> {
                        Apps.setHidden(this, item.key, true)
                        Toast.makeText(this, getString(R.string.hidden_done, item.label), Toast.LENGTH_LONG).show()
                        reload()
                    }
                    2 -> startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + item.key))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }.show()
    }

    /** הגדרות: ניקוי זיכרון והגדרות המקרן */
    private fun showSettingsMenu() {
        dialog().setItems(arrayOf(getString(R.string.nav_clean), getString(R.string.projector_settings))) { _, which ->
            if (which == 0) cleanMemory()
            else startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.show()
    }

    /** "אפליקציות": Google Play, או החזרה של אפליקציות מוסתרות. */
    private fun showAppsMenu() {
        val hidden = Apps.hidden(this)
        dialog().setItems(arrayOf(getString(R.string.apps_play), getString(R.string.apps_hidden, hidden.size))) { _, which ->
            if (which == 0) {
                val play = packageManager.getLeanbackLaunchIntentForPackage("com.android.vending")
                    ?: packageManager.getLaunchIntentForPackage("com.android.vending")
                if (play != null) startActivity(play.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else showHiddenApps()
        }.show()
    }

    private fun showHiddenApps() {
        io.execute {
            val hidden = Apps.hidden(this)
            val list = Apps.load(this).filter { it.key in hidden }
            main.post {
                if (list.isEmpty()) { Toast.makeText(this, R.string.hidden_none, Toast.LENGTH_SHORT).show(); return@post }
                dialog().setTitle(R.string.hidden_title)
                    .setItems(list.map { it.label }.toTypedArray()) { _, which ->
                        Apps.setHidden(this, list[which].key, false)
                        lastFocusedKey = list[which].key
                        reload()
                    }.show()
            }
        }
    }

    /** ניקוי זיכרון: סוגר אפליקציות שרצות ברקע (לא את זו שפתוחה). */
    private fun cleanMemory() {
        io.execute {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            val before = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
            var count = 0
            val pm = packageManager
            for (info in pm.getInstalledApplications(0)) {
                if (info.packageName == packageName) continue
                if (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) continue
                am.killBackgroundProcesses(info.packageName); count++
            }
            Thread.sleep(1500)
            val after = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
            val freedMb = ((after - before) / (1024 * 1024)).coerceAtLeast(0).toInt()
            main.post {
                val msg = getString(R.string.cleaned, freedMb)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                slotsBox.announceForAccessibility(msg)
            }
        }
    }

    // ---------- הזזה ----------

    private fun startMove(idx: Int) {
        movingIndex = idx
        slots[idx % PER_ROW].let { applyFocus(it, true, animate = false) }
        val label = items[idx].label
        slotsBox.announceForAccessibility(getString(R.string.move_a11y, label))
        Toast.makeText(this, R.string.move_hint, Toast.LENGTH_SHORT).show()
    }

    private fun moveKey(keyCode: Int): Boolean {
        val rtl = slotsBox.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val step = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (rtl) 1 else -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (rtl) -1 else 1
            KeyEvent.KEYCODE_DPAD_DOWN -> PER_ROW
            KeyEvent.KEYCODE_DPAD_UP -> -PER_ROW
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK -> { endMove(); return true }
            else -> return false
        }
        val lastMovable = items.indexOfLast { it.key != Apps.SETTINGS_KEY }
        val target = (movingIndex + step).coerceIn(0, lastMovable)
        if (target == movingIndex) return true
        val item = items.removeAt(movingIndex)
        items.add(target, item)
        movingIndex = target
        val newPage = target / PER_ROW
        showPage(newPage, target % PER_ROW, animateDir = if (newPage == page) 0 else (newPage - page).coerceIn(-1, 1))
        slotsBox.announceForAccessibility("${item.label}, מקום ${target + 1}")
        return true
    }

    private fun endMove() {
        val idx = movingIndex
        movingIndex = -1
        Apps.saveOrder(this, items)
        if (idx >= 0) applyFocus(slots[idx % PER_ROW], slots[idx % PER_ROW].ring.isFocused, animate = false)
        Toast.makeText(this, R.string.moved, Toast.LENGTH_SHORT).show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (movingIndex >= 0 && keyCode == KeyEvent.KEYCODE_BACK) { endMove(); return true }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* מסך הבית: חזור לא עושה כלום */ }

    private fun darker(c: Int): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv); hsv[2] *= 0.8f
        return Color.HSVToColor(hsv)
    }
}
