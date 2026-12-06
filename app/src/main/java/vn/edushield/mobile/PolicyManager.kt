package vn.edushield.mobile

import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

data class EffectivePolicy(
    val isEnforcing: Boolean,
    val isScreenLocked: Boolean,
    val lockMessage: String,
    val mode: String,
    val allowedPackages: Set<String>,
    val allowedDomains: Set<String>,
    val allowBrowsers: Boolean,
    val dailyLimitExceeded: Boolean
)

object PolicyManager {

    private val ESSENTIAL_SYSTEM_PACKAGES = setOf(
        "vn.edushield.mobile",
        "com.android.systemui",
        "com.android.phone",
        "com.android.server.telecom",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.android.contacts",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.inputmethod.latin",
        "com.google.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.vng.inputmethod.labankey",
        "com.touchtype.swiftkey",
        "com.miui.inputmethod",
        "com.android.camera",
        "com.android.camera2",
        "com.sec.android.app.camera",
        "com.android.calculator2",
        "com.google.android.calculator",
        "com.sec.android.app.popupcalculator",
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.sec.android.app.clockpackage"
    )

    private val MOBILE_BROWSERS = setOf(
        "com.android.chrome",
        "com.microsoft.emmx",
        "com.sec.android.app.sbrowser",
        "org.mozilla.firefox",
        "com.coccoc.trinhduyet",
        "com.opera.browser",
        "com.brave.browser"
    )

    private val EDU_DOMAIN_TO_PACKAGES = mapOf(
        "olm.vn" to listOf("vn.olm.app", "vn.olm.hocsinh"),
        "azota.vn" to listOf("vn.azota.app", "vn.azota.student"),
        "vio.edu.vn" to listOf("vn.edu.vioedu", "vn.vioedu.student"),
        "ioe.vn" to listOf("vn.ioe.app", "vn.vtc.ioe"),
        "geogebra.org" to listOf("org.geogebra.android", "org.geogebra.android.geometry"),
        "docs.google.com" to listOf("com.google.android.apps.docs", "com.google.android.apps.docs.editors.docs", "com.google.android.apps.docs.editors.sheets"),
        "youtube.com" to listOf("com.google.android.youtube", "com.google.android.apps.youtube.kids")
    )

    private val EXE_TO_PACKAGES = mapOf(
        "winword.exe" to listOf("com.microsoft.office.word", "com.microsoft.office.officehubrow"),
        "excel.exe" to listOf("com.microsoft.office.excel", "com.microsoft.office.officehubrow"),
        "powerpnt.exe" to listOf("com.microsoft.office.powerpoint", "com.microsoft.office.officehubrow"),
        "geogebra.exe" to listOf("org.geogebra.android"),
        "zalo.exe" to listOf("com.zing.zalo")
    )

