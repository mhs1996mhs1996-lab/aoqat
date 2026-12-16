package com.aoqat.calendar

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream


object IqamaPersistentNotification {
    const val CHANNEL_ID = "iqama_persistent_v122"
    const val NOTIFICATION_ID = 45221
    private const val REQUEST_SWITCH = 45222
    private const val REQUEST_HIDE = 45223
    private var dispatchLock: android.os.PowerManager.WakeLock? = null

    @Synchronized fun releaseDispatchLock() {
        if (dispatchLock?.isHeld == true) dispatchLock?.release()
        dispatchLock = null
    }

    fun ensureChannel(context: android.content.Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(CHANNEL_ID, "إشعار الإقامة", NotificationManager.IMPORTANCE_LOW).apply {
            description = "إشعار ثابت للوقت المتبقي أو المنقضي على الإقامة"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    // Only native prayer alarms may start a cycle. WebView text is never a clock source.
    fun startCycle(context: android.content.Context, prayerAt: Long, prayerId: String) {
        if(FridaySchedule.suppress(context,prayerId,prayerAt))return
        val age = System.currentTimeMillis() - prayerAt
        if (!IqamaNativeScheduler.enabled(context) || prayerId.isBlank() || age < 0) return
        if (age >= IqamaNativeScheduler.durations(context, prayerId).totalMs) {
            val state = context.getSharedPreferences("iqama_service_state", android.content.Context.MODE_PRIVATE)
            if (state.getLong("prayerAt", 0L) == prayerAt) hide(context)
            return
        }
        ensureChannel(context)
        val intent = Intent(context, IqamaNotificationService::class.java)
            .setAction("START_CYCLE").putExtra("prayerAt", prayerAt).putExtra("prayerId", prayerId)
        synchronized(this) {
            releaseDispatchLock()
            val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
            dispatchLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "aoqat:iqamaDispatch")
                .apply { setReferenceCounted(false); acquire(15_000L) }
        }
        try { context.startForegroundService(intent) }
        catch (e: Exception) { releaseDispatchLock();android.util.Log.e("IqamaCycle", "Cannot start notification service", e) }
    }

    fun scheduleBoundary(context: android.content.Context, prayerAt: Long, deadline: Long, finish: Boolean) {
        val am = context.getSystemService(android.content.Context.ALARM_SERVICE) as AlarmManager
        val action = if (finish) "EXPIRE" else "PHASE_BOUNDARY"
        val request = if (finish) REQUEST_HIDE else REQUEST_SWITCH
        val intent = Intent(context, IqamaNotificationReceiver::class.java)
            .setAction(action).putExtra("prayerAt", prayerAt)
        val pi = PendingIntent.getBroadcast(context, request, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, pi)
        } else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, pi)
    }

    fun hide(context: android.content.Context) {
        context.getSharedPreferences("iqama_service_state", android.content.Context.MODE_PRIVATE).edit().putBoolean("active", false).apply()
        context.stopService(Intent(context, IqamaNotificationService::class.java))
        val manager = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(NOTIFICATION_ID)
        if(LockScreenPrayer.enabled(context))LockScreenPrayer.showNow(context)
        // Keep the home-screen iqama card in sync when the native cycle ends.
        runCatching { PrayerWidget.update(context) }
        val am = context.getSystemService(android.content.Context.ALARM_SERVICE) as AlarmManager
        listOf("SWITCH" to REQUEST_SWITCH, "HIDE" to REQUEST_HIDE, "EXPIRE" to REQUEST_HIDE, "PHASE_BOUNDARY" to REQUEST_SWITCH).forEach { (action, request) ->
            val pi = PendingIntent.getBroadcast(context, request, Intent(context, IqamaNotificationReceiver::class.java).setAction(action), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (pi != null) am.cancel(pi)
        }
    }
}

class IqamaNotificationService : android.app.Service() {
    private var prayerAt = 0L
    private var prayerId = ""
    private var startRealtime = 0L
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("iqama_service_state", MODE_PRIVATE) }
    private var publishedPhase: IqamaCycle.Phase? = null
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent?) { reconcile(force = true) }
    }
    private val boundary = Runnable { reconcile() }

    override fun onCreate() {
        super.onCreate()
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(screenReceiver, filter)
    }

    // SystemUI ticks its Chronometers locally. The app only publishes phase changes
    // or reattaches a surface, avoiding per-second notify() throttling/cached text.
    private fun reconcile(force: Boolean = false) {
        if (prayerAt <= 0L) return
        val display = IqamaCycle.display(startRealtime, android.os.SystemClock.elapsedRealtime(), IqamaNativeScheduler.durations(this, prayerId))
        if (FridaySchedule.suppress(this,prayerId,prayerAt) || !IqamaNativeScheduler.enabled(this) || display == null) {
            finishCycle(); return
        }
        if (display.phase == IqamaCycle.Phase.ELAPSED && publishedPhase != IqamaCycle.Phase.ELAPSED)
            AfterIqamaQuiet.onCountdownZero(this, prayerAt)
        if (force || publishedPhase != display.phase) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(IqamaPersistentNotification.NOTIFICATION_ID, buildNotification(display))
            publishedPhase = display.phase
            if(LockScreenPrayer.enabled(this))LockScreenPrayer.showNow(this)
            // Existing native boundary is the only source of the widget phase update.
            runCatching { PrayerWidget.update(this) }
        }
        handler.removeCallbacks(boundary)
        handler.postDelayed(boundary, (display.nextBoundary - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L))
    }


    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incoming = if (intent?.action == "START_CYCLE") intent.getLongExtra("prayerAt", 0L)
            else prefs.getLong("prayerAt", 0L)
        prayerId = if (intent?.action == "START_CYCLE") intent.getStringExtra("prayerId") ?: ""
            else prefs.getString("prayerId", "") ?: ""
        val boot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        // Preserve the monotonic anchor across duplicate alarms and process restarts.
        if (incoming != prayerAt || startRealtime == 0L) {
            prayerAt = incoming
            val storedStart = prefs.getLong("startRealtime", 0L)
            val sameCycle = prefs.getLong("prayerAt", 0L) == prayerAt &&
                prefs.getInt("boot", -2) == boot && boot >= 0 && prefs.contains("startRealtime") && storedStart <= android.os.SystemClock.elapsedRealtime()
            startRealtime = if (sameCycle) storedStart else
                android.os.SystemClock.elapsedRealtime() - (System.currentTimeMillis() - prayerAt)
        }
        val nowRealtime = android.os.SystemClock.elapsedRealtime()
        val durations = IqamaNativeScheduler.durations(this, prayerId)
        val display = IqamaCycle.display(startRealtime, nowRealtime, durations)
        if (prayerAt <= 0L || prayerId.isBlank() || !IqamaNativeScheduler.enabled(this) ||
            display == null) {
            finishCycle(); return START_NOT_STICKY
        }
        prefs.edit().putBoolean("active", true).putLong("prayerAt", prayerAt)
            .putString("prayerId", prayerId)
            .putLong("startRealtime", startRealtime).putInt("boot", boot).commit()
        // If the service was restarted after the exact zero point, reconcile
        // the same saved countdown instead of waiting until the app is opened.
        if (display.phase == IqamaCycle.Phase.ELAPSED)
            AfterIqamaQuiet.onCountdownZero(this, prayerAt)
        IqamaPersistentNotification.ensureChannel(this)
        startForeground(IqamaPersistentNotification.NOTIFICATION_ID, buildNotification(display))
        publishedPhase = display.phase
        if(LockScreenPrayer.enabled(this))LockScreenPrayer.showNow(this)
        runCatching { PrayerWidget.update(this) }
        val remaining = (durations.totalMs - (nowRealtime - startRealtime)).coerceAtLeast(1L)
        if (wakeLock?.isHeld == true) wakeLock?.release()
        run {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "aoqat:iqamaCycle")
                .apply { setReferenceCounted(false); acquire(remaining + 5000L) }
        }
        IqamaPersistentNotification.releaseDispatchLock()
        if (display.countDown) IqamaPersistentNotification.scheduleBoundary(this, prayerAt, startRealtime + durations.beforeMs, finish = false)
        IqamaPersistentNotification.scheduleBoundary(this, prayerAt, startRealtime + durations.totalMs, finish = true)
        reconcile()
        return START_STICKY
    }

    private fun buildNotification(display: IqamaCycle.Display): android.app.Notification =
        IqamaNotificationRenderer.build(this, display)

    private fun finishCycle() {
        AfterIqamaQuiet.onCountdownComplete(this,prayerAt)
        IqamaPersistentNotification.releaseDispatchLock()
        handler.removeCallbacks(boundary)
        IqamaPersistentNotification.hide(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() {
        handler.removeCallbacks(boundary)
        IqamaPersistentNotification.releaseDispatchLock()
        unregisterReceiver(screenReceiver)
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

object IqamaNotificationRenderer {
    fun build(context: android.content.Context, display: IqamaCycle.Display, customTitle: String? = null): android.app.Notification {
        val title = customTitle ?: if (display.phase == IqamaCycle.Phase.ELAPSED) "مضى على الإقامة" else "باقي على الإقامة"
        val open = PendingIntent.getActivity(context, 45220, Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val view = android.widget.RemoteViews(context.packageName, R.layout.notification_iqama)
        val appearance = IqamaAppearance.colors(context)
        // Color the system notification card, never paint a rectangle inside it.
        view.setInt(R.id.iqama_root, "setBackgroundColor", Color.TRANSPARENT)
        view.setTextColor(R.id.iqama_state, appearance.second)
        view.setTextColor(R.id.iqama_chronometer, appearance.second)
        view.setTextViewText(R.id.iqama_state, title)
        view.setChronometerCountDown(R.id.iqama_chronometer, display.countDown)
        view.setChronometer(R.id.iqama_chronometer, display.baseRealtime, null, true)
        if (BuildConfig.OWNER_PILOT_ENABLED) {
            view.setViewVisibility(R.id.iqama_state_icon,android.view.View.VISIBLE)
            view.setImageViewResource(R.id.iqama_state_icon,
                if(display.countDown)R.drawable.pilot_notify_exact_wait
                else R.drawable.pilot_notify_exact_elapsed)
        } else view.setViewVisibility(R.id.iqama_state_icon,android.view.View.GONE)
        fun builder() = NotificationCompat.Builder(context, IqamaPersistentNotification.CHANNEL_ID)
            .setSmallIcon(if(BuildConfig.OWNER_PILOT_ENABLED)PilotNotificationIcons.smallAppMarker() else android.R.drawable.ic_lock_idle_alarm)
            .setCustomContentView(view).setCustomBigContentView(view).setCustomHeadsUpContentView(view)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setColor(if (appearance.first == Color.TRANSPARENT) Color.rgb(23,55,71) else appearance.first)
            .setColorized(IqamaAppearance.mode(context) != "transparent")
            .setContentTitle(title).setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW).setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true).setAutoCancel(false).setOnlyAlertOnce(true).setSilent(true).setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        // Explicit public version: lock-screen hosts receive the same running clock,
        // never a separately formatted/cached numeric fallback.
        val n = builder().setPublicVersion(builder().build()).build()
        n.flags = n.flags or android.app.Notification.FLAG_ONGOING_EVENT or
            android.app.Notification.FLAG_NO_CLEAR or android.app.Notification.FLAG_FOREGROUND_SERVICE
        return n
    }
}

class IqamaNotificationReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context, intent: Intent?) {
        when (intent?.action) {
            "REFRESH" -> {
                IqamaNativeScheduler.scheduleCached(context)
                val pending = goAsync()
                Thread { try { IqamaNativeScheduler.refresh(context) } finally { pending.finish() } }.start()
            }
            "NATIVE_START" -> {
                val id = intent.getStringExtra("prayerId") ?: ""
                if (id.isNotBlank()) IqamaPersistentNotification.startCycle(context, intent.getLongExtra("prayerAt", 0L), id)
                IqamaNativeScheduler.scheduleCached(context, recoverActive = false)
            }
            "PHASE_BOUNDARY", "EXPIRE" -> {
                // The lock-screen companion reacts immediately, even if the
                // existing foreground service's boundary delivery is delayed.
                if(LockScreenPrayer.enabled(context))LockScreenPrayer.showNow(context)
                val prefs = context.getSharedPreferences("iqama_service_state", android.content.Context.MODE_PRIVATE)
                if (prefs.getBoolean("active", false) && prefs.getLong("prayerAt", 0L) == intent.getLongExtra("prayerAt", -1L)) {
                    // Independent real-time countdown boundary backs up the
                    // dedicated after-iqama silent alarm on sleeping phones.
                    if (intent.action == "PHASE_BOUNDARY")
                        AfterIqamaQuiet.onCountdownZero(context, prefs.getLong("prayerAt", 0L))
                    if (intent.action == "EXPIRE")
                        AfterIqamaQuiet.onCountdownComplete(context, prefs.getLong("prayerAt", 0L))
                    // Reconcile from the persisted anchor, including a late delivery.
                    // Do not reset the zero point at the time the alarm is received.
                    val service = Intent(context, IqamaNotificationService::class.java).setAction("RECONCILE")
                    try { context.startForegroundService(service) }
                    catch (e: Exception) {
                        android.util.Log.e("IqamaCycle", "Cannot reconcile phase", e)
                        if (intent.action == "EXPIRE") IqamaPersistentNotification.hide(context)
                    }
                }
            }
            // Old phase alarms must never restart or stop a new cycle after upgrading.
            "SWITCH", "HIDE" -> Unit
        }
    }
}

class MainActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base.createConfigurationContext(DisplayColorPolicy.light(base.resources.configuration)))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(DisplayColorPolicy.light(newConfig))
        if (::webView.isInitialized) {
            protectDisplayColors()
            webView.invalidate()
        }
    }

    private fun protectDisplayColors() {
        if (Build.VERSION.SDK_INT >= 29) {
            window.decorView.isForceDarkAllowed = false
            webView.isForceDarkAllowed = false
            @Suppress("DEPRECATION")
            webView.settings.forceDark = WebSettings.FORCE_DARK_OFF
        }
        if (Build.VERSION.SDK_INT >= 33) webView.settings.isAlgorithmicDarkeningAllowed = false
    }


    private lateinit var startupScreen: StartupScreen
    private lateinit var startupContainer: android.widget.FrameLayout
    private var startupDismissRequested = false

    private var firstResume = true
    // Owner-only: while the pilot app remains open, keep checking for signed
    // OTA updates at the existing 5-minute limit. Production is unaffected.
    private val ownerPilotOtaHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ownerPilotOtaPoll = object : Runnable {
        override fun run() {
            if (!BuildConfig.OWNER_PILOT_ENABLED || isFinishing || isDestroyed) return
            if (::webUpdates.isInitialized) webUpdates.check()
            ownerPilotOtaHandler.postDelayed(this, WebUpdates.MIN_CHECK_INTERVAL_MS)
        }
    }
    private lateinit var webView: WebView
    private var capturingLegacyWebStorage = false
    private lateinit var localWebContent: WebLocalContent
    private lateinit var webUpdates: WebUpdates
    private val ADHAN_AUDIO_REQUEST = 812
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.rgb(5, 24, 34)
        window.navigationBarColor = Color.rgb(4, 18, 26)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(true)
        }

        startupContainer = android.widget.FrameLayout(this)
        startupScreen = StartupScreen(this)
        startupContainer.addView(startupScreen)
        setContentView(startupContainer)
        // Let the local launch surface paint before WebView construction.
        android.view.Choreographer.getInstance().postFrameCallback {
            startupContainer.post { if (!isFinishing && !isDestroyed) initializeWebView() }
        }
    }

    private fun initializeWebView() {
        webView = WebView(this).apply {
            if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
            setBackgroundColor(Color.rgb(5, 24, 34))
        }
        startupContainer.addView(webView, 0, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        // The pilot OTA status/actions now live inside the pilot-only settings drawer.
        // Do not add a floating control above the prayer UI.

        if (Build.VERSION.SDK_INT >= 29) window.decorView.isForceDarkAllowed = false
        configureWebView()
        protectDisplayColors()
        // First install shows one explanation and a single guided permission action.
        // Do not launch several independent Android settings pages during startup.
        if (!AdhanPlaybackService.running) AdhanPlaybackService.restoreVolume(this)
        AdhanPlaybackService.restoreRingerIfExpired(this)
        if (LockScreenPrayer.enabled(this) && LockScreenPrayer.notificationsAllowed(this))
            LockScreenPrayer.showNow(this)
        else if (NextPrayerService.wanted(this)) NextPrayerService.start(this)
        if (AdhanSchedule.enabled(this)) requestIqamaBackgroundAccessIfNeeded(forAdhan = true)
        else if (IqamaNativeScheduler.enabled(this)) requestIqamaBackgroundAccessIfNeeded()

        // The asset HTTPS origin is interceptable, unlike Android's special file:///android_asset/ path.
        webView.loadUrl(localWebContent.initialUrl())
        webView.postDelayed({showFirstInstallPermissionGuide()},2200L)
        PrayerStartup.refresh(this)
        restoreIqamaServiceIfActive()

        // Android-only startup assistance. We do not modify the original web project.
        listOf(250L, 700L, 1400L, 2500L, 4500L).forEach { delay ->
            webView.postDelayed({
                if (!isFinishing && ::webView.isInitialized) {
                    applyAndroidCompatibilityFixes(webView)
                }
            }, delay)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent);setIntent(intent)
        if(::webView.isInitialized)webView.evaluateJavascript("window.aoqatRefreshNativeReminders?.()",null)
    }

    override fun onResume() {
        super.onResume()
        // Recheck at each foreground entry, subject to the five-minute throttle.
        if (::webUpdates.isInitialized) webUpdates.check()
        if (BuildConfig.OWNER_PILOT_ENABLED) {
            PilotCloud.maybeSend(this)
            NativeDeltaFeed.check(this)
            window.decorView.postDelayed({if(!isFinishing&&!isDestroyed&&hasWindowFocus())NativeUpdateReports.maybeAsk(this)},1800L)
            ownerPilotOtaHandler.removeCallbacks(ownerPilotOtaPoll)
            ownerPilotOtaHandler.postDelayed(ownerPilotOtaPoll, WebUpdates.MIN_CHECK_INTERVAL_MS)
        }
        if(::webView.isInitialized)webView.evaluateJavascript("window.aoqatRefreshNativeReminders?.()",null)
        if (::webView.isInitialized) { protectDisplayColors(); webView.evaluateJavascript("window.aoqatRefreshNativePrayerRows?.()", null) }
        if (!PrayerAlarmAudio.running) PrayerAlarmAudio.restore(this)
        if(::webView.isInitialized)webView.evaluateJavascript("window.aoqatPrayerNotificationNativeSettings?.("+PrayerNotifications.settings(this).toString()+")",null)
        if(::webView.isInitialized)webView.evaluateJavascript("window.aoqatPrayerAlarmNativeSettings?.("+PrayerAlarm.settings(this).toString()+")",null)
        if(firstResume)firstResume=false else PrayerStartup.refresh(this)
        if (!AdhanPlaybackService.running) AdhanPlaybackService.restoreVolume(this)
        AdhanPlaybackService.restoreRingerIfExpired(this)
        PrayerAudioDnd.recover(this)
        if (LockScreenPrayer.enabled(this) && LockScreenPrayer.notificationsAllowed(this))
            LockScreenPrayer.showNow(this)
        else if (NextPrayerService.wanted(this)) NextPrayerService.start(this)
        if (::webView.isInitialized) {
            webView.postDelayed({ applyAndroidCompatibilityFixes(webView) }, 250L)
        }
    }

    private fun requestExactAlarmAccessIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = getSystemService(ALARM_SERVICE) as AlarmManager
            if (!am.canScheduleExactAlarms()) {
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName")))
                } catch (_: Exception) {}
            }
        }
    }

    private fun requestIqamaBackgroundAccessIfNeeded(force: Boolean = false, forAdhan: Boolean = false) {
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        val asked = getSharedPreferences("iqama_schedule", MODE_PRIVATE)
        val key = if (forAdhan) "adhanBackgroundAccessRequestedV126" else "backgroundAccessRequestedV125"
        if (!force && asked.getBoolean(key, false)) return
        asked.edit().putBoolean(key, true).apply()
        try {
            Toast.makeText(this, if (forAdhan) "اسمح بالعمل في الخلفية حتى يعمل الأذان بدون فتح البرنامج" else "اسمح بالعمل في الخلفية حتى يظهر إشعار الإقامة بدون فتح البرنامج", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) { android.util.Log.w("IqamaCycle", "Cannot open background access settings", e) }
    }

    private fun restoreIqamaServiceIfActive() {
        val prefs = getSharedPreferences("iqama_service_state", MODE_PRIVATE)
        if (!prefs.getBoolean("active", false)) return
        val prayerAt = prefs.getLong("prayerAt", 0L)
        if (prayerAt <= 0L) { IqamaPersistentNotification.hide(this); return }
        val id = prefs.getString("prayerId", "") ?: ""
        if (id.isBlank()) IqamaPersistentNotification.hide(this)
        else IqamaPersistentNotification.startCycle(this, prayerAt, id)
    }

    private fun configureWebView() {
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            @Suppress("DEPRECATION")
            // Old file:///android_asset/ is retained for one-time migration.
            // Do not grant it access to the network or arbitrary file origins.
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            cacheMode = WebSettings.LOAD_DEFAULT
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = false
            mediaPlaybackRequiresUserGesture = false
            // Keep the prayer designs in their authored colors even when the phone uses dark mode.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                isAlgorithmicDarkeningAllowed = false
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                forceDark = WebSettings.FORCE_DARK_OFF
            }
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidNative")

        val mushafStore = MushafAssetStore(this)
        webUpdates = WebUpdates(this)
        localWebContent = WebLocalContent(this, webUpdates, mushafStore)
        webUpdates.check()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, phoneBackCallback)
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: android.webkit.WebResourceRequest
            ): Boolean {
                if (!request.isForMainFrame) return false
                val uri = request.url
                // Privileged AndroidNative bridge must never belong to a web page.
                if (WebLocalContent.isAppResource(uri) ||
                    uri.toString() == WebLocalContent.LEGACY_URL) return false
                if (uri.scheme == "https" || uri.scheme == "http") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) { /* never load outside pages into this WebView */ }
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                if (request.method != "GET") return null
                val uri = request.url
                // Refuse remote main frames; JavaScript bridge belongs to local app.
                if (request.isForMainFrame && !WebLocalContent.isAppResource(uri) &&
                    uri.toString() != WebLocalContent.LEGACY_URL) {
                    return android.webkit.WebResourceResponse("text/plain", "UTF-8",
                        java.io.ByteArrayInputStream(ByteArray(0)))
                }
                return localWebContent.response(uri)
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                super.onPageCommitVisible(view, url)
                applyAndroidCompatibilityFixes(view)
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (localWebContent.needsLegacyCapture(url)) {
                    if (!capturingLegacyWebStorage) {
                        capturingLegacyWebStorage = true
                        // Copy the old file-origin localStorage before changing document origin.
                        view.evaluateJavascript("""
                          (function(){try{
                            var values={};
                            for(var i=0;i<localStorage.length;i++){
                              var k=localStorage.key(i);values[k]=localStorage.getItem(k);
                            }
                            return JSON.stringify(values);
                          }catch(e){return null;}})()
                        """.trimIndent()) { snapshot ->
                            if (localWebContent.captureLegacy(snapshot)) {
                                view.loadUrl(WebLocalContent.APP_URL)
                            } else {
                                // Do not discard user preferences if capture failed.
                                capturingLegacyWebStorage = false
                                android.util.Log.w("WebUpdates", "Legacy settings capture unavailable; keep installed page")
                            }
                        }
                    }
                    return
                }
                if (url == WebLocalContent.APP_URL &&
                    localWebContent.initialUrl() != WebLocalContent.APP_URL) {
                    view.evaluateJavascript("localStorage.getItem('${WebLocalContent.MIGRATED_KEY}')") { result ->
                        if (result == "\"1\"") localWebContent.confirmMigration()
                    }
                }
                applyAndroidCompatibilityFixes(view)
                if (BuildConfig.OWNER_PILOT_ENABLED &&
                    (url == WebLocalContent.APP_URL || url == WebLocalContent.LEGACY_URL) &&
                    getSharedPreferences("web_updates_v3_owner_pilot",MODE_PRIVATE).getLong("lastSequence",0L) <= 6L) {
                    // The old signed seq6 HTML/JS can outlive an Android APK upgrade.
                    // Bridge its existing OTA settings icon to the native review page
                    // until a newer signed WEB OTA updates the menu. Never change the
                    // signed OTA resolver, manifest, public key or stored snapshots.
                    view.evaluateJavascript("""
                        (function(){
                          if(window.aoqatNativePilotOtaMenuBridge)return;
                          window.aoqatNativePilotOtaMenuBridge=true;
                          document.addEventListener('click',function(event){
                            var n=event.target;
                            while(n && n!==document){
                              if(n.getAttribute && n.getAttribute('data-drawer')==='ownerPilotOta'){
                                event.preventDefault();
                                event.stopImmediatePropagation();
                                window.AndroidNative.openOwnerPilotOtaAdvanced();
                                return;
                              }
                              n=n.parentNode;
                            }
                          },true);
                        })()
                    """.trimIndent(),null)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback

                val intent = try {
                    fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "image/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                } catch (_: Exception) {
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "image/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                }

                return try {
                    startActivityForResult(intent, FILE_CHOOSER_REQUEST)
                    true
                } catch (_: Exception) {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = null
                    false
                }
            }
        }
    }

    private fun applyAndroidCompatibilityFixes(view: WebView) {
        val js = """
            (function () {
                function makeReady() {
                    if (!document.body || !window.aoqatUIReady) return;
                    document.body.classList.remove('aoqat-booting');
                    document.body.classList.add('aoqat-ready');
                    var app = document.querySelector('.app');
                    var workspace = document.querySelector('.workspace');
                    var sidebar = document.querySelector('.sidebar');
                    if (app) { app.style.visibility = 'visible'; app.style.opacity = '1'; }
                    if (workspace) { workspace.style.visibility = 'visible'; workspace.style.opacity = '1'; }
                    if (sidebar) { sidebar.style.visibility = 'visible'; sidebar.style.opacity = '1'; }
                }

                function nativeStatus() {
                    var status = document.getElementById('serverPushStatus');
                    if (!status) return;
                    var text = '✅ داخل نسخة Android يتم استخدام منبّه Android الأصلي، وليس إشعارات المتصفح.';
                    if (status.textContent !== text) status.textContent = text;
                    if (status.style.color !== 'rgb(131, 226, 173)') status.style.color = '#83e2ad';
                    status.style.borderLeftColor = '#2dbe73';
                }

                function wireNativeAlarm() {
                    if(window.aoqatNativePublishAlarm)return;
                    document.querySelectorAll('button').forEach(function (button) {
                        var text = (button.innerText || '').trim();
                        if (text.indexOf('تنبيه النشر على الهاتف') === -1) return;
                        if (button.dataset.androidNativeAlarm === '1') return;

                        var clean = button.cloneNode(true);
                        clean.dataset.androidNativeAlarm = '1';
                        button.parentNode.replaceChild(clean, button);

                        function draw(enabled) {
                            clean.dataset.androidAlarmEnabled = enabled ? '1' : '0';
                            clean.style.setProperty('background', enabled ? '#12a957' : '#7f9191', 'important');
                            clean.style.setProperty('border-color', enabled ? '#0b8f48' : '#708181', 'important');
                            clean.style.setProperty('color', '#fff', 'important');
                            clean.innerHTML = enabled
                                ? '🔔 تنبيه النشر على الهاتف <span style="margin-inline-start:12px;padding:4px 14px;border-radius:999px;background:rgba(255,255,255,.16)">تشغيل</span>'
                                : '🔔 تنبيه النشر على الهاتف <span style="margin-inline-start:12px;padding:4px 14px;border-radius:999px;background:rgba(255,255,255,.16)">إيقاف</span>';
                        }

                        var enabled = localStorage.getItem('aoqatAndroidPublishAlarmEnabled') === '1';
                        draw(enabled);

                        clean.addEventListener('click', function (event) {
                            event.preventDefault();
                            event.stopPropagation();
                            event.stopImmediatePropagation();
                            var next = clean.dataset.androidAlarmEnabled !== '1';
                            if (next) {
                                if (window.AndroidNative && AndroidNative.enableAlarm) AndroidNative.enableAlarm();
                                localStorage.setItem('aoqatAndroidPublishAlarmEnabled', '1');
                            } else {
                                if (window.AndroidNative && AndroidNative.disableAlarm) AndroidNative.disableAlarm();
                                localStorage.setItem('aoqatAndroidPublishAlarmEnabled', '0');
                            }
                            draw(next);
                            setTimeout(nativeStatus, 50);
                            setTimeout(nativeStatus, 1000);
                        }, true);
                    });
                }

                // Do NOT observe the whole DOM here. A previous MutationObserver reacted
                // to its own status updates and could keep the WebView main thread busy,
                // making the screen visible but untouchable.
                if (!window.__aoqatAndroidPeriodicFix) {
                    window.__aoqatAndroidPeriodicFix = true;
                    var runs = 0;
                    var timer = setInterval(function () {
                        makeReady();
                        wireNativeAlarm();
                        nativeStatus();
                        runs++;
                        if (runs >= 12) clearInterval(timer);
                    }, 500);
                }

                if (!window.__aoqatAndroidAnchorPatched) {
                    window.__aoqatAndroidAnchorPatched = true;
                    var originalClick = HTMLAnchorElement.prototype.click;
                    HTMLAnchorElement.prototype.click = function () {
                        var anchor = this;
                        var href = anchor.href || '';
                        var filename = anchor.download || 'prayer-preview.jpg';

                        if (anchor.download && href.indexOf('blob:') === 0 && window.AndroidNative) {
                            try {
                                fetch(href).then(function (response) { return response.blob(); }).then(function (blob) {
                                    var reader = new FileReader();
                                    reader.onloadend = function () {
                                        try { AndroidNative.saveDataUrl(String(reader.result || ''), filename); } catch (e) {}
                                    };
                                    reader.readAsDataURL(blob);
                                }).catch(function () { originalClick.call(anchor); });
                                return;
                            } catch (e) {}
                        }

                        if (anchor.download && href.indexOf('data:image/') === 0 && window.AndroidNative) {
                            try {
                                AndroidNative.saveDataUrl(href, filename);
                                return;
                            } catch (e) {}
                        }

                        return originalClick.call(anchor);
                    };
                }

                makeReady();
                wireNativeAlarm();
                nativeStatus();
            })();
        """.trimIndent()
        view.evaluateJavascript(js, null)
    }

    private fun dismissStartupWhenPainted() {
        if (startupDismissRequested || !::webView.isInitialized || isDestroyed) return
        startupDismissRequested = true
        // JS readiness alone is insufficient: wait for that layout to reach WebView's compositor.
        webView.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (!isDestroyed) {
                    startupContainer.removeView(startupScreen)
                    webView.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                }
            }
        })
    }

    inner class AndroidBridge {
        // Owner pilot only: expose read-only updater status to the existing
        // settings icon without weakening the original signed WebUpdates receiver.
        @JavascriptInterface fun readOwnerPilotOtaState():String {
            if (!BuildConfig.OWNER_PILOT_ENABLED) return ""
            val prefs=getSharedPreferences("web_updates_v3_owner_pilot",MODE_PRIVATE)
            return org.json.JSONObject()
                .put("lastSequence",prefs.getLong("lastSequence",0L))
                .put("pending",prefs.getString("pending",null)!=null)
                .put("trial",prefs.getString("trial",null)!=null)
                .put("active",prefs.getString("active",null)!=null)
                .put("trialConfirmed",prefs.getBoolean("trialConfirmed",false))
                .toString()
        }
        @JavascriptInterface fun openOwnerPilotOtaAdvanced() {
            if (!BuildConfig.OWNER_PILOT_ENABLED) return
            runOnUiThread { startActivity(Intent(this@MainActivity,OwnerPilotActivity::class.java)) }
        }
        @JavascriptInterface fun reopenOwnerPilotForUpdate() {
            if (!BuildConfig.OWNER_PILOT_ENABLED) return
            runOnUiThread {
                startActivity(Intent(this@MainActivity,MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                })
                finish()
            }
        }
        @JavascriptInterface fun requestPrayerAudioDndPermission(){runOnUiThread{
            val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if(!nm.isNotificationPolicyAccessGranted){
                try { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                catch(e:Exception){android.util.Log.w("PrayerSoundPolicy","Cannot open DND access",e)}
            }
        }}
        @JavascriptInterface fun readPrayerAudioPolicyStatus():String =
            PrayerSoundPolicy.status(this@MainActivity).toString()
        @JavascriptInterface fun configureMonthlyPublishReminder(json:String) {
            CalendarPublishAlarm.configure(this@MainActivity,json)
        }
        @JavascriptInterface fun readScreenWakeEnabled(): Boolean =
            PhoneScreenAlerts.enabled(this@MainActivity)

        @JavascriptInterface fun screenWakeStatus(): String =
            PhoneScreenAlerts.status(this@MainActivity).toString()

        @JavascriptInterface fun configureScreenWake(on: Boolean) {
            PhoneScreenAlerts.setEnabled(this@MainActivity, on)
            if (on) runOnUiThread {
                // Enabling the in-app switch alone cannot grant Android 14+
                // permission to display alarms over the lock screen.
                val manager=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                if(Build.VERSION.SDK_INT>=33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
                    requestNotificationPermissionIfNeeded()
                }else if(Build.VERSION.SDK_INT>=34 && !manager.canUseFullScreenIntent()) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                            Uri.parse("package:$packageName")))
                    }catch(e:Exception){
                        android.util.Log.w("PhoneScreenAlerts","Cannot request full-screen access",e)
                    }
                }
            }
        }

        @JavascriptInterface fun requestScreenWakeAccess() { runOnUiThread {
            val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if(Build.VERSION.SDK_INT>=33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
                requestNotificationPermissionIfNeeded()
            } else if(Build.VERSION.SDK_INT>=34 && !nm.canUseFullScreenIntent()) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    android.util.Log.w("PhoneScreenAlerts","Cannot open fullscreen access settings",e)
                    Toast.makeText(this@MainActivity,"افتح أذونات العرض بملء الشاشة من إعدادات التطبيق",Toast.LENGTH_LONG).show()
                }
            } else Toast.makeText(this@MainActivity,"أذونات الشاشة والتنبيهات متاحة",Toast.LENGTH_SHORT).show()
        }}

        @JavascriptInterface fun openSupportWhatsApp(url:String) {
            val target=try { Uri.parse(url) } catch (_:Exception) { return }
            if(target.scheme!="https" || target.host!="wa.me" ||
                !Regex("/[0-9]{8,15}").matches(target.path ?: "")) return
            runOnUiThread {
                try { startActivity(Intent(Intent.ACTION_VIEW,target).addCategory(Intent.CATEGORY_BROWSABLE)) }
                catch (_:Exception) { Toast.makeText(this@MainActivity,"تعذر فتح واتساب",Toast.LENGTH_LONG).show() }
            }
        }
        @JavascriptInterface fun readCommunityReminderSettings():String = CommunityReminders.settings(this@MainActivity)
        @JavascriptInterface fun configureCommunityReminders(json:String){CommunityReminders.configure(this@MainActivity,json)}
        @JavascriptInterface fun readCommunityReminderInbox():String = CommunityReminders.inbox(this@MainActivity).toString()
        @JavascriptInterface fun consumeCommunityReminderId():String {val id=intent.getStringExtra("communityReminderId")?:"";intent.removeExtra("communityReminderId");return id}
        @JavascriptInterface fun previewAzkarReminder(kind:String){if(kind !in AzkarReminderPlan.titles)return;CommunityReminders.preview(this@MainActivity,kind)}
        @JavascriptInterface fun communityReminderPermissions(){runOnUiThread{requestPrayerNoticeAccess(force=true)}}
        @JavascriptInterface fun startupReady() { runOnUiThread {
            // A new signed snapshot is confirmed only when the real local app,
            // not an external page, reports its UI initialization complete.
            if (::webView.isInitialized && webView.url == WebLocalContent.APP_URL) {
                webUpdates.confirmStartup()
            }
            dismissStartupWhenPainted()
        } }

        @JavascriptInterface fun readIqamaAppearance(): String = IqamaAppearance.mode(this@MainActivity)
        @JavascriptInterface fun configureIqamaAppearance(mode: String) {
            IqamaAppearance.save(this@MainActivity, mode)
            runOnUiThread {
                restoreIqamaServiceIfActive()
                val at=getSharedPreferences("friday_cycle", MODE_PRIVATE).getLong("at",0L)
                if(at>0L)FridaySchedule.start(this@MainActivity,at)
            }
        }
        @JavascriptInterface fun readIqamaTiming():String {
            val prefs=getSharedPreferences("iqama_schedule",MODE_PRIVATE)
            return org.json.JSONObject().put("enabled",prefs.getBoolean("enabled",false))
                .put("minutes",org.json.JSONObject(prefs.getString("minutes","{}")?:"{}"))
                .put("afterMinutes",org.json.JSONObject(prefs.getString("afterMinutes","{}")?:"{}")).toString()
        }
        @JavascriptInterface fun iqamaNotificationPermission():Boolean {
            val manager=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            return manager.areNotificationsEnabled() && manager.getNotificationChannel(IqamaPersistentNotification.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        }
        @JavascriptInterface fun iqamaBackgroundPermission():Boolean =
            (getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)
        @JavascriptInterface fun requestIqamaBackgroundPermission() { runOnUiThread { requestIqamaBackgroundAccessIfNeeded(force = true) } }

        @JavascriptInterface fun prayerAlarmReadiness():String {
            val am=getSystemService(ALARM_SERVICE) as AlarmManager
            if(Build.VERSION.SDK_INT>=31&&!am.canScheduleExactAlarms())return "الرنين يحتاج السماح بالمنبّهات الدقيقة من إعدادات الهاتف"
            val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if(!nm.areNotificationsEnabled()||nm.getNotificationChannel("prayer_alarm_v1")?.importance==NotificationManager.IMPORTANCE_NONE)return "اسمح بإشعارات منبّه الصلاة حتى يظهر المنبّه على الهاتف"
            if(PrayerAlarm.events(this@MainActivity).none{it.at>System.currentTimeMillis()})return "المواقيت غير متوفرة: اتصل بالإنترنت مرة لتحديثها"
            return "الرنين يعمل بالخلفية حسب المواقيت المحفوظة"
        }
        @JavascriptInterface fun readPrayerNotificationSettings():String = PrayerNotifications.settings(this@MainActivity).toString()
        @JavascriptInterface fun configurePrayerNotifications(json:String){runOnUiThread{PrayerNotifications.configure(this@MainActivity,json);if(PrayerNotifications.settings(this@MainActivity).optBoolean("enabled"))requestPrayerNoticeAccess()}}
        @JavascriptInterface fun previewPrayerNotification(){runOnUiThread{requestNotificationPermissionIfNeeded();PrayerNotifications.start(this@MainActivity,"fajr",preview=true)}}
        @JavascriptInterface fun prayerNotificationPermissions(){runOnUiThread{requestPrayerNoticeAccess(force=true)}}
        @JavascriptInterface fun prayerNotificationReadiness():String {
            val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val am=getSystemService(ALARM_SERVICE) as AlarmManager
            return when {
                !nm.areNotificationsEnabled()->"فعّل إذن الإشعارات من إعدادات الهاتف."
                Build.VERSION.SDK_INT>=31&&!am.canScheduleExactAlarms()->"فعّل إذن المنبّهات الدقيقة لعرض الإشعار بوقته."
                !(getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)->"اسمح بالعمل في الخلفية دون تقييد البطارية لضمان التنبيه."
                else->"الإشعارات تعمل من المواقيت المحفوظة، دون إنترنت وبالخلفية."
            }
        }
        @JavascriptInterface fun readPrayerAlarmSettings():String = PrayerAlarm.settings(this@MainActivity).toString()
        @JavascriptInterface fun configurePrayerAlarm(json:String){runOnUiThread{try{val s=org.json.JSONObject(json);PrayerAlarm.configure(this@MainActivity,json);if(s.optBoolean("enabled")){requestNotificationPermissionIfNeeded();requestExactAlarmAccessIfNeeded();requestIqamaBackgroundAccessIfNeeded(forAdhan=true);if(Build.VERSION.SDK_INT>=34&&!(getSystemService(NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent())startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,Uri.parse("package:$packageName")))};}catch(_:Exception){Toast.makeText(this@MainActivity,"تعذر حفظ المنبّه",Toast.LENGTH_LONG).show()}}}
        @JavascriptInterface fun previewPrayerAlarm(id:String){runOnUiThread{if(id in PrayerAlarm.ids){requestNotificationPermissionIfNeeded();PrayerAlarm.start(this@MainActivity,id,preview=true)}}}
        @JavascriptInterface fun stopPrayerAlarm(){stopService(Intent(this@MainActivity,PrayerAlarmService::class.java))}
        @JavascriptInterface fun choosePrayerAlarmTone(id:String,system:Boolean){runOnUiThread{if(id in PrayerAlarm.ids){prayerAlarmToneId=id;val pick=if(system)Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE,android.media.RingtoneManager.TYPE_ALARM) else Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="audio/*";addCategory(Intent.CATEGORY_OPENABLE)};startActivityForResult(pick,if(system)8202 else 8201)}}}
        @JavascriptInterface fun readAdhanSettings(): String = AdhanSchedule.settings(this@MainActivity).toString()
        @JavascriptInterface fun configureAdhan(json: String) { runOnUiThread {
            try {
                val settings=org.json.JSONObject(json)
                if(settings.optBoolean("enabled") || settings.optJSONObject("friday")?.optBoolean("enabled")==true || settings.optBoolean("persistent") || settings.optJSONObject("afterIqamaSilent")?.optBoolean("enabled")==true || settings.optJSONObject("atAdhanSilent")?.optBoolean("enabled")==true) { requestNotificationPermissionIfNeeded(); requestExactAlarmAccessIfNeeded() }
                if((settings.optInt("afterSilent")>0 || settings.optJSONObject("afterIqamaSilent")?.optBoolean("enabled")==true || settings.optJSONObject("atAdhanSilent")?.optBoolean("enabled")==true) && !(getSystemService(NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted) {
                    // Keep the user's chosen quiet durations: missing permission is temporary.
                    // Do not silently erase the enabled switch before the user returns from Settings.
                    startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    webView.evaluateJavascript("window.aoqatAdhanStatus?.('امنح إذن التحكم بوضع الصامت، وتبقى إعداداتك محفوظة')",null)
                }
                if(settings.optBoolean("screen") && Build.VERSION.SDK_INT>=34 && !(getSystemService(NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent()) {
                    settings.put("screen",false)
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,Uri.parse("package:$packageName")))
                }
                if(settings.optJSONObject("friday")?.optBoolean("enabled")==true&&settings.optJSONObject("friday")?.optBoolean("quiet",true)==true&&!(getSystemService(NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted){settings.getJSONObject("friday").put("quiet",false);startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));webView.evaluateJavascript("window.aoqatAdhanStatus?.('امنح إذن الصامت ثم فعّل صامت الجمعة مرة أخرى')",null)}
                AdhanSchedule.configure(this@MainActivity,settings.toString())
                if(settings.optBoolean("enabled") || settings.optJSONObject("friday")?.optBoolean("enabled")==true) requestIqamaBackgroundAccessIfNeeded(forAdhan = true)
                if(settings.toString()!=org.json.JSONObject(json).toString())webView.evaluateJavascript("window.aoqatNativeAdhanSettings?.("+settings.toString()+")",null)
            } catch(e:Exception){Toast.makeText(this@MainActivity,"تعذر حفظ إعدادات الأذان",Toast.LENGTH_LONG).show()}
        } }
        @JavascriptInterface fun readQuranAsset(name:String):String {
            // Use the native APK asset manager for local Quran JSON and gzip indexes.
            // WebView fetch(file://...) differs across Android versions and must not
            // be a dependency for opening the offline Mushaf.
            val path=when(name) {
                "quran.json","quran-pages.json" -> "www/assets/$name"
                "mushaf-phone-hafs.json.gz" -> "www/assets/mushaf-phone-hafs.json.gz.bin"
                "qcf604-web-verse-layouts.json.gz" -> "www/experiments/qcf604-web-verse-layouts.json.gz.bin"
                else -> return "null"
            }
            return try {
                val bytes=assets.open(path).use { it.readBytes() }
                String(MushafAssetStore.decode(bytes),Charsets.UTF_8)
            } catch(e:Exception) {
                android.util.Log.e("QuranNativeAssets","Failed native Quran read: $name",e)
                "null"
            }
        }
        @JavascriptInterface fun readPrayerRows():String = OfflinePrayerSync.rows(this@MainActivity).toString()
        @JavascriptInterface fun readPrayerTimeChoice():String = PrayerTimeChoice.settings(this@MainActivity).toString()
        @JavascriptInterface fun configurePrayerTimeChoice(json:String):String = PrayerTimeChoice.configure(this@MainActivity,json)
        @JavascriptInterface fun cachePrayerRows(json:String){AdhanSchedule.storeRows(this@MainActivity,json)}
        @JavascriptInterface fun previewAdhan(json:String){runOnUiThread{requestNotificationPermissionIfNeeded();try{val s=org.json.JSONObject(json);androidx.core.content.ContextCompat.startForegroundService(this@MainActivity,Intent(this@MainActivity,AdhanPlaybackService::class.java).putExtra("settings",json).putExtra("preview",true).putExtra("prayerId",s.optString("prayerId","fajr")))}catch(_:Exception){Toast.makeText(this@MainActivity,"تعذر تشغيل الصوت",Toast.LENGTH_LONG).show()}}}
        @JavascriptInterface fun stopAdhan(){AdhanPlaybackService.stop(this@MainActivity)}
        @JavascriptInterface fun chooseAdhanAudio(){runOnUiThread{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="audio/*";addCategory(Intent.CATEGORY_OPENABLE)},ADHAN_AUDIO_REQUEST)}}
        // A wallpaper preview is opened only by an explicit tap; Android asks
        // the owner whether to apply it to the home screen or lock screen.
        @JavascriptInterface fun previewPrayerLockWallpaper(){runOnUiThread {
            val component=ComponentName(this@MainActivity,PrayerLockWallpaperService::class.java)
            try {
                startActivity(Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                    .putExtra(android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,component))
            }catch(e:Exception){
                try {
                    startActivity(Intent(android.app.WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
                    Toast.makeText(this@MainActivity,
                        "اختر خلفية أوقات الصلاة من القائمة. توفر خيار شاشة القفل فقط يعتمد على جهازك.",
                        Toast.LENGTH_LONG).show()
                }catch(failure:Exception){
                    android.util.Log.w("PrayerLockWallpaper","Wallpaper preview unavailable",failure)
                    Toast.makeText(this@MainActivity,
                        "الهاتف لا يتيح معاينة الخلفية الحية من التطبيق.",
                        Toast.LENGTH_LONG).show()
                }
            }
        }}
        @JavascriptInterface fun readPrayerLockWallpaperShowTimes():Boolean =
            getSharedPreferences("prayer_lock_wallpaper",MODE_PRIVATE)
                .getBoolean("show_times",true)
        @JavascriptInterface fun configurePrayerLockWallpaperShowTimes(show:Boolean):Boolean =
            getSharedPreferences("prayer_lock_wallpaper",MODE_PRIVATE)
                .edit().putBoolean("show_times",show).commit()
        @JavascriptInterface fun readPrayerLockWallpaperConfig():String =
            LockWallpaperOptions.read(this@MainActivity).toString()
        @JavascriptInterface fun configurePrayerLockWallpaperConfig(json:String):Boolean =
            LockWallpaperOptions.configure(this@MainActivity,json)
        @JavascriptInterface fun openPrayerEssentialPermissions(){runOnUiThread{this@MainActivity.openPrayerEssentialPermissions()}}
        @JavascriptInterface fun openLockScreenTextStyle() {
            if(!BuildConfig.OWNER_PILOT_ENABLED)return
            runOnUiThread { LockScreenTextStyle.showEditor(this@MainActivity) }
        }
        @JavascriptInterface fun readLockScreenTextStyle(key:String):String {
            if(!BuildConfig.OWNER_PILOT_ENABLED)return "{}"
            return LockScreenTextStyle.readState(this@MainActivity,key)
        }
        @JavascriptInterface fun configureLockScreenTextStyle(
            key:String,title:Int,clock:Int,color:Int
        ):Boolean {
            if(!BuildConfig.OWNER_PILOT_ENABLED)return false
            val saved=LockScreenTextStyle.updateState(this@MainActivity,key,title,clock,color)
            if(saved)runOnUiThread {
                if(LockScreenPrayer.enabled(this@MainActivity))
                    LockScreenPrayer.showNow(this@MainActivity)
                if(NextPrayerService.wanted(this@MainActivity))
                    NextPrayerService.start(this@MainActivity)
            }
            return saved
        }
        @JavascriptInterface fun readLockScreenPrayerEnabled():Boolean =
            LockScreenPrayer.enabled(this@MainActivity)
        @JavascriptInterface fun readLockScreenPrayerStatus():String =
            LockScreenPrayer.status(this@MainActivity)
        @JavascriptInterface fun refreshLockScreenPrayer():Boolean =
            LockScreenPrayer.showNow(this@MainActivity)
        @JavascriptInterface fun configureLockScreenPrayer(on:Boolean):Boolean {
            val saved=LockScreenPrayer.configure(this@MainActivity,on)
            if(saved && on)runOnUiThread{requestNotificationPermissionIfNeeded()}
            return saved
        }
        @JavascriptInterface fun openLockScreenNotificationSettings(){runOnUiThread {
            try {
                // Open the exact channel rather than the global app settings.
                if (!LockScreenPrayer.notificationsAllowed(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
                } else {
                    NextPrayerService.lockNotification(this@MainActivity)
                    startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID,NextPrayerService.LOCK_CHANNEL))
                }
            }catch(e:Exception){
                try {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
                }catch(t:Exception){
                    android.util.Log.w("LockScreenPrayer","Cannot open notification settings",t)
                }
            }
        }}
        @JavascriptInterface fun readWidgetAppearance():String =
            WidgetAppearance.all(this@MainActivity).toString()
        @JavascriptInterface fun configureWidgetAppearance(json:String):Boolean =
            WidgetAppearance.configure(this@MainActivity,json)
        @JavascriptInterface fun pinWidget(kind:String){runOnUiThread{
            val provider=when(kind){
                "next"->PrayerWidget::class.java
                "times"->FivePrayerWidget::class.java
                "five_grid"->FivePrayerCompactWidget::class.java
                "five_featured"->FivePrayerFeaturedWidget::class.java
                "combined"->PrayerCombinedWidget::class.java
                "iqama"->IqamaCountdownWidget::class.java
                else->return@runOnUiThread
            }
            val manager=android.appwidget.AppWidgetManager.getInstance(this@MainActivity)
            if(manager.isRequestPinAppWidgetSupported)manager.requestPinAppWidget(
                ComponentName(this@MainActivity,provider),null,null)
            else Toast.makeText(this@MainActivity,"أضف البطاقة من قائمة الأدوات المصغّرة في شاشة الهاتف",Toast.LENGTH_LONG).show()
        }}
        @JavascriptInterface fun pinPrayerWidget(){runOnUiThread{val manager=android.appwidget.AppWidgetManager.getInstance(this@MainActivity);if(manager.isRequestPinAppWidgetSupported)manager.requestPinAppWidget(ComponentName(this@MainActivity,PrayerWidget::class.java),null,null)else Toast.makeText(this@MainActivity,"أضف ودجت أوقات الصلاة من قائمة الودجات في الشاشة الرئيسية",Toast.LENGTH_LONG).show()}}
        @JavascriptInterface fun openQibla(){runOnUiThread{startActivity(Intent(this@MainActivity,QiblaActivity::class.java))}}
        @JavascriptInterface fun readQuietModeStatus():String = AdhanPlaybackService.quietStatus(this@MainActivity).toString()
        @JavascriptInterface fun hasQuietPolicyAccess():Boolean =
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted
        @JavascriptInterface fun requestQuietPolicyAccess(){runOnUiThread{
            if(!hasQuietPolicyAccess())
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }}
        @JavascriptInterface fun adhanPermissions(){runOnUiThread{requestNotificationPermissionIfNeeded();requestExactAlarmAccessIfNeeded();val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager;if(!nm.isNotificationPolicyAccessGranted)startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))else if(Build.VERSION.SDK_INT>=34&&!nm.canUseFullScreenIntent())startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,Uri.parse("package:$packageName")))else Toast.makeText(this@MainActivity,"أذونات الأذان وشاشة القفل متاحة",Toast.LENGTH_LONG).show()}}

        @JavascriptInterface fun readPublishSnoozeMinutes():Int=AlarmScheduler.snoozeMinutes(this@MainActivity)
        @JavascriptInterface fun configurePublishSnoozeMinutes(minutes:Int){AlarmScheduler.setSnoozeMinutes(this@MainActivity,minutes)}
        @JavascriptInterface fun stopPublishAlarm(){AlarmSoundService.stop(this@MainActivity)}
        @JavascriptInterface fun readPublishAlarmEnabled(legacy:Boolean):Boolean=AlarmScheduler.migrate(this@MainActivity,legacy)

        @JavascriptInterface
        fun enableAlarm() {
            runOnUiThread {
                requestNotificationPermissionIfNeeded()
                openExactAlarmSettingsIfNeeded()
                AlarmScheduler.setEnabled(this@MainActivity,true)
                requestIqamaBackgroundAccessIfNeeded(forAdhan=true)
                if(Build.VERSION.SDK_INT>=34&&!(getSystemService(NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent())startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,Uri.parse("package:$packageName")))
                Toast.makeText(
                    this@MainActivity,
                    "تم تفعيل منبّه Android الأصلي وسيُجدول حسب وقت العشاء + 35 دقيقة",
                    Toast.LENGTH_LONG
                ).show()
                webView.postDelayed({ applyAndroidCompatibilityFixes(webView) }, 100L)
            }
        }

        @JavascriptInterface
        fun disableAlarm() {
            runOnUiThread {
                AlarmScheduler.setEnabled(this@MainActivity,false)
                Toast.makeText(this@MainActivity, "تم إيقاف منبّه النشر على الهاتف", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun configureIqamaNotifications(enabled: Boolean, minutes: String) {
            configureIqamaTiming(enabled, minutes, "{}")
        }

        @JavascriptInterface
        fun configureIqamaTiming(enabled: Boolean, minutes: String, afterMinutes: String) {
            runOnUiThread {
                if (enabled) {
                    requestNotificationPermissionIfNeeded()
                    requestExactAlarmAccessIfNeeded()
                }
                if(enabled){
                    IqamaPersistentNotification.ensureChannel(this@MainActivity)
                    val manager=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                    if(manager.getNotificationChannel(IqamaPersistentNotification.CHANNEL_ID)?.importance==NotificationManager.IMPORTANCE_NONE){
                        startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName).putExtra(Settings.EXTRA_CHANNEL_ID,IqamaPersistentNotification.CHANNEL_ID))
                    }else if(!manager.areNotificationsEnabled()&&(Build.VERSION.SDK_INT<33||checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)){
                        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
                    }
                }
                IqamaNativeScheduler.configure(this@MainActivity, enabled, minutes, afterMinutes)
                if(enabled)requestIqamaBackgroundAccessIfNeeded()
            }
        }

        @JavascriptInterface
        fun shareBackupFile(json: String, filename: String, requestId: String) {
            if (!BuildConfig.OWNER_PILOT_ENABLED) return
            Thread {
                try {
                    val send = ProfileBackupFile.shareIntent(this@MainActivity, json, filename)
                    runOnUiThread {
                        try {
                            startActivity(Intent.createChooser(send, "مشاركة ملف النسخة الاحتياطية"))
                            backupActionResult(requestId, true)
                        } catch (_: Exception) { backupActionResult(requestId, false) }
                    }
                } catch (_: Exception) {
                    runOnUiThread { backupActionResult(requestId, false) }
                }
            }.start()
        }

        @JavascriptInterface
        fun saveBackupFile(json: String, filename: String, requestId: String) {
            if (!BuildConfig.OWNER_PILOT_ENABLED) return
            Thread {
                try {
                    val bytes = ProfileBackupFile.checkedBytes(json)
                    runOnUiThread {
                        if (pendingBackupDocument != null) {
                            backupActionResult(requestId, false)
                            return@runOnUiThread
                        }
                        pendingBackupDocument = Pair(bytes, requestId)
                        val choose = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = ProfileBackupFile.MIME
                            putExtra(Intent.EXTRA_TITLE, ProfileBackupFile.safeName(filename))
                        }
                        try { startActivityForResult(choose, BACKUP_DOCUMENT_REQUEST) }
                        catch (_: Exception) {
                            pendingBackupDocument = null
                            backupActionResult(requestId, false)
                        }
                    }
                } catch (_: Exception) {
                    runOnUiThread { backupActionResult(requestId, false) }
                }
            }.start()
        }

        @JavascriptInterface
        fun sharePrayerImage(dataUrl: String, filename: String, requestId: String) {
            Thread {
                try {
                    val send = PrayerImageShare.intent(this@MainActivity, dataUrl)
                    runOnUiThread {
                        try { startActivity(Intent.createChooser(send, "مشاركة الصورة")); imageActionResult(requestId, true) }
                        catch (_: Exception) { imageActionResult(requestId, false) }
                    }
                } catch (_: Exception) { runOnUiThread { imageActionResult(requestId, false) } }
            }.start()
        }
        @JavascriptInterface
        fun savePrayerImage(dataUrl: String, filename: String, requestId: String) {
            Thread {
                try {
                    val (mime, bytes) = PrayerImageShare.decode(dataUrl)
                    val extension = when(mime) { "image/png" -> ".png"; "image/webp" -> ".webp"; else -> ".jpg" }
                    saveImage(bytes, mime, filename.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_-]"),"_").take(80)+"-"+System.nanoTime()+extension)
                    runOnUiThread { imageActionResult(requestId, true) }
                } catch (_: Exception) { runOnUiThread { imageActionResult(requestId, false) } }
            }.start()
        }

        // Compatibility bridge only. UI text never owns the native clock lifecycle.
        @JavascriptInterface
        fun showIqamaNotification(text: String) = Unit

        @JavascriptInterface
        fun hideIqamaNotification() = Unit

        @JavascriptInterface
        fun saveDataUrl(dataUrl: String, filename: String) {
            Thread {
                try {
                    val comma = dataUrl.indexOf(',')
                    if (comma <= 0) throw IllegalArgumentException("Invalid data URL")
                    val header = dataUrl.substring(0, comma)
                    val encoded = dataUrl.substring(comma + 1)
                    val mime = when {
                        header.contains("image/png") -> "image/png"
                        header.contains("image/webp") -> "image/webp"
                        else -> "image/jpeg"
                    }
                    val extension = when (mime) {
                        "image/png" -> ".png"
                        "image/webp" -> ".webp"
                        else -> ".jpg"
                    }
                    val safeName = filename.ifBlank { "prayer-preview$extension" }.let {
                        if (it.contains('.')) it else it + extension
                    }
                    val bytes = Base64.decode(encoded, Base64.DEFAULT)
                    saveImage(bytes, mime, safeName)
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "تم حفظ الصورة في الهاتف", Toast.LENGTH_LONG).show()
                    }
                } catch (_: Exception) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "تعذر حفظ الصورة، أعد المحاولة", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    private val BACKUP_DOCUMENT_REQUEST = 8714
    private var pendingBackupDocument: Pair<ByteArray, String>? = null

    private fun backupActionResult(id: String, ok: Boolean) {
        if (::webView.isInitialized && !isFinishing) {
            webView.evaluateJavascript(
                "window.aoqatBackupNativeResult?.(" +
                    org.json.JSONObject.quote(id) + "," + ok + ")", null
            )
        }
    }

    private fun imageActionResult(id: String, ok: Boolean) {
        if (::webView.isInitialized && !isFinishing) webView.evaluateJavascript("window.aoqatImageActionResult?.(" + org.json.JSONObject.quote(id) + "," + ok + ")", null)
    }

    private fun saveImage(bytes: ByteArray, mime: String, filename: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/TaqawimAlSalah")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to create image")
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("Unable to write image")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        } else {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread {
                    requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), STORAGE_PERMISSION_REQUEST)
                }
                throw SecurityException("Storage permission required")
            }
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "TaqawimAlSalah")
            if (!dir.exists()) dir.mkdirs()
            FileOutputStream(File(dir, filename)).use { it.write(bytes) }
        }
    }

    private var prayerAlarmToneId=""
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == BACKUP_DOCUMENT_REQUEST) {
            val pending = pendingBackupDocument
            pendingBackupDocument = null
            if (pending != null) {
                val uri = if (resultCode == RESULT_OK) data?.data else null
                if (uri == null) backupActionResult(pending.second, false)
                else Thread {
                    val succeeded = try {
                        contentResolver.openOutputStream(uri, "w")?.use { it.write(pending.first) }
                            ?: error("Document writing unavailable")
                        true
                    } catch (_: Exception) { false }
                    runOnUiThread { backupActionResult(pending.second, succeeded) }
                }.start()
            }
            return
        }
        if(requestCode==8201||requestCode==8202){
            val id=prayerAlarmToneId;val uri=if(resultCode==RESULT_OK){if(requestCode==8202)data?.getParcelableExtra<Uri>(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI)else data?.data}else null
            if(uri!=null&&id in PrayerAlarm.ids)Thread{try{
                var name="نغمة الهاتف"
                if(requestCode==8201){val temp=File(filesDir,"prayer-alarm-$id.tmp");contentResolver.openInputStream(uri)?.use{input->FileOutputStream(temp).use{out->val buf=ByteArray(8192);var count=0L;while(true){val n=input.read(buf);if(n<0)break;count+=n;if(count>25*1024*1024)throw IllegalArgumentException();out.write(buf,0,n)}}}?:throw IllegalArgumentException();val retriever=android.media.MediaMetadataRetriever();try{retriever.setDataSource(temp.absolutePath);if(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()==null)throw IllegalArgumentException()}finally{retriever.release()};if(!temp.renameTo(File(filesDir,"prayer-alarm-$id")))throw IllegalStateException();contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())name=it.getString(0)}}else name=android.media.RingtoneManager.getRingtone(this,uri)?.getTitle(this)?:name
                val tone=org.json.JSONObject().put("kind",if(requestCode==8201)"custom"else"system").put("value",if(requestCode==8202)uri.toString()else"").put("name",name)
                runOnUiThread{webView.evaluateJavascript("window.aoqatPrayerAlarmToneChosen?.("+org.json.JSONObject.quote(id)+","+tone.toString()+")",null)}
            }catch(_:Exception){runOnUiThread{Toast.makeText(this,"اختر صوتًا صالحًا أقل من 25 ميغابايت",Toast.LENGTH_LONG).show()}}}.start()
            return
        }
        if(requestCode==ADHAN_AUDIO_REQUEST){
            val uri=if(resultCode==RESULT_OK)data?.data else null
            if(uri!=null)Thread{
                try{
                    val temp=File(filesDir,"custom-adhan.tmp")
                    contentResolver.openInputStream(uri)?.use{input->FileOutputStream(temp).use{out->val buf=ByteArray(8192);var count=0L;while(true){val n=input.read(buf);if(n<0)break;count+=n;if(count>25*1024*1024)throw IllegalArgumentException("Audio too large");out.write(buf,0,n)}}}?:throw IllegalArgumentException("Cannot read audio")
                    val retriever=android.media.MediaMetadataRetriever();try{retriever.setDataSource(temp.absolutePath);if(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()==null)throw IllegalArgumentException("Invalid audio")}finally{retriever.release()}
                    val target=File(filesDir,"custom-adhan");if(!temp.renameTo(target))throw IllegalStateException("Cannot store audio")
                    var name="صوت من الهاتف";contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{cursor->if(cursor.moveToFirst())name=cursor.getString(0)}
                    runOnUiThread{webView.evaluateJavascript("window.aoqatAudioChosen?.("+org.json.JSONObject.quote(name)+")",null)}
                }catch(_:Exception){runOnUiThread{Toast.makeText(this,"اختر ملفًا صوتيًا صالحًا أقل من 25 ميغابايت",Toast.LENGTH_LONG).show()}}
            }.start()
            return
        }
        if (requestCode != FILE_CHOOSER_REQUEST) return

        val result = if (resultCode == RESULT_OK) {
            WebChromeClient.FileChooserParams.parseResult(resultCode, data)
        } else {
            null
        }
        fileCallback?.onReceiveValue(result)
        fileCallback = null
    }

    private var backPending = false
    private val phoneBackCallback by lazy { android.window.OnBackInvokedCallback { handlePhoneBack() } }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = handlePhoneBack()

    private fun handlePhoneBack() {
        if (backPending || isFinishing || isDestroyed) return
        if (!::webView.isInitialized) { moveTaskToBack(true); return }
        backPending = true
        webView.evaluateJavascript("Boolean(window.aoqatHandleBack && window.aoqatHandleBack())") { handled ->
            backPending = false
            if (!isDestroyed && handled != "true") {
                if (webView.canGoBack()) webView.goBack() else moveTaskToBack(true)
            }
        }
    }

    override fun onPause() {
        if (BuildConfig.OWNER_PILOT_ENABLED) ownerPilotOtaHandler.removeCallbacks(ownerPilotOtaPoll)
        super.onPause()
    }

    override fun onDestroy() {
        if (BuildConfig.OWNER_PILOT_ENABLED) ownerPilotOtaHandler.removeCallbacks(ownerPilotOtaPoll)
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(phoneBackCallback)
        super.onDestroy()
    }

    private fun requestPrayerNoticeAccess(force:Boolean=false) {
        requestNotificationPermissionIfNeeded()
        requestExactAlarmAccessIfNeeded()
        requestIqamaBackgroundAccessIfNeeded(force=force,forAdhan=true)
        val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if(!nm.areNotificationsEnabled()&&(Build.VERSION.SDK_INT<33||checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED))startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
    }

    override fun onRequestPermissionsResult(
        requestCode:Int, permissions:Array<out String>, grantResults:IntArray
    ) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==NOTIFICATION_PERMISSION_REQUEST &&
           grantResults.isNotEmpty() &&
           grantResults[0]==PackageManager.PERMISSION_GRANTED &&
           LockScreenPrayer.enabled(this)) {
            // The previous release started the service before consent, making
            // the silent foreground notification invisible on Android 13+.
            LockScreenPrayer.showNow(this)
        }
    }


    /** A one-time, non-forcing guide for required prayer alert permissions. */
    private fun showFirstInstallPermissionGuide() {
        val preferences=getSharedPreferences("aoqat_permission_intro_v198",MODE_PRIVATE)
        if(preferences.getBoolean("shown",false) || isFinishing || isDestroyed) return
        preferences.edit().putBoolean("shown",true).apply()
        val manager=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val alarm=getSystemService(ALARM_SERVICE) as AlarmManager
        val notificationMissing=(Build.VERSION.SDK_INT>=33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) ||
            !manager.areNotificationsEnabled()
        val alarmMissing=Build.VERSION.SDK_INT>=31 && !alarm.canScheduleExactAlarms()
        if(!notificationMissing&&!alarmMissing)return
        android.app.AlertDialog.Builder(this)
            .setTitle("أذونات أوقات الصلاة")
            .setMessage("حتى تصل التنبيهات بوقتها، اسمح بإشعارات التطبيق والمنبهات الدقيقة. تقدر تضبط الأذونات أيضاً من إعدادات التطبيق. ما راح نغيّر وضع الصامت أو خلفية الهاتف.")
            .setPositiveButton("ضبط الأذونات"){_,_->openPrayerEssentialPermissions()}
            .setNegativeButton("لاحقاً",null)
            .show()
    }

    private fun openPrayerEssentialPermissions() {
        val manager=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        when {
            Build.VERSION.SDK_INT>=33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED ->
                requestNotificationPermissionIfNeeded()
            !manager.areNotificationsEnabled() ->
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
            Build.VERSION.SDK_INT>=31 &&
                !(getSystemService(ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms() ->
                openExactAlarmSettingsIfNeeded()
            else -> Toast.makeText(this,"الإشعارات والمنبهات الدقيقة مسموحة",Toast.LENGTH_LONG).show()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST)
        }
    }

    private fun openExactAlarmSettingsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
            if (!alarmManager.canScheduleExactAlarms()) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }
    }

    companion object {
        private const val FILE_CHOOSER_REQUEST = 3011
        private const val NOTIFICATION_PERMISSION_REQUEST = 2001
        private const val STORAGE_PERMISSION_REQUEST = 2002
    }
}




