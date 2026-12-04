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
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.IBinder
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
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var syncFuture: ScheduledFuture<*>? = null
    private var lastHeartbeatMs = 0L
    private var lastUsageUploadMs = 0L
    private var lastAppsScanMs = 0L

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
        updateNotification()
        return START_STICKY
    }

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
        scheduler.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
