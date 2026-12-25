package com.pari.assistant.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pari.assistant.R
import com.pari.assistant.core.gemini.LiveSessionState
import com.pari.assistant.core.gemini.MissingPermissionBanner
import com.pari.assistant.core.gemini.PendingConfirmation
import com.pari.assistant.ui.theme.PariColors

/**
 * Floating glassmorphic control dock.
 * Exact button order: Scan | Mic (88 dp hero) | Chat.
 * Supports tap toggle AND long-press push-to-talk with live 3-ring halo reacting to input volume.
 */
@Composable
fun MicDock(
    state: LiveSessionState,
    inputVolume: Float,
    onScanClick: () -> Unit,
    onMicToggle: () -> Unit,
    onPushToTalkStart: () -> Unit,
    onPushToTalkEnd: () -> Unit,
    onChatClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val isLive = state == LiveSessionState.CONNECTING ||
        state == LiveSessionState.LISTENING ||
        state == LiveSessionState.THINKING ||
        state == LiveSessionState.SPEAKING

    val ring1Scale by animateFloatAsState(
        targetValue = if (isLive) 1.08f + inputVolume * 0.28f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.55f),
        label = "ring1",
    )
    val ring2Scale by animateFloatAsState(
        targetValue = if (isLive) 1.18f + inputVolume * 0.44f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.55f),
        label = "ring2",
    )
    val ring3Scale by animateFloatAsState(
        targetValue = if (isLive) 1.28f + inputVolume * 0.62f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessLow, dampingRatio = 0.6f),
        label = "ring3",
    )

    val micLabel = stringResource(if (isLive) R.string.cd_mic_stop else R.string.cd_mic_start)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Glassmorphic pill background behind Scan & Chat
        Row(
            modifier = Modifier
                .height(74.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(999.dp))
                .background(PariColors.SurfaceGlass)
                .border(1.dp, PariColors.Hairline, RoundedCornerShape(999.dp))
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Left: Scan button (72 dp touch target)
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onScanClick()
                },
                modifier = Modifier.size(72.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DocumentScanner,
                    contentDescription = stringResource(R.string.cd_scan),
                    tint = PariColors.Text,
                    modifier = Modifier.size(26.dp),
                )
            }

            // Spacer reserves clean center slot for hero Mic button
            Spacer(modifier = Modifier.width(88.dp))

            // Right: Chat button (72 dp touch target)
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onChatClick()
                },
                modifier = Modifier.size(72.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChatBubbleOutline,
                    contentDescription = stringResource(R.string.cd_chat),
                    tint = PariColors.Text,
                    modifier = Modifier.size(26.dp),
                )
            }
        }

        // Center hero: 88 dp Mic button with live 3-ring halo
        Box(contentAlignment = Alignment.Center) {
            if (isLive) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .scale(ring3Scale)
                        .background(PariColors.Accent.copy(alpha = 0.12f), CircleShape),
                )
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .scale(ring2Scale)
                        .background(PariColors.Primary.copy(alpha = 0.20f), CircleShape),
                )
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .scale(ring1Scale)
                        .border(2.dp, PariColors.Accent.copy(alpha = 0.55f), CircleShape),
                )
            }

            val buttonBrush = if (isLive) {
                Brush.linearGradient(listOf(PariColors.Primary, PariColors.Accent))
            } else {
                Brush.linearGradient(listOf(PariColors.Surface, PariColors.Surface))
            }

            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(buttonBrush)
                    .border(
                        width = if (isLive) 2.dp else 2.dp,
                        color = if (isLive) Color.White.copy(alpha = 0.35f) else PariColors.Primary.copy(alpha = 0.7f),
                        shape = CircleShape,
                    )
                    .semantics {
                        contentDescription = micLabel
                        role = Role.Button
                        onClick(label = micLabel) {
                            onMicToggle()
                            true
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onMicToggle()
                            },
                            onLongPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPushToTalkStart()
                            },
                            onPress = {
                                try {
                                    tryAwaitRelease()
                                } finally {
                                    onPushToTalkEnd()
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isLive) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = if (isLive) Color.White else PariColors.Text,
                    modifier = Modifier.size(34.dp),
                )
            }
        }
    }
}

@Composable
fun ConfirmActionChip(
    confirmation: PendingConfirmation?,
    onConfirm: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = confirmation != null,
        enter = slideInVertically { it / 2 } + fadeIn(),
        exit = slideOutVertically { it / 2 } + fadeOut(),
        modifier = modifier,
    ) {
        confirmation?.let { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(PariColors.Surface.copy(alpha = 0.94f))
                    .border(1.dp, PariColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = item.promptText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = PariColors.Text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = onReject,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(stringResource(R.string.confirm_no), color = PariColors.Muted)
                }
                Button(
                    onClick = onConfirm,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PariColors.Accent),
                ) {
                    Text(stringResource(R.string.confirm_yes), color = Color(0xFF2B071A))
                }
            }
        }
    }
}

@Composable
fun MissingPermissionChip(
    banner: MissingPermissionBanner?,
    onEnable: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = banner != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        banner?.let { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(PariColors.Surface.copy(alpha = 0.94f))
                    .border(1.dp, PariColors.Danger.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.permission_missing_banner, item.displayName),
                    style = MaterialTheme.typography.labelMedium,
                    color = PariColors.Text,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(999.dp)) {
                    Text(stringResource(R.string.cd_close), color = PariColors.Muted)
                }
                Spacer(modifier = Modifier.width(6.dp))
                Button(
                    onClick = { onEnable(item.permissionCode) },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PariColors.Primary),
                ) {
                    Text(stringResource(R.string.permission_enable), color = Color.White)
                }
            }
        }
    }
}
