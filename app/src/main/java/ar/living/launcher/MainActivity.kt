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
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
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
    private lateinit var gear: View
    private lateinit var tabs: LinearLayout
    private lateinit var appsBlock: View
    private lateinit var scrim: View
    private lateinit var calendarLayer: View
    private lateinit var board: CalendarBoard
    private var calendarAt = 0L
    private var calendarDay: java.time.LocalDate? = null
    /** The "Calendario" tab is selected: the family calendar replaces the photos. */
    private var calendarTab = false
    private lateinit var legend: LinearLayout
    private lateinit var clockView: TextView
    private lateinit var dateView: TextView
    private lateinit var weatherView: TextView
    private lateinit var weatherDetail: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var idle = false
    private var swallowNextUp = false
    private var inputs: List<InputItem> = emptyList()
    private var allApps: List<AppItem> = emptyList()
    /** Selected app tab. */
    private var category: AppCategory? = null
    /** The carousel starts hidden (below the screen edge); only the tabs show. */
    private var carouselShown = false
    /** True from onResume until the first key: the start position (tabs) must win. */
    private var freshStart = false
    private var categories: List<AppCategory> = emptyList()
    /** After a few seconds without touching the remote, the apps hide again. */
    private val hideCarousel = Runnable { if (carouselShown) focusTabs() }
    private val panelOpen get() = panel.visibility == View.VISIBLE
    private var weatherAt = 0L
    private val goIdle = Runnable { setIdle(true) }
    private val refreshInputsSoon = Runnable { refreshInputs() }
    private val ticker = object : Runnable {
        override fun run() {
            updateDate()
            if (System.currentTimeMillis() - weatherAt > WEATHER_EVERY_MS) refreshWeather()
            if (isCalendar && (System.currentTimeMillis() - calendarAt > CALENDAR_EVERY_MS ||
                    calendarDay != java.time.LocalDate.now())) refreshCalendar()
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
        gear = findViewById(R.id.gear)
        tabs = findViewById(R.id.tabs)
        appsBlock = findViewById(R.id.appsBlock)
        scrim = findViewById(R.id.scrim)
        calendarLayer = findViewById(R.id.calendarLayer)
        board = CalendarBoard(calendarLayer)
        legend = findViewById(R.id.legend)
        clockView = findViewById(R.id.clock)
        dateView = findViewById(R.id.date)
        weatherView = findViewById(R.id.weather)
        weatherDetail = findViewById(R.id.weatherDetail)
        panelList = findViewById(R.id.panelList)
        appsRow = findViewById(R.id.appsRow)

        panelAdapter = PanelAdapter(::openInput, ::inputMenu, ::panelAction, onLeft = { closePanel() })
        appsAdapter = AppsAdapter(::openApp, ::appMenu, onUp = ::focusTabs, onEdge = ::nextCategory)
        gear.setOnClickListener { openPanel() }
        gear.setOnKeyListener { _, k, e ->
            if (e.action == KeyEvent.ACTION_DOWN && k == KeyEvent.KEYCODE_DPAD_DOWN) { focusTabs(); true } else false
        }
        panelList.layoutManager = LinearLayoutManager(this)
        appsRow.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        panelList.adapter = panelAdapter
        appsRow.adapter = appsAdapter
        panelList.itemAnimator = null
        appsRow.itemAnimator = null

        // Start with the carousel pushed below the screen edge.
        appsBlock.post {
            if (!carouselShown) appsBlock.translationY = appsRow.height.toFloat()
            appsRow.alpha = if (carouselShown) 1f else 0f
        }
        appsRow.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            showCarousel(now != null && isInside(now, appsRow))
            if (now != null) Log.d(TAG, "focus -> " + ((now as? TextView)?.text ?: now.contentDescription ?: now.javaClass.simpleName))
        }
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
        io.shutdown()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        cfg.reload()
        setIdle(false, animate = false)
        refreshInputs()
        // Home always opens on the photos, with the first app tab selected.
        calendarTab = false
        category = null
        refreshApps()
        applyMode()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        // Coming back from an app or input: start again on the tabs, apps hidden.
        closePanel(animate = false)
        freshStart = true
        focusFirst()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // When the window gets focus Android may hand it to the first app card; put it back on the tabs.
        if (hasFocus && freshStart) {
            focusFirst()
            appsRow.postDelayed({ if (freshStart) focusFirst() }, 300)
        }
    }

    override fun onPause() {
        handler.removeCallbacks(goIdle)
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(hideCarousel)
        slideshow.stop()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        // HOME pressed while already home: close the panel and jump back to the first card.
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            closePanel(animate = false)
            focusFirst()
        }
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
        // adb shell am start -n ar.living.launcher/.MainActivity --es calName "Juani" --es calUrl "https://calendar.google.com/calendar/ical/.../basic.ics"
        val calUrl = intent?.getStringExtra("calUrl")
        if (calUrl != null) {
            cfg.addCalendar(intent.getStringExtra("calName") ?: "Calendario", calUrl)
            calendarAt = 0
            toast("Calendario agregado")
        }
        if (intent?.hasExtra("calClear") == true) cfg.clearCalendars()
        if ((calUrl != null || intent?.hasExtra("calClear") == true) && ::calendarLayer.isInitialized) buildTabs()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // This is the home screen: BACK closes the panel, or returns focus to the first app.
        if (panelOpen) closePanel() else focusFirst()
    }

    // ---------- idle mode ----------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        freshStart = false
        resetIdleTimer()
        handler.removeCallbacks(hideCarousel)
        if (carouselShown) handler.postDelayed(hideCarousel, CAROUSEL_HIDE_MS)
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

    /** Idle: hide the panel, gear and carousel, keep clock, date and weather over the photo. */
    private fun setIdle(on: Boolean, animate: Boolean = true) {
        idle = on
        val d = if (animate) 900L else 0L
        if (on) closePanel(animate = false)
        gear.animate().alpha(if (on) 0f else 1f).setDuration(d).start()
        appsBlock.animate().alpha(if (on) 0f else 1f).setDuration(d).start()
        scrim.animate().alpha(if (on) 0.6f else 1f).setDuration(d).start()
        if (!on) resetIdleTimer()
    }

    // ---------- photos or family calendar ----------

    private val isCalendar get() = calendarTab

    private fun applyMode() {
        if (isCalendar) {
            slideshow.stop()
            calendarLayer.visibility = View.VISIBLE
            scrim.visibility = View.GONE
            setInfoCompact(true)
            buildLegend()
            legend.visibility = View.VISIBLE
            if (calendarDay != java.time.LocalDate.now() || System.currentTimeMillis() - calendarAt > CALENDAR_EVERY_MS) {
                refreshCalendar()
            }
        } else {
            calendarLayer.visibility = View.GONE
            scrim.visibility = View.VISIBLE
            legend.visibility = View.GONE
            setInfoCompact(false)
            slideshow.start()
        }
    }

    /**
     * Clock, date and weather: the same (small) size on every tab; over the calendar
     * the column is narrow, so long weather text is cut to one line there.
     */
    private fun setInfoCompact(compact: Boolean) {
        val d = resources.displayMetrics.density
        clockView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 46f)
        dateView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
        weatherView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
        weatherDetail.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        val maxW = if (compact) (196 * d).toInt() else Int.MAX_VALUE
        listOf(weatherView, weatherDetail, dateView).forEach {
            it.maxWidth = maxW
            it.isSingleLine = true
            it.ellipsize = android.text.TextUtils.TruncateAt.END
        }
        (weatherView.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (4 * d).toInt()
        weatherView.requestLayout()
    }

    /** Color key next to the tabs: which calendar each color is. */
    private fun buildLegend() {
        legend.removeAllViews()
        val d = resources.displayMetrics.density
        cfg.calendars.chunked(4).forEach { rowCals ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowCals.forEach { c ->
                val tv = TextView(this).apply {
                    text = c.name
                    setTextColor(0xD9FFFFFF.toInt())
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f)
                    includeFontPadding = false
                    setShadowLayer(6f, 0f, 0f, 0x99000000.toInt())
                    compoundDrawablePadding = (4 * d).toInt()
                    val dot = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(c.color)
                        setBounds(0, 0, (7 * d).toInt(), (7 * d).toInt())
                    }
                    setCompoundDrawablesRelative(dot, null, null, null)
                    setPadding(0, (1 * d).toInt(), (12 * d).toInt(), (1 * d).toInt())
                }
                row.addView(tv)
            }
            legend.addView(row)
        }
    }

    private fun refreshCalendar() {
        val today = java.time.LocalDate.now()
        val sources = cfg.calendars
        val (from, to) = board.range(today)
        calendarAt = System.currentTimeMillis()
        calendarDay = today
        if (sources.isEmpty()) {
            board.render(today, emptyList(), configured = false)
            return
        }
        io.execute {
            val events = CalendarFeed.load(this, sources, from, to)
            Log.i(TAG, "calendar: ${events.size} events in $from..$to from ${sources.size} calendars")
            handler.post { board.render(today, events, configured = true) }
        }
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
        allApps = Apps.list(this, cfg)
        buildTabs()
        applyCategory()
    }

    /** Tabs above the carousel: every category that has apps (Video first). */
    private fun buildTabs() {
        val cats = AppCategory.values().filter { c -> allApps.any { it.category == c } }
        categories = cats
        if (category !in cats) category = cats.firstOrNull()
        val hadFocus = tabs.hasFocus()
        tabs.removeAllViews()
        for (c in cats) {
            val tv = layoutInflater.inflate(R.layout.item_tab, tabs, false) as TextView
            tv.text = c.label
            tv.tag = c
            tv.isSelected = c == category
            // Like Android TV: moving onto a tab switches the carousel.
            tv.setOnFocusChangeListener { _, has ->
                if (has && (category != c || calendarTab)) selectCategory(c)
            }
            tv.setOnClickListener { focusApps(0) }
            tv.setOnKeyListener { _, k, e ->
                if (e.action != KeyEvent.ACTION_DOWN) false else when (k) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> { focusApps(0); true }
                    KeyEvent.KEYCODE_DPAD_UP -> { gear.requestFocus(); true }
                    else -> false
                }
            }
            tabs.addView(tv)
        }
        if (cfg.calendars.isNotEmpty()) {
            val tv = layoutInflater.inflate(R.layout.item_tab, tabs, false) as TextView
            tv.text = "Calendario"
            tv.tag = CALENDAR_TAG
            tv.isSelected = calendarTab
            tv.setOnFocusChangeListener { _, has -> if (has && !calendarTab) selectCalendar() }
            // OK: back to this week.
            tv.setOnClickListener { board.scrollTo(0) }
            tv.setOnKeyListener { _, k, e ->
                if (e.action != KeyEvent.ACTION_DOWN) false else when (k) {
                    // DOWN / UP move the calendar a week; UP on this week goes to the gear.
                    KeyEvent.KEYCODE_DPAD_DOWN -> { board.scroll(1); true }
                    KeyEvent.KEYCODE_DPAD_UP -> { if (!board.scroll(-1)) gear.requestFocus(); true }
                    else -> false
                }
            }
            tabs.addView(tv)
        } else if (calendarTab) {
            calendarTab = false
            applyMode()
        }
        if (hadFocus) focusTabs()
    }

    private fun selectCategory(c: AppCategory) {
        category = c
        for (i in 0 until tabs.childCount) tabs.getChildAt(i).let { it.isSelected = it.tag == c }
        applyCategory()
        if (calendarTab) {
            calendarTab = false
            applyMode()
        }
    }

    private fun selectCalendar() {
        calendarTab = true
        for (i in 0 until tabs.childCount) tabs.getChildAt(i).let { it.isSelected = it.tag == CALENDAR_TAG }
        appsAdapter.items = emptyList()
        board.scrollTo(0)
        applyMode()
    }

    /** From the ends of the carousel, go on to the next/previous category, wrapping around. */
    private fun nextCategory(delta: Int) {
        if (categories.isEmpty()) return
        val i = categories.indexOf(category).coerceAtLeast(0)
        // Park focus on the carousel itself while its apps are swapped, so it doesn't
        // fall onto a tab (which would switch category again and hide the carousel).
        appsRow.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        appsRow.isFocusable = true
        appsRow.requestFocus()
        selectCategory(categories[Math.floorMod(i + delta, categories.size)])
        val target = if (delta > 0) 0 else appsAdapter.itemCount - 1
        appsRow.scrollToPosition(target)
        appsRow.post {
            appsRow.layoutManager?.findViewByPosition(target)?.requestFocus()
            appsRow.isFocusable = false
            appsRow.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
    }

    private fun applyCategory() {
        appsAdapter.items = allApps.filter { it.category == category }
        appsRow.scrollToPosition(0)
    }

    // ---------- side panel ----------

    private fun openPanel() {
        if (panelOpen) return
        panel.visibility = View.VISIBLE
        setBehindFocusable(false)
        panel.alpha = 0f
        panel.translationX = resources.displayMetrics.density * 80
        panel.animate().alpha(1f).translationX(0f).setDuration(220).withEndAction(null).start()
        focusIn(panelList, panelAdapter.firstFocusable())
    }

    private fun closePanel(animate: Boolean = true) {
        if (!panelOpen) return
        setBehindFocusable(true)
        if (panel.hasFocus()) gear.requestFocus()
        if (!animate) {
            panel.visibility = View.GONE
            return
        }
        panel.animate().alpha(0f).translationX(resources.displayMetrics.density * 80).setDuration(180)
            .withEndAction { panel.visibility = View.GONE }.start()
    }

    /** While the panel is open, the D-pad must not wander to what is behind it. */
    private fun setBehindFocusable(on: Boolean) {
        gear.isFocusable = on
        gear.animate().alpha(if (on) 1f else 0f).setDuration(150).start()
        (appsBlock as LinearLayout).descendantFocusability =
            if (on) android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS else android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }

    // ---------- focus ----------

    /** Start on the tabs: only they show at the bottom, the photo stays uncovered. */
    private fun focusFirst() = focusTabs()

    /**
     * The carousel only shows while one of its apps has focus; otherwise it slides
     * below the screen edge and only the tabs stay, low on the screen.
     */
    private fun showCarousel(show: Boolean, animate: Boolean = true) {
        if (show == carouselShown) return
        carouselShown = show
        handler.removeCallbacks(hideCarousel)
        if (show) handler.postDelayed(hideCarousel, CAROUSEL_HIDE_MS)
        val dy = if (show) 0f else appsRow.height.takeIf { it > 0 }?.toFloat() ?: (116 * resources.displayMetrics.density)
        val anim = appsBlock.animate().translationY(dy).setDuration(if (animate) 260L else 0L)
        anim.start()
        appsRow.animate().alpha(if (show) 1f else 0f).setDuration(if (animate) 200L else 0L).start()
    }

    private fun isInside(v: View, parent: View): Boolean {
        var p: Any? = v
        while (p is View) {
            if (p === parent) return true
            p = p.parent
        }
        return false
    }

    private fun focusTabs() {
        val tab = (0 until tabs.childCount).map { tabs.getChildAt(it) }.firstOrNull { it.isSelected }
        if (tab?.requestFocus() != true) showCarousel(false)
    }

    private fun focusApps(pos: Int = appsAdapter.lastFocused) {
        if (appsAdapter.itemCount == 0) return focusTabs()
        focusIn(appsRow, pos.coerceIn(0, appsAdapter.itemCount - 1))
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
            "Categoría: ${item.category.label}",
            "Ocultar",
            "Información de la app",
        )
        dialog().setTitle(item.label).setItems(options) { _, which ->
            when (which) {
                0 -> { cfg.toggleIn(Config.FAVORITE_APPS, item.pkg); refreshApps() }
                1 -> chooseCategory(item)
                2 -> { cfg.toggleIn(Config.HIDDEN_APPS, item.pkg); refreshApps() }
                3 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${item.pkg}")))
            }
        }.show()
    }

    private fun chooseCategory(item: AppItem) {
        val cats = AppCategory.values()
        val labels = cats.map { it.label }.toTypedArray() + "Automática"
        val current = cfg.appCategory(item.pkg)?.let { k -> cats.indexOfFirst { it.key == k } } ?: cats.size
        dialog().setTitle("Categoría de ${item.label}")
            .setSingleChoiceItems(labels, current) { d, which ->
                cfg.setAppCategory(item.pkg, cats.getOrNull(which)?.key)
                refreshApps()
                d.dismiss()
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
        private const val CAROUSEL_HIDE_MS = 5_000L
        private const val CALENDAR_EVERY_MS = 15 * 60_000L
        private const val CALENDAR_TAG = "calendar"
        private const val ACT_LAUNCHER = "launcher"
        private const val ACT_NETWORK = "network"
        private const val ACT_SETTINGS = "settings"
    }
}
