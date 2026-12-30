package com.graviti.client.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Choreographer
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.graviti.client.R
import com.graviti.client.data.GravitiModule
import com.graviti.client.data.GravitiPrefs
import com.graviti.client.data.HudStyle
import com.graviti.client.data.ModuleCategory
import com.graviti.client.data.ModuleRegistry
import com.graviti.client.data.Waypoint
import com.graviti.client.pack.PackManager
import com.graviti.client.ui.MainActivity
import com.graviti.client.ui.MarchingAntsDrawable
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

class GravitiOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var themedContext: Context
    private lateinit var inflater: LayoutInflater
    private lateinit var prefs: GravitiPrefs

    // Overlay views
    private var orbView: View? = null
    private var orbParams: WindowManager.LayoutParams? = null

    private var clickGuiView: View? = null
    private var isClickGuiOpen = false

    private var editorBarView: View? = null
    private var isEditorMode = false

    private var fpsView: View? = null
    private var fpsParams: WindowManager.LayoutParams? = null
    private var tvFpsLabel: TextView? = null
    private var tvFpsValue: TextView? = null

    private var waypointsView: View? = null
    private var waypointsParams: WindowManager.LayoutParams? = null
    private var wpHudList: LinearLayout? = null

    private var zoomView: View? = null
    private var zoomParams: WindowManager.LayoutParams? = null

    // ClickGUI state
    private var selectedCategory: ModuleCategory = ModuleCategory.ALL
    private var searchQuery: String = ""
    private var inspectingModuleId: String? = null
    private var isShowingClientSettings: Boolean = false

    // Animated marching-ants drawables (active ONLY during HUD Editor Mode)
    private val editorAntDrawables = mutableMapOf<String, MarchingAntsDrawable>()

    // Accurate Choreographer FPS loop (1-second sliding window, clamped to device refreshRate)
    private var fpsLoopActive = false
    private val frameTimestamps = ArrayDeque<Long>(128)
    private var lastFpsTextUpdateNanos = 0L
    private var maxDisplayRefreshRate = 60

    private val fpsCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!fpsLoopActive) return
            frameTimestamps.addLast(frameTimeNanos)
            val cutoff = frameTimeNanos - 1_000_000_000L
            while (frameTimestamps.isNotEmpty() && frameTimestamps.first() < cutoff) {
                frameTimestamps.removeFirst()
            }

            if (frameTimeNanos - lastFpsTextUpdateNanos >= 250_000_000L) {
                val measured = if (frameTimestamps.size >= 2) {
                    val spanNanos = (frameTimestamps.last() - frameTimestamps.first()).coerceAtLeast(1L)
                    (((frameTimestamps.size - 1) * 1_000_000_000.0) / spanNanos).roundToInt()
                } else {
                    0
                }
                val clamped = measured.coerceIn(0, maxDisplayRefreshRate)
                tvFpsValue?.text = clamped.toString()
                lastFpsTextUpdateNanos = frameTimeNanos
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        maxDisplayRefreshRate = queryDisplayRefreshRate()
        themedContext = ContextThemeWrapper(this, R.style.Theme_Graviti_Overlay)
        inflater = LayoutInflater.from(themedContext)
        prefs = GravitiPrefs(this)

        startForegroundNotification()
        createOrbOverlay()
        syncAllHudWidgets()

        if (prefs.welcomeToastEnabled) {
            Toast.makeText(this, R.string.welcome_toast, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OPEN_HUD_EDITOR) {
            closeClickGui()
            if (!isEditorMode) {
                enterHudEditorMode()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        // STRICT: Never disable persistent resource packs in onDestroy()
        stopAllMarchingAnts()
        stopFpsLoop()
        removeAllOverlays()
        isRunning = false
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_graviti_logo)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsType)
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    // region Floating Graviti Orb
    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createOrbOverlay() {
        val view = inflater.inflate(R.layout.overlay_orb, null)
        val dm = resources.displayMetrics
        val defaultX = dm.widthPixels - dp(62)
        val defaultY = dp(96)

        val params = WindowManager.LayoutParams(
            dp(48),
            dp(48),
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getPosX("orb", defaultX).coerceIn(0, maxOf(0, dm.widthPixels - dp(48)))
            y = prefs.getPosY("orb", defaultY).coerceIn(0, maxOf(0, dm.heightPixels - dp(48)))
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true
                    if (moved) {
                        val metrics = resources.displayMetrics
                        params.x = (startX + dx).coerceIn(0, maxOf(0, metrics.widthPixels - dp(48)))
                        params.y = (startY + dy).coerceIn(0, maxOf(0, metrics.heightPixels - dp(48)))
                        safeUpdateLayout(v, params)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                    if (!moved) {
                        toggleClickGui()
                    } else {
                        snapOrbToEdge(v, params)
                    }
                    true
                }

                else -> false
            }
        }

        orbView = view
        orbParams = params
        safeAddView(view, params)
    }

    private fun snapOrbToEdge(view: View, params: WindowManager.LayoutParams) {
        val screenW = resources.displayMetrics.widthPixels
        val edgePadding = dp(8)
        val targetX = if (params.x + dp(24) < screenW / 2) {
            edgePadding
        } else {
            maxOf(edgePadding, screenW - dp(48) - edgePadding)
        }
        val fromX = params.x
        ValueAnimator.ofInt(fromX, targetX).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                safeUpdateLayout(view, params)
            }
            start()
        }
        prefs.savePos("orb", targetX, params.y)
    }
    // endregion

    // region ClickGUI
    private fun toggleClickGui() {
        if (isEditorMode) {
            exitHudEditorMode()
            return
        }
        if (isClickGuiOpen) {
            closeClickGui()
        } else {
            openClickGui()
        }
    }

    @SuppressLint("InflateParams")
    private fun openClickGui() {
        if (isClickGuiOpen) return
        val root = inflater.inflate(R.layout.overlay_clickgui, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        root.findViewById<View>(R.id.clickGuiBackdrop).setOnClickListener { closeClickGui() }
        root.findViewById<View>(R.id.clickGuiPanel).setOnClickListener { /* consume */ }
        root.findViewById<View>(R.id.btnCloseClickGui).setOnClickListener { closeClickGui() }
        root.findViewById<View>(R.id.btnOpenHudEditor).setOnClickListener {
            closeClickGui()
            enterHudEditorMode()
        }
        root.findViewById<View>(R.id.btnOpenClientSettings).setOnClickListener {
            isShowingClientSettings = true
            inspectingModuleId = null
            renderInspector(root)
        }
        root.findViewById<View>(R.id.btnCloseInspector).setOnClickListener {
            isShowingClientSettings = false
            inspectingModuleId = null
            root.findViewById<View>(R.id.inspectorPanel).visibility = View.GONE
        }

        // Category rail
        val navMap = mapOf(
            R.id.navAll to ModuleCategory.ALL,
            R.id.navFavorites to ModuleCategory.FAVORITES,
            R.id.navHud to ModuleCategory.HUD,
            R.id.navVisual to ModuleCategory.VISUAL,
            R.id.navProxy to ModuleCategory.PROXY
        )
        navMap.forEach { (id, category) ->
            root.findViewById<TextView>(id).setOnClickListener {
                selectedCategory = category
                updateNavSelection(root, navMap)
                renderModuleCards(root)
            }
        }
        updateNavSelection(root, navMap)

        // Search box
        root.findViewById<EditText>(R.id.etModuleSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                renderModuleCards(root)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        renderModuleCards(root)
        clickGuiView = root
        isClickGuiOpen = true
        safeAddView(root, params)

        // Subtle entrance animation
        val panel = root.findViewById<View>(R.id.clickGuiPanel)
        panel.alpha = 0f
        panel.scaleX = 0.96f
        panel.scaleY = 0.96f
        panel.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(170)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun closeClickGui() {
        val view = clickGuiView ?: return
        clickGuiView = null
        isClickGuiOpen = false
        safeRemoveView(view)
    }

    private fun updateNavSelection(root: View, navMap: Map<Int, ModuleCategory>) {
        navMap.forEach { (id, category) ->
            val tv = root.findViewById<TextView>(id)
            if (category == selectedCategory) {
                tv.setBackgroundResource(R.drawable.bg_nav_active)
                tv.setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
            } else {
                tv.background = null
                tv.setTextColor(ContextCompat.getColor(themedContext, R.color.text_secondary))
            }
        }
    }

    private fun renderModuleCards(root: View) {
        val container = root.findViewById<LinearLayout>(R.id.modulesContainer)
        container.removeAllViews()

        val filtered = ModuleRegistry.ALL_MODULES.filter { mod ->
            val matchesCat = when (selectedCategory) {
                ModuleCategory.ALL -> true
                ModuleCategory.FAVORITES -> prefs.isFavorite(mod.id)
                else -> mod.category == selectedCategory
            }
            val matchesSearch = searchQuery.isEmpty() ||
                mod.name.contains(searchQuery, ignoreCase = true) ||
                mod.description.contains(searchQuery, ignoreCase = true)
            matchesCat && matchesSearch
        }

        if (filtered.isEmpty()) {
            val empty = TextView(themedContext).apply {
                text = if (selectedCategory == ModuleCategory.FAVORITES) {
                    "No favorite modules yet. Tap ★ on any module card."
                } else {
                    "No modules match \"$searchQuery\""
                }
                setTextColor(ContextCompat.getColor(themedContext, R.color.text_muted))
                textSize = 12f
                setPadding(dp(12), dp(24), dp(12), dp(24))
                gravity = Gravity.CENTER
            }
            container.addView(empty)
            return
        }

        for (mod in filtered) {
            val card = inflater.inflate(R.layout.item_module_card, container, false)
            val cardRoot = card.findViewById<View>(R.id.cardRoot)
            val icon = card.findViewById<ImageView>(R.id.ivModuleIcon)
            val name = card.findViewById<TextView>(R.id.tvModuleName)
            val catBadge = card.findViewById<TextView>(R.id.tvModuleCategory)
            val desc = card.findViewById<TextView>(R.id.tvModuleDesc)
            val btnFav = card.findViewById<ImageButton>(R.id.btnFavorite)
            val btnInspect = card.findViewById<ImageButton>(R.id.btnInspect)
            val sw = card.findViewById<SwitchCompat>(R.id.swModuleEnabled)

            icon.setImageResource(mod.iconRes)
            name.text = mod.name
            catBadge.text = mod.category.label.uppercase()
            desc.text = mod.description

            val enabled = prefs.isModuleEnabled(mod.id)
            sw.isChecked = enabled
            cardRoot.setBackgroundResource(
                if (enabled) R.drawable.bg_glass_card_active else R.drawable.bg_glass_card
            )

            val isFav = prefs.isFavorite(mod.id)
            btnFav.setImageResource(if (isFav) R.drawable.ic_star_filled else R.drawable.ic_star_outline)

            btnFav.setOnClickListener {
                val next = !prefs.isFavorite(mod.id)
                prefs.setFavorite(mod.id, next)
                btnFav.setImageResource(if (next) R.drawable.ic_star_filled else R.drawable.ic_star_outline)
                if (selectedCategory == ModuleCategory.FAVORITES) {
                    renderModuleCards(root)
                }
            }

            btnInspect.setOnClickListener {
                inspectingModuleId = mod.id
                isShowingClientSettings = false
                renderInspector(root)
            }

            cardRoot.setOnClickListener {
                inspectingModuleId = mod.id
                isShowingClientSettings = false
                renderInspector(root)
            }

            sw.setOnCheckedChangeListener { _, checked ->
                onModuleToggled(mod, checked)
                cardRoot.setBackgroundResource(
                    if (checked) R.drawable.bg_glass_card_active else R.drawable.bg_glass_card
                )
            }

            container.addView(card)
        }
    }

    private fun onModuleToggled(mod: GravitiModule, enabled: Boolean) {
        prefs.setModuleEnabled(mod.id, enabled)
        when (mod.id) {
            ModuleRegistry.ID_FPS_COUNTER,
            ModuleRegistry.ID_WAYPOINTS,
            ModuleRegistry.ID_ZOOM -> {
                syncAllHudWidgets()
                if (mod.id == ModuleRegistry.ID_ZOOM && enabled) {
                    Toast.makeText(this, R.string.zoom_phase2_note, Toast.LENGTH_SHORT).show()
                }
            }

            ModuleRegistry.ID_LOW_FIRE,
            ModuleRegistry.ID_FULLBRIGHT -> {
                val res = PackManager.syncEnabledPacks(this)
                Toast.makeText(
                    this,
                    if (res.foundMojangDir) "${mod.name} ${if (enabled) "enabled" else "disabled"} (restart MCPE to apply)"
                    else "Saved ${mod.name}. Use .mcpack import or switch MCPE storage to External.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    // endregion

    // region Inspector & Client Settings Panel
    private fun renderInspector(root: View) {
        val panel = root.findViewById<View>(R.id.inspectorPanel)
        val title = root.findViewById<TextView>(R.id.tvInspectorTitle)
        val body = root.findViewById<LinearLayout>(R.id.inspectorBody)
        body.removeAllViews()
        panel.visibility = View.VISIBLE

        if (isShowingClientSettings) {
            title.text = "Client Settings"
            buildClientSettingsInspector(body)
            return
        }

        val modId = inspectingModuleId ?: run {
            panel.visibility = View.GONE
            return
        }
        val mod = ModuleRegistry.ALL_MODULES.find { it.id == modId } ?: return
        title.text = "${mod.name} Settings"

        // Module-specific options
        when (mod.id) {
            ModuleRegistry.ID_LOW_FIRE -> {
                addInfoText(body, "Works in Application mode via 1-Tap Import or optionally auto-syncs to External com.mojang.")
                addProminentImportButton(body, "1-Tap Import Low-Fire .mcpack") {
                    closeClickGui()
                    PackManager.exportAndImportMcpack(this, isLowFire = true)
                }
                val swAuto = SwitchCompat(themedContext).apply {
                    text = "External auto-sync (optional)"
                    setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
                    textSize = 11f
                    isChecked = prefs.externalAutoSyncEnabled
                    setOnCheckedChangeListener { _, checked ->
                        prefs.externalAutoSyncEnabled = checked
                    }
                }
                body.addView(swAuto)
                addActionButton(body, "Sync Packs Now") {
                    val res = PackManager.syncEnabledPacks(this)
                    Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
                }
            }

            ModuleRegistry.ID_FULLBRIGHT -> {
                addInfoText(body, "Simple-graphics-compatible brightness pack. Use 1-Tap Import in Application mode or optional External sync.")
                addProminentImportButton(body, "1-Tap Import Fullbright .mcpack") {
                    closeClickGui()
                    PackManager.exportAndImportMcpack(this, isLowFire = false)
                }
                val swGamma = SwitchCompat(themedContext).apply {
                    text = "Boost options.txt gamma (10.0)"
                    setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
                    textSize = 11f
                    isChecked = prefs.fullbrightGammaTweak
                    setOnCheckedChangeListener { _, checked ->
                        prefs.fullbrightGammaTweak = checked
                        PackManager.syncEnabledPacks(this@GravitiOverlayService)
                    }
                }
                body.addView(swGamma)
                val swAuto = SwitchCompat(themedContext).apply {
                    text = "External auto-sync (optional)"
                    setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
                    textSize = 11f
                    isChecked = prefs.externalAutoSyncEnabled
                    setOnCheckedChangeListener { _, checked ->
                        prefs.externalAutoSyncEnabled = checked
                    }
                }
                body.addView(swAuto)
                addActionButton(body, "Sync Packs Now") {
                    val res = PackManager.syncEnabledPacks(this)
                    Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
                }
            }

            ModuleRegistry.ID_ZOOM -> {
                addInfoText(body, getString(R.string.zoom_phase2_note))
                buildHudStyleInspector(root, body, mod.id, includeLabelToggle = false)
            }

            ModuleRegistry.ID_FPS_COUNTER -> {
                addInfoText(
                    body,
                    "Note: On non-root Android, this tracks live display/UI frame pacing (clamped to ${maxDisplayRefreshRate} Hz)."
                )
                buildHudStyleInspector(root, body, mod.id, includeLabelToggle = true)
            }

            ModuleRegistry.ID_WAYPOINTS -> {
                buildWaypointsCrudInspector(root, body)
                addDivider(body)
                buildHudStyleInspector(root, body, mod.id, includeLabelToggle = true)
            }
        }
    }

    private fun buildClientSettingsInspector(body: LinearLayout) {
        val swWelcome = SwitchCompat(themedContext).apply {
            text = "Welcome toast on launch"
            setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
            textSize = 11f
            isChecked = prefs.welcomeToastEnabled
            setOnCheckedChangeListener { _, checked -> prefs.welcomeToastEnabled = checked }
        }
        body.addView(swWelcome)

        addDivider(body)
        val ip = prefs.proxyIp.ifBlank { "Not configured" }
        addInfoText(body, "Phase 2 LAN Proxy: $ip:${prefs.proxyPort}")

        addActionButton(body, "Sync Persistent Packs") {
            val res = PackManager.syncEnabledPacks(this)
            Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
        }
        addActionButton(body, "Open HUD Editor") {
            closeClickGui()
            enterHudEditorMode()
        }
        addActionButton(body, "Open Launcher") {
            closeClickGui()
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
        addActionButton(body, "Stop Overlay Service", danger = true) {
            stopSelf()
        }
    }

    private fun buildHudStyleInspector(
        root: View,
        body: LinearLayout,
        modId: String,
        includeLabelToggle: Boolean
    ) {
        var style = prefs.getHudStyle(modId)

        addSlider(body, "Scale", ((style.scale - 0.6f) / 1.4f * 100).toInt()) { progress ->
            val scale = 0.6f + (progress / 100f) * 1.4f
            style = style.copy(scale = scale)
            prefs.saveHudStyle(modId, style)
            applyHudStyle(modId)
        }

        addSlider(body, "Opacity", (style.opacity * 100).toInt()) { progress ->
            val op = (progress / 100f).coerceIn(0.2f, 1.0f)
            style = style.copy(opacity = op)
            prefs.saveHudStyle(modId, style)
            applyHudStyle(modId)
        }

        addSlider(body, "Corner Radius", (style.cornerRadiusDp / 28f * 100).toInt()) { progress ->
            val radius = (progress / 100f) * 28f
            style = style.copy(cornerRadiusDp = radius)
            prefs.saveHudStyle(modId, style)
            applyHudStyle(modId)
        }

        val swBorder = SwitchCompat(themedContext).apply {
            text = "Glowing rim border"
            setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
            textSize = 11f
            isChecked = style.borderEnabled
            setOnCheckedChangeListener { _, checked ->
                style = style.copy(borderEnabled = checked)
                prefs.saveHudStyle(modId, style)
                applyHudStyle(modId)
            }
        }
        body.addView(swBorder)

        if (includeLabelToggle) {
            val swLabel = SwitchCompat(themedContext).apply {
                text = "Show header/label"
                setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
                textSize = 11f
                isChecked = style.showLabel
                setOnCheckedChangeListener { _, checked ->
                    style = style.copy(showLabel = checked)
                    prefs.saveHudStyle(modId, style)
                    applyHudStyle(modId)
                }
            }
            body.addView(swLabel)
        }

        addActionButton(body, "Reset Style") {
            prefs.resetHudStyle(modId)
            applyHudStyle(modId)
            renderInspector(root)
        }
    }

    private fun buildWaypointsCrudInspector(root: View, body: LinearLayout) {
        var editingId: String? = null
        val dimensions = listOf("Overworld", "Nether", "End")
        var dimIdx = 0

        val etName = makeInput("Name (e.g. Base)")
        val coordsRow = LinearLayout(themedContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        val etX = makeInput("X", number = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(4) }
        }
        val etY = makeInput("Y", number = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                leftMargin = dp(2)
                rightMargin = dp(2)
            }
        }
        val etZ = makeInput("Z", number = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginStart = dp(4) }
        }
        coordsRow.addView(etX)
        coordsRow.addView(etY)
        coordsRow.addView(etZ)

        val btnDim = TextView(themedContext).apply {
            text = "Dimension: ${dimensions[dimIdx]}"
            setBackgroundResource(R.drawable.bg_input)
            setTextColor(ContextCompat.getColor(themedContext, R.color.accent_cyan))
            textSize = 11f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32)
            ).apply { topMargin = dp(6) }
            setOnClickListener {
                dimIdx = (dimIdx + 1) % dimensions.size
                text = "Dimension: ${dimensions[dimIdx]}"
            }
        }

        body.addView(etName)
        body.addView(coordsRow)
        body.addView(btnDim)

        addActionButton(body, "Save Waypoint") {
            val name = etName.text.toString().trim().ifBlank { "Waypoint" }
            val x = etX.text.toString().trim().toIntOrNull() ?: 0
            val y = etY.text.toString().trim().toIntOrNull() ?: 64
            val z = etZ.text.toString().trim().toIntOrNull() ?: 0
            val wp = Waypoint(
                id = editingId ?: UUID.randomUUID().toString(),
                name = name,
                x = x,
                y = y,
                z = z,
                dimension = dimensions[dimIdx]
            )
            prefs.upsertWaypoint(wp)
            refreshWaypointsHud()
            renderInspector(root)
        }

        // Saved Waypoints List
        val list = prefs.getWaypoints()
        for (wp in list) {
            val row = inflater.inflate(R.layout.item_waypoint_row, body, false)
            row.findViewById<TextView>(R.id.tvWpName).text = wp.name
            val coordsTv = row.findViewById<TextView>(R.id.tvWpCoords)
            coordsTv.text = "${wp.x}, ${wp.y}, ${wp.z} • ${wp.dimension}"
            coordsTv.setTextColor(dimensionColor(wp.dimension))

            row.findViewById<View>(R.id.btnEditWp).setOnClickListener {
                editingId = wp.id
                etName.setText(wp.name)
                etX.setText(wp.x.toString())
                etY.setText(wp.y.toString())
                etZ.setText(wp.z.toString())
                dimIdx = dimensions.indexOf(wp.dimension).takeIf { it >= 0 } ?: 0
                btnDim.text = "Dimension: ${dimensions[dimIdx]}"
            }
            row.findViewById<View>(R.id.btnDeleteWp).setOnClickListener {
                prefs.deleteWaypoint(wp.id)
                refreshWaypointsHud()
                renderInspector(root)
            }
            body.addView(row)
        }
    }

    private fun makeInput(hintText: String, number: Boolean = false): EditText =
        EditText(themedContext).apply {
            hint = hintText
            setBackgroundResource(R.drawable.bg_input)
            setTextColor(ContextCompat.getColor(themedContext, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(themedContext, R.color.text_muted))
            textSize = 11f
            isSingleLine = true
            setPadding(dp(8), 0, dp(8), 0)
            inputType = if (number) {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            } else {
                InputType.TYPE_CLASS_TEXT
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)
            )
        }

    private fun addInfoText(parent: LinearLayout, textValue: String) {
        parent.addView(TextView(themedContext).apply {
            text = textValue
            setTextColor(ContextCompat.getColor(themedContext, R.color.text_secondary))
            textSize = 10.5f
            setPadding(0, dp(2), 0, dp(6))
        })
    }

    private fun addDivider(parent: LinearLayout) {
        parent.addView(View(themedContext).apply {
            setBackgroundColor(ContextCompat.getColor(themedContext, R.color.rim_divider))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        })
    }

    private fun addProminentImportButton(
        parent: LinearLayout,
        label: String,
        onClick: () -> Unit
    ) {
        val btn = TextView(themedContext).apply {
            text = label
            setBackgroundResource(R.drawable.bg_btn_launch)
            setTextColor(ContextCompat.getColor(themedContext, R.color.white))
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(6)
            }
            setOnClickListener { onClick() }
        }
        parent.addView(btn)
    }

    private fun addActionButton(
        parent: LinearLayout,
        label: String,
        danger: Boolean = false,
        onClick: () -> Unit
    ) {
        val btn = TextView(themedContext).apply {
            text = label
            setBackgroundResource(R.drawable.bg_btn_secondary)
            setTextColor(
                ContextCompat.getColor(
                    themedContext,
                    if (danger) R.color.status_err else R.color.text_primary
                )
            )
            textSize = 11f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32)
            ).apply { topMargin = dp(6) }
            setOnClickListener { onClick() }
        }
        parent.addView(btn)
    }

    private fun addSlider(
        parent: LinearLayout,
        label: String,
        initialProgress: Int,
        onChanged: (Int) -> Unit
    ) {
        val lbl = TextView(themedContext).apply {
            text = "$label ($initialProgress%)"
            setTextColor(ContextCompat.getColor(themedContext, R.color.text_secondary))
            textSize = 10.5f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        val sb = SeekBar(themedContext).apply {
            max = 100
            progress = initialProgress.coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        lbl.text = "$label ($p%)"
                        onChanged(p)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        parent.addView(lbl)
        parent.addView(sb)
    }
    // endregion

    // region HUD Widgets & Layout Editor Mode
    private fun syncAllHudWidgets() {
        // FPS Counter
        if (prefs.isModuleEnabled(ModuleRegistry.ID_FPS_COUNTER)) {
            ensureFpsWidget()
            applyHudStyle(ModuleRegistry.ID_FPS_COUNTER)
            startFpsLoop()
        } else {
            stopFpsLoop()
            fpsView?.let { safeRemoveView(it) }
            fpsView = null
            fpsParams = null
        }

        // Waypoints HUD
        if (prefs.isModuleEnabled(ModuleRegistry.ID_WAYPOINTS)) {
            ensureWaypointsWidget()
            refreshWaypointsHud()
            applyHudStyle(ModuleRegistry.ID_WAYPOINTS)
        } else {
            waypointsView?.let { safeRemoveView(it) }
            waypointsView = null
            waypointsParams = null
        }

        // Zoom Button
        if (prefs.isModuleEnabled(ModuleRegistry.ID_ZOOM)) {
            ensureZoomWidget()
            applyHudStyle(ModuleRegistry.ID_ZOOM)
        } else {
            zoomView?.let { safeRemoveView(it) }
            zoomView = null
            zoomParams = null
        }
    }

    @SuppressLint("InflateParams")
    private fun ensureFpsWidget() {
        if (fpsView != null) return
        val view = inflater.inflate(R.layout.overlay_fps, null)
        tvFpsLabel = view.findViewById(R.id.tvFpsLabel)
        tvFpsValue = view.findViewById(R.id.tvFpsValue)

        val flags = if (isEditorMode) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getPosX(ModuleRegistry.ID_FPS_COUNTER, dp(16))
            y = prefs.getPosY(ModuleRegistry.ID_FPS_COUNTER, dp(16))
        }

        attachHudDragListener(view, params, ModuleRegistry.ID_FPS_COUNTER)
        fpsView = view
        fpsParams = params
        safeAddView(view, params)
    }

    @SuppressLint("InflateParams")
    private fun ensureWaypointsWidget() {
        if (waypointsView != null) return
        val view = inflater.inflate(R.layout.overlay_waypoints, null)
        wpHudList = view.findViewById(R.id.wpHudList)

        val flags = if (isEditorMode) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getPosX(ModuleRegistry.ID_WAYPOINTS, dp(16))
            y = prefs.getPosY(ModuleRegistry.ID_WAYPOINTS, dp(64))
        }

        attachHudDragListener(view, params, ModuleRegistry.ID_WAYPOINTS)
        waypointsView = view
        waypointsParams = params
        safeAddView(view, params)
    }

    private fun refreshWaypointsHud() {
        val listView = wpHudList ?: return
        listView.removeAllViews()
        val waypoints = prefs.getWaypoints()
        if (waypoints.isEmpty()) {
            listView.addView(TextView(themedContext).apply {
                text = "No waypoints"
                setTextColor(ContextCompat.getColor(themedContext, R.color.text_muted))
                textSize = 10f
            })
            return
        }
        for (wp in waypoints.take(5)) {
            listView.addView(TextView(themedContext).apply {
                text = "${wp.name}: ${wp.x}, ${wp.y}, ${wp.z}"
                setTextColor(dimensionColor(wp.dimension))
                textSize = 10.5f
                typeface = android.graphics.Typeface.MONOSPACE
            })
        }
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun ensureZoomWidget() {
        if (zoomView != null) return
        val view = inflater.inflate(R.layout.overlay_zoom_btn, null)
        val dm = resources.displayMetrics
        val params = WindowManager.LayoutParams(
            dp(46),
            dp(46),
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getPosX(ModuleRegistry.ID_ZOOM, dm.widthPixels - dp(72))
            y = prefs.getPosY(ModuleRegistry.ID_ZOOM, dm.heightPixels / 2 - dp(23))
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (isEditorMode) {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 5 || abs(dy) > 5) moved = true
                        params.x = (startX + dx).coerceAtLeast(0)
                        params.y = (startY + dy).coerceAtLeast(0)
                        safeUpdateLayout(v, params)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                    if (isEditorMode && moved) {
                        prefs.savePos(ModuleRegistry.ID_ZOOM, params.x, params.y)
                    } else if (!isEditorMode) {
                        Toast.makeText(
                            this,
                            "Zoom ready — smooth camera FOV zoom activates in Phase 2 LAN Proxy.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    true
                }

                else -> false
            }
        }

        zoomView = view
        zoomParams = params
        safeAddView(view, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachHudDragListener(
        view: View,
        params: WindowManager.LayoutParams,
        prefKey: String
    ) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { v, event ->
            if (!isEditorMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = (startX + (event.rawX - touchX).toInt()).coerceAtLeast(0)
                    params.y = (startY + (event.rawY - touchY).toInt()).coerceAtLeast(0)
                    safeUpdateLayout(v, params)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    prefs.savePos(prefKey, params.x, params.y)
                    true
                }
                else -> false
            }
        }
    }

    private fun applyHudStyle(modId: String) {
        val style: HudStyle = prefs.getHudStyle(modId)
        val alphaInt = (style.opacity * 255).toInt().coerceIn(50, 255)
        val bgColor = Color.argb(alphaInt, 12, 17, 32)
        val radiusPx = style.cornerRadiusDp * resources.displayMetrics.density

        // Cancel any previous marching ants drawable for this widget
        editorAntDrawables.remove(modId)?.stop()

        fun makeBg(isOval: Boolean = false): android.graphics.drawable.Drawable {
            return if (isEditorMode) {
                MarchingAntsDrawable(
                    bgColor = if (isOval) Color.argb(204, 13, 18, 38) else bgColor,
                    cornerRadiusPx = radiusPx,
                    strokeWidthPx = dp(2f).toFloat(),
                    isOval = isOval
                ).also {
                    editorAntDrawables[modId] = it
                    it.start()
                }
            } else {
                GradientDrawable().apply {
                    shape = if (isOval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
                    setColor(if (isOval) Color.argb(204, 13, 18, 38) else bgColor)
                    if (!isOval) cornerRadius = radiusPx
                    if (style.borderEnabled) {
                        setStroke(
                            dp(1f),
                            if (isOval) ContextCompat.getColor(themedContext, R.color.accent_cyan)
                            else Color.argb(120, 124, 92, 255)
                        )
                    }
                }
            }
        }

        when (modId) {
            ModuleRegistry.ID_FPS_COUNTER -> {
                fpsView?.let { v ->
                    v.background = makeBg(isOval = false)
                    v.scaleX = style.scale
                    v.scaleY = style.scale
                    tvFpsLabel?.visibility = if (style.showLabel) View.VISIBLE else View.GONE
                }
            }
            ModuleRegistry.ID_WAYPOINTS -> {
                waypointsView?.let { v ->
                    v.background = makeBg(isOval = false)
                    v.scaleX = style.scale
                    v.scaleY = style.scale
                    v.findViewById<TextView>(R.id.tvWpHudHeader)?.visibility =
                        if (style.showLabel) View.VISIBLE else View.GONE
                }
            }
            ModuleRegistry.ID_ZOOM -> {
                zoomView?.let { v ->
                    v.alpha = style.opacity
                    v.scaleX = style.scale
                    v.scaleY = style.scale
                    v.background = makeBg(isOval = true)
                }
            }
        }
    }

    @SuppressLint("InflateParams")
    private fun enterHudEditorMode() {
        isEditorMode = true
        updateHudTouchability(touchable = true)

        val bar = inflater.inflate(R.layout.overlay_editor_bar, null)
        bar.findViewById<View>(R.id.btnExitEditor).setOnClickListener { exitHudEditorMode() }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(12)
        }
        editorBarView = bar
        safeAddView(bar, params)

        applyHudStyle(ModuleRegistry.ID_FPS_COUNTER)
        applyHudStyle(ModuleRegistry.ID_WAYPOINTS)
        applyHudStyle(ModuleRegistry.ID_ZOOM)
    }

    private fun exitHudEditorMode() {
        isEditorMode = false
        stopAllMarchingAnts()
        editorBarView?.let { safeRemoveView(it) }
        editorBarView = null
        updateHudTouchability(touchable = false)

        applyHudStyle(ModuleRegistry.ID_FPS_COUNTER)
        applyHudStyle(ModuleRegistry.ID_WAYPOINTS)
        applyHudStyle(ModuleRegistry.ID_ZOOM)
    }

    private fun stopAllMarchingAnts() {
        editorAntDrawables.values.forEach { it.stop() }
        editorAntDrawables.clear()
    }

    private fun updateHudTouchability(touchable: Boolean) {
        val flags = if (touchable) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }

        fpsView?.let { v ->
            fpsParams?.let { p ->
                p.flags = flags
                safeUpdateLayout(v, p)
            }
        }
        waypointsView?.let { v ->
            waypointsParams?.let { p ->
                p.flags = flags
                safeUpdateLayout(v, p)
            }
        }
    }

    private fun startFpsLoop() {
        val choreographer = Choreographer.getInstance()
        // Always remove any prior callback first to prevent double-counting
        choreographer.removeFrameCallback(fpsCallback)
        fpsLoopActive = true
        frameTimestamps.clear()
        lastFpsTextUpdateNanos = 0L
        choreographer.postFrameCallback(fpsCallback)
    }

    private fun stopFpsLoop() {
        fpsLoopActive = false
        frameTimestamps.clear()
        Choreographer.getInstance().removeFrameCallback(fpsCallback)
    }

    @Suppress("DEPRECATION")
    private fun queryDisplayRefreshRate(): Int {
        return try {
            val rate = windowManager.defaultDisplay?.refreshRate ?: 60f
            rate.roundToInt().coerceIn(30, 240)
        } catch (_: Exception) {
            60
        }
    }
    // endregion

    // region Helpers
    private fun dimensionColor(dim: String): Int = ContextCompat.getColor(
        themedContext,
        when (dim) {
            "Nether" -> R.color.dim_nether
            "End" -> R.color.dim_end
            else -> R.color.dim_overworld
        }
    )

    private fun removeAllOverlays() {
        clickGuiView?.let { safeRemoveView(it) }
        clickGuiView = null
        editorBarView?.let { safeRemoveView(it) }
        editorBarView = null
        fpsView?.let { safeRemoveView(it) }
        fpsView = null
        waypointsView?.let { safeRemoveView(it) }
        waypointsView = null
        zoomView?.let { safeRemoveView(it) }
        zoomView = null
        orbView?.let { safeRemoveView(it) }
        orbView = null
    }

    private fun safeAddView(view: View, params: WindowManager.LayoutParams) {
        try {
            windowManager.addView(view, params)
        } catch (_: Exception) {
        }
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    private fun safeRemoveView(view: View) {
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()
    // endregion

    companion object {
        const val ACTION_OPEN_HUD_EDITOR = "com.graviti.client.action.OPEN_HUD_EDITOR"
        private const val CHANNEL_ID = "graviti_overlay_channel"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
