package dev.familiar.app

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * Takes pictures of the screen. Android 11 and later let the accessibility
 * service do it directly. Android 8 to 10 need screen-capture consent
 * (MediaProjection), granted once from the setup screen after each restart.
 */
object Capture {
    private val lock = Any()
    private var lastShotAt = 0L

    // Android 8-10 path.
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null

    /** The last captured frame; a still screen produces no new ones. */
    private var lastFrame: Bitmap? = null

    fun describe(): String = when {
        Build.VERSION.SDK_INT >= 30 -> "on (built in)"
        projection != null -> "on (screen capture granted)"
        else -> "off: open Familiar and tap \"Allow screenshots\""
    }

    fun bitmap(service: AccessibilityService): Bitmap = synchronized(lock) {
        if (Build.VERSION.SDK_INT >= 30) direct(service) else projected()
    }

    private fun direct(service: AccessibilityService): Bitmap {
        var failure = "unknown"
        repeat(4) { attempt ->
            // Android allows roughly one capture every third of a second.
            val wait = 360 - (SystemClock.uptimeMillis() - lastShotAt)
            if (wait > 0) Thread.sleep(wait)
            val done = CountDownLatch(1)
            var result: Bitmap? = null
            var code = 0
            val inline = Executor { it.run() }
            service.takeScreenshot(Display.DEFAULT_DISPLAY, inline, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                    result = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                    hardware?.recycle()
                    buffer.close()
                    done.countDown()
                }

                override fun onFailure(errorCode: Int) {
                    code = errorCode
                    done.countDown()
                }
            })
            done.await(5, TimeUnit.SECONDS)
            lastShotAt = SystemClock.uptimeMillis()
            result?.let { return it }
            failure = when (code) {
                AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "too soon after the last one"
                AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "the app on screen blocks screenshots"
                AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "no screenshot permission"
                else -> "error $code"
            }
            if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                throw IllegalStateException("the app on screen blocks screenshots; the element list still works")
            }
            Thread.sleep(200L * (attempt + 1))
        }
        throw IllegalStateException("screenshot failed: $failure")
    }

    /** Called by the setup screen with the user's consent result. */
    fun grant(context: Context, resultCode: Int, data: Intent) {
        if (Build.VERSION.SDK_INT >= 29) {
            // Android 10 only hands out a projection to a running foreground service.
            val intent = Intent(context, ProjectionService::class.java)
                .putExtra("code", resultCode)
                .putExtra("data", data)
            context.startForegroundService(intent)
        } else {
            begin(context, resultCode, data)
        }
    }

    fun begin(context: Context, resultCode: Int, data: Intent) = synchronized(lock) {
        stop()
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val granted = manager.getMediaProjection(resultCode, data) ?: return
        val size = Point()
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(size)
        val density = context.resources.displayMetrics.densityDpi
        val worker = HandlerThread("familiar-capture").apply { start() }
        val images = ImageReader.newInstance(size.x, size.y, PixelFormat.RGBA_8888, 2)
        projection = granted
        thread = worker
        reader = images
        display = granted.createVirtualDisplay(
            "familiar", size.x, size.y, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, images.surface, null, Handler(worker.looper),
        )
        val appContext = context.applicationContext
        granted.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                synchronized(lock) {
                    if (projection !== granted) return
                    stop()
                }
                if (Build.VERSION.SDK_INT >= 29) appContext.stopService(Intent(appContext, ProjectionService::class.java))
            }
        }, Handler(worker.looper))
    }

    private fun stop() {
        display?.release(); display = null
        reader?.close(); reader = null
        thread?.quitSafely(); thread = null
        lastFrame?.recycle(); lastFrame = null
        val old = projection
        projection = null
        try { old?.stop() } catch (e: Exception) {}
    }

    private fun projected(): Bitmap {
        val images = reader ?: throw IllegalStateException(
            "screenshots on Android ${Build.VERSION.RELEASE} need consent: open Familiar on the phone and tap \"Allow screenshots\""
        )
        // A still screen sends no new frames, so only wait long when there has never been one.
        val deadline = SystemClock.uptimeMillis() + if (lastFrame == null) 1500 else 150
        var image = images.acquireLatestImage()
        while (image == null && SystemClock.uptimeMillis() < deadline) {
            Thread.sleep(50)
            image = images.acquireLatestImage()
        }
        if (image == null) {
            val kept = lastFrame ?: throw IllegalStateException("no frame from screen capture yet; try again")
            return kept.copy(Bitmap.Config.ARGB_8888, false)
        }
        val fresh = image.use {
            val plane = it.planes[0]
            val rowPixels = plane.rowStride / plane.pixelStride
            val padded = Bitmap.createBitmap(rowPixels, it.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            if (rowPixels == it.width) padded
            else Bitmap.createBitmap(padded, 0, 0, it.width, it.height).also { padded.recycle() }
        }
        lastFrame?.recycle()
        lastFrame = fresh.copy(Bitmap.Config.ARGB_8888, false)
        return fresh
    }
}

/** Holds the screen-capture grant on Android 10, which requires a foreground service for it. */
class ProjectionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel("capture", "Screen capture", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, "capture")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Familiar can see the screen")
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(7, notification)
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data != null) Capture.begin(this, code, data) else stopSelf()
        return START_NOT_STICKY
    }
}
