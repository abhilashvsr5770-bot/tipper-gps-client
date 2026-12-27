package com.tippertracking.client

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("tipper_client", Context.MODE_PRIVATE) }
    private lateinit var tvStatus: TextView
    private lateinit var btnToggle: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val scroll = ScrollView(this).apply {
                setBackgroundColor(Color.parseColor("#0F172A"))
            }
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 64, 48, 48)
            }
            scroll.addView(root)

            root.addView(TextView(this).apply {
                text = "Tipper Tracking Client"
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 22f
                setPadding(0, 0, 0, 8)
            })

            tvStatus = TextView(this).apply {
                text = "Status: Stopped"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 14f
                setPadding(0, 0, 0, 32)
            }
            root.addView(tvStatus)

            fun addLabel(txt: String) {
                root.addView(TextView(this).apply {
                    text = txt
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 12f
                    setPadding(0, 16, 0, 6)
                })
            }

            fun addInput(hintText: String, value: String): EditText {
                return EditText(this).apply {
                    hint = hintText
                    setText(value)
                    setTextColor(Color.parseColor("#F8FAFC"))
                    setHintTextColor(Color.parseColor("#64748B"))
                    setBackgroundColor(Color.parseColor("#1E293B"))
                    setPadding(24, 24, 24, 24)
                    root.addView(this)
                }
            }

            addLabel("SERVER URL")
            val etServerUrl = addInput(
                "http://demo.traccar.org:5055",
                prefs.getString("serverUrl", "") ?: ""
            )

            addLabel("NAME (DRIVER / TIPPER NAME)")
            val etName = addInput("Enter Name", prefs.getString("name", "") ?: "")

            addLabel("IDENTIFIER (TIPPER NO. / ID)")
            val etIdentifier = addInput("e.g. TIPPER-01", prefs.getString("identifier", "") ?: "")

            btnToggle = Button(this).apply {
                text = "START BACKGROUND TRACKING"
                setBackgroundColor(Color.parseColor("#10B981"))
                setTextColor(Color.parseColor("#052E16"))
                setPadding(0, 28, 0, 28)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 40 }
            }
            root.addView(btnToggle)

            val btnBattery = Button(this).apply {
                text = "Allow Unrestricted Battery (Lock Screen)"
                setBackgroundColor(Color.parseColor("#1E293B"))
                setTextColor(Color.parseColor("#38BDF8"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 20 }
            }
            root.addView(btnBattery)

            setContentView(scroll)
            updateUi(TrackingService.isRunning)

            btnBattery.setOnClickListener {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:$packageName")
                            }
                            startActivity(intent)
                        } else {
                            Toast.makeText(this, "Battery already Unrestricted", Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (e: Throwable) {
                    Toast.makeText(this, "Battery setting error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }

            btnToggle.setOnClickListener {
                try {
                    if (TrackingService.isRunning) {
                        stopService(Intent(this, TrackingService::class.java))
                        updateUi(false)
                    } else {
                        val url = etServerUrl.text.toString().trim().trimEnd('/')
                        val name = etName.text.toString().trim()
                        val id = etIdentifier.text.toString().trim()
                        if (url.isEmpty() || id.isEmpty()) {
                            Toast.makeText(this, "Enter Server URL and Identifier", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }
                        prefs.edit()
                            .putString("serverUrl", url)
                            .putString("name", name.ifEmpty { id })
                            .putString("identifier", id)
                            .apply()

                        if (!hasLocationPermission()) {
                            val perms = mutableListOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                perms.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 101)
                            return@setOnClickListener
                        }

                        startTrackingService()
                    }
                } catch (e: Throwable) {
                    Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        } catch (e: Throwable) {
            val errView = TextView(this).apply {
                text = "CRASH DETAILS:\n\n${e.javaClass.simpleName}: ${e.message}"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#7F1D1D"))
                setPadding(48, 80, 48, 48)
                gravity = Gravity.TOP
            }
            setContentView(errView)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::tvStatus.isInitialized && ::btnToggle.isInitialized) {
            updateUi(TrackingService.isRunning)
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && hasLocationPermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(
                    this, Manifest.permission.ACCESS_BACKGROUND_LOCATION
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(this, "Choose 'Allow all the time' for locked screen", Toast.LENGTH_LONG).show()
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                    102
                )
            } else {
                startTrackingService()
            }
        } else if (requestCode == 102 && hasLocationPermission()) {
            startTrackingService()
        }
    }

    private fun startTrackingService() {
        val intent = Intent(this, TrackingService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateUi(true)
    }

    private fun updateUi(running: Boolean) {
        if (running) {
            tvStatus.text = "Status: LIVE (Running in background)"
            tvStatus.setTextColor(Color.parseColor("#10B981"))
            btnToggle.text = "STOP TRACKING"
            btnToggle.setBackgroundColor(Color.parseColor("#EF4444"))
            btnToggle.setTextColor(Color.WHITE)
        } else {
            tvStatus.text = "Status: Stopped"
            tvStatus.setTextColor(Color.parseColor("#94A3B8"))
            btnToggle.text = "START BACKGROUND TRACKING"
            btnToggle.setBackgroundColor(Color.parseColor("#10B981"))
            btnToggle.setTextColor(Color.parseColor("#052E16"))
        }
    }
}
