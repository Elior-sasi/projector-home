package il.elior.projectorhome

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * גיבוי הסידור (סדר, מוסתרות והעדפות) לקובץ בזיכרון המקרן.
 * הגיבוי של Google כבוי במקרן, אז שומרים בקובץ שנשאר גם אחרי הסרה והתקנה מחדש.
 */
object Backup {
    private val file get() = File(Environment.getExternalStorageDirectory(), "Documents/Beam/beam-backup.json")
    private val LONG_KEYS = setOf("sleepAt")
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun prefs(c: Context) = c.getSharedPreferences("home", Context.MODE_PRIVATE)

    fun canUse() = try { Environment.isExternalStorageManager() } catch (e: Exception) { false }

    fun exists() = canUse() && file.exists()

    fun lastSaved(): Long = if (exists()) file.lastModified() else 0L

    /** שמירה אוטומטית בכל שינוי בסידור. */
    fun watch(c: Context) {
        if (listener != null) return
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> save(c) }
        listener = l
        prefs(c).registerOnSharedPreferenceChangeListener(l)
    }

    fun save(c: Context): Boolean {
        if (!canUse()) return false
        return try {
            val o = JSONObject()
            for ((k, v) in prefs(c).all) {
                when (v) {
                    is Set<*> -> o.put(k, JSONObject().put("set", JSONArray(v.map { it.toString() })))
                    else -> o.put(k, v)
                }
            }
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "beam-backup.tmp")
            tmp.writeText(o.toString(2))
            tmp.renameTo(file)
        } catch (e: Exception) { false }
    }

    /** שחזור מהקובץ. מחזיר true אם שוחזר משהו. */
    fun restore(c: Context): Boolean {
        if (!exists()) return false
        return try {
            val o = JSONObject(file.readText())
            val e = prefs(c).edit()
            for (k in o.keys()) {
                when (val v = o.get(k)) {
                    is JSONObject -> {
                        val a = v.optJSONArray("set") ?: continue
                        e.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet())
                    }
                    is Boolean -> e.putBoolean(k, v)
                    is Int -> if (k in LONG_KEYS) e.putLong(k, v.toLong()) else e.putInt(k, v)
                    is Long -> e.putLong(k, v)
                    is Double -> e.putFloat(k, v.toFloat())
                    is String -> e.putString(k, v)
                }
            }
            e.commit()
        } catch (ex: Exception) { false }
    }

    /** בהפעלה ראשונה אחרי התקנה מחדש: אם אין סידור והגיבוי קיים, משחזרים לבד. */
    fun restoreIfFresh(c: Context): Boolean =
        // רק בהתקנה מאפס: "known" נשמר בטעינה הראשונה ולא נמחק אף פעם
        if (!prefs(c).contains("known") && !prefs(c).contains("order") && exists()) restore(c) else false
}
