package com.pari.assistant.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.pari.assistant.R
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Dedicated Android 14+ foregroundServiceType="mediaProjection" service.
 * MediaProjection consent is requested by the user each session (Android platform rule).
 */
class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (resultCode == Activity.RESULT_OK && data != null) {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection?.stop()
            val proj = mgr.getMediaProjection(resultCode, data)
            proj?.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        mediaProjection = null
                        activeProjection = null
                        stopSelf()
                    }
                },
                Handler(Looper.getMainLooper()),
            )
            mediaProjection = proj
            activeProjection = proj
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mediaProjection?.stop()
        mediaProjection = null
        activeProjection = null
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.screen_capture_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pari)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.screen_capture_active))
            .setOngoing(true)
            .build()

    companion object {
        private const val CHANNEL_ID = "pari_screen_capture"
        private const val NOTIFICATION_ID = 4202
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "projection_data"

        @Volatile
        var activeProjection: MediaProjection? = null
            private set

        fun startWithConsent(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }

        suspend fun captureJpegFrame(context: Context, maxWidth: Int = 960): ByteArray? {
            val projection = activeProjection ?: return null
            val bitmap = captureBitmap(context, projection) ?: return null
            val scaled = if (bitmap.width > maxWidth) {
                val ratio = maxWidth.toFloat() / bitmap.width
                Bitmap.createScaledBitmap(bitmap, maxWidth, (bitmap.height * ratio).toInt(), true)
            } else bitmap
            return ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
                if (scaled !== bitmap) scaled.recycle()
                bitmap.recycle()
                out.toByteArray()
            }
        }

        suspend fun saveScreenshotToPictures(context: Context): String? {
            val projection = activeProjection ?: return null
            val bitmap = captureBitmap(context, projection) ?: return null
            val filename = "Pari_${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/Pari",
                    )
                }
            }
            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values,
            ) ?: run {
                bitmap.recycle()
                return null
            }
            val saved = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, stream)
                } ?: false
            }.getOrDefault(false)
            bitmap.recycle()
            return if (saved) uri.toString() else null
        }

        private suspend fun captureBitmap(
            context: Context,
            projection: MediaProjection,
        ): Bitmap? = suspendCancellableCoroutine { cont ->
            val dm = context.resources.displayMetrics
            val w = dm.widthPixels
            val h = dm.heightPixels
            val density = dm.densityDpi
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            val handler = Handler(Looper.getMainLooper())
            var vd: VirtualDisplay? = null
            var resumed = false

            fun finish(bmp: Bitmap?) {
                if (!resumed && cont.isActive) {
                    resumed = true
                    runCatching { vd?.release() }
                    runCatching { reader.close() }
                    cont.resume(bmp)
                }
            }

            reader.setOnImageAvailableListener({ ir ->
                val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val plane = img.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * w
                    val full = Bitmap.createBitmap(
                        w + rowPadding / pixelStride,
                        h,
                        Bitmap.Config.ARGB_8888,
                    )
                    full.copyPixelsFromBuffer(buffer)
                    val cropped = Bitmap.createBitmap(full, 0, 0, w, h)
                    full.recycle()
                    finish(cropped)
                } catch (_: Throwable) {
                    finish(null)
                } finally {
                    img.close()
                }
            }, handler)

            vd = runCatching {
                projection.createVirtualDisplay(
                    "PariCapture",
                    w,
                    h,
                    density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler,
                )
            }.getOrNull()

            if (vd == null) {
                finish(null)
            } else {
                handler.postDelayed({ finish(null) }, 1_800L)
            }

            cont.invokeOnCancellation {
                runCatching { vd?.release() }
                runCatching { reader.close() }
            }
        }
    }
}
