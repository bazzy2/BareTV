package com.bazzy.baretv

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AmbientPalette(val primary: Int, val secondary: Int)

data class AppEntry(
    val label: String,
    val packageName: String,
    val banner: Drawable?,
    val fallbackIcon: Drawable?,
    val darkSurfaceColor: Int,
    val palette: AmbientPalette,
    val isSpecialAction: String? = null
)

class MainActivity : Activity() {

    private lateinit var prefs: BarePrefs
    private lateinit var habits: HabitEngine

    private lateinit var dashboardRoot: FrameLayout
    private lateinit var ambientBg: AmbientBackgroundView
    private lateinit var secondScreenSection: LinearLayout
    private lateinit var tvClock: TextView
    private lateinit var tvSelectedApp: TextView
    private lateinit var rvApps: RecyclerView
    private lateinit var rvVideos: RecyclerView

    private lateinit var cinematicOverlay: FrameLayout
    private lateinit var whiteParticles: WhiteParticlesView
    private lateinit var tvCinematicTitle: TextView
    private lateinit var cinematicSecondStage: LinearLayout
    private lateinit var suggestedAppEmblem: ImageView
    private lateinit var tvCinematicMessage: TextView
    private lateinit var rvNightChannels: RecyclerView
    private lateinit var tvNightQuestion: TextView
    private lateinit var cinematicButtonsRow: LinearLayout
    private lateinit var btnCinematicPrimary: TextView
    private lateinit var btnCinematicSecondary: TextView

    private lateinit var onboardingOverlay: FrameLayout
    private lateinit var etOnboardName: EditText

    private lateinit var prefsOverlay: FrameLayout
    private lateinit var tvHabitsSummary: TextView
    private lateinit var etUserName: EditText
    private lateinit var etAddChannel: EditText
    private lateinit var btnAutoYtPermission: TextView
    private lateinit var btnToggleSound: TextView
    private lateinit var btnToggleHabits: TextView

