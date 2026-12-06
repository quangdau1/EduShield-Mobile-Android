package vn.edushield.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class EduShieldSyncService : Service() {

    companion object {
        const val CHANNEL_ID = "edushield_guard_channel"
        const val NOTIF_ID = 1001
        const val ACTION_TOGGLE_CHILD_MODE = "vn.edushield.mobile.ACTION_TOGGLE_CHILD_MODE"

        fun start(context: Context) {
            val intent = Intent(context, EduShieldSyncService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private lateinit var prefs: PrefsManager
    private val scheduler = Executors.newScheduledThreadPool(2)
    private var syncFuture: ScheduledFuture<*>? = null
    private var guardFuture: ScheduledFuture<*>? = null
    private var lastHeartbeatMs = 0L
    private var lastUsageUploadMs = 0L
    private var lastAppsScanMs = 0L
    private var lastDnsAlertMs = 0L
    private var lastSettingsAlertMs = 0L
    private var lastForegroundPkg = ""
    private var defaultLauncherPkg = ""
    private val recentViolations = mutableMapOf<String, Long>()

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!prefs.isSharedDevice || !prefs.autoProtectOnScreenOff) return
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    prefs.isChildSessionActive = true
                    updateNotification()
                }
                Intent.ACTION_USER_PRESENT -> {
                    if (prefs.isChildSessionActive && prefs.childBorrowUntilMs == 0L) {
                        val verifyIntent = Intent(context, ParentVerifyActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            putExtra("AUTO_CHALLENGE", true)
                        }
                        try {
                            context.startActivity(verifyIntent)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        defaultLauncherPkg = resolveDefaultLauncher()
        createNotificationChannel()

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, filter)

        syncFuture = scheduler.scheduleWithFixedDelay({
            try {
                syncWithFirebase()
            } catch (_: Exception) {
            }
        }, 0, 5, TimeUnit.SECONDS)

        if (!BuildConfig.USE_ACCESSIBILITY_GUARD) {
            guardFuture = scheduler.scheduleWithFixedDelay({
                try {
                    watchForegroundAppViaUsageStats()
                } catch (_: Exception) {
                }
            }, 1000, 800, TimeUnit.MILLISECONDS)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TOGGLE_CHILD_MODE && prefs.isSharedDevice) {
            if (!prefs.isChildSessionActive) {
                prefs.isChildSessionActive = true
                prefs.childBorrowUntilMs = 0L
                updateNotification()
            } else {
                val verifyIntent = Intent(this, ParentVerifyActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra("EXIT_CHILD_MODE", true)
                }
                startActivity(verifyIntent)
            }
        }
        applyVpnState(PolicyManager.computeEffectivePolicy(prefs))
        updateNotification()
        return START_STICKY
    }

    private fun applyVpnState(policy: EffectivePolicy) {
        if (VpnService.prepare(this) == null) {
            val vpnIntent = Intent(this, LocalDnsVpnService::class.java).apply {
                action = if (policy.isEnforcing) LocalDnsVpnService.ACTION_START else LocalDnsVpnService.ACTION_STOP
            }
            try {
                startService(vpnIntent)
            } catch (_: Exception) {
            }
        }
    }

    private fun watchForegroundAppViaUsageStats() {
        val policy = PolicyManager.computeEffectivePolicy(prefs)
        if (!policy.isEnforcing || LockOverlayActivity.isCurrentlyVisible) return
        if (policy.isScreenLocked) {
            launchLockOverlay("🌙 MÀN HÌNH ĐANG KHÓA", policy.lockMessage)
            return
        }
        val fgPkg = UsageStatsTracker.getForegroundPackage(this, lastForegroundPkg)
        if (fgPkg.isBlank()) return
        lastForegroundPkg = fgPkg
        val activeImePkg = getDefaultInputMethodPkg()
        if (fgPkg == packageName || fgPkg == "com.android.systemui" ||
            fgPkg == defaultLauncherPkg || (activeImePkg.isNotBlank() && fgPkg == activeImePkg)
        ) return

        val now = System.currentTimeMillis()
        if ((fgPkg == "com.android.settings" || fgPkg.contains("packageinstaller") || fgPkg.contains("securitycenter")) &&
            now > prefs.settingsUnlockUntilMs
        ) {
            if (now - lastSettingsAlertMs > 60_000L && prefs.familyId.isNotBlank()) {
                lastSettingsAlertMs = now
                FirebaseRestClient.sendSecurityAlert(
                    prefs.familyId, "[Android-Chung] ${prefs.deviceName}",
                    "CANH_BAO_CO_TINH_GO_APP",
                    "Phát hiện mở Cài đặt hệ thống trong lúc con đang mượn máy!"
                )
            }
            val verifyIntent = Intent(this, ParentVerifyActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("UNLOCK_SETTINGS", true)
            }
            try { startActivity(verifyIntent) } catch (_: Exception) {}
            return
        }

        val privateDnsMode = try {
            Settings.Global.getString(contentResolver, "private_dns_mode")?.lowercase() ?: "off"
        } catch (_: Exception) { "off" }
        if ((privateDnsMode == "hostname" || privateDnsMode == "opportunistic") &&
            (fgPkg.contains("chrome") || fgPkg.contains("browser") || fgPkg.contains("emmx") || fgPkg.contains("firefox"))
        ) {
            launchLockOverlay(
                "🔒 PHÁT HIỆN DNS RIÊNG TƯ (PRIVATE DNS)",
                "Thiết bị đang bật Private DNS khiến bộ lọc web bị vô hiệu hóa. Hãy nhờ bố/mẹ tắt Private DNS trong Cài đặt mạng!"
            )
            if (now - lastDnsAlertMs > 120_000L && prefs.familyId.isNotBlank()) {
                lastDnsAlertMs = now
                FirebaseRestClient.sendSecurityAlert(
                    prefs.familyId, "[Android-Chung] ${prefs.deviceName}",
                    "CANH_BAO_PRIVATE_DNS", "Thiết bị đang bật Private DNS ($privateDnsMode) khi mở trình duyệt."
                )
            }
            return
        }

        if (!policy.allowedPackages.contains(fgPkg)) {
            val appLabel = getAppLabel(fgPkg)
            val reason = if (policy.dailyLimitExceeded) {
                "Đã đạt giới hạn thời gian trong ngày (${prefs.todayTotalMinutes} phút). Ứng dụng [$appLabel] đã khóa!"
            } else {
                "Ứng dụng [$appLabel] hiện chưa được phép mở. Con có thể bấm nút bên dưới để xin phép bố/mẹ!"
            }
            launchLockOverlay("🚫 ỨNG DỤNG ĐANG KHÓA", reason, fgPkg, appLabel)
            val lastViol = recentViolations[fgPkg] ?: 0L
            if (prefs.familyId.isNotBlank() && now - lastViol >= 60_000L) {
                recentViolations[fgPkg] = now
                FirebaseRestClient.logViolation(prefs.familyId, "[Android-Chung] ${prefs.deviceName}", "$appLabel ($fgPkg)", "HocSinh (May chung)")
            }
        }
    }

    private fun launchLockOverlay(title: String, msg: String, blockedAppPkg: String = "", blockedAppLabel: String = "") {
        val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("LOCK_TITLE", title)
            putExtra("LOCK_MSG", msg)
            if (blockedAppPkg.isNotBlank()) {
                putExtra("BLOCKED_APP_PKG", blockedAppPkg)
                putExtra("BLOCKED_APP_LABEL", blockedAppLabel)
            }
        }
        try { startActivity(lockIntent) } catch (_: Exception) {}
    }

    private fun getAppLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString().trim().ifBlank { pkg }
    } catch (_: Exception) { pkg }

    private fun resolveDefaultLauncher(): String = try {
        val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME) }
        packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.lowercase() ?: ""
    } catch (_: Exception) { "" }

    private fun getDefaultInputMethodPkg(): String = try {
        (Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: "").substringBefore("/").lowercase().trim()
    } catch (_: Exception) { "" }

    private fun syncWithFirebase() {
        val famId = prefs.familyId
        if (famId.isBlank()) return

        // Kiểm tra phiên bản ứng dụng mới trên system_config
        val sysCfg = FirebaseRestClient.getJson("system_config")
        if (sysCfg != null) {
            val latestVer = sysCfg.optInt("android_latest_version_code", BuildConfig.VERSION_CODE)
            val apkUrl = sysCfg.optString("android_installer_url", "")
            prefs.latestAndroidVersionCode = latestVer
            if (apkUrl.isNotBlank()) prefs.latestAndroidApkUrl = apkUrl
        }

        val lic = FirebaseRestClient.getJson("families/$famId/license")
        if (lic != null) {
            prefs.licenseExpiresAt = lic.optLong("expires_at", 0L)
        }

        val prof = FirebaseRestClient.getJson("families/$famId/rooms/HOME/current_profile")
        if (prof != null) {
            prefs.profileJson = prof.toString()
        }

        val sched = FirebaseRestClient.getJson("families/$famId/schedule")
        if (sched != null) {
            prefs.scheduleJson = sched.toString()
        }

        val policy = PolicyManager.computeEffectivePolicy(prefs)

        if (VpnService.prepare(this) == null) {
            val vpnIntent = Intent(this, LocalDnsVpnService::class.java).apply {
                action = if (policy.isEnforcing) LocalDnsVpnService.ACTION_START else LocalDnsVpnService.ACTION_STOP
            }
            startService(vpnIntent)
        }

        if (policy.isEnforcing && policy.isScreenLocked && !LockOverlayActivity.isCurrentlyVisible) {
            val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("LOCK_TITLE", "🌙 MÀN HÌNH ĐANG KHÓA")
                putExtra("LOCK_MSG", policy.lockMessage)
            }
            try {
                startActivity(lockIntent)
            } catch (_: Exception) {
            }
        }

        val now = System.currentTimeMillis()

        // Gửi nhịp tim mỗi 30 giây
        if (now - lastHeartbeatMs >= 30_000L) {
            lastHeartbeatMs = now
            val prefix = if (prefs.isSharedDevice) "[Android-Chung]" else "[Android-Rieng]"
            val hostLabel = "$prefix ${prefs.deviceName}"
            val activeUserLabel = when {
                !prefs.isSharedDevice -> "HocSinh (May rieng)"
                prefs.isChildSessionActive -> "HocSinh (Dang muon)"
                else -> "PhuHuynh (Bo me dung)"
            }
            FirebaseRestClient.sendHeartbeat(famId, prefs.deviceId, hostLabel, activeUserLabel)
        }

        // Thống kê thời gian dùng từng app mỗi 60 giây
        if (now - lastUsageUploadMs >= 60_000L) {
            lastUsageUploadMs = now
            UsageStatsTracker.collectAndUpload(this, prefs)
        }

        // Quét & đồng bộ danh sách app cài trên máy mỗi 5 phút
        if (now - lastAppsScanMs >= 300_000L) {
            lastAppsScanMs = now
            InstalledAppsScanner.scanAndUpload(this, prefs)
        }

        updateNotification()
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = when {
            prefs.familyId.isBlank() -> "Chưa kết nối Mã Gia Đình"
            !prefs.isSharedDevice -> "Mã ${prefs.familyId} • Bảo vệ 24/7 • Hôm nay: ${prefs.todayTotalMinutes}p"
            prefs.isChildSessionActive -> "Mã ${prefs.familyId} • 🔒 Chế độ Con dùng đang BẬT"
            else -> "Mã ${prefs.familyId} • 🔓 Bố/Mẹ đang dùng máy"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_launcher)
            .setContentTitle("EduShield Mobile")
            .setContentText(statusText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (prefs.isSharedDevice && prefs.familyId.isNotBlank()) {
            val toggleIntent = PendingIntent.getService(
                this, 1,
                Intent(this, EduShieldSyncService::class.java).apply { action = ACTION_TOGGLE_CHILD_MODE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val btnLabel = if (prefs.isChildSessionActive) "🔓 Thoát chế độ Con" else "🔒 Bật chế độ Con"
            builder.addAction(0, btnLabel, toggleIntent)
        }

        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Bảo vệ EduShield Mobile",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Duy trì kết nối quản lý giờ học với phụ huynh"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        syncFuture?.cancel(true)
        guardFuture?.cancel(true)
        scheduler.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
