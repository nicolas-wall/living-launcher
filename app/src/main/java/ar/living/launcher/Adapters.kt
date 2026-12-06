package ar.living.launcher

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

private const val INACTIVE_ALPHA = 0.4f
private const val INACTIVE_FOCUS_ALPHA = 0.85f

/**
 * Focus scale/alpha, and OK / long-OK / MENU routed to the callbacks.
 * [onDpad] can take over a D-pad key (used to jump between the carousel and the panel).
 */
private fun View.bindCard(
    onClick: () -> Unit,
    onMenu: () -> Unit,
    restAlpha: Float = 1f,
    focusAlpha: Float = 1f,
    focusScale: Float = 1.1f,
    onFocused: () -> Unit = {},
    onDpad: (Int) -> Boolean = { false },
) {
    alpha = if (isFocused) focusAlpha else restAlpha
    setOnClickListener { onClick() }
    setOnLongClickListener { onMenu(); true }
    setOnKeyListener { _, keyCode, event ->
        when {
            keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP -> { onMenu(); true }
            event.action == KeyEvent.ACTION_DOWN -> onDpad(keyCode)
            else -> false
        }
    }
    setOnFocusChangeListener { v, has ->
        val s = if (has) focusScale else 1f
        v.animate().scaleX(s).scaleY(s).alpha(if (has) focusAlpha else restAlpha).setDuration(150).start()
        v.elevation = if (has) 12f else 0f
        if (has) onFocused()
    }
}

/** Entries of the right-hand, system-style panel. */
sealed class PanelEntry {
    abstract val key: String

    data class Header(val text: String) : PanelEntry() {
        override val key get() = "h:$text"
    }

    data class Input(val item: InputItem) : PanelEntry() {
        override val key get() = "i:${item.id}"
    }

    data class Action(val id: String, val title: String, val subtitle: String?, val icon: Int) : PanelEntry() {
        override val key get() = "a:$id"
    }
}

class PanelAdapter(
    private val onInput: (InputItem) -> Unit,
    private val onInputMenu: (InputItem) -> Unit,
    private val onAction: (PanelEntry.Action) -> Unit,
    private val onLeft: () -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var items: List<PanelEntry> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    /** Adapter position that last had focus, to come back to it. */
    var lastFocused = -1
        private set

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int) = items[position].key.hashCode().toLong()
    override fun getItemCount() = items.size
    override fun getItemViewType(position: Int) = if (items[position] is PanelEntry.Header) 0 else 1

    fun firstFocusable(): Int = items.indexOfFirst { it !is PanelEntry.Header }

    class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
        val text: TextView = v.findViewById(R.id.header)
    }

    class RowVH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val title: TextView = v.findViewById(R.id.title)
        val subtitle: TextView = v.findViewById(R.id.subtitle)
        val dot: View = v.findViewById(R.id.dot)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 0) HeaderVH(inf.inflate(R.layout.item_panel_header, parent, false))
        else RowVH(inf.inflate(R.layout.item_panel_row, parent, false))
    }

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
        val entry = items[position]
        if (h is HeaderVH && entry is PanelEntry.Header) {
            h.text.text = entry.text
            return
        }
        h as RowVH
        val dpad: (Int) -> Boolean = { k -> if (k == KeyEvent.KEYCODE_DPAD_LEFT) { onLeft(); true } else false }
        val focused = { lastFocused = h.bindingAdapterPosition }
        when (entry) {
            is PanelEntry.Input -> {
                val item = entry.item
                h.icon.setImageResource(R.drawable.ic_hdmi)
                h.title.text = item.title
                h.subtitle.text = item.subtitle
                h.subtitle.visibility = View.VISIBLE
                h.dot.visibility = if (item.active) View.VISIBLE else View.GONE
                h.itemView.contentDescription = "${item.title}, ${item.subtitle}"
                h.itemView.bindCard(
                    onClick = { onInput(item) },
                    onMenu = { onInputMenu(item) },
                    restAlpha = if (item.active) 1f else INACTIVE_ALPHA,
                    focusAlpha = if (item.active) 1f else INACTIVE_FOCUS_ALPHA,
                    focusScale = 1f,
                    onFocused = focused,
                    onDpad = dpad,
                )
            }
            is PanelEntry.Action -> {
                h.icon.setImageResource(entry.icon)
                h.title.text = entry.title
                h.subtitle.text = entry.subtitle
                h.subtitle.visibility = if (entry.subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
                h.dot.visibility = View.GONE
                h.itemView.contentDescription = entry.title
                h.itemView.bindCard(
                    onClick = { onAction(entry) },
                    onMenu = { onAction(entry) },
                    focusScale = 1f,
                    onFocused = focused,
                    onDpad = dpad,
                )
            }
            is PanelEntry.Header -> Unit
        }
    }
}

