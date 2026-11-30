package com.devicecontrol.remote.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.devicecontrol.remote.R
import com.devicecontrol.remote.RemoteApp
import com.devicecontrol.remote.ui.MainActivity
import com.devicecontrol.remote.util.DeviceInfo
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Foreground service (type connectedDevice) that:
 *  - Registers this device under /devices/{deviceId}/meta
 *  - Sends a 30-second online heartbeat
 *  - Listens for commands at /devices/{deviceId}/commands
 *  - Executes them via [RemoteAccessibilityService] and writes results
 */
class CommandService : Service() {

    private val executor = Executors.newSingleThreadExecutor()
    private val db = FirebaseDatabase.getInstance().reference
    private lateinit var deviceId: String
    private var commandsListener: ChildEventListener? = null
    private var heartbeatRunnable: Runnable? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        deviceId = DeviceInfo.deviceId(this)
        startForeground(NOTIFICATION_ID, buildNotification())
        ensureAuthThenStart()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        stopHeartbeat()
        commandsListener?.let {
            db.child("devices").child(deviceId).child("commands").removeEventListener(it)
        }
        // Mark offline under meta
        db.child("devices").child(deviceId).child("meta").child("online").setValue(false)
        executor.shutdown()
        super.onDestroy()
    }

    private fun ensureAuthThenStart() {
        val auth = FirebaseAuth.getInstance()
        if (auth.currentUser != null) {
            registerAndListen()
        } else {
            auth.signInAnonymously()
                .addOnSuccessListener { registerAndListen() }
                .addOnFailureListener { e ->
                    Log.e(TAG, "Anonymous auth failed", e)
                    stopSelf()
                }
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun registerAndListen() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: ""
        val (w, h) = screenSize()
        val meta = mapOf(
            "deviceId" to deviceId,
            "model" to DeviceInfo.model(),
            "battery" to DeviceInfo.batteryLevel(this),
            "online" to true,
            "lastSeen" to ServerValue.TIMESTAMP,
            "uid" to uid,
            "screenWidth" to w,
            "screenHeight" to h,
            "sharing" to false
        )
        db.child("devices").child(deviceId).child("meta").updateChildren(meta)
            .addOnSuccessListener {
                Log.i(TAG, "Device registered: $deviceId uid=$uid ${w}x$h")
                startHeartbeat()
                listenForCommands()
            }
            .addOnFailureListener { e -> Log.e(TAG, "Registration failed", e) }
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        heartbeatRunnable = object : Runnable {
            override fun run() {
                val updates = mapOf(
                    "online" to true,
                    "lastSeen" to ServerValue.TIMESTAMP,
                    "battery" to DeviceInfo.batteryLevel(this@CommandService)
                )
                db.child("devices").child(deviceId).child("meta").updateChildren(updates)
                handler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
            }
        }
        handler.post(heartbeatRunnable!!)
    }

    private fun stopHeartbeat() {
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable = null
    }

    private fun listenForCommands() {
        val commandsRef = db.child("devices").child(deviceId).child("commands")
        commandsListener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                val status = snapshot.child("status").getValue(String::class.java)
                if (status != "pending") return
                val id = snapshot.key ?: return
                val type = snapshot.child("type").getValue(String::class.java) ?: return
                val args = snapshot.child("args")
                snapshot.ref.child("status").setValue("processing")
                executor.execute { executeCommand(id, type, args) }
            }
            override fun onChildChanged(s: DataSnapshot, p: String?) {}
            override fun onChildRemoved(s: DataSnapshot) {}
            override fun onChildMoved(s: DataSnapshot, p: String?) {}
            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "Commands listener cancelled: ${error.message}")
            }
        }
        commandsRef.addChildEventListener(commandsListener!!)
    }

    private fun executeCommand(id: String, type: String, args: DataSnapshot) {
        val a11y = RemoteAccessibilityService.instance
        var success = false
        var message = ""

        try {
            when (type) {
                "tap" -> {
                    val x = args.child("x").getValue(Double::class.java)?.toFloat() ?: 0f
                    val y = args.child("y").getValue(Double::class.java)?.toFloat() ?: 0f
                    if (a11y == null) {
                        message = "AccessibilityService not connected"
                    } else {
                        val latch = CountDownLatch(1)
                        var ok = false
                        a11y.tap(x, y) { result -> ok = result; latch.countDown() }
                        latch.await(3, TimeUnit.SECONDS)
                        success = ok
                        message = if (ok) "tap ok" else "tap cancelled"
                    }
                }
                "swipe" -> {
                    val x1 = args.child("x1").getValue(Double::class.java)?.toFloat() ?: 0f
                    val y1 = args.child("y1").getValue(Double::class.java)?.toFloat() ?: 0f
                    val x2 = args.child("x2").getValue(Double::class.java)?.toFloat() ?: 0f
                    val y2 = args.child("y2").getValue(Double::class.java)?.toFloat() ?: 0f
                    val duration = args.child("durationMs").getValue(Long::class.java) ?: 300L
                    if (a11y == null) {
                        message = "AccessibilityService not connected"
                    } else {
                        val latch = CountDownLatch(1)
                        var ok = false
                        a11y.swipe(x1, y1, x2, y2, duration) { result -> ok = result; latch.countDown() }
                        latch.await(duration + 2000, TimeUnit.MILLISECONDS)
                        success = ok
                        message = if (ok) "swipe ok" else "swipe cancelled"
                    }
                }
                "back" -> {
                    success = a11y?.pressBack() == true
                    message = if (success) "back ok" else "back failed"
                }
                "home" -> {
                    success = a11y?.pressHome() == true
                    message = if (success) "home ok" else "home failed"
                }
                "recents" -> {
                    success = a11y?.pressRecents() == true
                    message = if (success) "recents ok" else "recents failed"
                }
                "set_text" -> {
                    val text = args.child("text").getValue(String::class.java) ?: ""
                    success = a11y?.setText(text) == true
                    message = if (success) "set_text ok" else "no focused editable field"
                }
                else -> message = "unknown type: $type"
            }
        } catch (e: Exception) {
            message = "error: ${e.message}"
            Log.e(TAG, "Command $id failed", e)
        }

        val result = mapOf(
            "id" to id,
            "success" to success,
            "message" to message,
            "timestamp" to ServerValue.TIMESTAMP
        )
        db.child("devices").child(deviceId).child("results").child(id).setValue(result)
        db.child("devices").child(deviceId).child("commands").child(id)
            .child("status").setValue(if (success) "done" else "error")
    }

    private fun buildNotification(): Notification {
        val pending = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, RemoteApp.CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentIntent(pending)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "CommandService"
        private const val NOTIFICATION_ID = 42
        private const val HEARTBEAT_INTERVAL_MS = 30_000L

        fun start(context: android.content.Context) {
            context.startForegroundService(Intent(context, CommandService::class.java))
        }
    }
}
