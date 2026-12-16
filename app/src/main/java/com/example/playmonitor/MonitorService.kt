package com.example.playmonitor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Always-on (specialUse) service that watches for the selected games.
 * When one opens it upgrades itself to a camera-type foreground service and
 * takes periodic photos; when the game closes it drops the camera again.
 */
class MonitorService : LifecycleService() {
    private val tag = "PlayMonitor"
    private val h = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var usm: UsageStatsManager
    private lateinit var dao: PlayDao

    private var provider: ProcessCameraProvider? = null
    private var capture: ImageCapture? = null
    private var overlay: View? = null
    private var fg: String? = null
    private var lastQuery = 0L
    private var lastShot = 0L
    private var lastPurge = 0L
    private var activePkg: String? = null
    private var sessionId: Long? = null

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).build()
        )
    }

    private val tick = object : Runnable {
        override fun run() {
            try { poll() } catch (e: Exception) { Log.e(tag, "poll failed", e) }
            h.postDelayed(this, 2000)
        }
    }

    private fun notif(text: String): Notification =
        NotificationCompat.Builder(this, "mon")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Play monitor is active")
            .setContentText(text).setOngoing(true).build()

    override fun onCreate() {
        super.onCreate()
        usm = getSystemService(UsageStatsManager::class.java)
        dao = Db.get(this).dao()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("mon", "Play monitor", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, 1, notif("Waiting for a monitored game"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        lastQuery = System.currentTimeMillis() - 10_000
        h.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    private fun poll() {
        val now = System.currentTimeMillis()
        val ev = UsageEvents.Event()
        val events = usm.queryEvents(lastQuery, now)
        while (events.hasNextEvent()) {
            events.getNextEvent(ev)
            when (ev.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> fg = ev.packageName
                UsageEvents.Event.ACTIVITY_PAUSED -> if (ev.packageName == fg) fg = null
            }
        }
        lastQuery = now

        val cur = fg?.takeIf { it in Cfg.games(this) }
        if (cur != activePkg) {                    // game opened / closed / switched
            if (activePkg != null) endSession()
            if (cur != null) startSession(cur)
        }
        if (activePkg != null && capture != null && now - lastShot >= Cfg.interval(this) * 1000L) {
            lastShot = now
            shoot()
        }
        if (now - lastPurge > 3_600_000L) { lastPurge = now; purgeOld() }
    }

    private fun startSession(pkg: String) {
        activePkg = pkg
        lastShot = 0L
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) { pkg }
        val start = System.currentTimeMillis()
        scope.launch {
            val id = dao.insertSession(Session(pkg = pkg, label = label, start = start))
            if (activePkg == pkg) sessionId = id else dao.close(id, System.currentTimeMillis())
        }
        enableCamera(label)
    }

    private fun enableCamera(label: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            // A tiny invisible overlay lets Android treat us as "visible", which is what permits
            // a background-started service to use the camera.
            if (Settings.canDrawOverlays(this) && overlay == null) addOverlay()
            ServiceCompat.startForeground(this, 1, notif("Taking photos while $label is open"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Exception) {
            Log.e(tag, "camera not allowed, logging time only", e)
            removeOverlay()
            return
        }
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            try {
                val p = f.get(); provider = p
                val ic = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, ic)
                capture = ic
            } catch (e: Exception) { Log.e(tag, "camera bind failed", e) }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun endSession() {
        val id = sessionId
        activePkg = null; sessionId = null; capture = null
        provider?.unbindAll()                      // releases camera and privacy indicator
        removeOverlay()
        try {
            ServiceCompat.startForeground(this, 1, notif("Waiting for a monitored game"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Exception) { Log.e(tag, "downgrade failed", e) }
        if (id != null) scope.launch { dao.close(id, System.currentTimeMillis()) }
    }

    private fun addOverlay() {
        val v = View(this)
        val lp = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
        getSystemService(WindowManager::class.java).addView(v, lp)
        overlay = v
    }

    private fun removeOverlay() {
        overlay?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) {} }
        overlay = null
    }

    private fun shoot() {
        val ic = capture ?: return
        val id = sessionId ?: return
        val dir = File(filesDir, "shots").apply { mkdirs() }
        val file = File(dir, "${System.currentTimeMillis()}.jpg")
        ic.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    fun save(face: Boolean) = scope.launch {
                        dao.insertShot(Shot(sessionId = id, time = System.currentTimeMillis(), path = file.path, face = face))
                    }
                    try {
                        detector.process(InputImage.fromFilePath(this@MonitorService, Uri.fromFile(file)))
                            .addOnSuccessListener { save(it.isNotEmpty()) }
                            .addOnFailureListener { save(false) }
                    } catch (e: Exception) { save(false) }
                }
                override fun onError(e: ImageCaptureException) { Log.e(tag, "capture failed", e) }
            })
    }

    private fun purgeOld() = scope.launch {
        val cutoff = System.currentTimeMillis() - Cfg.retention(this@MonitorService) * 86_400_000L
        dao.oldShots(cutoff).forEach { File(it.path).delete() }
        dao.deleteOld(cutoff)
    }

    override fun onDestroy() {
        h.removeCallbacks(tick)
        endSession()
        detector.close()
        super.onDestroy()
    }

    companion object {
        fun start(c: Context) { Cfg.setEnabled(c, true); ContextCompat.startForegroundService(c, Intent(c, MonitorService::class.java)) }
        fun stop(c: Context) { Cfg.setEnabled(c, false); c.stopService(Intent(c, MonitorService::class.java)) }
    }
}
