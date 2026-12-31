package com.pari.assistant.feature.home

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pari.assistant.R
import com.pari.assistant.core.gemini.LiveSessionState
import com.pari.assistant.feature.chat.ChatSheet
import com.pari.assistant.feature.scan.ScanSheet
import com.pari.assistant.ui.theme.PariColors

/**
 * The only main screen (§3.1):
 *  - Full-bleed, no top app bar, no visible cards.
 *  - Top-right 44 dp settings icon; top-left empty.
 *  - Anime girl occupies ~75% of screen height anchored bottom-center.
 *  - One-line status text + tiny session timer above the glassmorphic Scan | Mic | Chat dock.
 */
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val state by viewModel.sessionState.collectAsStateWithLifecycle()
    val inputVolume by viewModel.inputVolume.collectAsStateWithLifecycle()
    val statusHint by viewModel.statusHint.collectAsStateWithLifecycle()
    val sessionSeconds by viewModel.sessionSeconds.collectAsStateWithLifecycle()
    val mouthFrame by viewModel.mouthFrame.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val confirmation by viewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val missingPermission by viewModel.missingPermission.collectAsStateWithLifecycle()
    val tapReaction by viewModel.tapReactionActive.collectAsStateWithLifecycle()
    val hasKey by viewModel.hasApiKey.collectAsStateWithLifecycle()

    var showChatSheet by remember { mutableStateOf(false) }
    var showScanSheet by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.toggleMic()
        } else {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    fun requestMicAndStart(isPushToTalk: Boolean = false) {
        if (!hasKey) {
            onOpenSettings()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            if (isPushToTalk) viewModel.startPushToTalk() else viewModel.toggleMic()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val statusText = when {
        tapReaction -> stringResource(R.string.status_tap_reaction)
        !hasKey -> stringResource(R.string.status_no_key)
        statusHint != null -> statusHint.orEmpty()
        else -> when (state) {
            LiveSessionState.IDLE -> stringResource(R.string.status_idle)
            LiveSessionState.CONNECTING -> stringResource(R.string.status_connecting)
            LiveSessionState.LISTENING -> stringResource(R.string.status_listening)
            LiveSessionState.THINKING -> stringResource(R.string.status_thinking)
            LiveSessionState.SPEAKING -> stringResource(R.string.status_speaking)
            LiveSessionState.ERROR -> stringResource(R.string.status_error)
            LiveSessionState.OFFLINE -> stringResource(R.string.status_offline)
        }
    }

    val isLive = state == LiveSessionState.CONNECTING ||
        state == LiveSessionState.LISTENING ||
        state == LiveSessionState.THINKING ||
        state == LiveSessionState.SPEAKING

    // Responsive layout for phones, foldables, and tablets (Android 16 large screens, Bug #10)
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 600.dp
        val avatarHeightFraction = if (isWide && maxHeight < maxWidth) 0.72f else 0.76f

        // 1. Slow 20s animated gradient + bokeh background
        AnimatedPariBackground(state = state)

        // 2. Character anchored bottom-center occupying ~72-76% of screen height
        AvatarView(
            state = state,
            mouthFrame = mouthFrame,
            character = settings.avatarCharacter,
            contentDescriptionText = stringResource(R.string.cd_avatar),
            onTap = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                viewModel.onAvatarTap()
            },
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .fillMaxHeight(avatarHeightFraction)
                .align(Alignment.BottomCenter)
                .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 44.dp),
        )

        // 3. Top-right 44 dp settings icon (top-left deliberately empty)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(WindowInsets.statusBars.asPaddingValues())
                .padding(top = 8.dp, end = 12.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.cd_settings),
                    tint = PariColors.Text.copy(alpha = 0.88f),
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        // 4. Bottom overlay: Confirm/Permission chips + Status line + Glassmorphic Mic Dock
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(WindowInsets.navigationBars.asPaddingValues())
                .padding(bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ConfirmActionChip(
                confirmation = confirmation,
                onConfirm = viewModel::confirmAction,
                onReject = viewModel::rejectAction,
                modifier = Modifier.padding(bottom = 10.dp),
            )

            MissingPermissionChip(
                banner = missingPermission,
                onEnable = viewModel::openPermissionDeepLink,
                onDismiss = viewModel::dismissPermissionBanner,
                modifier = Modifier.padding(bottom = 10.dp),
            )

            // Real offline / error recovery pill (never a crash)
            AnimatedVisibility(
                visible = state == LiveSessionState.OFFLINE || state == LiveSessionState.ERROR,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Row(
                    modifier = Modifier.padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state == LiveSessionState.OFFLINE) {
                        Icon(
                            imageVector = Icons.Rounded.WifiOff,
                            contentDescription = null,
                            tint = PariColors.Muted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Button(
                        onClick = { if (!hasKey) onOpenSettings() else viewModel.retryConnection() },
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (hasKey) PariColors.Primary else PariColors.Accent,
                        ),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            text = stringResource(if (!hasKey) R.string.action_open_settings else R.string.action_retry),
                            color = Color.White,
                        )
                    }
                }
            }

            // One-line live status + tiny session timer
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 10.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state == LiveSessionState.ERROR) PariColors.Danger else PariColors.Text,
                    textAlign = TextAlign.Center,
                )
                if (isLive && sessionSeconds > 0L) {
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = formatTimer(sessionSeconds),
                        style = MaterialTheme.typography.labelMedium,
                        color = PariColors.Accent,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Exact order: Scan | Mic | Chat
            MicDock(
                state = state,
                inputVolume = inputVolume,
                onScanClick = { showScanSheet = true },
                onMicToggle = { requestMicAndStart(isPushToTalk = false) },
                onPushToTalkStart = { requestMicAndStart(isPushToTalk = true) },
                onPushToTalkEnd = viewModel::endPushToTalk,
                onChatClick = { showChatSheet = true },
            )
        }
    }

    if (showChatSheet) {
        ChatSheet(
            messages = messages,
            onSendText = viewModel::sendTextMessage,
            onRegenerate = viewModel::regenerateLast,
            onClear = viewModel::clearChat,
            onDismiss = { showChatSheet = false },
        )
    }

    if (showScanSheet) {
        ScanSheet(
            onFrameCaptured = { jpeg, isLiveFrame ->
                viewModel.sendScanFrame(jpeg, isLiveFrame = isLiveFrame)
            },
            onDismiss = { showScanSheet = false },
        )
    }
}

private fun formatTimer(totalSeconds: Long): String {
    val m = totalSeconds / 60
    val s = totalSeconds % 60
    return "%02d:%02d".format(m, s)
}
