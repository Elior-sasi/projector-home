package il.elior.projectorhome

import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class TileAdapter(
    val items: MutableList<AppItem>,
    private val listener: Listener,
) : RecyclerView.Adapter<TileAdapter.VH>() {

    interface Listener {
        fun onFocus(item: AppItem)
        fun onOpen(item: AppItem)
        fun onLongPress(position: Int)
        /** מחזיר true אם המקש טופל (במצב הזזה). */
        fun onMoveKey(position: Int, keyCode: Int): Boolean
        fun isMoving(): Boolean
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val ring: FrameLayout = v.findViewById(R.id.ring)
        val card: FrameLayout = v.findViewById(R.id.card)
        val banner: ImageView = v.findViewById(R.id.banner)
        val icon: ImageView = v.findViewById(R.id.icon)
        val fallbackName: TextView = v.findViewById(R.id.fallbackName)
        val shine: View = v.findViewById(R.id.shine)
        val label: TextView = v.findViewById(R.id.label)
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.tile, parent, false)
        val h = VH(v)
        val r = parent.resources.displayMetrics.density * 10f
        h.card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        h.card.clipToOutline = true
        h.shine.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(30, 255, 255, 255), Color.TRANSPARENT),
        )
        h.shine.alpha = 0f
        return h
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        h.card.setBackgroundColor(darker(item.color))
        if (item.banner != null) {
            h.banner.setImageDrawable(item.banner)
            h.banner.visibility = View.VISIBLE
            h.icon.visibility = View.GONE
            h.fallbackName.visibility = View.GONE
        } else {
            h.banner.visibility = View.GONE
            h.icon.setImageDrawable(item.icon)
            h.icon.visibility = View.VISIBLE
            h.fallbackName.text = item.label
            h.fallbackName.visibility = View.VISIBLE
        }
        h.label.text = item.label
        h.ring.contentDescription = item.label
        applyFocus(h, h.ring.hasFocus() || h.ring.isFocused, animate = false)

        h.ring.setOnFocusChangeListener { _, has ->
            applyFocus(h, has, animate = true)
            if (has) {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) listener.onFocus(items[p])
            }
        }
        h.ring.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p == RecyclerView.NO_POSITION) return@setOnClickListener
            if (listener.isMoving()) listener.onMoveKey(p, KeyEvent.KEYCODE_DPAD_CENTER)
            else listener.onOpen(items[p])
        }
        h.ring.setOnLongClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION && items[p].key != Apps.SETTINGS_KEY) listener.onLongPress(p)
            true
        }
        h.ring.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN || !listener.isMoving()) return@setOnKeyListener false
            val p = h.bindingAdapterPosition
            if (p == RecyclerView.NO_POSITION) false else listener.onMoveKey(p, keyCode)
        }
    }

    /** שילוב: הגדלה קטנה + צל רך + מסגרת לבנה, והשאר מעומעמים מעט. */
    fun applyFocus(h: VH, focused: Boolean, animate: Boolean) {
        val moving = focused && listener.isMoving()
        val scale = if (focused) 1.06f else 1f
        val alpha = if (focused) 1f else 0.75f
        val d = h.itemView.resources.displayMetrics.density
        h.ring.background = if (focused) ringDrawable(h, moving) else null
        h.card.elevation = if (focused) 6 * d else 0f
        h.itemView.translationZ = if (focused) 1f else 0f
        if (animate) {
            h.ring.animate().scaleX(scale).scaleY(scale).alpha(alpha).setDuration(160).start()
            h.label.animate().alpha(if (focused) 1f else 0f).setDuration(160).start()
            h.shine.animate().alpha(if (focused) 1f else 0f).setDuration(160).start()
        } else {
            h.ring.scaleX = scale; h.ring.scaleY = scale; h.ring.alpha = alpha
            h.label.alpha = if (focused) 1f else 0f
            h.shine.alpha = if (focused) 1f else 0f
        }
    }

    private fun ringDrawable(h: VH, moving: Boolean): GradientDrawable {
        val d = h.itemView.resources.displayMetrics.density
        return GradientDrawable().apply {
            cornerRadius = 15 * d
            setStroke((3 * d).toInt(), Color.WHITE, if (moving) 10 * d else 0f, if (moving) 6 * d else 0f)
        }
    }

    private fun darker(c: Int): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
        hsv[2] *= 0.8f
        return Color.HSVToColor(hsv)
    }
}
