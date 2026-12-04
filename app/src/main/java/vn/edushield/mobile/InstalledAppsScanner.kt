package vn.edushield.mobile

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject

object InstalledAppsScanner {

    private val EXCLUDED_SYSTEM_PREFIXES = listOf(
        "com.android.settings",
        "com.android.systemui",
        "com.android.phone",
        "com.android.server",
        "com.android.providers",
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.packageinstaller",
        "com.samsung.android.incallui",
        "com.miui.securitycenter"
    )

    fun scanAndUpload(context: Context, prefs: PrefsManager) {
        val famId = prefs.familyId
        if (famId.isBlank()) return

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val resolveList = try {
            pm.queryIntentActivities(mainIntent, 0)
        } catch (_: Exception) {
            emptyList()
        }

        val seenPkgs = mutableSetOf<String>()
        val items = mutableListOf<Pair<String, String>>() // (pkg, label)

        for (ri in resolveList) {
            val ai = ri.activityInfo?.applicationInfo ?: continue
            val pkg = ai.packageName?.lowercase()?.trim() ?: continue
            if (pkg.isBlank() || pkg == context.packageName || seenPkgs.contains(pkg)) continue
            if (EXCLUDED_SYSTEM_PREFIXES.any { pkg.startsWith(it) }) continue

            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSystem = (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            // Giữ toàn bộ ứng dụng cài thêm + các app quan trọng như YouTube, Chrome, Facebook...
            val isImportantPreinstalled = pkg.contains("youtube") || pkg.contains("chrome") ||
                pkg.contains("facebook") || pkg.contains("tiktok") || pkg.contains("netflix") ||
                pkg.contains("browser") || pkg.contains("zalo")

            if (isSystem && !isUpdatedSystem && !isImportantPreinstalled) continue

            seenPkgs.add(pkg)
            val label = try {
                pm.getApplicationLabel(ai).toString().trim().ifBlank { pkg }
            } catch (_: Exception) {
                pkg
            }
            items.add(pkg to label.take(48))
        }

        val sorted = items.sortedBy { it.second.lowercase() }.take(120)
        val appsArray = JSONArray()
        for ((pkg, label) in sorted) {
            appsArray.put(JSONObject().apply {
                put("pkg", pkg.take(80))
                put("name", label)
            })
        }

        val rootPayload = JSONObject().apply {
            put("hostname", prefs.deviceName.take(64))
            put("updated_at", System.currentTimeMillis())
            put("apps", appsArray)
        }

        FirebaseRestClient.uploadInstalledApps(famId, prefs.deviceId, rootPayload)
    }
}
