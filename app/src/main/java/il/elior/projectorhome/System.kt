package il.elior.projectorhome

import android.accessibilityservice.AccessibilityService
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

// ================= כיבוי וטיימר שינה =================

/** מנהל מכשיר עם הרשאה אחת בלבד: לכבות את המסך (מופעל פעם אחת דרך ADB). */
class PowerAdmin : DeviceAdminReceiver()

object Power {
    fun admin(c: Context) = ComponentName(c, PowerAdmin::class.java)

    /** מכבה את המקרן (מצב המתנה). מחזיר false אם אין הרשאה. */
    fun sleepNow(c: Context): Boolean {
        val dpm = c.getSystemService(DevicePolicyManager::class.java)
        if (!dpm.isAdminActive(admin(c))) return false
        dpm.lockNow(); return true
    }

    private fun pi(c: Context) = PendingIntent.getBroadcast(
        c, 7, Intent(c, SleepReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** טיימר שינה: 0 מבטל. */
    fun setSleepTimer(c: Context, minutes: Int) {
        val am = c.getSystemService(AlarmManager::class.java)
        am.cancel(pi(c))
        if (minutes <= 0) { Prefs.setSleepAt(c, 0); return }
        val at = System.currentTimeMillis() + minutes * 60_000L
        // בלי הרשאת שעון מדויק המערכת נותנת חלון של 10 דקות, אז מבקשים מדויק (ההרשאה ניתנת דרך ADB)
        if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c))
        else am.setWindow(AlarmManager.RTC_WAKEUP, at, 30_000L, pi(c))
        Prefs.setSleepAt(c, at)
    }
}

class SleepReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Prefs.setSleepAt(c, 0)
        Power.sleepNow(c)
    }
}

// ================= מצב מערכת =================

object SysInfo {
    fun memoryFree(c: Context): String {
        val am = c.getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return "${mi.availMem / (1024 * 1024)} MB פנויים מתוך ${mi.totalMem / (1024 * 1024)} MB"
    }

    fun storageFree(): String {
        val s = StatFs("/data")
        val free = s.availableBytes / (1024.0 * 1024 * 1024)
        val total = s.totalBytes / (1024.0 * 1024 * 1024)
        return String.format("%.1f GB פנויים מתוך %.1f GB", free, total)
    }

    @Suppress("DEPRECATION")
    fun wifi(c: Context): String {
        val wm = c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return "לא זמין"
        val cm = c.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        if (caps == null || !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) return "לא מחובר"
        @Suppress("DEPRECATION") val info = wm.connectionInfo ?: return "מחובר"
        val level = android.net.wifi.WifiManager.calculateSignalLevel(info.rssi, 5)
        val word = arrayOf("חלש מאוד", "חלש", "בינוני", "טוב", "מצוין")[level.coerceIn(0, 4)]
        return "מחובר · אות $word"
    }

    /** מצב ה-Bluetooth: כבוי, פועל, או שם המכשיר המחובר. */
    @Suppress("MissingPermission")
    fun bluetooth(c: Context): String {
        val bm = c.getSystemService(android.bluetooth.BluetoothManager::class.java) ?: return "לא זמין"
        val ad = bm.adapter ?: return "לא זמין"
        return try {
            if (!ad.isEnabled) return "כבוי"
            val names = ad.bondedDevices.filter { d ->
                try { d.javaClass.getMethod("isConnected").invoke(d) as Boolean } catch (e: Exception) { false }
            }.filter { d -> d.bluetoothClass?.majorDeviceClass == android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO } // רק רמקולים ואוזניות, לא השלט
                .mapNotNull { it.name }
            if (names.isEmpty()) "פועל · לא מחובר" else "מחובר · " + names.joinToString(", ")
        } catch (e: SecurityException) { "פועל" }
    }

    fun uptime(): String {
        val m = SystemClock.elapsedRealtime() / 60_000
        return if (m < 60) "$m דקות" else "${m / 60} שעות ו-${m % 60} דקות"
    }
}

// ================= הגדרות מערכת =================

object SysSettings {
    /** מהירות האנימציות של המערכת: 1, 0.5 או 0. דורש WRITE_SECURE_SETTINGS (ניתן דרך ADB). */
    fun animScale(c: Context): Float = Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

