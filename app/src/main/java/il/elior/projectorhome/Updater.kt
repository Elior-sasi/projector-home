package il.elior.projectorhome

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL

/** עדכון מתוך המקרן: בודק ב-GitHub אם יש גרסה חדשה, מוריד ומתקין. */
object Updater {
    private const val BASE = "https://github.com/Elior-sasi/projector-home/releases/download/latest/"

    fun currentVersion(ctx: Context): Long =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** רץ ברקע. מחזיר את מספר הגרסה החדשה, או null אם אין. */
    fun checkForUpdate(ctx: Context): Long? = try {
        val remote = open(BASE + "version.txt").use { it.readBytes() }.toString(Charsets.UTF_8).trim().toLong()
        if (remote > currentVersion(ctx)) remote else null
    } catch (e: Exception) { null }

    /** רץ ברקע: מוריד ומעביר להתקנה. המערכת מציגה חלון אישור. */
    fun downloadAndInstall(ctx: Context) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        // מאפשר לעדכונים הבאים לעבור בלי חלון אישור (אחרי שהעדכון הראשון הותקן דרך Beam עצמו)
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            open(BASE + "projector-home.apk").use { input ->
                session.openWrite("beam.apk", 0, -1).use { out -> input.copyTo(out); session.fsync(out) }
            }
            val intent = Intent(ctx, InstallReceiver::class.java)
            val pi = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pi.intentSender)
        }
    }

    /** "מה חדש" בגרסה האחרונה, מתוך ה-Release. */
    fun changes(): String? = try {
        open(BASE + "changes.txt").use { it.readBytes() }.toString(Charsets.UTF_8).trim().ifEmpty { null }
    } catch (e: Exception) { null }

    private fun open(url: String): java.io.InputStream {
        var u = URL(url)
        repeat(5) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000; c.readTimeout = 30000
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
            if (code != 200) throw java.io.IOException("HTTP $code")
            return c.inputStream
        }
        throw java.io.IOException("too many redirects")
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Toast.makeText(ctx, "העדכון לא הצליח", Toast.LENGTH_LONG).show()
        }
    }
}

/** אחרי שהעדכון הותקן, Android סוגר את Beam. זה מחזיר את מסך הבית מיד. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        SelfHeal.run(ctx)
        val home = Intent(ctx, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        try { ctx.startActivity(home) } catch (_: Exception) {}
    }
}


/**
 * אחרי עדכון המערכת מכבה לפעמים את שירות הנגישות (ווליום, התרעות, כרטיסים).
 * עם ההרשאה WRITE_SECURE_SETTINGS (נשארת אחרי עדכון) מחזירים אותו לבד.
 */
object SelfHeal {
    fun run(ctx: Context) {
        try {
            val cr = ctx.contentResolver
            val me = ctx.packageName + "/" + BeamService::class.java.name
            val cur = android.provider.Settings.Secure.getString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            val list = cur.split(":").filter { it.isNotBlank() }
            val short = ctx.packageName + "/.BeamService"
            val others = list.filter { it != me && it != short }
            val key = android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            if (list.size == others.size) {
                android.provider.Settings.Secure.putString(cr, key, (others + short).joinToString(":"))
            } else if (BeamService.instance == null) {
                // רשום אבל לא רץ (קורה אחרי עדכון): מורידים ומחזירים כדי שהמערכת תפעיל אותו שוב
                android.provider.Settings.Secure.putString(cr, key, others.joinToString(":"))
                Thread.sleep(400)
                android.provider.Settings.Secure.putString(cr, key, (others + short).joinToString(":"))
            }
            android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        } catch (e: Exception) { }
    }
}


/** אחרי עלייה: מחזירים את שירות הנגישות אם נמחק. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        SelfHeal.run(ctx)
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        h.postDelayed({ SelfHeal.run(ctx) }, 30_000L)
        // אפליקציות שעולות לבד בהדלקה בלי שפתחו אותן (VLC, מנהל קבצים): סוגרים אותן דקה אחרי העלייה
        h.postDelayed({
            val am = ctx.getSystemService(android.app.ActivityManager::class.java)
            for (pkg in listOf("org.videolan.vlc", "com.alphainventor.filemanager", "com.amazon.amazonvideo.livingroom", "com.apple.atve.androidtv.appletv"))
                try { am.killBackgroundProcesses(pkg) } catch (e: Exception) { }
        }, 60_000L)
    }
}
