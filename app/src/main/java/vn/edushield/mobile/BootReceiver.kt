package vn.edushield.mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val prefs = PrefsManager(context)
            if (prefs.familyId.isNotBlank()) {
                if (prefs.isSharedDevice && prefs.autoProtectOnScreenOff) {
                    prefs.isChildSessionActive = true
                }
                EduShieldSyncService.start(context)
            }
        }
    }
}
