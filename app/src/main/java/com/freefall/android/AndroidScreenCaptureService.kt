package com.freefall.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class AndroidScreenCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.freefall.android.action.START_CAPTURE"
        const val ACTION_STOP = "com.freefall.android.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        const val ACTION_CAPTURE_STATUS = "com.freefall.android.action.CAPTURE_STATUS"
        const val EXTRA_CAPTURE_ACTIVE = "capture_active"
        const val EXTRA_CAPTURE_MESSAGE = "capture_message"
        private const val CHANNEL_ID = "freefall_screen_capture"
        private const val NOTIFICATION_ID = 4107
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private val stopping = AtomicBoolean(false)
    @Volatile private var lastFrameAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) return START_NOT_STICKY
        if (projection != null) return START_STICKY

        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData = intent.intentExtra(EXTRA_RESULT_DATA)
        if (resultCode == 0 || resultData == null) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
                ?: error("Android did not create a screen-capture session.")
            startCapture()
            if (virtualDisplay == null) error("Android could not create the screen display.")
            publishCaptureStatus(true, "Screen sharing is active. Use the notification or app button to stop.")
        } catch (error: Exception) {
            stopCapture()
            publishCaptureStatus(false, "Screen sharing could not start: ${error.message ?: "Android rejected the capture session."}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        val display = (getSystemService(WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val density = metrics.densityDpi

        worker = HandlerThread("FreefallScreenCapture").also { it.start() }
        workerHandler = Handler(worker!!.looper)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader!!.setOnImageAvailableListener({ reader ->
            if (stopping.get()) return@setOnImageAvailableListener
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < 900L) {
                reader.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            lastFrameAt = now
            try {
                val jpeg = imageToJpeg(image) ?: return@setOnImageAvailableListener
                FrameRelay.sendJpeg(jpeg, width, height, metrics.density)
            } finally {
                image.close()
            }
        }, workerHandler)

        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopCapture()
                stopSelf()
            }
        }, workerHandler)
        virtualDisplay = projection?.createVirtualDisplay(
            "Freefall Android screen",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface, null, workerHandler
        )
    }

    private fun publishCaptureStatus(active: Boolean, message: String) {
        sendBroadcast(Intent(ACTION_CAPTURE_STATUS).setPackage(packageName)
            .putExtra(EXTRA_CAPTURE_ACTIVE, active)
            .putExtra(EXTRA_CAPTURE_MESSAGE, message))
    }

    private fun imageToJpeg(image: Image): ByteArray? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val paddedWidth = image.width + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        val output = ByteArrayOutputStream()
        val ok = cropped.compress(Bitmap.CompressFormat.JPEG, 55, output)
        padded.recycle()
        cropped.recycle()
        return if (ok) output.toByteArray() else null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Freefall screen sharing", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Visible notification while Freefall shares the screen." }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, AndroidScreenCaptureService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(
            this, 4108, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Freefall screen sharing is active")
            .setContentText("Your screen is being sent to the connected Freefall session.")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop sharing", pending)
            .build()
    }

    private fun stopCapture() {
        if (!stopping.compareAndSet(false, true)) return
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null
        projection?.stop()
        projection = null
        worker?.quitSafely()
        worker = null
        workerHandler = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        publishCaptureStatus(false, "Screen sharing is off.")
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun Intent.intentExtra(name: String): Intent? =
        if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(name, Intent::class.java)
        else getParcelableExtra(name)
}
