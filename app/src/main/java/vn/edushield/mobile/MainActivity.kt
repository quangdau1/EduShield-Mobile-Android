package vn.edushield.mobile
import android.view.accessibility.AccessibilityManager

import android.Manifest
import android.accessibilityservice.AccessibilityManager
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshPermissionButtons()
        if (prefs.familyId.isNotBlank()) {
            EduShieldSyncService.start(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = PrefsManager(this)

        findViewById<TextView>(R.id.tvAppHeaderTitle).text =
            "🛡️ EDUSHIELD MOBILE v${BuildConfig.VERSION_NAME.substringBefore("-")}"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        bindUiValues()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusAndSharedControls()
        refreshPermissionButtons()
        refreshUpdateBanner()
    }

    private fun bindUiValues() {
        findViewById<EditText>(R.id.etFamilyCode).setText(prefs.familyId)
        findViewById<EditText>(R.id.etDeviceName).setText(prefs.deviceName)
        if (!BuildConfig.USE_ACCESSIBILITY_GUARD && prefs.familyId.isBlank()) {
            prefs.isSharedDevice = true
        }
        if (prefs.isSharedDevice) {
            findViewById<RadioButton>(R.id.rbSharedFamily).isChecked = true
        } else {
            findViewById<RadioButton>(R.id.rbDedicatedChild).isChecked = true
        }
        findViewById<CheckBox>(R.id.cbAutoProtectOnScreenOff).isChecked = prefs.autoProtectOnScreenOff
    }

    private fun setupListeners() {
        findViewById<Button>(R.id.btnSaveConfig).setOnClickListener {
            val code = findViewById<EditText>(R.id.etFamilyCode).text.toString().trim().uppercase()
            val devName = findViewById<EditText>(R.id.etDeviceName).text.toString().trim()
            val newPin = findViewById<EditText>(R.id.etParentPin).text.toString().trim()
            val isShared = findViewById<RadioGroup>(R.id.rgDeviceMode).checkedRadioButtonId == R.id.rbSharedFamily

            if (!code.startsWith("GD") || code.length < 5) {
                Toast.makeText(this, "Vui lòng nhập đúng Mã Gia Đình (VD: GD123456)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (newPin.isNotEmpty() && newPin.length < 4) {
                Toast.makeText(this, "Mã PIN của Bố/Mẹ phải gồm 4 đến 6 chữ số.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (!prefs.hasPinSet() && newPin.isEmpty()) {
                Toast.makeText(this, "Vui lòng đặt Mã PIN bí mật của Bố/Mẹ (4-6 số) ở lần đầu cài đặt!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val btnSave = findViewById<Button>(R.id.btnSaveConfig)
            btnSave.isEnabled = false
            btnSave.text = "Đang đồng bộ danh sách app & máy chủ..."

            ioExecutor.execute {
                val exists = FirebaseRestClient.checkFamilyExists(code)
                if (exists) {
                    prefs.familyId = code
                    if (devName.isNotBlank()) prefs.deviceName = devName
                    prefs.isSharedDevice = isShared
                    if (newPin.isNotEmpty()) {
                        prefs.setParentPin(newPin)
                    }
                    InstalledAppsScanner.scanAndUpload(this, prefs)
                    UsageStatsTracker.collectAndUpload(this, prefs)
                }

                runOnUiThread {
                    btnSave.isEnabled = true
                    btnSave.text = "💾 Lưu Cấu Hình & Đồng Bộ Danh Sách App"

                    if (!exists) {
                        Toast.makeText(
                            this,
                            "❌ Không tìm thấy Mã Gia Đình [$code]. Kiểm tra lại trên Phuhuynh.html!",
                            Toast.LENGTH_LONG
                        ).show()
                        return@runOnUiThread
                    }

                    if (newPin.isNotEmpty()) {
                        findViewById<EditText>(R.id.etParentPin).setText("")
                    }

                    EduShieldSyncService.start(this)
                    refreshStatusAndSharedControls()
                    Toast.makeText(this, "✅ Đã kết nối & gửi danh sách app lên Phuhuynh.html!", Toast.LENGTH_LONG).show()
                }
            }
        }

        findViewById<Button>(R.id.btnEnableChildBorrow).setOnClickListener {
            showBorrowDurationDialog()
        }

        findViewById<Button>(R.id.btnExitChildBorrow).setOnClickListener {
            if (!prefs.isChildSessionActive) {
                Toast.makeText(this, "Máy đang ở Chế độ Bố/Mẹ sử dụng.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startActivity(Intent(this, ParentVerifyActivity::class.java).apply {
                putExtra("EXIT_CHILD_MODE", true)
            })
        }

        findViewById<CheckBox>(R.id.cbAutoProtectOnScreenOff).setOnCheckedChangeListener { _, isChecked ->
            prefs.autoProtectOnScreenOff = isChecked
        }

        findViewById<Button>(R.id.btnPermDeviceAdmin).setOnClickListener {
            val comp = ComponentName(this, EduShieldDeviceAdminReceiver::class.java)
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Kích hoạt để ngăn trẻ tự ý gỡ cài đặt EduShield Mobile."
                )
            }
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnPermAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnPermOverlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnPermVpn).setOnClickListener {
            val prep = VpnService.prepare(this)
            if (prep != null) {
                vpnPermissionLauncher.launch(prep)
            } else {
                if (prefs.familyId.isNotBlank()) EduShieldSyncService.start(this)
                Toast.makeText(this, "✅ Bộ lọc web VPN đã sẵn sàng!", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnPermBattery).setOnClickListener {
            try {
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        findViewById<Button>(R.id.btnPermUsageStats).setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        findViewById<Button>(R.id.btnDownloadUpdateNow).setOnClickListener {
            val url = prefs.latestAndroidApkUrl.ifBlank { "https://edushield-home.web.app" }
            prefs.settingsUnlockUntilMs = System.currentTimeMillis() + 180_000L
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    private fun refreshUpdateBanner() {
        val updateCard = findViewById<LinearLayout>(R.id.cardUpdateAvailable)
        val hasUpdate = prefs.latestAndroidVersionCode > BuildConfig.VERSION_CODE &&
            prefs.latestAndroidApkUrl.isNotBlank()
        updateCard.visibility = if (hasUpdate) View.VISIBLE else View.GONE
    }

    private fun showBorrowDurationDialog() {
        val options = arrayOf(
            "Không giới hạn giờ (điều khiển từ web)",
            "Cho con mượn 30 phút",
            "Cho con mượn 45 phút",
            "Cho con mượn 60 phút"
        )
        val minutes = longArrayOf(0L, 30L, 45L, 60L)

        AlertDialog.Builder(this)
            .setTitle("🔒 Bật Chế Độ Cho Con Mượn")
            .setItems(options) { _, which ->
                prefs.isChildSessionActive = true
                val m = minutes[which]
                prefs.childBorrowUntilMs = if (m > 0L) System.currentTimeMillis() + m * 60_000L else 0L
                EduShieldSyncService.start(this)
                refreshStatusAndSharedControls()
                Toast.makeText(
                    this,
                    "✅ Đã bật Chế độ Con dùng! Zalo, Ngân hàng & Game đã được khóa an toàn.",
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun refreshStatusAndSharedControls() {
        val banner = findViewById<LinearLayout>(R.id.cardStatusBanner)
        val tvTitle = findViewById<TextView>(R.id.tvActiveStateTitle)
        val tvDesc = findViewById<TextView>(R.id.tvActiveStateDesc)
        val tvUsage = findViewById<TextView>(R.id.tvTodayUsageSummary)
        val sharedBox = findViewById<LinearLayout>(R.id.cardSharedModeControl)
        val tvSharedInfo = findViewById<TextView>(R.id.tvSharedTimerInfo)

        if (prefs.familyId.isBlank()) {
            banner.setBackgroundResource(R.drawable.bg_banner_info)
            tvTitle.text = "Trạng thái: Chưa kích hoạt"
            tvDesc.text = if (BuildConfig.USE_ACCESSIBILITY_GUARD) {
                "Nhập Mã Gia Đình (GDxxxxxx), đặt Mã PIN bố/mẹ và bật đủ 6 quyền bên dưới."
            } else {
                "Bản Dùng Chung (KHÔNG Trợ năng - An toàn Ngân hàng & VNeID). Nhập Mã Gia Đình, đặt Mã PIN và bật đủ 5 quyền bên dưới."
            }
            tvUsage.visibility = View.GONE
            sharedBox.visibility = View.GONE
            return
        }

        if (UsageStatsTracker.hasUsageStatsPermission(this)) {
            tvUsage.visibility = View.VISIBLE
            tvUsage.text = "⏱️ Thời gian dùng hôm nay: ${prefs.todayTotalMinutes} phút (Giải trí: ${prefs.todayEntertainmentMinutes} phút)"
        } else {
            tvUsage.visibility = View.GONE
        }

        if (prefs.isSharedDevice) {
            sharedBox.visibility = View.VISIBLE
            if (prefs.isChildSessionActive) {
                banner.setBackgroundResource(R.drawable.bg_banner_child)
                tvTitle.text = "🔒 CHẾ ĐỘ CON DÙNG ĐANG BẬT (${prefs.familyId})"
                tvDesc.text = "Ứng dụng cá nhân của bố/mẹ & game đã khóa. Bấm 'Bố/Mẹ Nhận Lại' khi thu máy."
                tvSharedInfo.text = if (prefs.childBorrowUntilMs > 0L) {
                    val leftMin = maxOf(0L, (prefs.childBorrowUntilMs - System.currentTimeMillis()) / 60_000L)
                    "Đang cho con mượn • Còn lại khoảng $leftMin phút."
                } else {
                    "Đang cho con mượn (theo lịch & lệnh từ Phuhuynh.html)."
                }
            } else {
                banner.setBackgroundResource(R.drawable.bg_banner_info)
                tvTitle.text = "🔓 BỐ/MẸ ĐANG DÙNG MÁY (${prefs.familyId})"
                tvDesc.text = "Lá chắn chống gỡ app vẫn chạy ngầm. Bấm 'Cho Con Mượn' trước khi đưa máy cho con."
                tvSharedInfo.text = "Hiện tại: Bố/Mẹ đang sử dụng máy bình thường."
            }
        } else {
            sharedBox.visibility = View.GONE
            banner.setBackgroundResource(R.drawable.bg_banner_info)
            tvTitle.text = "🛡️ ĐANG BẢO VỆ MÁY CON 24/7 (${prefs.familyId})"
            tvDesc.text = "Thiết bị đồng bộ tự động mỗi 5 giây với trang quản lý Phuhuynh.html."
        }
    }

    private fun refreshPermissionButtons() {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val comp = ComponentName(this, EduShieldDeviceAdminReceiver::class.java)
        stylePermButton(
            findViewById(R.id.btnPermDeviceAdmin),
            dpm.isAdminActive(comp),
            "1. Quyền Quản trị thiết bị (Chống xóa app)"
        )

        val btnAcc = findViewById<Button>(R.id.btnPermAccessibility)
        if (BuildConfig.USE_ACCESSIBILITY_GUARD) {
            btnAcc.visibility = View.VISIBLE
            stylePermButton(
                btnAcc,
                isAccessibilityEnabled(),
                "2. Dịch vụ Trợ năng (Khóa app & chia đôi màn hình)"
            )
        } else {
            btnAcc.visibility = View.GONE
        }

        stylePermButton(
            findViewById(R.id.btnPermOverlay),
            Settings.canDrawOverlays(this),
            "3. Quyền hiển thị trên ứng dụng khác"
        )

        stylePermButton(
            findViewById(R.id.btnPermVpn),
            VpnService.prepare(this) == null,
            "4. Bộ lọc web cục bộ (VPN DNS chặn web & DoT)"
        )

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        stylePermButton(
            findViewById(R.id.btnPermBattery),
            pm.isIgnoringBatteryOptimizations(packageName),
            "5. Bỏ qua tối ưu hóa pin (Chạy ngầm bền bỉ)"
        )

        stylePermButton(
            findViewById(R.id.btnPermUsageStats),
            UsageStatsTracker.hasUsageStatsPermission(this),
            if (BuildConfig.USE_ACCESSIBILITY_GUARD)
                "6. Quyền thống kê thời gian dùng ứng dụng"
            else
                "5. Quyền thống kê & khóa ứng dụng (BẮT BUỘC thay Trợ năng)"
        )
    }

    private fun stylePermButton(btn: Button, granted: Boolean, baseLabel: String) {
        if (granted) {
            btn.text = "✅ $baseLabel"
            btn.backgroundTintList = ContextCompat.getColorStateList(this, android.R.color.holo_green_dark)
        } else {
            btn.text = "❌ $baseLabel"
            btn.backgroundTintList = ContextCompat.getColorStateList(this, android.R.color.darker_gray)
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, AppGuardAccessibilityService::class.java).flattenToString()
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            if (splitter.next().equals(expected, ignoreCase = true)) return true
        }
        return am.isEnabled && enabledServices.contains(packageName)
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }
}
