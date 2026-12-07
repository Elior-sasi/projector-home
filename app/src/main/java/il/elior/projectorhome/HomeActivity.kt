package il.elior.projectorhome

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class HomeActivity : Activity(), TileAdapter.Listener {

    private lateinit var shelf: ShelfView
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var row: RecyclerView
    private var adapter: TileAdapter? = null
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var movingPos = -1
    private var lastFocusedKey: String? = null

    private val packagesChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = reload()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        shelf = findViewById(R.id.shelf)
        title = findViewById(R.id.title)
        subtitle = findViewById(R.id.subtitle)
        row = findViewById(R.id.row)
        row.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        row.itemAnimator?.changeDuration = 0
        row.setItemViewCacheSize(24)

        registerReceiver(packagesChanged, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        reload()
    }

    override fun onDestroy() {
        unregisterReceiver(packagesChanged)
        io.shutdown()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (movingPos >= 0) endMove()
    }

    private fun reload() {
        io.execute {
            val items = Apps.load(this)
            main.post { show(items) }
        }
    }

    private fun show(items: List<AppItem>) {
        val a = TileAdapter(items.toMutableList(), this)
        adapter = a
        row.adapter = a
        val start = items.indexOfFirst { it.key == lastFocusedKey }.coerceAtLeast(0)
        if (items.isNotEmpty()) {
            onFocus(items[start])
            focusAt(start)
        }
    }

    private fun focusAt(pos: Int) {
        row.scrollToPosition(pos)
        row.post {
            val vh = row.findViewHolderForAdapterPosition(pos) as? TileAdapter.VH
            vh?.ring?.requestFocus()
        }
    }

    // ---- Listener ----

    override fun onFocus(item: AppItem) {
        lastFocusedKey = item.key
        shelf.show(item.color, item.logo)
        title.text = item.label
        subtitle.text = item.subtitle
        subtitle.visibility = if (item.subtitle.isEmpty()) View.GONE else View.VISIBLE
    }

    override fun onOpen(item: AppItem) {
        try {
            startActivity(item.intent)
        } catch (e: Exception) {
            Toast.makeText(this, "לא הצלחתי לפתוח את ${item.label}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun isMoving() = movingPos >= 0

    override fun onLongPress(position: Int) {
        movingPos = position
        refreshFocused(position)
        val label = adapter?.items?.get(position)?.label ?: ""
        val msg = getString(R.string.move_a11y, label)
        row.announceForAccessibility(msg)
        Toast.makeText(this, R.string.move_hint, Toast.LENGTH_SHORT).show()
    }

    override fun onMoveKey(position: Int, keyCode: Int): Boolean {
        val a = adapter ?: return false
        val rtl = row.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val step = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (rtl) 1 else -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (rtl) -1 else 1
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK -> { endMove(); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
            else -> return false
        }
        val target = position + step
        val lastMovable = a.items.indexOfLast { it.key != Apps.SETTINGS_KEY }
        if (target < 0 || target > lastMovable) return true
        val item = a.items.removeAt(position)
        a.items.add(target, item)
        a.notifyItemMoved(position, target)
        movingPos = target
        focusAt(target)
        row.announceForAccessibility("${item.label}, מקום ${target + 1}")
        return true
    }

    private fun endMove() {
        val a = adapter ?: return
        val pos = movingPos
        movingPos = -1
        Apps.saveOrder(this, a.items)
        if (pos >= 0) refreshFocused(pos)
        Toast.makeText(this, R.string.moved, Toast.LENGTH_SHORT).show()
    }

    private fun refreshFocused(pos: Int) {
        val vh = row.findViewHolderForAdapterPosition(pos) as? TileAdapter.VH ?: return
        adapter?.applyFocus(vh, true, animate = false)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (movingPos >= 0 && keyCode == KeyEvent.KEYCODE_BACK) { endMove(); return true }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // מסך הבית: חזור לא עושה כלום
    }
}
