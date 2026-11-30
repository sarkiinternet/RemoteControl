package com.devicecontrol.remote.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import com.devicecontrol.remote.databinding.ActivityOnboardingBinding
import com.devicecontrol.remote.util.AccessibilityHelper

class OnboardingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOnboardingBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnBattery.setOnClickListener {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            try {
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        binding.btnContinue.setOnClickListener {
            startActivity(Intent(this, DeviceStatusActivity::class.java))
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val a11yOk = AccessibilityHelper.isEnabled(this)
        val batteryOk = !AccessibilityHelper.isBatteryOptimized(this)

        binding.tvAccessStatus.text = if (a11yOk) "✓ Enabled" else "✗ Not enabled"
        binding.tvAccessStatus.setTextColor(if (a11yOk) 0xFF2E7D32.toInt() else 0xFFC62828.toInt())

        binding.tvBatteryStatus.text = if (batteryOk) "✓ Exempted" else "✗ Still optimized"
        binding.tvBatteryStatus.setTextColor(if (batteryOk) 0xFF2E7D32.toInt() else 0xFFC62828.toInt())

        binding.btnContinue.isEnabled = a11yOk && batteryOk
    }
}