    fun setAnimScale(c: Context, v: Float): Boolean = try {
        listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE, Settings.Global.ANIMATOR_DURATION_SCALE)
            .forEach { Settings.Global.putFloat(c.contentResolver, it, v) }
        true
    } catch (e: SecurityException) { false }

    /** אחרי כמה דקות נדלק שומר המסך. דורש WRITE_SETTINGS (ניתן דרך ADB). */
    fun screensaverMinutes(c: Context): Int =
        Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 600_000) / 60_000

    fun setScreensaverMinutes(c: Context, m: Int): Boolean = try {
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, m * 60_000); true
    } catch (e: SecurityException) { false }
}

// ================= אפליקציות אחרונות =================

object Recents {
    /** האפליקציות שנפתחו לאחרונה (24 שעות), מתוך מה שמוצג ב-Beam. דורש PACKAGE_USAGE_STATS (ניתן דרך ADB). */
    fun load(c: Context, visible: List<AppItem>): List<Pair<AppItem, Long>> {
        val usm = c.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val now = System.currentTimeMillis()
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 24 * 3600_000L, now) ?: return emptyList()
        val last = HashMap<String, Long>()
        for (s in stats) if (s.lastTimeUsed > 0) last[s.packageName] = maxOf(last[s.packageName] ?: 0, s.lastTimeUsed)
        return visible.mapNotNull { a -> last[a.key]?.let { a to it } }.sortedByDescending { it.second }.take(8)
    }

    fun ago(t: Long): String {
        val m = (System.currentTimeMillis() - t) / 60_000
        return when {
            m < 1 -> "עכשיו"
            m < 60 -> "לפני $m דקות"
            m < 120 -> "לפני שעה"
            else -> "לפני ${m / 60} שעות"
        }
    }
}

// ================= התראות =================

data class BeamNote(val app: String, val title: String, val text: String, val time: Long)

object Notes {
    val list = ArrayList<BeamNote>()
    fun add(n: BeamNote) { synchronized(list) { list.add(0, n); while (list.size > 30) list.removeAt(list.size - 1) } }
    fun all(): List<BeamNote> = synchronized(list) { list.toList() }
    fun clear() = synchronized(list) { list.clear() }
}

/** מקבל את ההתראות של כל האפליקציות ומציג אותן בעיצוב Beam. מופעל דרך ADB. */
class BeamNotifications : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.isOngoing || sbn.packageName == packageName || sbn.packageName == "android") return
        val ex = sbn.notification.extras
        val title = ex.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = ex.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        val app = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() } catch (e: Exception) { sbn.packageName }
        Notes.add(BeamNote(app, title, text, sbn.postTime))
        if (!Prefs.dnd(this)) BeamService.instance?.showCard(app, if (title.isNotEmpty()) title else text)
    }
}

/** פותח את האפליקציה שנבחרה להדלקה, אם נבחרה. */
fun launchStartApp(c: Context): Boolean {
    val pkg = Prefs.startApp(c)
    if (pkg.isEmpty()) return false
    val pm = c.packageManager
    val i = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: return false
    return try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }
}

// ================= שירות הנגישות: ווליום, כרטיסים, מחליף אפליקציות =================

class BeamService : AccessibilityService() {

    companion object { var instance: BeamService? = null }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private lateinit var audio: AudioManager
    private var volView: View? = null
    private var volBar: VolumeBar? = null
    private var volNum: TextView? = null
    private var volIcon: ImageView? = null
    private val hideVol = Runnable { volView?.animate()?.alpha(0f)?.setDuration(200)?.start() }
    private var homeDownAt = 0L
    private var homeLongFired = false

