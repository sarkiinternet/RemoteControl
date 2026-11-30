package com.devicecontrol.remote.service

import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.devicecontrol.remote.R
import com.devicecontrol.remote.RemoteApp
import com.devicecontrol.remote.ui.MainActivity
import com.devicecontrol.remote.util.DeviceInfo
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.storage.FirebaseStorage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Captures the screen via MediaProjection, scales to max 720px wide,
 * JPEG quality 40, and uploads to Firebase Storage at /frames/{deviceId}.jpg
 * at ~2 fps (every 500 ms).
 */
class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var uploadInFlight = false
    private lateinit var deviceId: String

    private val captureRunnable = object : Runnable {
        override fun run() {
            captureAndUpload()
            handler?.postDelayed(this, FRAME_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        deviceId = DeviceInfo.deviceId(this)
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
        if (resultCode != Activity.RESULT_OK || data == null) {
            Log.e(TAG, "Invalid MediaProjection result")
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpm.getMediaProjection(resultCode, data)
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopCapture()
                stopSelf()
            }
        }, null)

        startCapture()
        // Mark sharing=true in meta
        FirebaseDatabase.getInstance().reference
            .child("devices").child(deviceId).child("meta")
            .child("sharing").setValue(true)

        return START_STICKY
    }

    override fun onDestroy() {
        stopCapture()
        FirebaseDatabase.getInstance().reference
            .child("devices").child(deviceId).child("meta")
            .child("sharing").setValue(false)
        super.onDestroy()
    }

    private fun startCapture() {
        val (screenW, screenH) = screenSize()
        // Scale so max dimension is 720
        val scale = 720f / maxOf(screenW, screenH)
        val width = (screenW * scale).toInt().coerceAtLeast(1)
        val height = (screenH * scale).toInt().coerceAtLeast(1)
        val density = resources.displayMetrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "RemoteControlMirror",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null, null
        )

        handlerThread = HandlerThread("ScreenCapture").also { it.start() }
        handler = Handler(handlerThread!!.looper)
        handler?.post(captureRunnable)
        Log.i(TAG, "Capture started ${width}x${height} from ${screenW}x${screenH}")
    }

    private fun stopCapture() {
        handler?.removeCallbacks(captureRunnable)
        handlerThread?.quitSafely()
        handlerThread = null
        handler = null
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
    }

    private fun captureAndUpload() {
        if (uploadInFlight) return
        val reader = imageReader ?: return
        var image: Image? = null
        try {
            image = reader.acquireLatestImage() ?: return
            val planes = image.planes
            val buffer: ByteBuffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val bitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            val cropped = if (rowPadding == 0) {
                bitmap
            } else {
                Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height).also {
                    if (it != bitmap) bitmap.recycle()
                }
            }

            val baos = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
            cropped.recycle()
            val bytes = baos.toByteArray()

            uploadInFlight = true
            val ref = FirebaseStorage.getInstance().reference
                .child("frames").child("$deviceId.jpg")
            ref.putBytes(bytes)
                .addOnCompleteListener {
                    uploadInFlight = false
                    if (!it.isSuccessful) {
                        Log.w(TAG, "Upload failed: ${it.exception?.message}")
                    }
                }
        } catch (e: Exception) {
            uploadInFlight = false
            Log.e(TAG, "Capture error", e)
        } finally {
            image?.close()
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun buildNotification(): Notification {
        val pending = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, RemoteApp.CHANNEL_ID)
            .setContentTitle("Screen sharing")
            .setContentText("Streaming screen to admin…")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "ScreenCapture"
        private const val NOTIFICATION_ID = 43
        private const val FRAME_INTERVAL_MS = 500L
        private const val JPEG_QUALITY = 40
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }
}
