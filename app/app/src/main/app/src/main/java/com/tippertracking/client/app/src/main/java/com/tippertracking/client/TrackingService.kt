package com.tippertracking.client

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

class TrackingService : Service() {

    companion object {
        @Volatile
        var isRunning = false
        private const val CHANNEL_ID = "tipper_tracking_channel"
        private const val NOTIF_ID = 1001
        private const val MAX_QUEUE_SIZE = 500
    }

    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private var wakeLock: PowerManager.WakeLock? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("tipper_client", Context.MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        createNotificationChannel()
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                for (loc in result.locations) {
                    handleLocation(loc)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification("Tracking active in background")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }

        acquireWakeLock()
        startLocationUpdates()
        isRunning = true
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 10_000L)
            .setMinUpdateIntervalMillis(5_000L)
            .setWaitForAccurateLocation(false)
            .build()
        try {
            fusedClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
        } catch (_: Throwable) {
        }
    }

    private fun handleLocation(loc: Location) {
        val serverUrl = prefs.getString("serverUrl", "")?.trim()?.trimEnd('/') ?: return
        val identifier = prefs.getString("identifier", "")?.trim() ?: return
        val name = prefs.getString("name", identifier)?.trim() ?: identifier
        if (serverUrl.isEmpty() || identifier.isEmpty()) return

        val point = JSONObject().apply {
            put("id", identifier)
            put("name", name)
            put("lat", loc.latitude)
            put("lon", loc.longitude)
            put("speed", loc.speed.toDouble())
            put("bearing", loc.bearing.toDouble())
            put("accuracy", loc.accuracy.toDouble())
            put("time", loc.time)
        }

        executor.execute {
            enqueuePoint(point)
            flushQueue(serverUrl)
        }
    }

    private fun enqueuePoint(point: JSONObject) {
        val raw = prefs.getString("offline_queue", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Throwable) { JSONArray() }
        arr.put(point)
        while (arr.length() > MAX_QUEUE_SIZE) {
            arr.remove(0)
        }
        prefs.edit().putString("offline_queue", arr.toString()).apply()
    }

    private fun flushQueue(serverUrl: String) {
        val raw = prefs.getString("offline_queue", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Throwable) { return }
        if (arr.length() == 0) return

        val remaining = JSONArray()
        var networkFailed = false
        for (i in 0 until arr.length()) {
            val pt = arr.optJSONObject(i) ?: continue
            if (networkFailed || !sendPoint(serverUrl, pt)) {
                networkFailed = true
                remaining.put(pt)
            }
        }
        prefs.edit().putString("offline_queue", remaining.toString()).apply()
    }

    private fun sendPoint(serverUrl: String, pt: JSONObject): Boolean {
        return try {
            val isTraccar = serverUrl.contains(":5055")
            if (isTraccar) {
                val id = URLEncoder.encode(pt.getString("id"), "UTF-8")
                val ts = pt.getLong("time") / 1000L
                val qUrl = "$serverUrl/?id=$id&lat=${pt.getDouble("lat")}&lon=${pt.getDouble("lon")}&speed=${pt.getDouble("speed")}&bearing=${pt.getDouble("bearing")}&timestamp=$ts"
                val conn = (URL(qUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                val code = conn.responseCode
                conn.disconnect()
                code in 200..299
            } else {
                val target = if (serverUrl.endsWith("/api/location")) serverUrl else "$serverUrl/api/location"
                val conn = (URL(target).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Content-Type", "application/json")
                }
                conn.outputStream.use { it.write(pt.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                conn.disconnect()
                code in 200..299
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TipperClient::WakeLock")
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Tipper GPS Tracking",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Tipper Tracking Client")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        try { fusedClient.removeLocationUpdates(locationCallback) } catch (_: Throwable) {}
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
