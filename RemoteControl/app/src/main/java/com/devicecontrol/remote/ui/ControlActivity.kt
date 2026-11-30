package com.devicecontrol.remote.ui

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.devicecontrol.remote.databinding.ActivityControlBinding
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.storage.FirebaseStorage
import java.util.UUID

/**
 * Admin control screen with optional live screen mirror.
 * Polls Firebase Storage /frames/{deviceId}.jpg every 500 ms and draws it
 * as the touchpad background. Taps/swipes are mapped using the device's
 * real screen dimensions from meta.
 */
class ControlActivity : AppCompatActivity() {

    private lateinit var binding: ActivityControlBinding
    private lateinit var targetId: String
    private var remoteWidth = 1080f
    private var remoteHeight = 1920f

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var pollRunnable: Runnable? = null
    private var frameFetchInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityControlBinding.inflate(layoutInflater)
        setContentView(binding.root)

        targetId = intent.getStringExtra(EXTRA_DEVICE_ID) ?: run {
            finish(); return
        }
        val model = intent.getStringExtra(EXTRA_MODEL) ?: targetId
        remoteWidth = (intent.getIntExtra(EXTRA_SCREEN_W, 1080)).toFloat()
        remoteHeight = (intent.getIntExtra(EXTRA_SCREEN_H, 1920)).toFloat()
        binding.tvTarget.text = "Controlling: $model  (${remoteWidth.toInt()}×${remoteHeight.toInt()})"

        setupTouchpad()
        setupButtons()
        startFramePolling()
    }

    override fun onDestroy() {
        stopFramePolling()
        super.onDestroy()
    }

    private fun startFramePolling() {
        pollRunnable = object : Runnable {
            override fun run() {
                fetchFrame()
                handler.postDelayed(this, FRAME_POLL_MS)
            }
        }
        handler.post(pollRunnable!!)
    }

    private fun stopFramePolling() {
        pollRunnable?.let { handler.removeCallbacks(it) }
        pollRunnable = null
    }

    private fun fetchFrame() {
        if (frameFetchInFlight) return
        frameFetchInFlight = true
        val ref = FirebaseStorage.getInstance().reference
            .child("frames").child("$targetId.jpg")
        ref.getBytes(MAX_FRAME_BYTES)
            .addOnSuccessListener { bytes ->
                frameFetchInFlight = false
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@addOnSuccessListener
                binding.touchpad.background = BitmapDrawable(resources, bmp)
            }
            .addOnFailureListener {
                frameFetchInFlight = false
            }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchpad() {
        binding.touchpad.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val upX = event.x
                    val upY = event.y
                    val duration = System.currentTimeMillis() - downTime
                    val dx = upX - downX
                    val dy = upY - downY
                    val distance = Math.hypot(dx.toDouble(), dy.toDouble())

                    val w = view.width.toFloat().coerceAtLeast(1f)
                    val h = view.height.toFloat().coerceAtLeast(1f)

                    if (distance < 20 && duration < 300) {
                        val rx = downX / w * remoteWidth
                        val ry = downY / h * remoteHeight
                        sendCommand("tap", mapOf("x" to rx, "y" to ry))
                    } else {
                        val x1 = downX / w * remoteWidth
                        val y1 = downY / h * remoteHeight
                        val x2 = upX / w * remoteWidth
                        val y2 = upY / h * remoteHeight
                        val swipeMs = duration.coerceIn(100, 1000)
                        sendCommand(
                            "swipe",
                            mapOf(
                                "x1" to x1, "y1" to y1,
                                "x2" to x2, "y2" to y2,
                                "durationMs" to swipeMs
                            )
                        )
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun setupButtons() {
        binding.btnBack.setOnClickListener { sendCommand("back", emptyMap()) }
        binding.btnHome.setOnClickListener { sendCommand("home", emptyMap()) }
        binding.btnRecents.setOnClickListener { sendCommand("recents", emptyMap()) }
        binding.btnSendText.setOnClickListener {
            val text = binding.etText.text?.toString() ?: return@setOnClickListener
            if (text.isBlank()) return@setOnClickListener
            sendCommand("set_text", mapOf("text" to text))
            binding.etText.text?.clear()
        }
    }

    private fun sendCommand(type: String, args: Map<String, Any>) {
        val id = UUID.randomUUID().toString().take(12)
        val payload = hashMapOf<String, Any>(
            "id" to id,
            "type" to type,
            "args" to args,
            "status" to "pending",
            "createdAt" to ServerValue.TIMESTAMP
        )
        FirebaseDatabase.getInstance().reference
            .child("devices").child(targetId)
            .child("commands").child(id)
            .setValue(payload)
            .addOnSuccessListener {
                Toast.makeText(this, "$type sent", Toast.LENGTH_SHORT).show()
            }
            .addOnFailureListener { e ->
                Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
    }

    companion object {
        const val EXTRA_DEVICE_ID = "device_id"
        const val EXTRA_MODEL = "model"
        const val EXTRA_SCREEN_W = "screen_w"
        const val EXTRA_SCREEN_H = "screen_h"
        private const val FRAME_POLL_MS = 500L
        private const val MAX_FRAME_BYTES = 2L * 1024 * 1024
    }
}
