package vn.edushield.mobile

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest
import java.util.UUID

class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences("edushield_mobile_prefs", Context.MODE_PRIVATE)
    private val prefsContext = context.applicationContext

    var familyId: String
        get() = prefs.getString("family_id", "") ?: ""
        set(value) = prefs.edit().putString("family_id", value.trim().uppercase()).apply()

    var deviceName: String
        get() {
            val saved = prefs.getString("device_name", "") ?: ""
            if (saved.isNotBlank()) return saved
            val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            return if (model.length > 36) model.substring(0, 36) else model
        }
        set(value) = prefs.edit().putString("device_name", value.trim()).apply()

    val deviceId: String
        get() {
            var id = prefs.getString("device_id", "") ?: ""
            if (id.isBlank()) {
                val androidId = try {
                    Settings.Secure.getString(
                        prefsContext.contentResolver,
                        Settings.Secure.ANDROID_ID
                    )
                } catch (_: Exception) {
                    null
                }
                id = "AND_" + (androidId ?: UUID.randomUUID().toString().replace("-", "").take(12)).uppercase()
                prefs.edit().putString("device_id", id).apply()
            }
            return id
        }

    var isSharedDevice: Boolean
        get() = prefs.getBoolean("is_shared_device", false)
        set(value) = prefs.edit().putBoolean("is_shared_device", value).apply()

    var isChildSessionActive: Boolean
        get() = prefs.getBoolean("is_child_session_active", false)
        set(value) = prefs.edit().putBoolean("is_child_session_active", value).apply()

    var childBorrowUntilMs: Long
        get() = prefs.getLong("child_borrow_until_ms", 0L)
        set(value) = prefs.edit().putLong("child_borrow_until_ms", value).apply()

    var autoProtectOnScreenOff: Boolean
        get() = prefs.getBoolean("auto_protect_screen_off", true)
        set(value) = prefs.edit().putBoolean("auto_protect_screen_off", value).apply()

    var settingsUnlockUntilMs: Long
        get() = prefs.getLong("settings_unlock_until_ms", 0L)
        set(value) = prefs.edit().putLong("settings_unlock_until_ms", value).apply()

    fun hasPinSet(): Boolean = !prefs.getString("parent_pin_hash", "").isNullOrBlank()

    fun setParentPin(rawPin: String) {
        val clean = rawPin.trim()
        if (clean.length < 4) return
        prefs.edit().putString("parent_pin_hash", sha256("EDUSHIELD_SALT_$clean")).apply()
    }

    fun verifyParentPin(rawPin: String): Boolean {
        val savedHash = prefs.getString("parent_pin_hash", "") ?: ""
        if (savedHash.isBlank()) return true
        return savedHash == sha256("EDUSHIELD_SALT_${rawPin.trim()}")
    }

    var profileJson: String
        get() = prefs.getString("cached_profile_json", "") ?: ""
        set(value) = prefs.edit().putString("cached_profile_json", value).apply()

    var scheduleJson: String
        get() = prefs.getString("cached_schedule_json", "") ?: ""
        set(value) = prefs.edit().putString("cached_schedule_json", value).apply()

    var licenseExpiresAt: Long
        get() = prefs.getLong("license_expires_at", 0L)
        set(value) = prefs.edit().putLong("license_expires_at", value).apply()

    var lastBlockedDomain: String
        get() = prefs.getString("last_blocked_domain", "") ?: ""
        set(value) = prefs.edit().putString("last_blocked_domain", value).apply()

    // Thống kê sử dụng trong ngày (phút)
    var todayTotalMinutes: Int
        get() = prefs.getInt("today_total_minutes", 0)
        set(value) = prefs.edit().putInt("today_total_minutes", value).apply()

    var todayEntertainmentMinutes: Int
        get() = prefs.getInt("today_entertainment_minutes", 0)
        set(value) = prefs.edit().putInt("today_entertainment_minutes", value).apply()

    // Kiểm tra cập nhật phiên bản mới
    var latestAndroidVersionCode: Int
        get() = prefs.getInt("latest_android_version_code", BuildConfig.VERSION_CODE)
        set(value) = prefs.edit().putInt("latest_android_version_code", value).apply()

    var latestAndroidApkUrl: String
        get() = prefs.getString("latest_android_apk_url", "") ?: ""
        set(value) = prefs.edit().putString("latest_android_apk_url", value).apply()

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
