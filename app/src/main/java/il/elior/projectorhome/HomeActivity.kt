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
        val badge: TextView = root.findViewById(R.id.badge)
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

    private lateinit var ui: Ui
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
        ui = Ui(this, findViewById(R.id.root))
        // עבודה שלא צריכה להאט את הופעת המסך: ברקע, לפני טעינת האפליקציות (אותו תור)
        io.execute {
            SelfHeal.run(this)
            if (Backup.restoreIfFresh(this)) main.postDelayed({ ui.notice(R.drawable.ic_check, getString(R.string.backup_restored)) }, 1500)
        }
        Backup.watch(this)
        main.postDelayed({ io.execute { Backup.save(this) } }, 20_000L)
        // אחרי עלייה המערכת לפעמים מוחקת את שירות הנגישות מהרשימה - בודקים שוב אחרי דקה ושתיים
        main.postDelayed({ io.execute { SelfHeal.run(this) } }, 60_000L)
        main.postDelayed({ io.execute { SelfHeal.run(this) } }, 120_000L)
        setupNav()

        registerReceiver(packagesChanged, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        reload()
        // אחרי הדלקה מלאה (אתחול): פותחים את האפליקציה שנבחרה
        if (savedInstanceState == null && android.os.SystemClock.elapsedRealtime() < 5 * 60_000L)
            main.postDelayed({ launchStartApp(this) }, 1500)
        // בדיקת עדכון דקה אחרי העלייה, כשהרשת כבר מחוברת
        main.postDelayed({ checkUpdate() }, 60_000L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("switcher", false)) { main.postDelayed({ showRecents() }, 150); return }
        // לחיצה על בית: סוגרים הכל וחוזרים לשורה הראשונה
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            if (ui.isOpen) ui.close()
            if (movingIndex >= 0) endMove()
            closeGrid()
            showPage(0, 0)
        }
    }

    override fun onDestroy() {
        unregisterReceiver(packagesChanged)
        io.shutdown()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (movingIndex >= 0) endMove()
        io.execute { SelfHeal.run(this) }
        // מיד אחרי עלייה לא מעמיסים: בדיקת עדכון וניקוי זיכרון מחכים
        if (android.os.SystemClock.elapsedRealtime() > 3 * 60_000L) { checkUpdate(); autoClean() }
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
    private fun checkUpdate(manual: Boolean = false) {
        if (installing) return
        io.execute {
            val v = Updater.checkForUpdate(this) ?: run {
                main.post {
                    findViewById<View>(R.id.navUpdate).visibility = View.GONE
                    if (manual) ui.notice(R.drawable.ic_check, getString(R.string.up_to_date))
                }
                return@execute
            }
            main.post {
                findViewById<View>(R.id.navUpdate).visibility = View.VISIBLE
                ui.notice(R.drawable.ic_restart, getString(R.string.updating), tint = Color.WHITE)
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
                if (grid != null) {
                    page = idx / PER_ROW
                    for (col in 0 until PER_ROW) bindSlot(slots[col], itemAt(col))
                    openGrid()
                } else showPage(idx / PER_ROW, focusCol = idx % PER_ROW)
            }
        }
    }

    private val pageCount get() = (items.size + PER_ROW - 1) / PER_ROW

    // ---------- שורה אחת של 4 ----------

    private fun prepSlot(s: Slot) {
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
    }

    private fun setupSlot(s: Slot, col: Int) {
        prepSlot(s)
        s.ring.nextFocusUpId = R.id.navHome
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
        if (animateDir == 0 || !Prefs.motion(this)) { bind(); return }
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
        s.badge.visibility = if (item.isNew) View.VISIBLE else View.GONE
        val base = if (item.subtitle.isEmpty()) item.label else "${item.label}, ${item.subtitle}"
        s.ring.contentDescription = if (item.isNew) "$base, ${getString(R.string.badge_new)}" else base
        applyFocus(s, s.ring.isFocused, animate = false)
    }


    /** א': הנבחר גדל, מקבל צל עמוק וזוהר רך בצבע שלו מתחתיו. השאר מעומעמים. בלי קווים. */
    private fun applyFocus(s: Slot, focused: Boolean, animate: Boolean) {
        val moving = focused && movingIndex >= 0
        val scale = if (focused) (if (moving) 1.16f else 1.12f) else 1f
        val alpha = if (focused) 1f else 0.35f
        s.ring.background = null
        s.card.elevation = if (focused) floatArrayOf(12f, 24f, 40f)[Prefs.glow(this).coerceIn(0, 2)] * density else 0f
        s.ring.translationZ = if (focused) 8 * density else 0f
        if (animate && Prefs.motion(this)) {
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
        if (item.isNew) {
            Apps.markSeen(this, item.key)
            val i = items.indexOfFirst { it.key == item.key }
            if (i >= 0) items[i] = item.copy(isNew = false)
            main.postDelayed({ reload() }, 1500)
        }
        try { startActivity(item.intent) }
        catch (e: Exception) { ui.notice(R.drawable.ic_alert, "לא הצלחתי לפתוח את ${item.label}", tint = Color.rgb(255, 170, 60)) }
    }

    // ---------- פס עליון ----------

    private fun setupNav() {
        findViewById<View>(R.id.navHome).setOnClickListener { closeGrid(); showPage(0, 0) }
        findViewById<View>(R.id.navApps).setOnClickListener { if (grid == null) openGrid() else closeGrid() }
        findViewById<View>(R.id.navUpdate).setOnClickListener {
            ui.notice(R.drawable.ic_restart, getString(R.string.updating), tint = Color.WHITE)
            io.execute {
                try { Updater.downloadAndInstall(this) }
                catch (e: Exception) { main.post { ui.notice(R.drawable.ic_alert, "העדכון לא הצליח", tint = Color.rgb(255, 170, 60)) } }
            }
        }
        findViewById<View>(R.id.navSearch).setOnClickListener { openSearch() }
        findViewById<View>(R.id.navSettings).setOnClickListener { showControlCenter() }
        findViewById<View>(R.id.navStore).setOnClickListener { showStore() }
        // כפתורי אייקון: השם מופיע לידם רק כשעומדים עליהם
        listOf(R.id.navSearch, R.id.navStore, R.id.navSettings).forEach { id ->
            val v = findViewById<TextView>(id)
            v.setOnFocusChangeListener { _, has ->
                v.text = if (has) "  " + v.contentDescription else ""
            }
        }
        // מהפס העליון, למטה חוזר לשורה
        listOf(R.id.navHome, R.id.navApps, R.id.navSearch, R.id.navUpdate, R.id.navStore, R.id.navSettings).forEach { id ->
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
        ui.notice(R.drawable.ic_alert, getString(R.string.no_search), tint = Color.rgb(255, 170, 60))
    }

    // ---------- תפריטים ----------

    // ---------- תפריטים בעיצוב Beam ----------

    private fun item(icon: Int, label: String, sub: String? = null, on: Boolean = false, click: (Ui.Item, View) -> Unit) =
        Ui.Item(icon, label, sub, on, click)

    /** לחיצה ארוכה על אפליקציה: הזזה, הסתרה ומידע, בשורה ליד האריח. */
    private fun showAppMenu(idx: Int, anchorView: View? = null) {
        val appItem = items[idx]
        val anchor = anchorView ?: slots[idx % PER_ROW].ring
        ui.actionRow(anchor, listOf(
            item(R.drawable.ic_swap, getString(R.string.menu_move)) { _, _ ->
                ui.close(); closeGrid(); showPage(idx / PER_ROW, idx % PER_ROW); startMove(idx)
            },
            item(R.drawable.ic_hide, getString(R.string.menu_hide)) { _, _ ->
                ui.close()
                Apps.setHidden(this, appItem.key, true)
                ui.notice(R.drawable.ic_hide, getString(R.string.hidden_title_done, appItem.label), getString(R.string.hidden_sub_done), Color.WHITE)
                reload()
            },
            item(R.drawable.ic_info, getString(R.string.menu_info)) { _, _ ->
                ui.close()
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + appItem.key))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
        ))
    }

    /** "אפליקציות": Google Play, אחרונות ומוסתרות. */
    private fun showAppsMenu() {
        val hidden = Apps.hidden(this)
        ui.panel(ui.header(getString(R.string.nav_apps)), listOf(Ui.Section(null, listOf(
            item(R.drawable.ic_apps, getString(R.string.recents_title)) { _, _ -> showRecents() },
            item(R.drawable.ic_hide, getString(R.string.apps_hidden, hidden.size)) { _, _ -> showHiddenApps() },
        ), grid = false)))
    }

    /** כפתור החנות: Google Play ומשחקים. */
    private fun showStore() {
        fun launch(pkg: String) {
            ui.close()
            val i = packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg)
            if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else ui.notice(R.drawable.ic_alert, getString(R.string.store_missing), tint = Color.rgb(255, 170, 60))
        }
        ui.panel(ui.header(getString(R.string.store_title)), listOf(Ui.Section(null, listOf(
            item(R.drawable.ic_store, "Google Play", getString(R.string.store_play_sub)) { _, _ -> launch("com.android.vending") },
            item(R.drawable.ic_gamepad, getString(R.string.store_games), "Play Games") { _, _ -> launch("com.google.android.play.games") },
        ), grid = false)))
    }

    private fun showHiddenApps() {
        io.execute {
            val hidden = Apps.hidden(this)
            val list = Apps.load(this).filter { it.key in hidden }
            main.post {
                if (list.isEmpty()) { ui.close(); ui.notice(R.drawable.ic_info, getString(R.string.hidden_none), tint = Color.WHITE); return@post }
                ui.panel(ui.header(getString(R.string.hidden_header)), listOf(Ui.Section(getString(R.string.hidden_title), list.map { a ->
                    item(R.drawable.ic_hide, a.label) { _, _ ->
                        ui.close()
                        Apps.setHidden(this, a.key, false)
                        lastFocusedKey = a.key
                        reload()
                    }
                }, grid = false)))
            }
        }
    }

    /** מחליף אפליקציות: מה שנפתח לאחרונה. */
    private fun showRecents() {
        io.execute {
            val list = try { Recents.load(this, items) } catch (e: Exception) { emptyList() }
            main.post {
                if (list.isEmpty()) { ui.close(); ui.notice(R.drawable.ic_info, getString(R.string.recents_none), tint = Color.WHITE); return@post }
                ui.panel(ui.header(getString(R.string.recents_title)), listOf(Ui.Section(null, list.map { (a, t) ->
                    item(R.drawable.ic_apps, a.label, Recents.ago(t)) { _, _ -> ui.close(); open(a) }
                }, grid = false)))
            }
        }
    }

    /** מרכז הבקרה. */
    private fun showControlCenter() {
        val sleepAt = Prefs.sleepAt(this)
        val sleepSub = if (sleepAt > System.currentTimeMillis())
            getString(R.string.sleep_at, java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(sleepAt)))
        else getString(R.string.off)
        val notesCount = Notes.all().size
        val quick = listOf(
            item(R.drawable.ic_wifi, "Wi-Fi", SysInfo.wifi(this)) { _, _ ->
                ui.close(); startActivity(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            item(R.drawable.ic_bluetooth, "Bluetooth", SysInfo.bluetooth(this)) { _, _ ->
                ui.close(); startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            item(R.drawable.ic_moon, getString(R.string.sleep_timer), sleepSub, on = sleepAt > System.currentTimeMillis()) { it, v ->
                val steps = intArrayOf(0, 15, 30, 45, 60, 90)
                val curMin = if (Prefs.sleepAt(this) > System.currentTimeMillis()) ((Prefs.sleepAt(this) - System.currentTimeMillis()) / 60_000 + 1).toInt() else 0
                val next = steps.firstOrNull { s -> s > curMin } ?: 0
                Power.setSleepTimer(this, next)
                ui.updateSub(v, it, if (next == 0) getString(R.string.off) else getString(R.string.sleep_in, next))
            },
            item(R.drawable.ic_clean, getString(R.string.nav_clean), getString(R.string.clean_sub)) { _, _ -> ui.close(); cleanMemory() },
            item(R.drawable.ic_bell, getString(R.string.notes_title), if (notesCount == 0) getString(R.string.notes_none_short) else getString(R.string.notes_count, notesCount)) { _, _ -> showNotes() },
            item(R.drawable.ic_bell_off, getString(R.string.dnd_title), dndSub(notesCount), on = Prefs.dnd(this)) { it, v ->
                val n = !Prefs.dnd(this); Prefs.setDnd(this, n); ui.updateSub(v, it, dndSub(Notes.all().size))
            },
            item(R.drawable.ic_palette, getString(R.string.look_title)) { _, _ -> showLook() },
            item(R.drawable.ic_tune, getString(R.string.status_title), getString(R.string.status_sub)) { _, _ -> showStatus() },
        )
        val system = listOf(
            item(R.drawable.ic_alert, getString(R.string.alert_title), if (Prefs.alertArea(this).isEmpty()) getString(R.string.off) else Prefs.alertArea(this)) { _, _ -> showAlerts() },
            item(R.drawable.ic_power, getString(R.string.start_app_title), startAppSub()) { _, _ -> showStartAppPicker() },
            item(R.drawable.ic_power, getString(R.string.power_off)) { _, _ ->
                ui.close()
                if (!Power.sleepNow(this)) ui.notice(R.drawable.ic_alert, getString(R.string.power_no_admin), tint = Color.rgb(255, 170, 60))
            },
            item(R.drawable.ic_restart, getString(R.string.restart)) { _, _ ->
                ui.close()
                if (BeamService.instance?.powerMenu() != true) ui.notice(R.drawable.ic_alert, getString(R.string.restart_unavailable), tint = Color.rgb(255, 170, 60))
            },
            item(R.drawable.ic_settings, getString(R.string.projector_settings), getString(R.string.sys_sub)) { _, _ -> showSystemSettings() },
            item(R.drawable.ic_info, getString(R.string.about_title)) { _, _ -> showAbout() },
        )
        ui.panel(ui.header(getString(R.string.settings)), listOf(Ui.Section(null, quick, grid = true), Ui.Section(getString(R.string.system_title), system, grid = false)))
    }

    // ---------- הגדרות המערכת בעברית ----------

    private fun openScreen(vararg intents: Intent) {
        ui.close()
        for (i in intents) {
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (e: Exception) { }
        }
        ui.notice(R.drawable.ic_alert, getString(R.string.sys_unavailable), tint = Color.rgb(255, 170, 60))
    }

    private fun act(a: String) = Intent(a)
    private fun comp(pkg: String, cls: String) = Intent().setClassName(pkg, cls)

    private fun onOff(v: Boolean) = getString(if (v) R.string.on else R.string.off)

    private fun showSystemSettings() {
        val cr = contentResolver
        val G = android.provider.Settings.Global::class.java
        fun g(k: String) = android.provider.Settings.Global.getInt(cr, k, 0) == 1
        fun setG(k: String, v: Boolean) = try { android.provider.Settings.Global.putInt(cr, k, if (v) 1 else 0) } catch (e: Exception) { false }
        val scales = floatArrayOf(0.85f, 1f, 1.15f, 1.3f)
        val scaleNames = resources.getStringArray(R.array.text_sizes)
        fun scaleIdx(): Int {
            val f = android.provider.Settings.System.getFloat(cr, android.provider.Settings.System.FONT_SCALE, 1f)
            return scales.indices.minByOrNull { kotlin.math.abs(scales[it] - f) } ?: 1
        }
        val ts = "com.android.tv.settings"
        val dl = "com.droidlogic.tv.settings"
        val direct = listOf(
            item(R.drawable.ic_tune, getString(R.string.sys_text), scaleNames[scaleIdx()]) { it, v ->
                val n = (scaleIdx() + 1) % scales.size
                if (try { android.provider.Settings.System.putFloat(cr, android.provider.Settings.System.FONT_SCALE, scales[n]) } catch (e: Exception) { false })
                    ui.updateSub(v, it, scaleNames[n])
                else ui.notice(R.drawable.ic_alert, getString(R.string.no_permission), tint = Color.rgb(255, 170, 60))
            },
            item(R.drawable.ic_power, getString(R.string.sys_cec), onOff(g("hdmi_control_enabled"))) { it, v ->
                val n = !g("hdmi_control_enabled")
                if (setG("hdmi_control_enabled", n)) ui.updateSub(v, it, onOff(n)) else ui.notice(R.drawable.ic_alert, getString(R.string.no_permission), tint = Color.rgb(255, 170, 60))
            },
            item(R.drawable.ic_power, getString(R.string.sys_cec_off), onOff(g("hdmi_control_auto_device_off_enabled"))) { it, v ->
                val n = !g("hdmi_control_auto_device_off_enabled")
                if (setG("hdmi_control_auto_device_off_enabled", n)) ui.updateSub(v, it, onOff(n)) else ui.notice(R.drawable.ic_alert, getString(R.string.no_permission), tint = Color.rgb(255, 170, 60))
            },
            item(R.drawable.ic_power, getString(R.string.sys_cec_on), onOff(g("hdmi_control_one_touch_play_enabled"))) { it, v ->
                val n = !g("hdmi_control_one_touch_play_enabled")
                if (setG("hdmi_control_one_touch_play_enabled", n)) ui.updateSub(v, it, onOff(n)) else ui.notice(R.drawable.ic_alert, getString(R.string.no_permission), tint = Color.rgb(255, 170, 60))
            },
        )
        val S = android.provider.Settings::class.java
        val screens = listOf(
            item(R.drawable.ic_tune, getString(R.string.sys_resolution)) { _, _ -> openScreen(comp(dl, "$dl.sliceprovider.dialog.AdjustResolutionDialogActivity"), comp(ts, "$ts.device.displaysound.DisplaySoundActivity")) },
            item(R.drawable.ic_palette, getString(R.string.sys_display)) { _, _ -> openScreen(comp(ts, "$ts.device.displaysound.DisplaySoundActivity"), act(android.provider.Settings.ACTION_DISPLAY_SETTINGS)) },
            item(R.drawable.ic_volume, getString(R.string.sys_sound)) { _, _ -> openScreen(comp(dl, "$dl.SoundActivity"), act(android.provider.Settings.ACTION_SOUND_SETTINGS)) },
            item(R.drawable.ic_wifi, getString(R.string.sys_network)) { _, _ -> openScreen(act(android.provider.Settings.ACTION_WIFI_SETTINGS)) },
            item(R.drawable.ic_bluetooth, getString(R.string.sys_accessories)) { _, _ -> openScreen(act(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) },
            item(R.drawable.ic_apps, getString(R.string.sys_apps)) { _, _ -> openScreen(comp(ts, "$ts.device.apps.AppsActivity"), act(android.provider.Settings.ACTION_APPLICATION_SETTINGS)) },
            item(R.drawable.ic_store, getString(R.string.sys_storage)) { _, _ -> openScreen(act(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) },
            item(R.drawable.ic_moon, getString(R.string.sys_energy)) { _, _ -> openScreen(comp(ts, "$ts.device.eco.EnergyModesActivity")) },
            item(R.drawable.ic_restart, getString(R.string.sys_datetime)) { _, _ -> openScreen(comp(ts, "$ts.system.DateTimeActivity"), act(android.provider.Settings.ACTION_DATE_SETTINGS)) },
            item(R.drawable.ic_info, getString(R.string.sys_language)) { _, _ -> openScreen(comp(ts, "$ts.system.LanguageActivity"), act(android.provider.Settings.ACTION_LOCALE_SETTINGS)) },
            item(R.drawable.ic_tune, getString(R.string.sys_keyboard)) { _, _ -> openScreen(comp(ts, "$ts.inputmethod.KeyboardActivity"), act(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)) },
            item(R.drawable.ic_info, getString(R.string.sys_captions)) { _, _ -> openScreen(comp(ts, "$ts.system.CaptionSetupActivity"), act(android.provider.Settings.ACTION_CAPTIONING_SETTINGS)) },
            item(R.drawable.ic_info, getString(R.string.sys_accessibility)) { _, _ -> openScreen(act(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            item(R.drawable.ic_hide, getString(R.string.sys_privacy)) { _, _ -> openScreen(act(android.provider.Settings.ACTION_PRIVACY_SETTINGS)) },
            item(R.drawable.ic_settings, getString(R.string.sys_accounts)) { _, _ -> openScreen(act(android.provider.Settings.ACTION_SYNC_SETTINGS), act(android.provider.Settings.ACTION_SETTINGS)) },
            item(R.drawable.ic_info, getString(R.string.sys_about)) { _, _ -> openScreen(comp(ts, "$ts.about.AboutActivity"), act(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS)) },
            item(R.drawable.ic_settings, getString(R.string.sys_all)) { _, _ -> openScreen(act(android.provider.Settings.ACTION_SETTINGS)) },
        )
        ui.panel(ui.header(getString(R.string.projector_settings)), listOf(
            Ui.Section(getString(R.string.sys_direct), direct, grid = false),
            Ui.Section(getString(R.string.sys_screens), screens, grid = false),
        ), back = { showControlCenter() })
    }

    private fun showAlerts() {
        val on = Prefs.alertArea(this).isNotEmpty()
        ui.panel(ui.header(getString(R.string.alert_title)), listOf(Ui.Section(getString(R.string.alert_note), listOf(
            item(R.drawable.ic_alert, getString(R.string.alert_area), if (on) Prefs.alertArea(this) else getString(R.string.off), on = on) { it, v ->
                val n = if (Prefs.alertArea(this).isEmpty()) "ירושלים" else ""
                Prefs.setAlertArea(this, n); ui.updateSub(v, it, if (n.isEmpty()) getString(R.string.off) else n)
            },
            item(R.drawable.ic_check, getString(R.string.alert_test), getString(R.string.alert_test_sub)) { _, _ ->
                ui.close()
                val r = BeamService.instance?.redAlert
                if (r != null) r.test() else ui.notice(R.drawable.ic_alert, getString(R.string.restart_unavailable), tint = Color.rgb(255, 170, 60))
            },
        ), grid = false)), back = { showControlCenter() })
    }

    private fun startAppSub(): String {
        val k = Prefs.startApp(this)
        return if (k.isEmpty()) getString(R.string.off) else items.firstOrNull { it.key == k }?.label ?: getString(R.string.off)
    }

    private fun showStartAppPicker() {
        val cur = Prefs.startApp(this)
        val list = listOf(item(R.drawable.ic_power, getString(R.string.start_app_none), on = cur.isEmpty()) { _, _ ->
            Prefs.setStartApp(this, ""); ui.close(); ui.notice(R.drawable.ic_check, getString(R.string.start_app_off_done))
        }) + items.map { a ->
            item(R.drawable.ic_apps, a.label, if (a.key == cur) getString(R.string.start_app_current) else null, on = a.key == cur) { _, _ ->
                Prefs.setStartApp(this, a.key); ui.close()
                ui.notice(R.drawable.ic_check, getString(R.string.start_app_done, a.label))
            }
        }
        ui.panel(ui.header(getString(R.string.start_app_title)), listOf(Ui.Section(null, list, grid = false)), back = { showControlCenter() })
    }

    private fun dndSub(n: Int) = if (!Prefs.dnd(this)) getString(R.string.off)
        else if (n > 0) getString(R.string.dnd_on_waiting, n) else getString(R.string.on)

    /** מראה: הגדרות של Beam והגדרות מערכת. */
    private fun showLook() {
        val glowNames = resources.getStringArray(R.array.glow_names)
        val anim = SysSettings.animScale(this)
        val animName = when { anim == 0f -> getString(R.string.anim_off); anim < 1f -> getString(R.string.anim_fast); else -> getString(R.string.anim_normal) }
        ui.panel(ui.header(getString(R.string.look_title)), listOf(
            Ui.Section("מסך הבית", listOf(
                item(R.drawable.ic_palette, getString(R.string.glow_title), glowNames[Prefs.glow(this)]) { it, v ->
                    val n = (Prefs.glow(this) + 1) % 3; Prefs.setGlow(this, n); ui.updateSub(v, it, glowNames[n])
                },
                item(R.drawable.ic_swap, getString(R.string.motion_title), getString(if (Prefs.motion(this)) R.string.on else R.string.off)) { it, v ->
                    val n = !Prefs.motion(this); Prefs.setMotion(this, n); ui.updateSub(v, it, getString(if (n) R.string.on else R.string.off))
                },
                item(R.drawable.ic_clean, getString(R.string.autoclean_title), getString(if (Prefs.autoClean(this)) R.string.on else R.string.off)) { it, v ->
                    val n = !Prefs.autoClean(this); Prefs.setAutoClean(this, n); ui.updateSub(v, it, getString(if (n) R.string.on else R.string.off))
                },
            ), grid = false),
            Ui.Section(getString(R.string.system_title), listOf(
                item(R.drawable.ic_tune, getString(R.string.anim_title), animName) { it, v ->
                    val cur = SysSettings.animScale(this)
                    val next = when { cur >= 1f -> 0.5f; cur > 0f -> 0f; else -> 1f }
                    if (SysSettings.setAnimScale(this, next)) {
                        ui.updateSub(v, it, when (next) { 0f -> getString(R.string.anim_off); 0.5f -> getString(R.string.anim_fast); else -> getString(R.string.anim_normal) })
                    } else ui.notice(R.drawable.ic_alert, getString(R.string.no_permission), tint = Color.rgb(255, 170, 60))
                },
                item(R.drawable.ic_moon, getString(R.string.saver_title), getString(R.string.minutes, SysSettings.screensaverMinutes(this))) { it, v ->
                    val steps = intArrayOf(5, 10, 15, 30)
                    val cur = SysSettings.screensaverMinutes(this)
                    val next = steps.firstOrNull { s -> s > cur } ?: steps[0]
                    if (SysSettings.setScreensaverMinutes(this, next)) ui.updateSub(v, it, getString(R.string.minutes, next))
                    else ui.notice(R.drawable.ic_alert, getString(R.string.no_permission), tint = Color.rgb(255, 170, 60))
                },
            ), grid = false),
        ), back = { showControlCenter() })
    }

    private fun showStatus() {
        ui.panel(ui.header(getString(R.string.status_title)), listOf(Ui.Section(null, listOf(
            item(R.drawable.ic_tune, getString(R.string.status_memory), SysInfo.memoryFree(this)) { _, _ -> },
            item(R.drawable.ic_store, getString(R.string.status_storage), SysInfo.storageFree()) { _, _ -> },
            item(R.drawable.ic_wifi, "Wi-Fi", SysInfo.wifi(this)) { _, _ -> },
            item(R.drawable.ic_power, getString(R.string.status_uptime), SysInfo.uptime()) { _, _ -> },
        ), grid = false)), back = { showControlCenter() })
    }

    private fun showNotes() {
        val notes = Notes.all()
        if (notes.isEmpty()) { ui.close(); ui.notice(R.drawable.ic_info, getString(R.string.notes_none), tint = Color.WHITE); return }
        val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        ui.panel(ui.header(getString(R.string.notes_title)), listOf(Ui.Section(null, notes.map { n ->
            item(R.drawable.ic_info, if (n.title.isNotEmpty()) n.title else n.text, "${n.app} · ${fmt.format(java.util.Date(n.time))}") { _, _ -> }
        } + item(R.drawable.ic_check, getString(R.string.notes_clear)) { _, _ -> Notes.clear(); ui.close() }, grid = false)), back = { showControlCenter() })
    }

    private fun showAbout() {
        val pi = packageManager.getPackageInfo(packageName, 0)
        val fmt = java.text.SimpleDateFormat("d.M.yyyy HH:mm", java.util.Locale.getDefault())
        val whatsNew = item(R.drawable.ic_info, getString(R.string.about_new), getString(R.string.loading)) { _, _ -> }
        ui.panel(ui.header(getString(R.string.about_title)), listOf(Ui.Section(null, listOf(
            item(R.drawable.ic_info, getString(R.string.about_version), pi.versionName ?: "") { _, _ -> },
            item(R.drawable.ic_restart, getString(R.string.about_updated), fmt.format(java.util.Date(pi.lastUpdateTime))) { _, _ -> },
            whatsNew,
            item(R.drawable.ic_check, getString(R.string.backup_title),
                if (!Backup.canUse()) getString(R.string.backup_off)
                else if (Backup.lastSaved() > 0) getString(R.string.backup_saved, fmt.format(java.util.Date(Backup.lastSaved())))
                else getString(R.string.backup_none)) { it, v ->
                if (Backup.save(this)) ui.updateSub(v, it, getString(R.string.backup_saved, fmt.format(java.util.Date())))
                else ui.notice(R.drawable.ic_alert, getString(R.string.backup_off), tint = Color.rgb(255, 170, 60))
            },
            item(R.drawable.ic_restart, getString(R.string.backup_restore)) { _, _ ->
                ui.close()
                if (Backup.restore(this)) { ui.notice(R.drawable.ic_check, getString(R.string.backup_restored)); reload() }
                else ui.notice(R.drawable.ic_alert, getString(R.string.backup_missing), tint = Color.rgb(255, 170, 60))
            },
            item(R.drawable.ic_restart, getString(R.string.about_check)) { _, _ -> ui.close(); checkUpdate(manual = true) },
        ), grid = false)), back = { showControlCenter() })
        io.execute {
            val txt = Updater.changes() ?: getString(R.string.about_no_notes)
            main.post {
                // עדכון שורת "מה חדש" בפאנל הפתוח
                val decor = window.decorView as android.view.ViewGroup
                findCard(decor, whatsNew.label)?.let { ui.updateSub(it, whatsNew, txt) }
            }
        }
    }

    private fun findCard(v: View, label: String): View? {
        if (v.contentDescription?.toString()?.startsWith(label) == true && v.isFocusable) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findCard(v.getChildAt(i), label)?.let { return it }
        return null
    }

    /** ניקוי זיכרון: סוגר אפליקציות שרצות ברקע (לא את זו שפתוחה). */
    private var lastAutoClean = 0L

    /** חזרה לבית עם זיכרון כמעט מלא (פחות מ-400MB פנויים): ניקוי לבד, לכל היותר פעם ב-10 דקות. */
    private fun autoClean() {
        if (!Prefs.autoClean(this) || System.currentTimeMillis() - lastAutoClean < 10 * 60_000L) return
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val avail = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
        if (avail >= 400L * 1024 * 1024) return
        lastAutoClean = System.currentTimeMillis()
        main.postDelayed({ cleanMemory(auto = true) }, 1200)
    }

    private fun cleanMemory(auto: Boolean = false) {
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
                // ניקוי אוטומטי קורה בשקט, בלי הודעה
                if (!auto) ui.notice(R.drawable.ic_check, getString(R.string.cleaned_title), getString(R.string.cleaned_sub, freedMb))
            }
        }
    }

    // ---------- הזזה ----------

    private fun startMove(idx: Int) {
        movingIndex = idx
        slots[idx % PER_ROW].let { applyFocus(it, true, animate = false) }
        val label = items[idx].label
        slotsBox.announceForAccessibility(getString(R.string.move_a11y, label))
        ui.notice(R.drawable.ic_swap, getString(R.string.move_hint), tint = Color.WHITE)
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
        ui.notice(R.drawable.ic_check, getString(R.string.moved))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && ui.isOpen) { ui.back(); return true }
        if (movingIndex >= 0 && keyCode == KeyEvent.KEYCODE_BACK) { endMove(); return true }
        if (keyCode == KeyEvent.KEYCODE_BACK && grid != null) { closeGrid(); slots[0].ring.requestFocus(); return true }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* מסך הבית: חזור לא עושה כלום */ }

    // ---------- כל האפליקציות: רשת של 4 בשורה ----------

    private var grid: FrameLayout? = null

    private fun openGrid() {
        closeGrid()
        val root = findViewById<FrameLayout>(R.id.root)
        val top = findViewById<View>(R.id.topBar).bottom
        val ov = FrameLayout(this).apply {
            // שקוף למחצה: האור של מסך הבית ממשיך מאחורי הרשת, עמום יותר
            setBackgroundColor(Color.argb(110, 14, 15, 18)); isClickable = true
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val label = TextView(this).apply {
            textSize = 20f; setTextColor(Color.WHITE); typeface = title.typeface
            setPadding((48 * density).toInt(), 0, (48 * density).toInt(), (26 * density).toInt())
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textDirection = View.TEXT_DIRECTION_RTL
        }
        val scroll = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; clipChildren = false }
        val gl = android.widget.GridLayout(this).apply {
            columnCount = PER_ROW; layoutDirection = View.LAYOUT_DIRECTION_RTL; clipChildren = false; clipToPadding = false
            val pad = (34 * density).toInt(); setPadding(pad, (18 * density).toInt(), pad, (24 * density).toInt())
        }
        val inflater = LayoutInflater.from(this)
        var first: View? = null
        items.forEachIndexed { idx, app ->
            val v = inflater.inflate(R.layout.tile, gl, false)
            val sl = Slot(v)
            prepSlot(sl)
            sl.ring.layoutParams = sl.ring.layoutParams.apply { width = (196 * density).toInt(); height = (118 * density).toInt() }
            bindSlot(sl, app)
            sl.ring.setOnFocusChangeListener { _, has ->
                applyFocus(sl, has, animate = true)
                if (has) {
                    shelf.show(app.color, null)
                    label.text = if (app.subtitle.isEmpty()) app.label else "${app.label}  ·  ${app.subtitle}"
                    lastFocusedKey = app.key
                }
            }
            sl.ring.setOnClickListener { open(app) }
            sl.ring.setOnLongClickListener { showAppMenu(idx, sl.ring); true }
            gl.addView(v, android.widget.GridLayout.LayoutParams().apply {
                width = 0; columnSpec = android.widget.GridLayout.spec(idx % PER_ROW, 1f)
                setMargins(0, (6 * density).toInt(), 0, (10 * density).toInt())
            })
            if (first == null || app.key == lastFocusedKey) first = sl.ring
        }
        // בסוף: מוסתרות
        val hiddenCount = Apps.hidden(this).size
        val hiddenBtn = TextView(this).apply {
            text = getString(R.string.apps_hidden, hiddenCount); textSize = 18f; setTextColor(Color.WHITE)
            gravity = android.view.Gravity.CENTER; isFocusable = true; isClickable = true
            setPadding((22 * density).toInt(), (12 * density).toInt(), (22 * density).toInt(), (12 * density).toInt())
            background = GradientDrawable().apply { cornerRadius = 30 * density; setColor(Color.argb(30, 255, 255, 255)) }
            setOnFocusChangeListener { v, has ->
                (v.background as GradientDrawable).setColor(if (has) Color.WHITE else Color.argb(30, 255, 255, 255))
                setTextColor(if (has) Color.rgb(17, 17, 20) else Color.WHITE)
                if (has) label.text = ""
            }
            setOnClickListener { showHiddenApps() }
        }
        gl.addView(hiddenBtn, android.widget.GridLayout.LayoutParams().apply {
            columnSpec = android.widget.GridLayout.spec(0, PER_ROW, android.widget.GridLayout.CENTER)
            setMargins(0, (14 * density).toInt(), 0, 0)
        })
        scroll.addView(gl)
        ov.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = (64 * density).toInt() })
        ov.addView(label, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        root.addView(ov, FrameLayout.LayoutParams(-1, -1).apply { topMargin = top })
        grid = ov
        // מסתירים את הכותרת והשורה של מסך הבית, ואת הלוגו הגדול - נשאר רק האור
        findViewById<View>(R.id.titleBlock).visibility = View.INVISIBLE
        slotsBox.visibility = View.INVISIBLE
        for (sl in slots) sl.ring.isFocusable = false
        (first ?: hiddenBtn).requestFocus()
        ov.announceForAccessibility(getString(R.string.apps_count, items.size))
    }

    private fun closeGrid() {
        val g = grid ?: return
        (g.parent as? android.view.ViewGroup)?.removeView(g)
        grid = null
        findViewById<View>(R.id.titleBlock).visibility = View.VISIBLE
        slotsBox.visibility = View.VISIBLE
        for (col in 0 until PER_ROW) bindSlot(slots[col], itemAt(col))
    }

    private fun darker(c: Int): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv); hsv[2] *= 0.8f
        return Color.HSVToColor(hsv)
    }
}