    /** המקרן נדלק (יציאה משינה): פותחים את האפליקציה שנבחרה. */
    private val screenOn = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { main.postDelayed({ launchStartApp(this@BeamService) }, 800) }
    }

    override fun onServiceConnected() {
        instance = this
        wm = getSystemService(WindowManager::class.java)
        audio = getSystemService(AudioManager::class.java)
        registerReceiver(screenOn, android.content.IntentFilter(Intent.ACTION_SCREEN_ON))
        redAlert = RedAlert(this).also { it.start() }
    }

    var redAlert: RedAlert? = null

    override fun onDestroy() {
        instance = null
        redAlert?.stop()
        try { unregisterReceiver(screenOn) } catch (e: Exception) {}
        super.onDestroy()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onKeyEvent(e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> {
                if (e.action == KeyEvent.ACTION_DOWN) {
                    val dir = when (e.keyCode) {
                        KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
                        KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
                        else -> AudioManager.ADJUST_TOGGLE_MUTE
                    }
                    if (dir == AudioManager.ADJUST_RAISE && audio.isStreamMute(AudioManager.STREAM_MUSIC)) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                    } else audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
                    showVolume()
                }
                return true // לא נותנים ל-Android להציג את הפס שלו
            }
            KeyEvent.KEYCODE_HOME -> {
                // לחיצה ארוכה על בית: מחליף אפליקציות
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                    homeDownAt = e.eventTime; homeLongFired = false
                    main.postDelayed(homeLong, 450)
                } else if (e.action == KeyEvent.ACTION_DOWN && (e.flags and KeyEvent.FLAG_LONG_PRESS) != 0 && !homeLongFired) {
                    main.removeCallbacks(homeLong); homeLong.run(); return true
                } else if (e.action == KeyEvent.ACTION_UP) {
                    main.removeCallbacks(homeLong)
                    if (homeLongFired) return true
                }
                return homeLongFired
            }
        }
        return false
    }

    private val homeLong = Runnable {
        homeLongFired = true
        startActivity(Intent(this, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("switcher", true))
    }

    fun powerMenu() = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)

    // ---------- פס ווליום אנכי עם מספר ----------

    private fun overlayParams(gravity: Int) = WindowManager.LayoutParams(
        -2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply { this.gravity = gravity }

    private fun showVolume() {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val muted = audio.isStreamMute(AudioManager.STREAM_MUSIC)
        if (volView == null) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(14f), 0, dp(14f))
                background = GradientDrawable().apply { cornerRadius = dp(32f).toFloat(); setColor(Color.argb(225, 20, 20, 24)) }
            }
            val num = TextView(this).apply { textSize = 22f; setTextColor(Color.WHITE); typeface = resources.getFont(R.font.heebo_medium); gravity = Gravity.CENTER }
            val bar = VolumeBar(this)
            val icon = ImageView(this).apply { imageTintList = ColorStateList.valueOf(Color.WHITE) }
            box.addView(num, LinearLayout.LayoutParams(dp(64f), -2))
            box.addView(bar, LinearLayout.LayoutParams(dp(12f), dp(260f)).apply { topMargin = dp(10f); bottomMargin = dp(12f) })
            box.addView(icon, LinearLayout.LayoutParams(dp(26f), dp(26f)))
            wm.addView(box, overlayParams(Gravity.LEFT or Gravity.CENTER_VERTICAL).apply { x = dp(48f) })
            volView = box; volBar = bar; volNum = num; volIcon = icon
        }
        volNum!!.text = cur.toString()
        volNum!!.alpha = if (muted) 0.5f else 1f
        volBar!!.fraction = if (muted) 0f else cur.toFloat() / max
        volIcon!!.setImageResource(if (muted || cur == 0) R.drawable.ic_volume_off else R.drawable.ic_volume)
        volView!!.alpha = 1f
        volView!!.announceForAccessibility(if (muted) "מושתק" else "עוצמה $cur")
        main.removeCallbacks(hideVol); main.postDelayed(hideVol, 2000)
    }

    // ---------- כרטיס התראה מעל כל אפליקציה ----------

    fun showCard(app: String, text: String) = main.post {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(14f), dp(20f), dp(14f))
            background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(Color.argb(235, 28, 29, 34)) }
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        card.addView(TextView(this).apply { this.text = app; textSize = 14f; setTextColor(Color.argb(170, 255, 255, 255)); typeface = resources.getFont(R.font.heebo_regular) })
        card.addView(TextView(this).apply { this.text = text; textSize = 17f; setTextColor(Color.WHITE); maxLines = 2; typeface = resources.getFont(R.font.heebo_medium) })
        try {
            wm.addView(card, overlayParams(Gravity.TOP or Gravity.LEFT).apply { x = dp(44f); y = dp(40f); width = dp(420f) })
            card.announceForAccessibility("$app: $text")
            main.postDelayed({ try { wm.removeView(card) } catch (_: Exception) {} }, 5000)
        } catch (_: Exception) {}
    }
}

/** פס אנכי שמתמלא מלמטה. */
class VolumeBar(c: Context) : View(c) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val rad = w / 2
        p.color = Color.argb(46, 255, 255, 255); r.set(0f, 0f, w, h); canvas.drawRoundRect(r, rad, rad, p)
        p.color = Color.WHITE; r.set(0f, h * (1 - fraction), w, h); canvas.drawRoundRect(r, rad, rad, p)
    }
}
