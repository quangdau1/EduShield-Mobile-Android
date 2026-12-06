package vn.edushield.mobile

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object FirebaseRestClient {
    private const val DB_BASE = "https://edushield-home-default-rtdb.asia-southeast1.firebasedatabase.app"

    fun getJson(path: String): JSONObject? {
        return try {
            val url = URL("$DB_BASE/$path.json")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7000
                readTimeout = 7000
            }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
                if (body.isBlank() || body == "null") null else JSONObject(body)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun putJson(path: String, payload: JSONObject): Boolean {
        return try {
            val url = URL("$DB_BASE/$path.json")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        }
    }

    fun checkFamilyExists(familyId: String): Boolean {
        if (familyId.isBlank()) return false
        val lic = getJson("families/$familyId/license")
        return lic != null && lic.has("expires_at")
    }

    fun sendHeartbeat(familyId: String, deviceId: String, hostname: String, activeUser: String) {
        if (familyId.isBlank()) return
        val obj = JSONObject().apply {
            put("hostname", hostname.take(64))
            put("active_user", activeUser.take(64))
            put("version", BuildConfig.VERSION_NAME.take(32))
            put("last_seen", System.currentTimeMillis())
        }
        putJson("families/$familyId/rooms/HOME/machines/$deviceId", obj)
    }

    fun logViolation(familyId: String, hostname: String, exeInfo: String, userLabel: String) {
        if (familyId.isBlank()) return
        val key = "v_${System.currentTimeMillis()}_${(100..999).random()}"
        val obj = JSONObject().apply {
            put("hostname", hostname.take(64))
            put("exe", exeInfo.take(128))
            put("user", userLabel.take(64))
            put("timestamp", System.currentTimeMillis())
        }
        putJson("families/$familyId/rooms/HOME/violations/$key", obj)
    }

    // Gửi cảnh báo bảo mật tức thì (KHÔNG chứa GPS / vị trí)
    fun sendSecurityAlert(familyId: String, hostname: String, code: String, message: String) {
        if (familyId.isBlank()) return
        val key = "a_${System.currentTimeMillis()}_${(100..999).random()}"
        val obj = JSONObject().apply {
            put("hostname", hostname.take(64))
            put("code", code.take(48))
            put("message", message.take(200))
            put("timestamp", System.currentTimeMillis())
        }
        putJson("families/$familyId/rooms/HOME/alerts/$key", obj)
        logViolation(familyId, hostname, "[$code] $message".take(80), "Canh bao khan cap")
    }

    fun requestDomainAccess(familyId: String, domain: String): Boolean {
        if (familyId.isBlank() || domain.isBlank()) return false
        val clean = domain.lowercase().trim().removePrefix("www.")
        val key = clean.replace(".", "_")
        val obj = JSONObject().apply {
            put("domain", clean.take(150))
            put("status", "pending")
            put("count", 1)
        }
        return putJson("families/$familyId/rooms/HOME/requests/$key", obj)
    }

    fun requestAppAccess(familyId: String, pkg: String, appLabel: String, hostname: String): Boolean {
        if (familyId.isBlank() || pkg.isBlank()) return false
        val cleanPkg = pkg.lowercase().trim()
        val key = "app_" + cleanPkg.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(76)
        val obj = JSONObject().apply {
            put("domain", "app:$cleanPkg".take(150))
            put("type", "app")
            put("exe", cleanPkg.take(120))
            put("app_name", appLabel.take(64))
            put("hostname", hostname.take(64))
            put("status", "pending")
            put("count", 1)
            put("timestamp", System.currentTimeMillis())
        }
        return putJson("families/$familyId/rooms/HOME/requests/$key", obj)
    }

    fun uploadInstalledApps(familyId: String, deviceId: String, payload: JSONObject): Boolean {
        if (familyId.isBlank()) return false
        return putJson("families/$familyId/rooms/HOME/android_apps/$deviceId", payload)
    }

    fun uploadAppUsage(familyId: String, deviceId: String, payload: JSONObject): Boolean {
        if (familyId.isBlank()) return false
        return putJson("families/$familyId/rooms/HOME/app_usage/$deviceId", payload)
    }
}
