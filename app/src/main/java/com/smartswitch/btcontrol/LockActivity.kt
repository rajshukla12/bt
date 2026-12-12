package com.smartswitch.btcontrol

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

/** PIN / fingerprint lock shown when "App PIN lock" is on. */
@SuppressLint("SetTextI18n")
class LockActivity : AppCompatActivity() {

    private var entered = ""
    private lateinit var dots: TextView
    private lateinit var msg: TextView
    private var wrong = 0
    private var lockedUntil = 0L
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this) { finishAffinity() }

        val pinLen = Config.pin(this).length.coerceAtLeast(4)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundResource(R.drawable.bg_header)
            setPadding(dp(24), dp(56), dp(24), dp(24))
        }

        val logoFrame = LinearLayout(this).apply {
            setBackgroundResource(R.drawable.bg_logo_circle)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.school_logo)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(80), dp(80)))
        }
        root.addView(logoFrame, LinearLayout.LayoutParams(dp(104), dp(104)))

        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(0xFFFFFFFF.toInt()); textSize = 22f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(4))
        })
        msg = TextView(this).apply {
            text = "Enter PIN"
            setTextColor(0xDDFFFFFF.toInt()); textSize = 15f
            gravity = Gravity.CENTER
        }
        root.addView(msg)

        dots = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt()); textSize = 30f
            letterSpacing = 0.4f
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(24))
        }
        root.addView(dots)
        updateDots(pinLen)

        val pad = GridLayout(this).apply { columnCount = 3 }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "bio", "0", "del")
        val bioAvailable = Config.biometric(this) &&
            BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        keys.forEach { k ->
            val b = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = when (k) { "bio" -> if (bioAvailable) "👆" else ""; "del" -> "⌫"; else -> k }
                textSize = 24f
                setTextColor(0xFFFFFFFF.toInt())
                strokeColor = android.content.res.ColorStateList.valueOf(0x55FFFFFF)
                cornerRadius = dp(36)
                isEnabled = !(k == "bio" && !bioAvailable)
                if (k == "bio" && !bioAvailable) strokeWidth = 0
                setOnClickListener { onKey(k, pinLen) }
            }
            val lp = GridLayout.LayoutParams().apply {
                width = dp(72); height = dp(72)
                setMargins(dp(10), dp(8), dp(10), dp(8))
            }
            pad.addView(b, lp)
        }
        root.addView(pad, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply {
            text = getString(R.string.credit)
            setTextColor(0x99FFFFFF.toInt()); textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, 0)
        })

        setContentView(root)
        window.statusBarColor = ContextCompat.getColor(this, R.color.brand_dark)

        if (bioAvailable) handler.postDelayed({ showBiometric() }, 300)
    }

    private fun onKey(k: String, pinLen: Int) {
        if (SystemClock.elapsedRealtime() < lockedUntil) return
        when (k) {
            "del" -> if (entered.isNotEmpty()) entered = entered.dropLast(1)
            "bio" -> { showBiometric(); return }
            else -> if (entered.length < pinLen) entered += k
        }
        updateDots(pinLen)
        if (entered.length == pinLen) check(pinLen)
    }

    private fun check(pinLen: Int) {
        if (entered == Config.pin(this)) {
            unlock()
            return
        }
        wrong++
        entered = ""
        ObjectAnimator.ofFloat(dots, "translationX", 0f, 25f, -25f, 15f, -15f, 0f).setDuration(350).start()
        if (wrong >= 5) {
            lockedUntil = SystemClock.elapsedRealtime() + 30_000
            msg.text = "Too many attempts – wait 30 seconds"
            handler.postDelayed({ wrong = 0; msg.text = "Enter PIN" }, 30_000)
        } else {
            msg.text = "Wrong PIN (${5 - wrong} tries left)"
        }
        updateDots(pinLen)
    }

    private fun updateDots(pinLen: Int) {
        dots.text = "●".repeat(entered.length) + "○".repeat(pinLen - entered.length)
    }

    private fun showBiometric() {
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { unlock() }
            })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Smart Home Automation")
            .setSubtitle("Use your fingerprint or face")
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            .build()
        try { prompt.authenticate(info) } catch (_: Exception) {}
    }

    private fun unlock() {
        Session.unlocked = true
        Session.backgroundAt = 0
        finish()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
