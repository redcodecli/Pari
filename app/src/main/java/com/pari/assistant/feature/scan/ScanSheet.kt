package com.pari.assistant.feature.scan

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ScreenshotMonitor
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pari.assistant.R
import com.pari.assistant.core.gemini.SendFrameStatus
import com.pari.assistant.service.ScreenCaptureService
import com.pari.assistant.ui.theme.PariColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

enum class ScanMode {
    PHOTO,
    SCREEN,
    LIVE,
}

/**
 * CameraX + MediaProjection Scan sheet (§3.3).
 *
 * Fixes integrated:
 *  - Bug #8: Visible Stop Capture button when ScreenCaptureService is active
 *  - Bug #9: Calls cameraProvider.unbindAll() cleanly inside DisposableEffect onDispose
 *  - Bug #14: Shows accurate SENT / QUEUED / FAILED feedback from LiveSessionClient
 *  - Bug #20: Displays clear notice when OTP/password screen blocks screenshot capture
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanSheet(
    onFrameCaptured: (jpegBytes: ByteArray, isLiveFrame: Boolean) -> SendFrameStatus,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var mode by remember { mutableStateOf(ScanMode.PHOTO) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusColor by remember { mutableStateOf(PariColors.Muted) }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val screenCaptureActive by ScreenCaptureService.isActive.collectAsStateWithLifecycle()

    var hasCamera by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val imageCapture = remember {
        ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
    }

    fun applySendStatus(status: SendFrameStatus) {
        when (status) {
            SendFrameStatus.SENT -> {
                statusText = context.getString(R.string.scan_sent)
                statusColor = PariColors.Success
            }
            SendFrameStatus.QUEUED -> {
                statusText = context.getString(R.string.scan_queued)
                statusColor = PariColors.Primary
            }
            SendFrameStatus.FAILED -> {
                statusText = context.getString(R.string.scan_failed)
                statusColor = PariColors.Danger
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted -> hasCamera = granted }

    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenCaptureService.startWithConsent(context, result.resultCode, data)
            scope.launch {
                delay(500L)
                val jpeg = ScreenCaptureService.captureJpegFrame(context)
                if (jpeg != null) {
                    applySendStatus(onFrameCaptured(jpeg, false))
                } else {
                    statusText = context.getString(R.string.scan_failed)
                    statusColor = PariColors.Danger
                }
            }
        }
    }

    // Live 1 fps camera stream loop when mode == LIVE
    LaunchedEffect(mode, hasCamera) {
        if (mode == ScanMode.LIVE && hasCamera) {
            while (isActive) {
                captureInMemoryJpeg(context, imageCapture) { jpeg ->
                    onFrameCaptured(jpeg, true)
                }
                delay(1_000L)
            }
        }
    }

    // Bug #9 fix: always release CameraX binding when leaving ScanSheet or switching to Screen mode
    DisposableEffect(mode) {
        onDispose {
            runCatching { cameraProviderRef?.unbindAll() }
            cameraProviderRef = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            runCatching { cameraProviderRef?.unbindAll() }
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = PariColors.Surface,
        contentColor = PariColors.Text,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.78f)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top bar: mode chips + close button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        ScanMode.PHOTO to R.string.scan_mode_photo,
                        ScanMode.SCREEN to R.string.scan_mode_screen,
                        ScanMode.LIVE to R.string.scan_mode_live,
                    ).forEach { (m, labelRes) ->
                        FilterChip(
                            selected = mode == m,
                            onClick = {
                                if (mode != m) {
                                    runCatching { cameraProviderRef?.unbindAll() }
                                    mode = m
                                    statusText = null
                                }
                            },
                            label = { Text(stringResource(labelRes)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PariColors.Primary,
                                selectedLabelColor = Color.White,
                            ),
                        )
                    }
                }
                IconButton(onClick = {
                    runCatching { cameraProviderRef?.unbindAll() }
                    onDismiss()
                }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = PariColors.Text,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Preview area
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(PariColors.Bg)
                    .border(1.dp, PariColors.Hairline, RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                when (mode) {
                    ScanMode.SCREEN -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ScreenshotMonitor,
                                contentDescription = null,
                                tint = PariColors.Accent,
                                modifier = Modifier.size(64.dp),
                            )
                            Text(
                                text = stringResource(R.string.scan_hint_screen),
                                style = MaterialTheme.typography.bodyMedium,
                                color = PariColors.Text,
                                textAlign = TextAlign.Center,
                            )
                            if (screenCaptureActive) {
                                OutlinedButton(
                                    onClick = {
                                        ScreenCaptureService.stop(context)
                                        statusText = null
                                    },
                                    shape = RoundedCornerShape(999.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.StopCircle,
                                        contentDescription = null,
                                        tint = PariColors.Danger,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.size(6.dp))
                                    Text(
                                        text = stringResource(R.string.scan_stop_capture),
                                        color = PariColors.Danger,
                                    )
                                }
                            }
                        }
                    }
                    ScanMode.PHOTO, ScanMode.LIVE -> {
                        if (!hasCamera) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.padding(24.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.scan_camera_permission),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = PariColors.Text,
                                    textAlign = TextAlign.Center,
                                )
                                Button(
                                    onClick = { cameraLauncher.launch(Manifest.permission.CAMERA) },
                                    colors = ButtonDefaults.buttonColors(containerColor = PariColors.Primary),
                                    shape = RoundedCornerShape(999.dp),
                                ) {
                                    Text(stringResource(R.string.scan_grant_camera), color = Color.White)
                                }
                            }
                        } else {
                            AndroidView(
                                factory = { ctx ->
                                    PreviewView(ctx).apply {
                                        val future = ProcessCameraProvider.getInstance(ctx)
                                        future.addListener({
                                            val provider = future.get()
                                            cameraProviderRef = provider
                                            val preview = Preview.Builder().build().also {
                                                it.surfaceProvider = surfaceProvider
                                            }
                                            runCatching {
                                                provider.unbindAll()
                                                provider.bindToLifecycle(
                                                    lifecycleOwner,
                                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                                    preview,
                                                    imageCapture,
                                                )
                                            }
                                        }, ContextCompat.getMainExecutor(ctx))
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = statusText ?: when (mode) {
                    ScanMode.PHOTO -> stringResource(R.string.scan_hint_photo)
                    ScanMode.SCREEN -> stringResource(R.string.scan_hint_screen)
                    ScanMode.LIVE -> stringResource(R.string.scan_hint_live)
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (statusText != null) statusColor else PariColors.Muted,
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Single shutter button
            IconButton(
                onClick = {
                    if (mode == ScanMode.SCREEN) {
                        if (ScreenCaptureService.activeProjection != null) {
                            scope.launch {
                                val jpeg = ScreenCaptureService.captureJpegFrame(context)
                                if (jpeg != null) {
                                    applySendStatus(onFrameCaptured(jpeg, false))
                                } else {
                                    statusText = context.getString(R.string.scan_failed)
                                    statusColor = PariColors.Danger
                                }
                            }
                        } else {
                            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            projectionLauncher.launch(mgr.createScreenCaptureIntent())
                        }
                    } else if (hasCamera) {
                        captureInMemoryJpeg(context, imageCapture) { jpeg ->
                            applySendStatus(onFrameCaptured(jpeg, false))
                        }
                    } else {
                        cameraLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(PariColors.Accent)
                    .border(4.dp, Color.White.copy(alpha = 0.6f), CircleShape),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CameraAlt,
                    contentDescription = stringResource(R.string.cd_shutter),
                    tint = Color(0xFF2B071A),
                    modifier = Modifier.size(30.dp),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private fun captureInMemoryJpeg(
    context: Context,
    imageCapture: ImageCapture,
    onJpeg: (ByteArray) -> Unit,
) {
    imageCapture.takePicture(
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
                    val rotated = if (image.imageInfo.rotationDegrees != 0) {
                        val m = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
                        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                    } else decoded
                    val maxW = 960
                    val scaled = if (rotated.width > maxW) {
                        val ratio = maxW.toFloat() / rotated.width
                        Bitmap.createScaledBitmap(rotated, maxW, (rotated.height * ratio).toInt(), true)
                    } else rotated
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 76, out)
                    if (scaled !== rotated) scaled.recycle()
                    if (rotated !== decoded) rotated.recycle()
                    decoded.recycle()
                    onJpeg(out.toByteArray())
                } finally {
                    image.close()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                // Safe no-op; user stays inside ScanSheet and can retry
            }
        },
    )
}
