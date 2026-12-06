package vn.edushield.mobile

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object UsageStatsTracker {

    private val IGNORED_TRACKING_PKGS = setOf(
        "vn.edushield.mobile",
        "com.android.systemui",
        "com.android.settings",
        "com.android.launcher",
        "com.android.launcher3",
        "com.sec.android.app.launcher",
        "com.miui.home",
        "com.oppo.launcher"
    )

    private val KNOWN_ENTERTAINMENT_KEYWORDS = listOf(
        "youtube", "tiktok", "musically", "roblox", "garena", "pubg",
        "freefire", "minecraft", "facebook", "instagram", "netflix", "game"
    )

    fun hasUsageStatsPermission(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun getForegroundPackage(context: Context, fallbackPkg: String = ""): String {
        if (!hasUsageStatsPermission(context)) return fallbackPkg
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val found = queryLatestResumedPackage(usm, now - 10_000L, now)
                ?: queryLatestResumedPackage(usm, now - 300_000L, now)
            found ?: fallbackPkg
        } catch (_: Exception) {
            fallbackPkg
        }
    }

    private fun queryLatestResumedPackage(usm: UsageStatsManager, begin: Long, end: Long): String? {
        val events = usm.queryEvents(begin, end) ?: return null
        val event = UsageEvents.Event()
        var latestPkg: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val isResumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            if (isResumed && !event.packageName.isNullOrBlank()) {
                latestPkg = event.packageName.lowercase().trim()
            }
        }
        return latestPkg
    }

    fun collectAndUpload(context: Context, prefs: PrefsManager) {
        val famId = prefs.familyId
        if (famId.isBlank() || !hasUsageStatsPermission(context)) return

        val tz = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
        val cal = Calendar.getInstance(tz).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfDay = cal.timeInMillis
        val now = System.currentTimeMillis()
        if (now <= startOfDay) return

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val stats = try {
            usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, now)
        } catch (_: Exception) {
            emptyList()
        }

        val pm = context.packageManager
        val perPkgMs = mutableMapOf<String, Long>()
        for (us in stats) {
            val pkg = us.packageName?.lowercase()?.trim() ?: continue
            if (pkg.isBlank() || IGNORED_TRACKING_PKGS.contains(pkg)) continue
            if (us.lastTimeUsed < startOfDay) continue
            val fg = us.totalTimeInForeground
            if (fg >= 60_000L) {
                perPkgMs[pkg] = (perPkgMs[pkg] ?: 0L) + fg
            }
        }

        var totalMin = 0
        var entMin = 0
        val appEntries = mutableListOf<Triple<String, String, Int>>() // (pkg, label, minutes)

        for ((pkg, ms) in perPkgMs) {
            val mins = (ms / 60_000L).toInt()
            if (mins <= 0) continue
            totalMin += mins
            val isEnt = KNOWN_ENTERTAINMENT_KEYWORDS.any { pkg.contains(it) }
            if (isEnt) entMin += mins

            val label = try {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString().trim().ifBlank { pkg }
            } catch (_: Exception) {
                pkg
            }
            appEntries.add(Triple(pkg, label.take(44), mins))
        }

        prefs.todayTotalMinutes = totalMin
        prefs.todayEntertainmentMinutes = entMin

        val topApps = appEntries.sortedByDescending { it.third }.take(20)
        val appsArr = JSONArray()
        for ((pkg, label, mins) in topApps) {
            appsArr.put(JSONObject().apply {
                put("pkg", pkg.take(80))
                put("name", label)
                put("minutes", mins)
            })
        }

        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
        val payload = JSONObject().apply {
            put("date_str", sdf.format(cal.time))
            put("hostname", prefs.deviceName.take(64))
            put("total_minutes", totalMin)
            put("entertainment_minutes", entMin)
            put("updated_at", now)
            put("apps", appsArr)
        }

        FirebaseRestClient.uploadAppUsage(famId, prefs.deviceId, payload)
    }
}
