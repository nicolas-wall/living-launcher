package ar.living.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : Activity() {

    private lateinit var cfg: Config
    private lateinit var slideshow: Slideshow
    private lateinit var inputsAdapter: InputsAdapter
    private lateinit var appsAdapter: AppsAdapter
    private lateinit var inputsRow: RecyclerView
    private lateinit var appsRow: RecyclerView
    private lateinit var content: View
    private lateinit var clock: View
    private lateinit var scrim: View
    private lateinit var idleView: View

    private val handler = Handler(Looper.getMainLooper())
    private var idle = false
    private var swallowNextUp = false
    private val goIdle = Runnable { setIdle(true) }
    private val refreshInputsSoon = Runnable { refreshInputs() }

    private val tvCallback = object : TvInputManager.TvInputCallback() {
        override fun onInputStateChanged(inputId: String, state: Int) = scheduleInputRefresh()
        override fun onInputAdded(inputId: String) = scheduleInputRefresh()
        override fun onInputRemoved(inputId: String) = scheduleInputRefresh()
        override fun onInputUpdated(inputId: String) = scheduleInputRefresh()
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshApps()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        cfg = Config(this)

        content = findViewById(R.id.content)
        clock = findViewById(R.id.clock)
        scrim = findViewById(R.id.scrim)
        idleView = findViewById(R.id.idle)
        inputsRow = findViewById(R.id.inputsRow)
        appsRow = findViewById(R.id.appsRow)

        inputsAdapter = InputsAdapter(::openInput, ::inputMenu)
        appsAdapter = AppsAdapter(::openApp, ::appMenu)
        inputsRow.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        appsRow.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        inputsRow.adapter = inputsAdapter
        appsRow.adapter = appsAdapter
        inputsRow.itemAnimator = null
        appsRow.itemAnimator = null

        slideshow = Slideshow(findViewById<ImageView>(R.id.bgA), findViewById(R.id.bgB), this, cfg)

        (getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager)?.registerCallback(tvCallback, handler)
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })

        handleIntent(intent)
    }

    override fun onDestroy() {
        (getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager)?.unregisterCallback(tvCallback)
        unregisterReceiver(packageReceiver)
        slideshow.stop()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        cfg.reload()
        setIdle(false, animate = false)
        refreshInputs()
        refreshApps()
        slideshow.start()
        if (currentFocus == null) focusFirst()
    }

    override fun onPause() {
        handler.removeCallbacks(goIdle)
        slideshow.stop()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        // HOME pressed while already home: jump back to the first card.
        if (intent.hasCategory(Intent.CATEGORY_HOME)) focusFirst()
    }

    /**
     * Remote configuration from a PC, e.g.:
     *   adb shell am start -n ar.living.launcher/.MainActivity --es album "https://photos.app.goo.gl/..."
     */
    private fun handleIntent(intent: Intent?) {
        val album = intent?.getStringExtra("album") ?: return
        cfg.albumUrl = album
        PhotoSource.clearCache(this)
        slideshow.restart()
        toast("Álbum configurado")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // This is the home screen: BACK just returns focus to the first card.
        focusFirst()
    }

    // ---------- idle mode ----------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        resetIdleTimer()
        if (idle && event.action == KeyEvent.ACTION_DOWN) {
            setIdle(false)
            swallowNextUp = true
            return true
        }
        if (swallowNextUp && event.action == KeyEvent.ACTION_UP) {
            swallowNextUp = false
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun resetIdleTimer() {
        handler.removeCallbacks(goIdle)
        handler.postDelayed(goIdle, cfg.idleMinutes * 60_000L)
    }

    private fun setIdle(on: Boolean, animate: Boolean = true) {
        idle = on
        val d = if (animate) 900L else 0L
        content.animate().alpha(if (on) 0f else 1f).setDuration(d).start()
        clock.animate().alpha(if (on) 0f else 1f).setDuration(d).start()
        scrim.animate().alpha(if (on) 0.35f else 1f).setDuration(d).start()
        idleView.animate().alpha(if (on) 1f else 0f).setDuration(d).start()
        if (!on) resetIdleTimer()
    }

    // ---------- data ----------

    private fun scheduleInputRefresh() {
        handler.removeCallbacks(refreshInputsSoon)
        handler.postDelayed(refreshInputsSoon, 300)
    }

    private fun refreshInputs() {
        val all = Inputs.list(this, cfg)
        all.forEach { Log.i(TAG, "input ${it.id} '${it.portLabel}' cec='${it.deviceName}' state=${Inputs.stateName(it.tvState)} active=${it.active}") }
        inputsAdapter.items = all.filter { !it.hidden }
    }

    private fun refreshApps() {
        val settings = AppItem(AppItem.SETTINGS_TILE, "Ajustes", null, null, Intent(Settings.ACTION_SETTINGS), false)
        appsAdapter.items = Apps.list(this, cfg) + settings
    }

    private fun focusFirst() {
        val row = if (inputsAdapter.itemCount > 0) inputsRow else appsRow
        row.scrollToPosition(0)
        row.post { row.layoutManager?.findViewByPosition(0)?.requestFocus() }
    }

    // ---------- actions ----------

    private fun openInput(item: InputItem) {
        val uri = TvContract.buildChannelUriForPassthroughInput(item.id)
        // The TV app only matches when the MIME type is given explicitly.
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, TvContract.Channels.CONTENT_ITEM_TYPE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "cannot open ${item.id}", e)
            toast("No se pudo abrir ${item.title}")
        }
    }

    private fun openApp(item: AppItem) {
        try {
            startActivity(item.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            toast("No se pudo abrir ${item.label}")
        }
    }

    private fun inputMenu(item: InputItem) {
        val mode = cfg.inputMode(item.id)
        val modeLabel = mapOf("auto" to "automático", "on" to "siempre activa", "off" to "siempre apagada")[mode]
        val info = "${item.portLabel} · la tele la reporta ${Inputs.stateName(item.tvState)}" +
            (item.deviceName?.let { " · equipo: $it" } ?: "")
        val options = arrayOf("Cambiar nombre", "Estado: $modeLabel", "Ocultar esta entrada", "Restaurar nombre")
        dialog().setTitle(item.title).setMessage(null).setItems(options) { _, which ->
            when (which) {
                0 -> prompt("Nombre para ${item.portLabel}", item.title) { cfg.setInputName(item.id, it); refreshInputs() }
                1 -> chooseMode(item)
                2 -> { cfg.toggleIn(Config.HIDDEN_INPUTS, item.id); refreshInputs(); focusFirst() }
                3 -> { cfg.setInputName(item.id, null); refreshInputs() }
            }
        }.setNegativeButton("Cerrar", null).create().apply { setTitle("${item.title}\n$info") }.show()
    }

    private fun chooseMode(item: InputItem) {
        val keys = arrayOf("auto", "on", "off")
        val labels = arrayOf("Automático (lo que informa la tele)", "Siempre activa", "Siempre apagada (opaca)")
        dialog().setTitle("Estado de ${item.title}")
            .setSingleChoiceItems(labels, keys.indexOf(cfg.inputMode(item.id))) { d, which ->
                cfg.setInputMode(item.id, keys[which]); refreshInputs(); d.dismiss()
            }.show()
    }

    private fun appMenu(item: AppItem) {
        if (item.isSettingsTile) return launcherMenu()
        val options = arrayOf(
            if (item.favorite) "Quitar de favoritas" else "Mover al principio",
            "Ocultar",
            "Información de la app",
        )
        dialog().setTitle(item.label).setItems(options) { _, which ->
            when (which) {
                0 -> { cfg.toggleIn(Config.FAVORITE_APPS, item.pkg); refreshApps() }
                1 -> { cfg.toggleIn(Config.HIDDEN_APPS, item.pkg); refreshApps() }
                2 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${item.pkg}")))
            }
        }.show()
    }

    private fun launcherMenu() {
        val options = arrayOf(
            "Álbum de Google Fotos (link compartido)",
            "Recargar fotos",
            "Mostrar entradas ocultas",
            "Mostrar apps ocultas",
            "Ajustes de Android",
        )
        dialog().setTitle("Launcher").setItems(options) { _, which ->
            when (which) {
                0 -> prompt("Link del álbum compartido", cfg.albumUrl ?: "https://photos.app.goo.gl/") {
                    cfg.albumUrl = it; PhotoSource.clearCache(this); slideshow.restart()
                }
                1 -> { PhotoSource.clearCache(this); slideshow.restart(); toast("Recargando fotos") }
                2 -> { cfg.setList(Config.HIDDEN_INPUTS, emptyList()); refreshInputs() }
                3 -> { cfg.setList(Config.HIDDEN_APPS, emptyList()); refreshApps() }
                4 -> startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }.show()
    }

    // ---------- helpers ----------

    private fun dialog() = AlertDialog.Builder(this, R.style.Dialog_Living)

    private fun prompt(title: String, initial: String, onOk: (String) -> Unit) {
        val edit = EditText(this).apply {
            setText(initial)
            setSelection(initial.length)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        dialog().setTitle(title).setView(edit)
            .setPositiveButton("Guardar") { _, _ -> onOk(edit.text.toString()) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val TAG = "LivingLauncher"
    }
}