    private lateinit var allAppsOverlay: FrameLayout
    private lateinit var rvAllApps: RecyclerView
    private lateinit var btnCloseAllApps: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val clockFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val cinematicEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private var featuredApps: List<AppEntry> = emptyList()
    private var cachedVideos: List<YouTubeVideo> = emptyList()
    private var activeCinematicFlow = 0
    private var lastLaunchedPackage: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val autoDismissCinematicRunnable = Runnable {
        if (activeCinematicFlow != 0) revealDashboardSmoothly()
    }

    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON && prefs.onboardingCompleted && prefs.smartHabitsEnabled) {
                lastLaunchedPackage = null
                startLearnedBootFlow()
            }
        }
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            tvClock.text = clockFmt.format(Date())
            handler.postDelayed(this, 15_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = BarePrefs(this)
        habits = HabitEngine(this)
        AmbientSoundPlayer.enabled = prefs.ambientSoundEnabled
        AmbientSoundPlayer.init(this)

        setContentView(R.layout.activity_main)
        bindViews()
        setupListeners()
        setupLists()
        tvClock.text = clockFmt.format(Date())

        val savedVideos = prefs.loadCachedVideos()
        if (savedVideos.isNotEmpty()) applyVideoList(savedVideos)

        registerReceiver(screenOnReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))
        registerNetworkRefreshCallback()

        if (!prefs.onboardingCompleted) {
            showOnboarding()
        } else if (prefs.smartHabitsEnabled) {
            startLearnedBootFlow()
        } else {
            revealDashboardImmediatelyHidden()
            AmbientSoundPlayer.transitionAmbientToMenu()
            focusMainApps()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleReturnFromApp()
    }

    override fun onResume() {
        super.onResume()
        ambientBg.setAnimating(activeCinematicFlow == 0 && onboardingOverlay.visibility != View.VISIBLE)
        if (activeCinematicFlow == 0 && onboardingOverlay.visibility != View.VISIBLE) {
            AmbientSoundPlayer.transitionAmbientToMenu()
        }
        handler.removeCallbacks(clockRunnable)
        handler.post(clockRunnable)
        handleReturnFromApp()
    }

    override fun onPause() {
        super.onPause()
        ambientBg.setAnimating(false)
        whiteParticles.setAnimating(false)
        AmbientSoundPlayer.fadeOutAndStop()
        handler.removeCallbacks(clockRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        AmbientSoundPlayer.stopImmediately()
        try { unregisterReceiver(screenOnReceiver) } catch (_: Exception) {}
        try {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { cm?.unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
    }

    private fun handleReturnFromApp() {
        val exited = lastLaunchedPackage ?: return
        lastLaunchedPackage = null
        habits.markReturnedFromApp(exited)

        if (!prefs.smartHabitsEnabled || activeCinematicFlow != 0) return
        val slot = TimeSlot.current().name
        if (prefs.hasShownTransitionInSlotToday(slot)) return

        val installed = featuredApps.map { it.packageName }.filter { it.isNotBlank() }.toSet()
        val predictedNext = habits.predictNextAppAfter(exited, installed) ?: return
        prefs.markTransitionShownInSlotToday(slot)
        startLearnedTransitionFlow(predictedNext)
    }

    private fun registerNetworkRefreshCallback() {
        try {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    handler.postDelayed({ if (activeCinematicFlow == 0) refreshFeeds() }, 2000L)
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (_: Exception) {}
    }

    private fun bindViews() {
        dashboardRoot = findViewById(R.id.dashboardRoot)
        ambientBg = findViewById(R.id.ambientBg)
        secondScreenSection = findViewById(R.id.secondScreenSection)
        tvClock = findViewById(R.id.tvClock)
        tvSelectedApp = findViewById(R.id.tvSelectedApp)
        rvApps = findViewById(R.id.rvApps)
        rvVideos = findViewById(R.id.rvVideos)

        cinematicOverlay = findViewById(R.id.cinematicOverlay)
        whiteParticles = findViewById(R.id.whiteParticles)
        tvCinematicTitle = findViewById(R.id.tvCinematicTitle)
        cinematicSecondStage = findViewById(R.id.cinematicSecondStage)
        suggestedAppEmblem = findViewById(R.id.suggestedAppEmblem)
        tvCinematicMessage = findViewById(R.id.tvCinematicMessage)
        rvNightChannels = findViewById(R.id.rvNightChannels)
        tvNightQuestion = findViewById(R.id.tvNightQuestion)
        cinematicButtonsRow = findViewById(R.id.cinematicButtonsRow)
        btnCinematicPrimary = findViewById(R.id.btnCinematicPrimary)
        btnCinematicSecondary = findViewById(R.id.btnCinematicSecondary)

        onboardingOverlay = findViewById(R.id.onboardingOverlay)
        etOnboardName = findViewById(R.id.etOnboardName)

        prefsOverlay = findViewById(R.id.prefsOverlay)
        tvHabitsSummary = findViewById(R.id.tvHabitsSummary)
        etUserName = findViewById(R.id.etUserName)
        etAddChannel = findViewById(R.id.etAddChannel)
        btnAutoYtPermission = findViewById(R.id.btnAutoYtPermission)
        btnToggleSound = findViewById(R.id.btnToggleSound)
        btnToggleHabits = findViewById(R.id.btnToggleHabits)

        allAppsOverlay = findViewById(R.id.allAppsOverlay)
        rvAllApps = findViewById(R.id.rvAllApps)
        btnCloseAllApps = findViewById(R.id.btnCloseAllApps)
    }

    private fun setupListeners() {
        attachCapsuleFocus(btnCinematicPrimary)
        attachCapsuleFocus(btnCinematicSecondary)

        val btnFinishOnboarding = findViewById<TextView>(R.id.btnFinishOnboarding)
        attachCapsuleFocus(btnFinishOnboarding)
        btnFinishOnboarding.setOnClickListener {
            prefs.userName = etOnboardName.text.toString()
            prefs.onboardingCompleted = true
            onboardingOverlay.visibility = View.GONE
            AmbientSoundPlayer.playConfirmCue()
            revealDashboardSmoothly()
        }

        val btnAddChannel = findViewById<TextView>(R.id.btnAddChannel)
        val btnPreview1 = findViewById<TextView>(R.id.btnPreviewFlow1)
        val btnPreview2 = findViewById<TextView>(R.id.btnPreviewFlow2)
        val btnReset = findViewById<TextView>(R.id.btnResetHabits)
        val btnSave = findViewById<TextView>(R.id.btnSavePrefs)
        listOf(btnAddChannel, btnAutoYtPermission, btnToggleSound, btnToggleHabits, btnPreview1, btnPreview2, btnReset, btnSave, btnCloseAllApps)
            .forEach { attachCapsuleFocus(it) }

        btnAutoYtPermission.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                openSystemSettings()
            }
        }

        btnAddChannel.setOnClickListener {
            val raw = etAddChannel.text.toString().trim()
            if (raw.isBlank()) return@setOnClickListener
            Toast.makeText(this, "...", Toast.LENGTH_SHORT).show()
            YouTubeFeedManager.resolveHandleAsync(raw) { ch ->
                handler.post {
                    if (ch != null) {
                        prefs.addTrackedChannel(ch)
                        etAddChannel.setText("")
                        Toast.makeText(this, "+ ${ch.name}", Toast.LENGTH_SHORT).show()
                        refreshFeeds()
                    } else {
                        Toast.makeText(this, "Channel not found", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        btnToggleSound.setOnClickListener {
            prefs.ambientSoundEnabled = !prefs.ambientSoundEnabled
            AmbientSoundPlayer.enabled = prefs.ambientSoundEnabled
            if (!prefs.ambientSoundEnabled) AmbientSoundPlayer.fadeOutAndStop()
            else AmbientSoundPlayer.transitionAmbientToMenu()
            syncPrefsUi()
        }

        btnToggleHabits.setOnClickListener {
            prefs.smartHabitsEnabled = !prefs.smartHabitsEnabled
            syncPrefsUi()
        }

        btnReset.setOnClickListener {
            habits.resetAll()
            syncPrefsUi()
            Toast.makeText(this, getString(R.string.prefs_reset_habits), Toast.LENGTH_SHORT).show()
        }

        btnPreview1.setOnClickListener {
            prefs.userName = etUserName.text.toString()
            prefsOverlay.visibility = View.GONE
            startLearnedBootFlow()
        }

        btnPreview2.setOnClickListener {
            prefs.userName = etUserName.text.toString()
            prefsOverlay.visibility = View.GONE
            val fallbackPkg = featuredApps.firstOrNull { it.packageName.isNotBlank() }?.packageName
            if (fallbackPkg != null) startLearnedTransitionFlow(fallbackPkg)
        }

        btnSave.setOnClickListener {
            prefs.userName = etUserName.text.toString()
            prefsOverlay.visibility = View.GONE
            focusMainApps()
        }

        btnCloseAllApps.setOnClickListener {
            allAppsOverlay.visibility = View.GONE
            focusMainApps()
        }
    }

    private fun setupLists() {
        rvApps.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvVideos.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvNightChannels.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvAllApps.layoutManager = GridLayoutManager(this, 3)

        featuredApps = buildFeaturedApps()
        featuredApps.firstOrNull()?.let {
            tvSelectedApp.text = it.label
            ambientBg.transitionToPalette(it.palette.primary, it.palette.secondary)
        }

        rvApps.adapter = BannerAppAdapter(
            items = featuredApps,
            onFocused = { entry ->
                updateFocusedTitle(entry.label)
                ambientBg.transitionToPalette(entry.palette.primary, entry.palette.secondary)
            },
            onClick = { entry ->
                when (entry.isSpecialAction) {
                    "ALL_APPS" -> showAllAppsOverlay()
                    "SETTINGS" -> openSystemSettings()
                    "PREFS" -> showPrefsOverlay()
                    else -> launchPackage(entry.packageName)
                }
            }
        )
    }

    private fun showOnboarding() {
        dashboardRoot.visibility = View.INVISIBLE
        cinematicOverlay.visibility = View.GONE
        onboardingOverlay.visibility = View.VISIBLE
        etOnboardName.post { etOnboardName.requestFocus() }
    }

    private fun showPrefsOverlay() {
        etUserName.setText(prefs.userName)
        syncPrefsUi()
        prefsOverlay.visibility = View.VISIBLE
        etUserName.post { etUserName.requestFocus() }
    }

    private fun isMediaListenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return flat.contains(packageName)
    }

    private fun syncPrefsUi() {
        val stats = habits.getStats()
        tvHabitsSummary.text = getString(
            R.string.prefs_habits_summary,
            stats.totalLaunches,
            stats.totalTransitions,
            stats.discoveredChannels
        )
        btnAutoYtPermission.text = getString(
            if (isMediaListenerEnabled()) R.string.prefs_auto_yt_on else R.string.prefs_auto_yt_off
        )
        btnToggleSound.text = getString(if (prefs.ambientSoundEnabled) R.string.prefs_sound_on else R.string.prefs_sound_off)
        btnToggleHabits.text = getString(if (prefs.smartHabitsEnabled) R.string.prefs_habits_on else R.string.prefs_habits_off)
    }

    private fun greetingTitleForCurrentTime(): String {
        val name = prefs.userName
        return when (TimeSlot.current()) {
            TimeSlot.MORNING -> if (name.isBlank()) getString(R.string.good_morning_generic) else getString(R.string.good_morning_named, name)
            TimeSlot.AFTERNOON -> if (name.isBlank()) getString(R.string.good_afternoon_generic) else getString(R.string.good_afternoon_named, name)
            TimeSlot.EVENING, TimeSlot.NIGHT -> if (name.isBlank()) getString(R.string.good_evening_generic) else getString(R.string.good_evening_named, name)
        }
    }

    // ==================== FLOW 1: LEARNED BOOT / WAKE SUGGESTION ====================
    private fun startLearnedBootFlow() {
        val installed = featuredApps.map { it.packageName }.filter { it.isNotBlank() }.toSet()
        val predictedPkg = habits.predictBootApp(installed) ?: featuredApps.firstOrNull { it.packageName.isNotBlank() }?.packageName
        if (predictedPkg == null) {
            revealDashboardImmediatelyHidden()
            focusMainApps()
            return
        }
        val appLabel = getAppLabel(predictedPkg)
        val appIcon = getAppEmblemDrawable(predictedPkg)

        prepareCinematicStage(flowType = 1)
        val name = prefs.userName
        tvCinematicTitle.text = if (name.isBlank()) getString(R.string.welcome_generic) else getString(R.string.welcome_named, name)
        tvCinematicMessage.text = getString(R.string.flow1_question, appLabel)
        btnCinematicPrimary.text = getString(R.string.btn_continue)
        btnCinematicSecondary.text = getString(R.string.btn_to_home)
        rvNightChannels.visibility = View.GONE
        tvNightQuestion.visibility = View.GONE

        suggestedAppEmblem.setImageDrawable(appIcon)
        suggestedAppEmblem.visibility = if (appIcon != null) View.VISIBLE else View.GONE
        suggestedAppEmblem.alpha = 0f
        suggestedAppEmblem.scaleX = 0.88f
        suggestedAppEmblem.scaleY = 0.88f
        tvCinematicMessage.alpha = 0f
        tvCinematicMessage.translationY = 16f * resources.displayMetrics.density
        cinematicButtonsRow.alpha = 0f
        cinematicButtonsRow.translationY = 18f * resources.displayMetrics.density
        (cinematicSecondStage.layoutParams as? FrameLayout.LayoutParams)?.topMargin =
            (28f * resources.displayMetrics.density).toInt()

        btnCinematicPrimary.setOnClickListener {
            AmbientSoundPlayer.playConfirmCue()
            cancelCinematicTimers()
            revealDashboardImmediatelyHidden()
            launchPackage(predictedPkg)
        }
        btnCinematicSecondary.setOnClickListener {
            AmbientSoundPlayer.playConfirmCue()
            revealDashboardSmoothly()
        }

        handler.postDelayed(Runnable {
            if (activeCinematicFlow != 1) return@Runnable
            AmbientSoundPlayer.startAmbientForFlow()
            AmbientSoundPlayer.playTitleRevealCue()
            animateTitleReveal(tvCinematicTitle, 1100L)

            handler.postDelayed(Runnable {
                if (activeCinematicFlow != 1) return@Runnable
                AmbientSoundPlayer.playGlideTransitionCue()
                val upPx = -132f * resources.displayMetrics.density
                tvCinematicTitle.animate()
                    .translationY(upPx).scaleX(0.66f).scaleY(0.66f).alpha(0.78f)
                    .setDuration(850L).setInterpolator(AccelerateDecelerateInterpolator()).withLayer().start()

                handler.postDelayed(Runnable {
                    if (activeCinematicFlow != 1) return@Runnable
                    cinematicSecondStage.visibility = View.VISIBLE
                    cinematicSecondStage.alpha = 1f
                    cinematicSecondStage.translationY = 0f

                    AmbientSoundPlayer.playCardRevealTick(0)
                    suggestedAppEmblem.animate()
                        .alpha(1f).scaleX(1f).scaleY(1f)
                        .setDuration(620L).setInterpolator(cinematicEase).withLayer().start()
                    tvCinematicMessage.animate()
                        .alpha(1f).translationY(0f).setStartDelay(360L)
                        .setDuration(620L).setInterpolator(cinematicEase).withLayer().start()
                    cinematicButtonsRow.animate()
                        .alpha(1f).translationY(0f).setStartDelay(720L)
                        .setDuration(620L).setInterpolator(cinematicEase).withLayer()
                        .withEndAction { btnCinematicPrimary.requestFocus() }.start()

                    handler.removeCallbacks(autoDismissCinematicRunnable)
                    handler.postDelayed(autoDismissCinematicRunnable, 45_000L)
                }, 420L)
            }, 3100L)
        }, 900L)
    }

    // ==================== FLOW 2: LEARNED HABIT TRANSITION ====================
    private fun startLearnedTransitionFlow(targetPkg: String) {
        prepareCinematicStage(flowType = 2)
        val appLabel = getAppLabel(targetPkg)
        val isYouTube = targetPkg.contains("youtube", ignoreCase = true)

        tvCinematicTitle.text = greetingTitleForCurrentTime()
        btnCinematicPrimary.text = getString(R.string.btn_open_app, appLabel)
        btnCinematicSecondary.text = getString(R.string.btn_back_home)
        (cinematicSecondStage.layoutParams as? FrameLayout.LayoutParams)?.topMargin = 0

        val showcaseVideos = if (isYouTube && cachedVideos.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val last24h = cachedVideos.filter { it.publishedAtMs > 0 && (now - it.publishedAtMs) <= 86_400_000L }
                .distinctBy { it.channelName }.take(4)
            if (last24h.isNotEmpty()) {
                val names = last24h.map { it.channelName }.distinct().joinToString(", ")
                tvCinematicMessage.text = getString(R.string.flow2_new_videos, names)
                val extra = cachedVideos.filter { v -> last24h.none { it.videoId == v.videoId } }.distinctBy { it.channelName }
                (last24h + extra).take(4)
            } else {
                tvCinematicMessage.text = getString(R.string.flow2_latest_videos)
                cachedVideos.distinctBy { it.channelName }.take(4)
            }
        } else {
            tvCinematicMessage.text = getString(R.string.flow2_question, appLabel)
            emptyList()
        }

        val showEmblem = showcaseVideos.isEmpty()
        suggestedAppEmblem.setImageDrawable(if (showEmblem) getAppEmblemDrawable(targetPkg) else null)
        suggestedAppEmblem.visibility = if (showEmblem) View.VISIBLE else View.GONE
        suggestedAppEmblem.alpha = 1f
        tvCinematicMessage.alpha = 1f
        tvCinematicMessage.translationY = 0f
        tvNightQuestion.visibility = if (showcaseVideos.isNotEmpty()) View.VISIBLE else View.GONE
        tvNightQuestion.alpha = 0f
        cinematicButtonsRow.alpha = 0f
        cinematicButtonsRow.translationY = 18f * resources.displayMetrics.density

        btnCinematicPrimary.setOnClickListener {
            AmbientSoundPlayer.playConfirmCue()
            cancelCinematicTimers()
            revealDashboardImmediatelyHidden()
            launchPackage(targetPkg)
        }
        btnCinematicSecondary.setOnClickListener {
            AmbientSoundPlayer.playConfirmCue()
            revealDashboardSmoothly()
        }

        handler.postDelayed(Runnable {
            if (activeCinematicFlow != 2) return@Runnable
            AmbientSoundPlayer.startAmbientForFlow()
            AmbientSoundPlayer.playTitleRevealCue()
            animateTitleReveal(tvCinematicTitle, 1100L)

            handler.postDelayed(Runnable {
                if (activeCinematicFlow != 2) return@Runnable
                AmbientSoundPlayer.playGlideTransitionCue()
                val upFadePx = -86f * resources.displayMetrics.density
                tvCinematicTitle.animate()
                    .translationY(upFadePx).alpha(0f).scaleX(0.92f).scaleY(0.92f)
                    .setDuration(850L).setInterpolator(AccelerateDecelerateInterpolator()).withLayer().start()

                handler.postDelayed(Runnable {
                    if (activeCinematicFlow != 2) return@Runnable
                    cinematicSecondStage.visibility = View.VISIBLE
                    cinematicSecondStage.translationY = 0f
                    cinematicSecondStage.animate().alpha(1f).setDuration(600L).setInterpolator(cinematicEase).withLayer().start()

                    if (showcaseVideos.isNotEmpty()) {
                        rvNightChannels.visibility = View.VISIBLE
                        rvNightChannels.adapter = NightVideoRevealAdapter(showcaseVideos, cinematicEase, handler) { video ->
                            AmbientSoundPlayer.playConfirmCue()
                            cancelCinematicTimers()
                            revealDashboardImmediatelyHidden()
                            openYouTubeVideo(video.videoId)
                        }
                    } else {
                        rvNightChannels.visibility = View.GONE
                    }

                    val revealDelay = if (showcaseVideos.isNotEmpty()) (showcaseVideos.size * 240L) + 320L else 240L
                    handler.postDelayed(Runnable {
                        if (activeCinematicFlow != 2) return@Runnable
                        if (showcaseVideos.isNotEmpty()) {
                            tvNightQuestion.animate().alpha(1f).setDuration(520L).setInterpolator(cinematicEase).withLayer().start()
                        }
                        cinematicButtonsRow.animate()
                            .alpha(1f).translationY(0f).setStartDelay(180L)
                            .setDuration(550L).setInterpolator(cinematicEase).withLayer()
                            .withEndAction {
                                val firstCard = rvNightChannels.findViewHolderForAdapterPosition(0)?.itemView
                                    ?.findViewById<View>(R.id.nightVideoCard)
                                if (firstCard != null) firstCard.requestFocus() else btnCinematicPrimary.requestFocus()
                            }.start()

                        handler.removeCallbacks(autoDismissCinematicRunnable)
                        handler.postDelayed(autoDismissCinematicRunnable, 45_000L)
                    }, revealDelay)
                }, 760L)
            }, 3000L)
        }, 900L)
    }

    private fun prepareCinematicStage(flowType: Int) {
        cancelCinematicTimers()
        activeCinematicFlow = flowType
        AmbientSoundPlayer.primeSilentPipeline()
        prefsOverlay.visibility = View.GONE
        allAppsOverlay.visibility = View.GONE

        dashboardRoot.animate().cancel()
        dashboardRoot.visibility = View.INVISIBLE
        dashboardRoot.alpha = 0f
        ambientBg.setAnimating(false)

        cinematicOverlay.animate().cancel()
        cinematicOverlay.visibility = View.VISIBLE
        cinematicOverlay.alpha = 1f
        whiteParticles.setAnimating(true)

        tvCinematicTitle.animate().cancel()
        tvCinematicTitle.alpha = 0f
        tvCinematicTitle.translationY = 0f
        tvCinematicTitle.scaleX = 0.96f
        tvCinematicTitle.scaleY = 0.96f

        cinematicSecondStage.animate().cancel()
        cinematicSecondStage.visibility = View.INVISIBLE
        cinematicSecondStage.alpha = 0f
        cinematicSecondStage.translationY = 24f * resources.displayMetrics.density
    }

    private fun animateTitleReveal(target: TextView, durationMs: Long) {
        target.translationY = 14f * resources.displayMetrics.density
        target.animate()
            .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(durationMs).setInterpolator(cinematicEase).withLayer().start()
    }

    private fun revealDashboardSmoothly() {
        cancelCinematicTimers()
        activeCinematicFlow = 0
        whiteParticles.setAnimating(false)
        AmbientSoundPlayer.transitionAmbientToMenu()

        dashboardRoot.visibility = View.VISIBLE
        dashboardRoot.alpha = 0f
        ambientBg.setAnimating(true)

        cinematicOverlay.animate()
            .alpha(0f).setDuration(460L).setInterpolator(AccelerateDecelerateInterpolator()).withLayer()
            .withEndAction { cinematicOverlay.visibility = View.GONE }.start()

        dashboardRoot.animate()
            .alpha(1f).setStartDelay(120L).setDuration(520L).setInterpolator(cinematicEase).withLayer()
            .withEndAction {
                focusMainApps()
                handler.postDelayed({ refreshFeeds() }, 1000L)
            }.start()
    }

    private fun revealDashboardImmediatelyHidden() {
        activeCinematicFlow = 0
        whiteParticles.setAnimating(false)
        AmbientSoundPlayer.fadeOutAndStop()
        cinematicOverlay.visibility = View.GONE
        dashboardRoot.visibility = View.VISIBLE
        dashboardRoot.alpha = 1f
    }

    private fun cancelCinematicTimers() {
        handler.removeCallbacks(autoDismissCinematicRunnable)
    }

    // ==================== APPS & FEEDS ====================
    private fun updateFocusedTitle(newTitle: String) {
        if (tvSelectedApp.text.toString() == newTitle) return
        tvSelectedApp.animate().cancel()
        tvSelectedApp.animate().alpha(0f).setDuration(110L).withEndAction {
            tvSelectedApp.text = newTitle
            tvSelectedApp.animate().alpha(1f).setDuration(190L).start()
        }.start()
    }

    private fun getAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }
    }

    private fun getAppEmblemDrawable(pkg: String): Drawable? {
        if (pkg == "com.netflix.ninja") return getDrawable(R.drawable.ic_netflix_minimal)
        return try { packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
    }

    private fun getCrispVectorBanner(pkg: String): Drawable? {
        val resId = when (pkg) {
            "com.google.android.youtube.tv" -> R.drawable.banner_youtube
            "com.netflix.ninja" -> R.drawable.banner_netflix
            "com.spotify.tv.android" -> R.drawable.banner_spotify
            "com.amazon.amazonvideo.livingroom" -> R.drawable.banner_prime
            "com.wbd.stream" -> R.drawable.banner_max
            "com.google.android.youtube.tvmusic" -> R.drawable.banner_ytmusic
            "com.android.vending" -> R.drawable.banner_playstore
            "com.android.tv.settings" -> R.drawable.banner_settings
            else -> 0
        }
        return if (resId != 0) getDrawable(resId) else null
    }

    private fun paletteForPackage(pkg: String, fallbackDark: Int): AmbientPalette {
        return when (pkg) {
            "com.google.android.youtube.tv" -> AmbientPalette(Color.parseColor("#6E131B"), Color.parseColor("#2A0C14"))
            "com.netflix.ninja" -> AmbientPalette(Color.parseColor("#7D0B12"), Color.parseColor("#21060B"))
            "com.spotify.tv.android" -> AmbientPalette(Color.parseColor("#0F4F2E"), Color.parseColor("#0A2418"))
            "com.amazon.amazonvideo.livingroom" -> AmbientPalette(Color.parseColor("#0D426B"), Color.parseColor("#091C33"))
            "com.wbd.stream" -> AmbientPalette(Color.parseColor("#232066"), Color.parseColor("#111033"))
            "com.google.android.youtube.tvmusic" -> AmbientPalette(Color.parseColor("#5E1224"), Color.parseColor("#240A14"))
            "com.android.vending" -> AmbientPalette(Color.parseColor("#11464D"), Color.parseColor("#0D2130"))
            else -> AmbientPalette(fallbackDark, Color.parseColor("#0E1018"))
        }
    }

    private fun buildFeaturedApps(): List<AppEntry> {
        val pm = packageManager
        val leanbackIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) }
        val resolved = pm.queryIntentActivities(leanbackIntent, 0)
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<AppEntry>()

        // Prioritize popular streaming apps if installed
        val priorityOrder = listOf(
            "com.google.android.youtube.tv",
            "com.netflix.ninja",
            "com.spotify.tv.android",
            "com.amazon.amazonvideo.livingroom",
            "com.wbd.stream",
            "com.disney.disneyplus",
            "com.google.android.youtube.tvmusic",
            "com.android.vending"
        )
        for (pkg in priorityOrder) {
            try {
                val info = pm.getApplicationInfo(pkg, 0)
                if (info.enabled && seen.add(pkg)) {
                    result.add(buildAppEntry(pm, pkg, pm.getApplicationLabel(info).toString()))
                }
            } catch (_: Exception) {}
        }

        // Fill remaining installed TV apps up to 10 featured cards
        for (ri in resolved) {
            if (result.size >= 10) break
            val pkg = ri.activityInfo.packageName
            if (pkg == packageName || !seen.add(pkg)) continue
            result.add(buildAppEntry(pm, pkg, ri.loadLabel(pm)?.toString() ?: pkg))
        }

        result.add(
            AppEntry(
                label = getString(R.string.label_preferences),
                packageName = "",
                banner = getDrawable(R.drawable.banner_prefs),
                fallbackIcon = null,
                darkSurfaceColor = Color.parseColor("#1A202E"),
                palette = AmbientPalette(Color.parseColor("#1F2A40"), Color.parseColor("#0F131D")),
                isSpecialAction = "PREFS"
            )
        )
        result.add(
            AppEntry(
                label = getString(R.string.label_all_apps),
                packageName = "",
                banner = getDrawable(R.drawable.banner_all_apps),
                fallbackIcon = null,
                darkSurfaceColor = Color.parseColor("#181D29"),
                palette = AmbientPalette(Color.parseColor("#1E2538"), Color.parseColor("#0E111B")),
                isSpecialAction = "ALL_APPS"
            )
        )
        result.add(buildAppEntry(pm, "com.android.tv.settings", getString(R.string.label_settings), "SETTINGS"))
        return result
    }

    private fun buildAppEntry(pm: PackageManager, pkg: String, label: String, specialAction: String? = null): AppEntry {
        val crispVector = getCrispVectorBanner(pkg)
        val rawBanner = crispVector ?: loadHighResBanner(pm, pkg)
        val useBanner = when {
            crispVector != null -> crispVector
            rawBanner != null && rawBanner.intrinsicWidth >= 400 -> rawBanner
            else -> null
        }
        val icon = if (useBanner == null) loadHighResIcon(pm, pkg) else null
        val darkSurface = SquircleMath.extractDominantDarkColor(useBanner ?: icon)
        return AppEntry(label, pkg, useBanner, icon, darkSurface, paletteForPackage(pkg, darkSurface), specialAction)
    }

    private fun loadHighResBanner(pm: PackageManager, pkg: String): Drawable? {
        try {
            val appInfo = pm.getApplicationInfo(pkg, 0)
            if (appInfo.banner != 0) {
                return pm.getResourcesForApplication(appInfo)
                    .getDrawableForDensity(appInfo.banner, DisplayMetrics.DENSITY_XXXHIGH, null)
            }
        } catch (_: Exception) {}
        return try { pm.getApplicationBanner(pkg) } catch (_: Exception) { null }
    }

    private fun loadHighResIcon(pm: PackageManager, pkg: String): Drawable? {
        try {
            val appInfo = pm.getApplicationInfo(pkg, 0)
            if (appInfo.icon != 0) {
                return pm.getResourcesForApplication(appInfo)
                    .getDrawableForDensity(appInfo.icon, DisplayMetrics.DENSITY_XXXHIGH, null)
            }
        } catch (_: Exception) {}
        return try { pm.getApplicationIcon(pkg) } catch (_: Exception) { null }
    }

    private fun refreshFeeds() {
        val channels = prefs.getTrackedChannels()
        if (channels.isEmpty()) {
            secondScreenSection.visibility = View.GONE
            return
        }
        YouTubeFeedManager.fetchLatestVideos(channels) { videos ->
            handler.post {
                if (videos.isNotEmpty()) {
                    prefs.saveCachedVideos(videos)
                    applyVideoList(videos)
                }
            }
        }
    }

    private fun applyVideoList(videos: List<YouTubeVideo>) {
        cachedVideos = videos
        secondScreenSection.visibility = View.VISIBLE
        rvVideos.adapter = VideoBannerAdapter(
            items = videos,
            isWatched = { id -> prefs.isVideoWatched(id) },
            watchedLabel = getString(R.string.watched),
            unwatchedLabel = getString(R.string.unwatched),
            onFocused = { ambientBg.transitionToPalette(Color.parseColor("#4A141E"), Color.parseColor("#131522")) },
            onClick = { video ->
                prefs.markVideoWatched(video.videoId)
                rvVideos.adapter?.notifyDataSetChanged()
                openYouTubeVideo(video.videoId)
            }
        )
    }

    private fun showAllAppsOverlay() {
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) }
        val mobileIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val seen = LinkedHashSet<String>()
        val entries = mutableListOf<AppEntry>()
        for (ri in pm.queryIntentActivities(mainIntent, 0) + pm.queryIntentActivities(mobileIntent, 0)) {
            val pkg = ri.activityInfo.packageName
            if (pkg == packageName || !seen.add(pkg)) continue
            entries.add(buildAppEntry(pm, pkg, ri.loadLabel(pm)?.toString() ?: pkg))
        }
        entries.sortBy { it.label.lowercase(Locale.getDefault()) }

        rvAllApps.adapter = BannerAppAdapter(
            items = entries,
            onFocused = { e -> ambientBg.transitionToPalette(e.palette.primary, e.palette.secondary) },
            onClick = { e -> allAppsOverlay.visibility = View.GONE; launchPackage(e.packageName) }
        )
        allAppsOverlay.visibility = View.VISIBLE
        rvAllApps.post { rvAllApps.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() ?: btnCloseAllApps.requestFocus() }
    }

    private fun focusMainApps() {
        rvApps.post { rvApps.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
    }

    private fun openYouTubeVideo(videoId: String) {
        prefs.markVideoWatched(videoId)
        habits.recordAppLaunch("com.google.android.youtube.tv")
        lastLaunchedPackage = "com.google.android.youtube.tv"
        val uri = Uri.parse("https://www.youtube.com/watch?v=$videoId")
        val tvIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.youtube.tv")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { startActivity(tvIntent) } catch (_: Exception) {
            try { startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        }
    }

    private fun launchPackage(pkg: String) {
        if (pkg.isBlank()) return
        habits.recordAppLaunch(pkg)
        lastLaunchedPackage = pkg
        val intent = packageManager.getLeanbackLaunchIntentForPackage(pkg)
            ?: packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { startActivity(intent) } catch (_: Exception) { lastLaunchedPackage = null }
        }
    }

    private fun openSystemSettings() {
        try { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) { launchPackage("com.android.tv.settings") }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (activeCinematicFlow != 0 && event.action == KeyEvent.ACTION_DOWN) {
            handler.removeCallbacks(autoDismissCinematicRunnable)
            handler.postDelayed(autoDismissCinematicRunnable, 45_000L)
        }
        if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN && activeCinematicFlow == 0) {
            if (prefsOverlay.visibility == View.VISIBLE) { prefsOverlay.visibility = View.GONE; focusMainApps() }
            else showPrefsOverlay()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            when {
                activeCinematicFlow != 0 -> { AmbientSoundPlayer.playBackCue(); revealDashboardSmoothly(); return true }
                prefsOverlay.visibility == View.VISIBLE -> { AmbientSoundPlayer.playBackCue(); prefsOverlay.visibility = View.GONE; focusMainApps(); return true }
                allAppsOverlay.visibility == View.VISIBLE -> { AmbientSoundPlayer.playBackCue(); allAppsOverlay.visibility = View.GONE; focusMainApps(); return true }
                else -> return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val SPRING_DAMPING = 0.92f
        private const val SPRING_STIFFNESS = 220f

        fun attachBannerCardFocus(card: SquircleBannerCardView, onFocused: (() -> Unit)? = null) {
            card.scaleX = 1.0f; card.scaleY = 1.0f; card.alpha = 0.70f; card.elevation = 0f
            card.setOnFocusChangeListener { v, hasFocus ->
                val targetScale = if (hasFocus) 1.12f else 1.0f
                SpringAnimation(v, DynamicAnimation.SCALE_X, targetScale).apply {
                    spring.dampingRatio = SPRING_DAMPING; spring.stiffness = SPRING_STIFFNESS
                }.start()
                SpringAnimation(v, DynamicAnimation.SCALE_Y, targetScale).apply {
                    spring.dampingRatio = SPRING_DAMPING; spring.stiffness = SPRING_STIFFNESS
                }.start()
                val targetElev = if (hasFocus) 36f * v.resources.displayMetrics.density else 0f
                v.animate().alpha(if (hasFocus) 1.0f else 0.70f).translationZ(targetElev).setDuration(320L).start()
                card.setSpecularStrength(if (hasFocus) 1.0f else 0.0f)
                if (hasFocus) { AmbientSoundPlayer.playNavMove(); onFocused?.invoke() }
            }
        }

        fun attachCapsuleFocus(btn: TextView) {
            btn.scaleX = 1.0f; btn.scaleY = 1.0f; btn.alpha = 0.85f
            btn.setOnFocusChangeListener { v, hasFocus ->
                val target = if (hasFocus) 1.07f else 1.0f
                SpringAnimation(v, DynamicAnimation.SCALE_X, target).apply {
                    spring.dampingRatio = SPRING_DAMPING; spring.stiffness = SPRING_STIFFNESS
                }.start()
                SpringAnimation(v, DynamicAnimation.SCALE_Y, target).apply {
                    spring.dampingRatio = SPRING_DAMPING; spring.stiffness = SPRING_STIFFNESS
                }.start()
                v.animate().alpha(if (hasFocus) 1.0f else 0.85f).setDuration(260L).start()
                btn.setTextColor(if (hasFocus) Color.parseColor("#0A0A0D") else Color.parseColor("#E6FFFFFF"))
                if (hasFocus) AmbientSoundPlayer.playNavMove()
            }
        }
    }

    private class BannerAppAdapter(
        private val items: List<AppEntry>,
        private val onFocused: (AppEntry) -> Unit,
        private val onClick: (AppEntry) -> Unit
    ) : RecyclerView.Adapter<BannerAppAdapter.VH>() {
        class VH(v: View) : RecyclerView.ViewHolder(v) { val card: SquircleBannerCardView = v.findViewById(R.id.bannerCard) }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_app_card, parent, false))
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            if (item.banner != null) holder.card.setBannerDrawable(item.banner)
            else holder.card.setIconOnDarkSurface(item.fallbackIcon, item.darkSurfaceColor)
            attachBannerCardFocus(holder.card) { onFocused(item) }
            holder.card.setOnClickListener { onClick(item) }
        }
        override fun getItemCount() = items.size
    }

    private class VideoBannerAdapter(
        private val items: List<YouTubeVideo>,
        private val isWatched: (String) -> Boolean,
        private val watchedLabel: String,
        private val unwatchedLabel: String,
        private val onFocused: (YouTubeVideo) -> Unit,
        private val onClick: (YouTubeVideo) -> Unit
    ) : RecyclerView.Adapter<VideoBannerAdapter.VH>() {
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val card: SquircleBannerCardView = v.findViewById(R.id.videoBannerCard)
            val title: TextView = v.findViewById(R.id.tvVideoTitle)
            val meta: TextView = v.findViewById(R.id.tvVideoMeta)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_video_card, parent, false))
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            val state = if (isWatched(item.videoId)) watchedLabel else unwatchedLabel
            holder.meta.text = if (item.relativeTime.isNotBlank()) "${item.relativeTime}  ·  $state" else state
            ImageLoader.loadIntoBannerCard(item.thumbnailUrl, holder.card)
            attachBannerCardFocus(holder.card) { onFocused(item) }
            holder.card.setOnClickListener { onClick(item) }
        }
        override fun getItemCount() = items.size
    }

    private class NightVideoRevealAdapter(
        private val items: List<YouTubeVideo>,
        private val ease: PathInterpolator,
        private val soundHandler: Handler,
        private val onClick: (YouTubeVideo) -> Unit
    ) : RecyclerView.Adapter<NightVideoRevealAdapter.VH>() {
        private val animatedPositions = HashSet<Int>()
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val card: SquircleBannerCardView = v.findViewById(R.id.nightVideoCard)
            val title: TextView = v.findViewById(R.id.tvNightVideoTitle)
            val channel: TextView = v.findViewById(R.id.tvNightChannelName)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_night_channel, parent, false))
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            holder.channel.text = if (item.relativeTime.isNotBlank()) "${item.channelName}  ·  ${item.relativeTime}" else item.channelName
            ImageLoader.loadIntoBannerCard(item.thumbnailUrl, holder.card)
            attachBannerCardFocus(holder.card)
            holder.card.setOnClickListener { onClick(item) }
            if (animatedPositions.add(position)) {
                val delay = position * 220L
                val root = holder.itemView
                root.alpha = 0f; root.scaleX = 0.92f; root.scaleY = 0.92f
                root.translationY = 20f * root.resources.displayMetrics.density
                soundHandler.postDelayed({ AmbientSoundPlayer.playCardRevealTick(position) }, delay)
                root.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setStartDelay(delay).setDuration(460L).setInterpolator(ease).withLayer().start()
            }
        }
        override fun getItemCount() = items.size
    }
}