class AppsAdapter(
    private val onOpen: (AppItem) -> Unit,
    private val onMenu: (AppItem) -> Unit,
    private val onUp: () -> Unit,
    /** LEFT on the first app (-1) or RIGHT on the last one (+1): move to another category. */
    private val onEdge: (Int) -> Unit,
) : RecyclerView.Adapter<AppsAdapter.VH>() {

    var items: List<AppItem> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    var lastFocused = 0
        private set

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val card: View = v.findViewById(R.id.card)
        val banner: ImageView = v.findViewById(R.id.banner)
        val iconBox: LinearLayout = v.findViewById(R.id.iconBox)
        val icon: ImageView = v.findViewById(R.id.icon)
        val label: TextView = v.findViewById(R.id.label)
        val name: TextView = v.findViewById(R.id.name)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        // Clip the banner to the card's rounded background.
        v.findViewById<View>(R.id.card).clipToOutline = true
        return VH(v)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        if (item.banner != null) {
            h.banner.visibility = View.VISIBLE
            h.banner.setImageDrawable(item.banner)
            h.iconBox.visibility = View.GONE
        } else {
            h.banner.visibility = View.GONE
            h.iconBox.visibility = View.VISIBLE
            h.icon.setImageDrawable(item.icon)
            h.label.text = item.label
        }
        h.name.text = item.label
        h.itemView.contentDescription = item.label

        // Selected app: a bit bigger, with its name under it. The rest: a bit smaller.
        fun look(focused: Boolean, animate: Boolean) {
            val s = if (focused) FOCUS_SCALE else REST_SCALE
            val a = if (focused) 1f else 0f
            if (animate) {
                h.card.animate().scaleX(s).scaleY(s).setDuration(150).start()
                h.name.animate().alpha(a).setDuration(150).start()
            } else {
                h.card.scaleX = s; h.card.scaleY = s; h.name.alpha = a
            }
            h.card.elevation = if (focused) 12f else 0f
        }
        look(h.itemView.isFocused, animate = false)

        h.itemView.setOnClickListener { onOpen(item) }
        h.itemView.setOnLongClickListener { onMenu(item); true }
        h.itemView.setOnFocusChangeListener { _, has ->
            look(has, animate = true)
            if (has) lastFocused = h.bindingAdapterPosition
        }
        h.itemView.setOnKeyListener { _, k, e ->
            if (k == KeyEvent.KEYCODE_MENU && e.action == KeyEvent.ACTION_UP) {
                onMenu(item); return@setOnKeyListener true
            }
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val pos = h.bindingAdapterPosition
            when {
                k == KeyEvent.KEYCODE_DPAD_UP -> { onUp(); true }
                k == KeyEvent.KEYCODE_DPAD_DOWN -> true
                k == KeyEvent.KEYCODE_DPAD_RIGHT && pos == items.size - 1 -> { onEdge(1); true }
                k == KeyEvent.KEYCODE_DPAD_LEFT && pos == 0 -> { onEdge(-1); true }
                else -> false
            }
        }
    }

    companion object {
        private const val FOCUS_SCALE = 1.12f
        private const val REST_SCALE = 0.9f
    }
}
