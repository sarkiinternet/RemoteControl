package com.devicecontrol.remote.ui

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.devicecontrol.remote.databinding.ActivityDeviceStatusBinding
import com.devicecontrol.remote.service.CommandService
import com.devicecontrol.remote.service.ScreenCaptureService
import com.devicecontrol.remote.util.DeviceInfo

/**
 * Shown on non-admin devices: confirms registration and offers screen-share start.
 */
class DeviceStatusActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDeviceStatusBinding
    private var sharing = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenCaptureService.start(this, result.resultCode, result.data!!)
            sharing = true
            updateShareButton()
            Toast.makeText(this, "Screen share started", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Screen share cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceStatusBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.tvModel.text = DeviceInfo.model()
        binding.tvDeviceId.text = "ID: ${DeviceInfo.deviceId(this)}"
        binding.tvStatus.text = "Listening for commands from admin…"

        CommandService.start(this)

        binding.btnScreenShare.setOnClickListener {
            if (sharing) {
                ScreenCaptureService.stop(this)
                sharing = false
                updateShareButton()
                Toast.makeText(this, "Screen share stopped", Toast.LENGTH_SHORT).show()
            } else {
                val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projectionLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }
    }

    private fun updateShareButton() {
        binding.btnScreenShare.text = if (sharing) "Stop screen share" else "Start screen share"
    }
}