    fun computeEffectivePolicy(prefs: PrefsManager): EffectivePolicy {
        if (prefs.familyId.isBlank()) {
            return EffectivePolicy(false, false, "", "study", emptySet(), emptySet(), true, false)
        }

        if (prefs.isSharedDevice && !prefs.isChildSessionActive) {
            return EffectivePolicy(
                isEnforcing = false,
                isScreenLocked = false,
                lockMessage = "",
                mode = "parent",
                allowedPackages = emptySet(),
                allowedDomains = emptySet(),
                allowBrowsers = true,
                dailyLimitExceeded = false
            )
        }

        if (prefs.isSharedDevice && prefs.isChildSessionActive && prefs.childBorrowUntilMs > 0L) {
            if (System.currentTimeMillis() >= prefs.childBorrowUntilMs) {
                return EffectivePolicy(
                    isEnforcing = true,
                    isScreenLocked = true,
                    lockMessage = "Đã hết thời gian mượn máy của con. Hãy trả lại điện thoại cho bố/mẹ nhé!",
                    mode = "lock",
                    allowedPackages = ESSENTIAL_SYSTEM_PACKAGES,
                    allowedDomains = emptySet(),
                    allowBrowsers = false,
                    dailyLimitExceeded = false
                )
            }
        }

        val profileObj = try {
            if (prefs.profileJson.isNotBlank()) JSONObject(prefs.profileJson) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }

        val scheduleObj = try {
            if (prefs.scheduleJson.isNotBlank()) JSONObject(prefs.scheduleJson) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }

        var mode = profileObj.optString("mode", "study")
        val maintMode = profileObj.optBoolean("maintenance_mode", false)
        val maintUntil = profileObj.optLong("maintenance_until", 0L)
        val isTempOpen = maintMode && (maintUntil == 0L || System.currentTimeMillis() < maintUntil)

        if (isTempOpen) {
            return EffectivePolicy(
                isEnforcing = false,
                isScreenLocked = false,
                lockMessage = "",
                mode = "maint",
                allowedPackages = emptySet(),
                allowedDomains = emptySet(),
                allowBrowsers = true,
                dailyLimitExceeded = false
            )
        }

        var screenLocked = profileObj.optBoolean("attention_mode", false)
        var lockMsg = profileObj.optString("attention_message", "Đã hết giờ dùng thiết bị. Con hãy nghỉ ngơi nhé!")
            .ifBlank { "Đã hết giờ dùng thiết bị. Con hãy nghỉ ngơi nhé!" }

        // Kiểm tra giới hạn tổng phút dùng trong ngày (nếu phụ huynh có đặt)
        val dailyLimitMin = profileObj.optInt("daily_limit_minutes", 0)
        val dailyExceeded = dailyLimitMin > 0 && prefs.todayTotalMinutes >= dailyLimitMin
        if (dailyExceeded) {
            mode = "study"
        }

        // Lịch trình tự động hàng ngày (GMT+7)
        if (scheduleObj.optBoolean("enabled", false)) {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"))
            val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

            if (scheduleObj.optBoolean("bedtime_enabled", false)) {
                val bStart = parseHHMM(scheduleObj.optString("bedtime_start", "22:00"), 22 * 60)
                val bEnd = parseHHMM(scheduleObj.optString("bedtime_end", "06:30"), 6 * 60 + 30)
                if (isInTimeWindow(nowMinutes, bStart, bEnd)) {
                    screenLocked = true
                    lockMsg = "🌙 Đã đến giờ đi ngủ (${scheduleObj.optString("bedtime_start", "22:00")}). Con hãy nghỉ ngơi nhé!"
                }
            }

            if (!screenLocked && scheduleObj.optBoolean("study_enabled", false)) {
                val sStart = parseHHMM(scheduleObj.optString("study_start", "19:30"), 19 * 60 + 30)
                val sEnd = parseHHMM(scheduleObj.optString("study_end", "21:30"), 21 * 60 + 30)
                if (isInTimeWindow(nowMinutes, sStart, sEnd)) {
                    mode = "study"
                }
            }
        }

        val allowedPkgs = ESSENTIAL_SYSTEM_PACKAGES.toMutableSet()
        val allowedDomains = mutableSetOf(
            "edushield-home.web.app",
            "edushield-home.firebaseapp.com",
            "edushield-home-default-rtdb.asia-southeast1.firebasedatabase.app"
        )

        val domArr = profileObj.optJSONArray("allowed_domains")
        if (domArr != null) {
            for (i in 0 until domArr.length()) {
                val d = domArr.optString(i, "").trim().lowercase().removePrefix("www.")
                if (d.isNotBlank()) {
                    allowedDomains.add(d)
                    EDU_DOMAIN_TO_PACKAGES[d]?.let { allowedPkgs.addAll(it) }
                }
            }
        } else {
            allowedDomains.addAll(listOf("olm.vn", "azota.vn", "vio.edu.vn", "ioe.vn"))
        }

        var allowBrowsers = false
        val exeArr = profileObj.optJSONArray("allowed_exes")
        if (exeArr != null) {
            for (i in 0 until exeArr.length()) {
                val item = exeArr.optString(i, "").trim().lowercase()
                if (item.isBlank()) continue
                if (item == "chrome.exe" || item == "msedge.exe" || item == "firefox.exe" || item == "coccoc.exe") {
                    allowBrowsers = true
                }
                EXE_TO_PACKAGES[item]?.let { allowedPkgs.addAll(it) }
                if (item.contains(".") && !item.endsWith(".exe")) {
                    allowedPkgs.add(item)
                }
            }
        } else {
            allowBrowsers = true
        }

        if (allowBrowsers) {
            allowedPkgs.addAll(MOBILE_BROWSERS)
        }

        if (mode == "study" || dailyExceeded) {
            allowedPkgs.remove("com.google.android.youtube")
            allowedPkgs.remove("com.zhiliaoapp.musically")
            allowedPkgs.remove("com.ss.android.ugc.trill")
            allowedPkgs.remove("com.roblox.client")
            allowedDomains.remove("youtube.com")
            allowedDomains.remove("tiktok.com")
        }

        return EffectivePolicy(
            isEnforcing = true,
            isScreenLocked = screenLocked,
            lockMessage = lockMsg,
            mode = mode,
            allowedPackages = allowedPkgs,
            allowedDomains = allowedDomains,
            allowBrowsers = allowBrowsers,
            dailyLimitExceeded = dailyExceeded
        )
    }

    fun isDomainAllowed(rawDomain: String, allowedDomains: Set<String>): Boolean {
        val d = rawDomain.trim().lowercase().trimEnd('.').removePrefix("www.")
        if (d.isBlank()) return true

        // Chặn các máy chủ DNS-over-HTTPS (DoH) để không lách bộ lọc web
        val dohHosts = setOf(
            "dns.google", "dns.google.com",
            "cloudflare-dns.com", "mozilla.cloudflare-dns.com", "one.one.one.one",
            "dns.quad9.net", "doh.opendns.com", "dns.adguard.com", "dns.nextdns.io"
        )
        if (dohHosts.contains(d)) return false

        if (d.endsWith(".googleapis.com") || d.endsWith(".gstatic.com") ||
            (d.endsWith(".google.com") && (d.startsWith("connectivitycheck") || d.startsWith("clients"))) ||
            d == "connectivitycheck.gstatic.com" || d.endsWith(".android.com")
        ) {
            return true
        }
        return allowedDomains.any { allowed ->
            d == allowed || d.endsWith(".$allowed")
        }
    }

    private fun parseHHMM(str: String, fallbackMinutes: Int): Int {
        return try {
            val parts = str.trim().split(":")
            parts[0].toInt() * 60 + parts[1].toInt()
        } catch (_: Exception) {
            fallbackMinutes
        }
    }

    private fun isInTimeWindow(nowMin: Int, startMin: Int, endMin: Int): Boolean {
        return if (startMin <= endMin) {
            nowMin in startMin until endMin
        } else {
            nowMin >= startMin || nowMin < endMin
        }
    }
}
