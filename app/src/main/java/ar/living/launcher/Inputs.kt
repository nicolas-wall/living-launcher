package ar.living.launcher

import android.content.Context
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager

data class InputItem(
    val id: String,
    /** "HDMI 1", as the TV names the port. */
    val portLabel: String,
    val title: String,
    val subtitle: String,
    val active: Boolean,
    val hidden: Boolean,
    /** Name the connected device announces over HDMI-CEC, when it does. */
    val deviceName: String?,
    val tvState: Int,
)

object Inputs {

    fun list(ctx: Context, cfg: Config): List<InputItem> {
        val tim = ctx.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager ?: return emptyList()
        val all = try {
            tim.tvInputList
        } catch (e: Exception) {
            return emptyList()
        }
        // HDMI-CEC devices show up as child inputs of the physical port they are plugged into.
        val children = all.filter { it.parentId != null }
        val ports = all.filter { it.parentId == null && it.type == TvInputInfo.TYPE_HDMI }
        val hidden = cfg.list(Config.HIDDEN_INPUTS).toSet()

        return ports.map { hw ->
            val portLabel = hw.loadLabel(ctx).toString()
            val child = children.firstOrNull { it.parentId == hw.id }
            val device = child?.loadLabel(ctx)?.toString()?.takeIf { it.isNotBlank() && it != portLabel }
            val systemCustom = hw.loadCustomLabel(ctx)?.toString()?.takeIf { it.isNotBlank() && it != portLabel }
            val custom = cfg.inputName(hw.id) ?: systemCustom
            val state = stateOf(tim, hw.id)

            val auto = device != null || state == TvInputManager.INPUT_STATE_CONNECTED
            val active = when (cfg.inputMode(hw.id)) {
                "on" -> true
                "off" -> false
                else -> auto
            }
            val title = custom ?: device ?: portLabel
            val subtitle = when {
                title != portLabel -> portLabel
                active -> "Conectado"
                else -> "Sin equipo"
            }
            InputItem(hw.id, portLabel, title, subtitle, active, hw.id in hidden, device, state)
        }.sortedWith(compareBy({ portNumber(it.portLabel) }, { it.portLabel }))
    }

    private fun stateOf(tim: TvInputManager, id: String): Int = try {
        tim.getInputState(id)
    } catch (e: Exception) {
        TvInputManager.INPUT_STATE_CONNECTED
    }

    private fun portNumber(label: String): Int =
        Regex("(\\d+)").find(label)?.value?.toIntOrNull() ?: Int.MAX_VALUE

    fun stateName(state: Int): String = when (state) {
        TvInputManager.INPUT_STATE_CONNECTED -> "conectada"
        TvInputManager.INPUT_STATE_CONNECTED_STANDBY -> "en espera"
        TvInputManager.INPUT_STATE_DISCONNECTED -> "desconectada"
        else -> "desconocido ($state)"
    }
}
