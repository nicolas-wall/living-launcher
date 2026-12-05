package ar.living.launcher

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

private const val INACTIVE_ALPHA = 0.35f
private const val INACTIVE_FOCUS_ALPHA = 0.75f

/** Scale up on focus and route OK / long-OK / MENU to the callbacks. */
private fun View.bindCard(onClick: () -> Unit, onMenu: () -> Unit, restAlpha: Float, focusAlpha: Float) {
    alpha = if (isFocused) focusAlpha else restAlpha
    setOnClickListener { onClick() }
    setOnLongClickListener { onMenu(); true }
    setOnKeyListener { _, keyCode, event ->
        if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
            onMenu(); true
        } else false
    }
    setOnFocusChangeListener { v, has ->
        val s = if (has) 1.1f else 1f
        v.animate().scaleX(s).scaleY(s).alpha(if (has) focusAlpha else restAlpha).setDuration(150).start()
        v.elevation = if (has) 12f else 0f
    }
}

class InputsAdapter(
    private val onOpen: (InputItem) -> Unit,
    private val onMenu: (InputItem) -> Unit,
) : RecyclerView.Adapter<InputsAdapter.VH>() {

    var items: List<InputItem> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.title)
        val subtitle: TextView = v.findViewById(R.id.subtitle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_input, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        h.title.text = item.title
        h.subtitle.text = item.subtitle
        h.itemView.contentDescription = "${item.title}, ${item.subtitle}"
        h.itemView.bindCard(
            onClick = { onOpen(item) },
            onMenu = { onMenu(item) },
            restAlpha = if (item.active) 1f else INACTIVE_ALPHA,
            focusAlpha = if (item.active) 1f else INACTIVE_FOCUS_ALPHA,
        )
    }
}

class AppsAdapter(
    private val onOpen: (AppItem) -> Unit,
    private val onMenu: (AppItem) -> Unit,
) : RecyclerView.Adapter<AppsAdapter.VH>() {

    var items: List<AppItem> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val banner: ImageView = v.findViewById(R.id.banner)
        val iconBox: LinearLayout = v.findViewById(R.id.iconBox)
        val icon: ImageView = v.findViewById(R.id.icon)
        val label: TextView = v.findViewById(R.id.label)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        if (item.banner != null) {
            h.banner.visibility = View.VISIBLE
            h.banner.setImageDrawable(item.banner)
            h.banner.clipToOutline = true
            h.iconBox.visibility = View.GONE
        } else {
            h.banner.visibility = View.GONE
            h.iconBox.visibility = View.VISIBLE
            if (item.isSettingsTile) h.icon.setImageResource(R.drawable.ic_settings) else h.icon.setImageDrawable(item.icon)
            h.label.text = item.label
        }
        h.itemView.contentDescription = item.label
        h.itemView.bindCard({ onOpen(item) }, { onMenu(item) }, 1f, 1f)
    }
}
