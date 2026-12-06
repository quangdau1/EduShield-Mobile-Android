package vn.edushield.mobile

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.Executors

class AppGuardAccessibilityService : AccessibilityService() {

    private lateinit var prefs: PrefsManager
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val recentViolations = mutableMapOf<String, Long>()
    private var defaultLauncherPkg: String = ""
    private var lastDnsAlertMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = PrefsManager(this)
        defaultLauncherPkg = resolveDefaultLauncher()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val evType = event?.eventType ?: return
        if (evType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            evType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) return

        // Thu thập toàn bộ gói ứng dụng đang hiển thị trên màn hình (bao gồm cả Chia đôi màn hình & Cửa sổ nổi PiP)
        val visiblePackages = mutableSetOf<String>()
        event.packageName?.toString()?.lowercase()?.trim()?.let {
            if (it.isNotBlank()) visiblePackages.add(it)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                for (win in windows) {
                    val pkg = win?.root?.packageName?.toString()?.lowercase()?.trim()
                    if (!pkg.isNullOrBlank()) visiblePackages.add(pkg)
                }
            } catch (_: Exception) {
            }
        }

        if (visiblePackages.isEmpty()) return

        // 1. Bảo vệ trang Cài đặt (Settings) chống gỡ app / tắt quyền 24/7
        for (pkg in visiblePackages) {
            if (pkg == "com.android.settings" || pkg.contains("packageinstaller") || pkg.contains("securitycenter")) {
                val now = System.currentTimeMillis()
                val policy = PolicyManager.computeEffectivePolicy(prefs)
                val needGuardSettings = policy.isEnforcing || (prefs.hasPinSet() && now > prefs.settingsUnlockUntilMs)
                if (needGuardSettings) {
                    val clsName = event.className?.toString()?.lowercase() ?: ""
                    val nodeText = collectRootText().lowercase()
                    val isSensitiveSettings = clsName.contains("deviceadmin") ||
                        clsName.contains("installedappdetails") ||
                        clsName.contains("accessibility") ||
                        clsName.contains("vpn") ||
                        clsName.contains("usageaccess") ||
                        nodeText.contains("edushield") ||
                        nodeText.contains("quản trị thiết bị") ||
                        nodeText.contains("buộc dừng") ||
                        nodeText.contains("gỡ cài đặt")

                    if (isSensitiveSettings) {
                        performGlobalAction(GLOBAL_ACTION_HOME)
                        sendImmediateSecurityAlert(
                            "CANH_BAO_CO_TINH_GO_APP",
                            "Phát hiện thao tác mở Cài đặt bảo vệ / gỡ EduShield Mobile trên thiết bị!"
                        )
                        val verifyIntent = Intent(this, ParentVerifyActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            putExtra("UNLOCK_SETTINGS", true)
                        }
                        try {
                            startActivity(verifyIntent)
                        } catch (_: Exception) {
                        }
                        return
                    }
                }
            }
        }

        // 2. Kiểm tra chính sách khi đang ở chế độ Con dùng
        val policy = PolicyManager.computeEffectivePolicy(prefs)
        if (!policy.isEnforcing) return

        if (policy.isScreenLocked) {
            launchLockOverlay("🌙 MÀN HÌNH ĐANG KHÓA", policy.lockMessage, "")
            return
        }

        // 3. Kiểm tra Private DNS (DNS riêng tư) chống lách bộ lọc web
        val privateDnsMode = try {
            Settings.Global.getString(contentResolver, "private_dns_mode")?.lowercase() ?: "off"
        } catch (_: Exception) {
            "off"
        }
        if (privateDnsMode == "hostname" || privateDnsMode == "opportunistic") {
            val browserOpen = visiblePackages.any {
                it.contains("chrome") || it.contains("browser") || it.contains("emmx") || it.contains("firefox")
            }
            if (browserOpen) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                launchLockOverlay(
                    "🔒 PHÁT HIỆN DNS RIÊNG TƯ (PRIVATE DNS)",
                    "Thiết bị đang bật Private DNS khiến bộ lọc web an toàn bị vô hiệu hóa. Hãy nhờ bố/mẹ tắt Private DNS trong Cài đặt mạng!",
                    ""
                )
                val now = System.currentTimeMillis()
                if (now - lastDnsAlertMs > 120_000L) {
                    lastDnsAlertMs = now
                    sendImmediateSecurityAlert(
                        "CANH_BAO_PRIVATE_DNS",
                        "Thiết bị đang bật Private DNS ($privateDnsMode) khi mở trình duyệt."
                    )
                }
                return
            }
        }

        // 4. Quét mọi cửa sổ hiển thị (chặn cả app chính lẫn app mở ở chế độ Chia đôi màn hình / Cửa sổ nổi)
        for (pkg in visiblePackages) {
            if (pkg == "vn.edushield.mobile" || pkg == "com.android.systemui" || pkg == defaultLauncherPkg) continue
            if (!policy.allowedPackages.contains(pkg)) {
                val appLabel = getAppLabel(pkg)
                performGlobalAction(GLOBAL_ACTION_HOME)
                val reason = if (policy.dailyLimitExceeded) {
                    "Đã đạt giới hạn thời gian sử dụng trong ngày (${prefs.todayTotalMinutes} phút). Ứng dụng [$appLabel] đã tự động khóa!"
                } else {
                    "Ứng dụng [$appLabel] không được phép mở (kể cả ở chế độ chia đôi màn hình). Hãy tập trung học tập nhé!"
                }
                launchLockOverlay("🚫 ỨNG DỤNG ĐANG KHÓA", reason, "", pkg, appLabel)
                recordViolationAsync(pkg, appLabel)
                return
            }
        }
    }

    private fun launchLockOverlay(
        title: String,
        msg: String,
        blockedDomain: String,
        blockedAppPkg: String = "",
        blockedAppLabel: String = ""
    ) {
        val intent = Intent(this, LockOverlayActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("LOCK_TITLE", title)
            putExtra("LOCK_MSG", msg)
            putExtra("BLOCKED_DOMAIN", blockedDomain)
            if (blockedAppPkg.isNotBlank()) {
                putExtra("BLOCKED_APP_PKG", blockedAppPkg)
                putExtra("BLOCKED_APP_LABEL", blockedAppLabel)
            }
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun sendImmediateSecurityAlert(code: String, msg: String) {
        val famId = prefs.familyId
        if (famId.isBlank()) return
        val host = "[Android] ${prefs.deviceName}"
        ioExecutor.execute {
            FirebaseRestClient.sendSecurityAlert(famId, host, code, msg)
        }
    }

    private fun recordViolationAsync(pkg: String, appLabel: String) {
        val famId = prefs.familyId
        if (famId.isBlank()) return
        val now = System.currentTimeMillis()
        val last = recentViolations[pkg] ?: 0L
        if (now - last < 60_000L) return
        recentViolations[pkg] = now

        val host = "[Android] ${prefs.deviceName}"
        val exeStr = "$appLabel ($pkg)"
        val userStr = if (prefs.isSharedDevice) "HocSinh (May chung)" else "HocSinh (May rieng)"
        ioExecutor.execute {
            FirebaseRestClient.logViolation(famId, host, exeStr, userStr)
        }
    }

    private fun collectRootText(): String {
        return try {
            val root = rootInActiveWindow ?: return ""
            val sb = StringBuilder()
            for (i in 0 until minOf(root.childCount, 12)) {
                val child = root.getChild(i) ?: continue
                child.text?.let { sb.append(it).append(" ") }
            }
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }

    private fun getAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }
    }

    private fun resolveDefaultLauncher(): String {
        return try {
            val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME) }
            val res = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            res?.activityInfo?.packageName?.lowercase() ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }
}
