package vn.edushield.mobile

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class ParentVerifyActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private val handler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var autoChallenge = false
    private var unlockSettings = false
    private var exitChildMode = false
    private var countdownSec = 5

    private val countdownRunnable = object : Runnable {
        override fun run() {
            if (!autoChallenge) return
            if (countdownSec <= 0) {
                prefs.isChildSessionActive = true
                EduShieldSyncService.start(this@ParentVerifyActivity)
                ioExecutor.execute {
                    FirebaseRestClient.sendSecurityAlert(
                        prefs.familyId,
                        "[Android-Chung] ${prefs.deviceName}",
                        "CANH_BAO_MO_MAY_CHUA_XAC_THUC",
                        "Mở khóa màn hình nhưng không xác thực Vân tay / PIN Bố Mẹ sau 5 giây!"
                    )
                }
                Toast.makeText(
                    this@ParentVerifyActivity,
                    "Đã tự động bật Chế độ Con dùng!",
                    Toast.LENGTH_SHORT
                ).show()
                finish()
                return
            }
            findViewById<TextView>(R.id.tvVerifySubtitle).text =
                "Chạm vân tay hoặc nhập Mã PIN EduShield trong ${countdownSec}s (nếu không máy tự khóa sang Chế độ Con)."
            countdownSec--
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_parent_verify)
        prefs = PrefsManager(this)

        autoChallenge = intent.getBooleanExtra("AUTO_CHALLENGE", false)
        unlockSettings = intent.getBooleanExtra("UNLOCK_SETTINGS", false)
        exitChildMode = intent.getBooleanExtra("EXIT_CHILD_MODE", false)

        if (!prefs.hasPinSet() && !canUseBiometric()) {
            onAuthenticatedSuccess()
            return
        }

        val btnBio = findViewById<Button>(R.id.btnVerifyBiometric)
        val btnPin = findViewById<Button>(R.id.btnVerifyConfirmPin)
        val btnChild = findViewById<Button>(R.id.btnSwitchToChildNow)
        val etPin = findViewById<EditText>(R.id.etVerifyPin)

        btnChild.visibility = if (autoChallenge) View.VISIBLE else View.GONE
        btnChild.setOnClickListener {
            handler.removeCallbacks(countdownRunnable)
            prefs.isChildSessionActive = true
            EduShieldSyncService.start(this)
            finish()
        }

        btnPin.setOnClickListener {
            val entered = etPin.text.toString()
            if (prefs.verifyParentPin(entered)) {
                onAuthenticatedSuccess()
            } else {
                Toast.makeText(this, "Sai Mã PIN của Bố/Mẹ!", Toast.LENGTH_SHORT).show()
            }
        }

        if (canUseBiometric()) {
            btnBio.setOnClickListener { showBiometricPrompt() }
            showBiometricPrompt()
        } else {
            btnBio.visibility = View.GONE
        }

        if (autoChallenge) {
            handler.post(countdownRunnable)
        }
    }

    private fun canUseBiometric(): Boolean {
        val bm = BiometricManager.from(this)
        return bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun showBiometricPrompt() {
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                onAuthenticatedSuccess()
            }
        })

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Xác thực Phụ Huynh")
            .setSubtitle("Chạm vân tay hoặc khuôn mặt của Bố/Mẹ")
            .setNegativeButtonText("Dùng Mã PIN")
            .build()

        try {
            prompt.authenticate(info)
        } catch (_: Exception) {
        }
    }

    private fun onAuthenticatedSuccess() {
        handler.removeCallbacks(countdownRunnable)
        if (unlockSettings) {
            prefs.settingsUnlockUntilMs = System.currentTimeMillis() + 60_000L
            Toast.makeText(this, "Đã mở quyền Cài đặt trong 60 giây.", Toast.LENGTH_SHORT).show()
        } else {
            prefs.isChildSessionActive = false
            prefs.childBorrowUntilMs = 0L
            prefs.settingsUnlockUntilMs = System.currentTimeMillis() + 60_000L
            EduShieldSyncService.start(this)
            Toast.makeText(this, "✅ Đã chuyển về Chế độ Bố/Mẹ!", Toast.LENGTH_SHORT).show()
            if (exitChildMode) {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                })
            }
        }
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(countdownRunnable)
        ioExecutor.shutdownNow()
        super.onDestroy()
    }
}
