package vn.edushield.mobile

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class LockOverlayActivity : AppCompatActivity() {

    companion object {
        @Volatile var isCurrentlyVisible = false
    }

    private lateinit var prefs: PrefsManager
    private val ioExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lock_overlay)
        prefs = PrefsManager(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                goHomeScreen()
            }
        })

        renderFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        renderFromIntent(intent)
    }

    private fun renderFromIntent(intent: Intent?) {
        val title = intent?.getStringExtra("LOCK_TITLE") ?: "🛡️ ỨNG DỤNG ĐANG TẠM KHÓA"
        val msg = intent?.getStringExtra("LOCK_MSG")
            ?: "Ứng dụng này không nằm trong danh sách được phép sử dụng trong Giờ Học Tập."
        val blockedDomain = intent?.getStringExtra("BLOCKED_DOMAIN") ?: ""
        val blockedAppPkg = intent?.getStringExtra("BLOCKED_APP_PKG") ?: ""
        val blockedAppLabel = intent?.getStringExtra("BLOCKED_APP_LABEL") ?: blockedAppPkg

        findViewById<TextView>(R.id.tvLockTitle).text = title
        findViewById<TextView>(R.id.tvLockMessage).text = msg

        val boxDomain = findViewById<LinearLayout>(R.id.boxRequestDomain)
        val tvDomain = findViewById<TextView>(R.id.tvBlockedDomainLabel)
        val btnRequest = findViewById<Button>(R.id.btnSendDomainRequest)

        if (blockedDomain.isNotBlank()) {
            boxDomain.visibility = View.VISIBLE
            tvDomain.text = "Trang web: $blockedDomain"
            btnRequest.isEnabled = true
            btnRequest.text = "📩 Xin Phép Bố/Mẹ Mở Trang Web Này"
            btnRequest.setOnClickListener {
                btnRequest.isEnabled = false
                btnRequest.text = "Đang gửi yêu cầu..."
                ioExecutor.execute {
                    val ok = FirebaseRestClient.requestDomainAccess(prefs.familyId, blockedDomain)
                    runOnUiThread {
                        if (ok) {
                            btnRequest.text = "✅ Đã gửi yêu cầu! Hãy đợi bố/mẹ duyệt"
                            Toast.makeText(this, "Đã gửi xin phép mở trang $blockedDomain", Toast.LENGTH_LONG).show()
                        } else {
                            btnRequest.isEnabled = true
                            btnRequest.text = "📩 Thử gửi lại yêu cầu"
                            Toast.makeText(this, "Không gửi được, kiểm tra kết nối mạng", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } else if (blockedAppPkg.isNotBlank()) {
            boxDomain.visibility = View.VISIBLE
            tvDomain.text = "Ứng dụng: $blockedAppLabel"
            btnRequest.isEnabled = true
            btnRequest.text = "📩 Xin Phép Bố/Mẹ Mở Ứng Dụng Này"
            btnRequest.setOnClickListener {
                btnRequest.isEnabled = false
                btnRequest.text = "Đang gửi yêu cầu..."
                ioExecutor.execute {
                    val okReq = FirebaseRestClient.requestAppAccess(
                        prefs.familyId, blockedAppPkg, blockedAppLabel, prefs.deviceName
                    )
                    runOnUiThread {
                        if (okReq) {
                            btnRequest.text = "✅ Đã gửi yêu cầu! Hãy đợi bố/mẹ duyệt"
                            Toast.makeText(this, "Đã gửi xin phép mở $blockedAppLabel", Toast.LENGTH_LONG).show()
                        } else {
                            btnRequest.isEnabled = true
                            btnRequest.text = "📩 Thử gửi lại yêu cầu"
                            Toast.makeText(this, "Không gửi được (hoặc ứng dụng trong Sổ đen)", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } else {
            boxDomain.visibility = View.GONE
        }

        findViewById<Button>(R.id.btnBackHome).setOnClickListener {
            goHomeScreen()
        }

        findViewById<Button>(R.id.btnParentUnlockNow).setOnClickListener {
            val verify = Intent(this, ParentVerifyActivity::class.java).apply {
                putExtra("EXIT_CHILD_MODE", true)
            }
            startActivity(verify)
        }
    }

    private fun goHomeScreen() {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(home)
        finish()
    }

    override fun onResume() {
        super.onResume()
        isCurrentlyVisible = true
    }

    override fun onPause() {
        super.onPause()
        isCurrentlyVisible = false
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }
}
