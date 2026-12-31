package com.pari.assistant.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Dedicated Android 14+ foregroundServiceType="mediaProjection" service.
 *
 * Bug #3 fix: creates a single persistent VirtualDisplay + ImageReader per MediaProjection consent
 *             and reuses it across captures (Android 14+ forbids creating multiple VirtualDisplays).
 * Bug #4 fix: records the exact scaled frame dimensions (lastFrameWidth / lastFrameHeight) so
 *             AccessibilityAndScreenTools.tap() accurately scales model coordinates back to real pixels.
 * Bug #8 fix: exposes isActive StateFlow + notification Stop action + clean stop() teardown.
 * Bug #20 fix: refuses to capture when PariAccessibilityService detects an OTP/password screen.
 */
class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            cleanupProjection()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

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
            cleanupProjection()
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mgr.getMediaProjection(resultCode, data)
            proj?.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        cleanupProjection()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                },
                mainHandler,
            )
            mediaProjection = proj
            activeProjection = proj
            setupPersistentDisplay(this, proj)
            _isActive.value = proj != null
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanupProjection()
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

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pari)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.screen_capture_active))
            .setOngoing(true)
            .addAction(0, getString(R.string.fg_stop_action), stopPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "pari_screen_capture"
        private const val NOTIFICATION_ID = 4202
        const val ACTION_STOP = "com.pari.assistant.action.STOP_SCREEN_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "projection_data"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val displayLock = Any()

        @Volatile
        var activeProjection: MediaProjection? = null
            private set

        private var persistentDisplay: VirtualDisplay? = null
        private var persistentReader: ImageReader? = null
        private var displayWidth = 0
        private var displayHeight = 0

        @Volatile
        var latestFrame: Bitmap? = null
            private set

        // Dimensions of the last scaled JPEG sent to Gemini (Bug #4 coordinate scaling)
        @Volatile
        var lastSentFrameWidth: Int = 0
            private set

        @Volatile
        var lastSentFrameHeight: Int = 0
            private set

        private val _isActive = MutableStateFlow(false)
        val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

        private var pendingWaiter: ((Bitmap?) -> Unit)? = null

        fun startWithConsent(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            cleanupProjection()
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }

        private fun cleanupProjection() {
            synchronized(displayLock) {
                runCatching { persistentDisplay?.release() }
                persistentDisplay = null
                runCatching { persistentReader?.close() }
                persistentReader = null
                latestFrame?.recycle()
                latestFrame = null
                pendingWaiter?.invoke(null)
                pendingWaiter = null
                lastSentFrameWidth = 0
                lastSentFrameHeight = 0
                displayWidth = 0
                displayHeight = 0
            }
            val proj = activeProjection
            activeProjection = null
            runCatching { proj?.stop() }
            _isActive.value = false
        }

        private fun setupPersistentDisplay(context: Context, projection: MediaProjection?) {
            if (projection == null) return
            synchronized(displayLock) {
                if (persistentDisplay != null) return
                val dm = context.resources.displayMetrics
                val w = dm.widthPixels.coerceAtLeast(1)
                val h = dm.heightPixels.coerceAtLeast(1)
                displayWidth = w
                displayHeight = h

                val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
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
                        synchronized(displayLock) {
                            latestFrame?.recycle()
                            latestFrame = cropped.copy(Bitmap.Config.ARGB_8888, false)
                            val waiter = pendingWaiter
                            pendingWaiter = null
                            waiter?.invoke(cropped.copy(Bitmap.Config.ARGB_8888, false))
                        }
                        cropped.recycle()
                    } catch (_: Throwable) {
                        synchronized(displayLock) {
                            val waiter = pendingWaiter
                            pendingWaiter = null
                            waiter?.invoke(null)
                        }
                    } finally {
                        img.close()
                    }
                }, mainHandler)

                val vd = runCatching {
                    projection.createVirtualDisplay(
                        "PariCapture",
                        w,
                        h,
                        dm.densityDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        reader.surface,
                        null,
                        mainHandler,
                    )
                }.getOrNull()

                if (vd != null) {
                    persistentReader = reader
                    persistentDisplay = vd
                } else {
                    runCatching { reader.close() }
                }
            }
        }

        suspend fun captureJpegFrame(context: Context, maxWidth: Int = 960): ByteArray? {
            if (activeProjection == null) return null
            // Bug #20: refuse to capture screen while an OTP / password screen is active
            if (PariAccessibilityService.instance?.isCurrentScreenSensitive() == true) {
                return null
            }
            val bitmap = obtainFreshBitmap(context) ?: return null
            val scaled = if (bitmap.width > maxWidth) {
                val ratio = maxWidth.toFloat() / bitmap.width
                Bitmap.createScaledBitmap(bitmap, maxWidth, (bitmap.height * ratio).toInt(), true)
            } else {
                bitmap
            }
            lastSentFrameWidth = scaled.width
            lastSentFrameHeight = scaled.height
            return ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
                if (scaled !== bitmap) scaled.recycle()
                bitmap.recycle()
                out.toByteArray()
            }
        }

        suspend fun saveScreenshotToPictures(context: Context): String? {
            if (activeProjection == null) return null
            if (PariAccessibilityService.instance?.isCurrentScreenSensitive() == true) {
                return null
            }
            val bitmap = obtainFreshBitmap(context) ?: return null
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

        private suspend fun obtainFreshBitmap(context: Context): Bitmap? {
            val proj = activeProjection ?: return null
            synchronized(displayLock) {
                if (persistentDisplay == null) {
                    setupPersistentDisplay(context, proj)
                }
                val cached = latestFrame
                if (cached != null && !cached.isRecycled) {
                    return cached.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
            return suspendCancellableCoroutine { cont ->
                var resumed = false
                fun finish(bmp: Bitmap?) {
                    if (!resumed && cont.isActive) {
                        resumed = true
                        cont.resume(bmp)
                    }
                }
                synchronized(displayLock) {
                    pendingWaiter = { bmp -> finish(bmp) }
                }
                mainHandler.postDelayed({
                    synchronized(displayLock) {
                        if (!resumed) {
                            val fallback = latestFrame?.takeIf { !it.isRecycled }
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                            pendingWaiter = null
                            finish(fallback)
                        }
                    }
                }, 1_500L)
            }
        }
    }
}
