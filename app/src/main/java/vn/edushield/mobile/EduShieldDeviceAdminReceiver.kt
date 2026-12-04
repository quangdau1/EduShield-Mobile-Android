package vn.edushield.mobile

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

class EduShieldDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        return "Cảnh báo: EduShield Mobile đang bảo vệ giờ học của con. Cần xác thực của phụ huynh trước khi tắt!"
    }
}
