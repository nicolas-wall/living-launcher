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
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var cfg: Config
    private lateinit var slideshow: Slideshow
    private lateinit var panelAdapter: PanelAdapter
    private lateinit var appsAdapter: AppsAdapter
    private lateinit var panelList: RecyclerView
    private lateinit var appsRow: RecyclerView
    private lateinit var panel: View
    private lateinit var appsBlock: View
    private lateinit var scrim: View
    private lateinit var dateView: TextView
    private lateinit var weatherView: TextView
    private lateinit var weatherDetail: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var idle = false
    private var swallowNextUp = false
    private var inputs: List<InputItem> = emptyList()
    private var weatherAt = 0L
    private val goIdle = Runnable { setIdle(true) }
    private val refreshInputsSoon = Runnable { refreshInputs() }
    private val ticker = object : Runnable {
        override fun run() {
            updateDate()
            if (System.currentTimeMillis() - weatherAt > WEATHER_EVERY_MS) refreshWeather()
            handler.postDelayed(this, 60_000)
        }
    }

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

        panel = findViewById(R.id.panel)
        appsBlock = findViewById(R.id.appsBlock)
        scrim = findViewById(R.id.scrim)
        dateView = findViewById(R.id.date)
        weatherView = findViewById(R.id.weather)
        weatherDetail = findViewById(R.id.weatherDetail)
        panelList = findViewById(R.id.panelList)
        appsRow = findViewById(R.id.appsRow)

        panelAdapter = PanelAdapter(::openInput, ::inputMenu, ::panelAction, onLeft = ::focusApps)
        appsAdapter = AppsAdapter(::openApp, ::appMenu, onUp = ::focusPanel)
        panelList.layoutManager = LinearLayoutManager(this)
        appsRow.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        panelList.adapter = panelAdapter
        appsRow.adapter = appsAdapter
        panelList.itemAnimator = null
        appsRow.itemAnimator = null

        // Narrow photos are centered in the area left of the panel (left two thirds).
        slideshow = Slideshow(findViewById<ImageView>(R.id.bgA), findViewById(R.id.bgB), this, cfg, centerX = 0.33f)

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
        io.shutdown()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        cfg.reload()
        setIdle(false, animate = false)
        refreshInputs()
        refreshApps()
        slideshow.start()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        if (currentFocus == null) focusFirst()
    }

    override fun onPause() {
        handler.removeCallbacks(goIdle)
        handler.removeCallbacks(ticker)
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
     *   adb shell am start -n ar.living.launcher/.MainActivity --es city "Rosario"
     */
    private fun handleIntent(intent: Intent?) {
        intent?.getStringExtra("album")?.let {
            cfg.albumUrl = it
            PhotoSource.clearCache(this)
            slideshow.restart()
            toast("Álbum configurado")
        }
        intent?.getStringExtra("city")?.let { setCity(it) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // This is the home screen: BACK just returns focus to the first item.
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

    /** Idle: hide the panel and the carousel, keep clock, date and weather over the photo. */
    private fun setIdle(on: Boolean, animate: Boolean = true) {
        idle = on
        val d = if (animate) 900L else 0L
        panel.animate().alpha(if (on) 0f else 1f).setDuration(d).start()
        appsBlock.animate().alpha(if (on) 0f else 1f).setDuration(d).start()
        scrim.animate().alpha(if (on) 0.6f else 1f).setDuration(d).start()
        if (!on) resetIdleTimer()
    }

    // ---------- clock, date, weather ----------

    private fun updateDate() {
        val s = SimpleDateFormat("EEEE d 'de' MMMM", Locale("es", "AR")).format(Date())
        dateView.text = s.replaceFirstChar { it.uppercase() }
    }

    private fun refreshWeather() {
        val place = cfg.weatherPlace
        io.execute {
            val w = Weather.fetch(place.lat, place.lon)
            handler.post {
                if (w == null) {
                    if (weatherAt == 0L) weatherView.text = ""
                    return@post
                }
                weatherAt = System.currentTimeMillis()
                val (emoji, text) = Weather.describe(w.code, w.isDay)
                weatherView.text = "$emoji  ${w.temp}°  $text"
                weatherDetail.text = "${place.name} · máx ${w.max}° · mín ${w.min}°"
            }
        }
    }

    private fun setCity(name: String) {
        io.execute {
            val p = Weather.geocode(name)
            handler.post {
                if (p == null) {
                    toast("No encontré \"$name\"")
                } else {
                    cfg.setWeatherPlace(p)
                    weatherAt = 0
                    refreshWeather()
                    toast("Clima de ${p.name}")
                }
            }
        }
    }

    // ---------- data ----------

    private fun scheduleInputRefresh() {
        handler.removeCallbacks(refreshInputsSoon)
        handler.postDelayed(refreshInputsSoon, 300)
    }

    private fun refreshInputs() {
        val all = Inputs.list(this, cfg)
        all.forEach { Log.i(TAG, "input ${it.id} '${it.portLabel}' cec='${it.deviceName}' state=${Inputs.stateName(it.tvState)} active=${it.active}") }
        inputs = all.filter { !it.hidden }
        rebuildPanel()
    }

    private fun rebuildPanel() {
        val entries = mutableListOf<PanelEntry>()
        if (inputs.isNotEmpty()) {
            entries += PanelEntry.Header(getString(R.string.inputs))
            inputs.forEach { entries += PanelEntry.Input(it) }
        }
        entries += PanelEntry.Header("Ajustes")
        entries += PanelEntry.Action(ACT_LAUNCHER, "Fondo, clima y launcher", "Fotos, ciudad, ocultos", R.drawable.ic_tune)
        entries += PanelEntry.Action(ACT_NETWORK, "Red e Internet", null, R.drawable.ic_wifi)
        entries += PanelEntry.Action(ACT_SETTINGS, "Ajustes de la tele", null, R.drawable.ic_settings)
        panelAdapter.items = entries
    }

    private fun refreshApps() {
        appsAdapter.items = Apps.list(this, cfg)
    }

    // ---------- focus ----------

    private fun focusFirst() = focusPanel(panelAdapter.firstFocusable())

    private fun focusPanel() {
        val last = panelAdapter.lastFocused
        focusPanel(if (last >= 0 && last < panelAdapter.itemCount) last else panelAdapter.firstFocusable())
    }

    private fun focusPanel(pos: Int) = focusIn(panelList, pos)

    private fun focusApps() {
        if (appsAdapter.itemCount == 0) return
        focusIn(appsRow, appsAdapter.lastFocused.coerceIn(0, appsAdapter.itemCount - 1))
    }

    private fun focusIn(list: RecyclerView, pos: Int) {
        if (pos < 0) return
        list.scrollToPosition(pos)
        list.post { list.layoutManager?.findViewByPosition(pos)?.requestFocus() }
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

    private fun panelAction(a: PanelEntry.Action) {
        when (a.id) {
            ACT_LAUNCHER -> launcherMenu()
            ACT_NETWORK -> startFirst(Intent(Settings.ACTION_WIRELESS_SETTINGS), Intent(Settings.ACTION_WIFI_SETTINGS))
            ACT_SETTINGS -> startFirst(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun startFirst(vararg intents: Intent) {
        for (i in intents) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
        toast("No disponible en esta tele")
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
            "Ciudad del clima: ${cfg.weatherPlace.name}",
            "Mostrar entradas ocultas",
            "Mostrar apps ocultas",
        )
        dialog().setTitle("Fondo, clima y launcher").setItems(options) { _, which ->
            when (which) {
                0 -> prompt("Link del álbum compartido", cfg.albumUrl ?: "https://photos.app.goo.gl/") {
                    cfg.albumUrl = it; PhotoSource.clearCache(this); slideshow.restart()
                }
                1 -> { PhotoSource.clearCache(this); slideshow.restart(); toast("Recargando fotos") }
                2 -> prompt("Ciudad", cfg.weatherPlace.name) { setCity(it) }
                3 -> { cfg.setList(Config.HIDDEN_INPUTS, emptyList()); refreshInputs() }
                4 -> { cfg.setList(Config.HIDDEN_APPS, emptyList()); refreshApps() }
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
        private const val WEATHER_EVERY_MS = 30 * 60_000L
        private const val ACT_LAUNCHER = "launcher"
        private const val ACT_NETWORK = "network"
        private const val ACT_SETTINGS = "settings"
    }
}
