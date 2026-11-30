package com.devicecontrol.remote.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.devicecontrol.remote.Constants
import com.devicecontrol.remote.R
import com.devicecontrol.remote.databinding.ActivityMainBinding
import com.devicecontrol.remote.util.AccessibilityHelper
import com.devicecontrol.remote.util.DeviceInfo
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener

/**
 * Launcher activity.
 * - Ensures anonymous auth
 * - If uid == ADMIN_UID → admin device list
 * - Otherwise → DeviceStatusActivity (controlled device)
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val devices = mutableListOf<DeviceItem>()
    private lateinit var adapter: DeviceAdapter
    private var listener: ValueEventListener? = null

    private val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureAuthThenRoute()
    }

    private fun ensureAuthThenRoute() {
        val auth = FirebaseAuth.getInstance()
        if (auth.currentUser != null) {
            routeByRole(auth.currentUser!!.uid)
        } else {
            auth.signInAnonymously()
                .addOnSuccessListener { routeByRole(it.user!!.uid) }
                .addOnFailureListener {
                    Toast.makeText(this, "Auth failed: ${it.message}", Toast.LENGTH_LONG).show()
                    finish()
                }
        }
    }

    private fun routeByRole(uid: String) {
        if (uid == Constants.ADMIN_UID) {
            showAdminUi()
        } else {
            if (!AccessibilityHelper.isEnabled(this) || AccessibilityHelper.isBatteryOptimized(this)) {
                startActivity(Intent(this, OnboardingActivity::class.java))
            } else {
                startActivity(Intent(this, DeviceStatusActivity::class.java))
            }
            finish()
        }
    }

    private fun showAdminUi() {
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()

        binding.tvLocalInfo.text = "Admin mode  ·  ${DeviceInfo.model()}"
        binding.title.text = "My Devices"

        adapter = DeviceAdapter(devices) { item ->
            val i = Intent(this, ControlActivity::class.java)
            i.putExtra(ControlActivity.EXTRA_DEVICE_ID, item.deviceId)
            i.putExtra(ControlActivity.EXTRA_MODEL, item.model)
            i.putExtra(ControlActivity.EXTRA_SCREEN_W, item.screenWidth)
            i.putExtra(ControlActivity.EXTRA_SCREEN_H, item.screenHeight)
            startActivity(i)
        }
        binding.rvDevices.layoutManager = LinearLayoutManager(this)
        binding.rvDevices.adapter = adapter

        binding.btnSettings.setOnClickListener {
            Toast.makeText(this, "Admin UID: ${Constants.ADMIN_UID}", Toast.LENGTH_SHORT).show()
        }

        listenDevices()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun listenDevices() {
        val ref = FirebaseDatabase.getInstance().reference.child("devices")
        listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                devices.clear()
                val now = System.currentTimeMillis()
                for (child in snapshot.children) {
                    val id = child.key ?: continue
                    val meta = child.child("meta")
                    val model = meta.child("model").getValue(String::class.java) ?: id
                    val online = meta.child("online").getValue(Boolean::class.java) ?: false
                    val lastSeen = meta.child("lastSeen").getValue(Long::class.java) ?: 0L
                    val battery = meta.child("battery").getValue(Int::class.java) ?: -1
                    val screenW = meta.child("screenWidth").getValue(Int::class.java) ?: 1080
                    val screenH = meta.child("screenHeight").getValue(Int::class.java) ?: 1920
                    val sharing = meta.child("sharing").getValue(Boolean::class.java) ?: false
                    val isOnline = online && (now - lastSeen < 90_000)
                    devices.add(
                        DeviceItem(id, model, isOnline, battery, lastSeen, screenW, screenH, sharing)
                    )
                }
                devices.sortByDescending { it.online }
                adapter.notifyDataSetChanged()
                binding.tvEmpty.visibility = if (devices.isEmpty()) View.VISIBLE else View.GONE
            }

            override fun onCancelled(error: DatabaseError) {
                binding.tvEmpty.visibility = View.VISIBLE
                binding.tvEmpty.text = "Error: ${error.message}"
            }
        }
        ref.addValueEventListener(listener!!)
    }

    override fun onDestroy() {
        listener?.let {
            FirebaseDatabase.getInstance().reference.child("devices").removeEventListener(it)
        }
        super.onDestroy()
    }

    data class DeviceItem(
        val deviceId: String,
        val model: String,
        val online: Boolean,
        val battery: Int,
        val lastSeen: Long,
        val screenWidth: Int,
        val screenHeight: Int,
        val sharing: Boolean
    )

    class DeviceAdapter(
        private val items: List<DeviceItem>,
        private val onClick: (DeviceItem) -> Unit
    ) : RecyclerView.Adapter<DeviceAdapter.VH>() {

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val statusDot: View = view.findViewById(R.id.statusDot)
            val tvModel: TextView = view.findViewById(R.id.tvModel)
            val tvMeta: TextView = view.findViewById(R.id.tvMeta)
            val tvStatus: TextView = view.findViewById(R.id.tvStatus)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_device, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.tvModel.text = item.model
            val bat = if (item.battery >= 0) "${item.battery}%" else "–"
            val share = if (item.sharing) " · sharing" else ""
            holder.tvMeta.text = "Battery $bat  ·  ${item.deviceId.take(8)}…$share"
            holder.tvStatus.text = if (item.online) "Online" else "Offline"
            holder.tvStatus.setTextColor(
                if (item.online) 0xFF2E7D32.toInt() else 0xFF757575.toInt()
            )
            val bg = (holder.statusDot.background as? GradientDrawable)
                ?: GradientDrawable().also { holder.statusDot.background = it }
            bg.shape = GradientDrawable.OVAL
            bg.setColor(if (item.online) 0xFF4CAF50.toInt() else 0xFF9E9E9E.toInt())
            holder.itemView.setOnClickListener { onClick(item) }
        }

        override fun getItemCount() = items.size
    }
}
