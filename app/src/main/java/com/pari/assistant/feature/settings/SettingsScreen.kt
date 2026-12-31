package com.pari.assistant.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pari.assistant.BuildConfig
import com.pari.assistant.R
import com.pari.assistant.core.gemini.KeyValidationState
import com.pari.assistant.core.gemini.LiveSessionState
import com.pari.assistant.core.permissions.PariPermissionId
import com.pari.assistant.core.permissions.PermissionHelper
import com.pari.assistant.core.permissions.PermissionStatusItem
import com.pari.assistant.core.settings.AppLanguage
import com.pari.assistant.core.settings.AvatarCharacter
import com.pari.assistant.core.settings.GeminiVoices
import com.pari.assistant.feature.home.AvatarView
import com.pari.assistant.feature.home.MouthFrame
import com.pari.assistant.ui.theme.PariColors

/**
 * Grouped Settings screen (§3.4):
 *  1. Gemini API key (masked, Paste, Test key, status line, link)
 *  2. Voice (independent horizontal chip strip of all 30 Gemini Live voices + 2s sample preview)
 *  3. Avatar (independent 4-character grid with live AvatarView previews)
 *  4. Permissions dashboard (green check or Enable deep-link per capability)
 *  5. Behaviour (Confirm toggle, Wake word, Language, Speak replies, Floating bubble)
 *  6. About (version, how Pari works, privacy note)
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val apiKeyDraft by viewModel.apiKeyDraft.collectAsStateWithLifecycle()
    val keyValidation by viewModel.keyValidation.collectAsStateWithLifecycle()
    val previewingVoice by viewModel.previewingVoice.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()

    var showKey by remember { mutableStateOf(false) }

    val runtimeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { viewModel.refreshPermissions() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PariColors.Bg),
        contentAlignment = Alignment.TopCenter,
    ) {
    LazyColumn(
        modifier = Modifier
            .widthIn(max = 720.dp)
            .fillMaxSize()
            .padding(WindowInsets.statusBars.asPaddingValues()),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Top header row
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = PariColors.Text,
                    )
                }
                Text(
                    text = stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.displaySmall,
                )
            }
        }

        // Section 1: Gemini API key
        item {
            SettingsCard(title = stringResource(R.string.settings_section_key)) {
                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = viewModel::onApiKeyInput,
                    label = { Text(stringResource(R.string.settings_key_label)) },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = null,
                                tint = PariColors.Muted,
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PariColors.Primary,
                        unfocusedBorderColor = PariColors.Hairline,
                        focusedTextColor = PariColors.Text,
                        unfocusedTextColor = PariColors.Text,
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            clipboard.getText()?.text?.let { pasted ->
                                viewModel.onApiKeyInput(pasted.trim())
                            }
                        },
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_key_paste))
                    }
                    Button(
                        onClick = viewModel::testApiKey,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PariColors.Primary),
                    ) {
                        Text(stringResource(R.string.settings_key_test), color = Color.White)
                    }
                    if (apiKeyDraft.isNotBlank()) {
                        OutlinedButton(
                            onClick = viewModel::clearApiKey,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(stringResource(R.string.settings_key_clear), color = PariColors.Danger)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                val (statusLabel, statusColor) = when (val s = keyValidation) {
                    KeyValidationState.NotSet -> stringResource(R.string.settings_key_status_not_set) to PariColors.Muted
                    KeyValidationState.Testing -> stringResource(R.string.settings_key_status_testing) to PariColors.Primary
                    KeyValidationState.Valid -> stringResource(R.string.settings_key_status_valid) to PariColors.Success
                    is KeyValidationState.Invalid -> "${stringResource(R.string.settings_key_status_invalid)} (${s.reason})" to PariColors.Danger
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(R.string.settings_key_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = PariColors.Muted,
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.settings_key_link),
                        style = MaterialTheme.typography.bodyMedium,
                        color = PariColors.Accent,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = PariColors.Accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // Section 2: Voice selector (independent)
        item {
            SettingsCard(title = stringResource(R.string.settings_section_voice)) {
                Text(
                    text = stringResource(R.string.settings_voice_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = PariColors.Muted,
                )
                Spacer(modifier = Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(GeminiVoices.ALL, key = { it.name }) { voice ->
                        val selected = settings.voiceName == voice.name
                        val isPlaying = previewingVoice == voice.name
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (selected) Color(0xFF281748) else PariColors.Bg)
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    brush = if (selected) {
                                        Brush.linearGradient(listOf(PariColors.Primary, PariColors.Accent))
                                    } else {
                                        Brush.linearGradient(listOf(PariColors.Hairline, PariColors.Hairline))
                                    },
                                    shape = RoundedCornerShape(999.dp),
                                )
                                .clickable { viewModel.selectVoice(voice.name) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = voice.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = PariColors.Text,
                                )
                                if (isPlaying) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.GraphicEq,
                                        contentDescription = null,
                                        tint = PariColors.Accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            Text(
                                text = voice.style,
                                style = MaterialTheme.typography.labelMedium,
                                color = PariColors.Muted,
                            )
                        }
                    }
                }
            }
        }

        // Section 3: Avatar picker (independent)
        item {
            SettingsCard(title = stringResource(R.string.settings_section_avatar)) {
                Text(
                    text = stringResource(R.string.settings_avatar_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = PariColors.Muted,
                )
                Spacer(modifier = Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AvatarCharacter.entries.chunked(2).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            rowItems.forEach { character ->
                                val selected = settings.avatarCharacter == character
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(PariColors.Bg)
                                        .border(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) Color(character.accentHex) else PariColors.Hairline,
                                            shape = RoundedCornerShape(20.dp),
                                        )
                                        .clickable { viewModel.selectAvatar(character) }
                                        .padding(10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    AvatarView(
                                        state = LiveSessionState.IDLE,
                                        mouthFrame = MouthFrame(),
                                        character = character,
                                        interactive = false,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(130.dp),
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = character.displayName,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = PariColors.Text,
                                    )
                                    Text(
                                        text = character.subtitle,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = PariColors.Muted,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Section 4: Permissions dashboard
        item {
            SettingsCard(title = stringResource(R.string.settings_section_permissions)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    permissions.forEach { item ->
                        PermissionRow(
                            item = item,
                            onEnable = {
                                val runtime = PermissionHelper.runtimePermissionsFor(item.id)
                                if (runtime.isNotEmpty() && !item.isSpecialAccess) {
                                    runtimeLauncher.launch(runtime)
                                } else {
                                    context.startActivity(PermissionHelper.deepLinkIntent(context, item.id))
                                }
                            },
                        )
                    }
                }
            }
        }

        // Section 5: Behaviour
        item {
            SettingsCard(title = stringResource(R.string.settings_section_behaviour)) {
                ToggleRow(
                    title = stringResource(R.string.settings_confirm_actions),
                    desc = stringResource(R.string.settings_confirm_actions_desc),
                    checked = settings.confirmBeforeActions,
                    onCheckedChange = viewModel::setConfirmActions,
                )
                ToggleRow(
                    title = stringResource(R.string.settings_wake_word),
                    desc = stringResource(R.string.settings_wake_word_desc),
                    checked = settings.wakeWordEnabled,
                    onCheckedChange = viewModel::setWakeWord,
                )
                ToggleRow(
                    title = stringResource(R.string.settings_speak_replies),
                    desc = stringResource(R.string.settings_speak_replies_desc),
                    checked = settings.speakRepliesAloud,
                    onCheckedChange = viewModel::setSpeakReplies,
                )
                ToggleRow(
                    title = stringResource(R.string.settings_floating_bubble),
                    desc = stringResource(R.string.settings_floating_bubble_desc),
                    checked = settings.floatingBubbleEnabled,
                    onCheckedChange = viewModel::setFloatingBubble,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.settings_language),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PariColors.Text,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppLanguage.entries.forEach { lang ->
                        FilterChip(
                            selected = settings.language == lang,
                            onClick = { viewModel.setLanguage(lang) },
                            label = { Text(lang.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PariColors.Primary,
                                selectedLabelColor = Color.White,
                            ),
                        )
                    }
                }
            }
        }

        // Section 6: About & privacy
        item {
            SettingsCard(title = stringResource(R.string.settings_section_about)) {
                Text(
                    text = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PariColors.Text,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.settings_how_it_works),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = PariColors.Accent,
                )
                Text(
                    text = stringResource(R.string.settings_how_it_works_body),
                    style = MaterialTheme.typography.labelMedium,
                    color = PariColors.Muted,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(PariColors.Bg)
                        .border(1.dp, PariColors.Success.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                        .padding(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_privacy_note),
                        style = MaterialTheme.typography.labelMedium,
                        color = PariColors.Success,
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(PariColors.Surface)
            .border(1.dp, PariColors.Hairline, RoundedCornerShape(24.dp))
            .padding(16.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = PariColors.Text,
        )
        Spacer(modifier = Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun ToggleRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = PariColors.Text)
            Text(text = desc, style = MaterialTheme.typography.labelMedium, color = PariColors.Muted)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = PariColors.Primary,
            ),
        )
    }
}

@Composable
fun PermissionRow(
    item: PermissionStatusItem,
    onEnable: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PariColors.Bg)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.id.titleRes,
                style = MaterialTheme.typography.bodyMedium,
                color = PariColors.Text,
            )
            Text(
                text = stringResource(permissionDescRes(item.id)),
                style = MaterialTheme.typography.labelMedium,
                color = PariColors.Muted,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (item.isGranted) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(PariColors.Success.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.perm_granted),
                    tint = PariColors.Success,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else {
            OutlinedButton(
                onClick = onEnable,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(stringResource(R.string.permission_enable), color = PariColors.Accent)
            }
        }
    }
}

private fun permissionDescRes(id: PariPermissionId): Int = when (id) {
    PariPermissionId.MICROPHONE -> R.string.perm_microphone_desc
    PariPermissionId.POST_NOTIFICATIONS -> R.string.perm_notifications_desc
    PariPermissionId.OVERLAY -> R.string.perm_overlay_desc
    PariPermissionId.ACCESSIBILITY -> R.string.perm_accessibility_desc
    PariPermissionId.NOTIFICATION_LISTENER -> R.string.perm_notification_listener_desc
    PariPermissionId.CONTACTS -> R.string.perm_contacts_desc
    PariPermissionId.PHONE -> R.string.perm_phone_desc
    PariPermissionId.SMS -> R.string.perm_sms_desc
    PariPermissionId.CALENDAR -> R.string.perm_calendar_desc
    PariPermissionId.ALARM -> R.string.perm_alarm_desc
    PariPermissionId.CAMERA -> R.string.perm_camera_desc
    PariPermissionId.WRITE_SETTINGS -> R.string.perm_write_settings_desc
    PariPermissionId.DND -> R.string.perm_dnd_desc
    PariPermissionId.SCREEN_CAPTURE -> R.string.perm_screen_capture_desc
    PariPermissionId.BATTERY -> R.string.perm_battery_desc
    PariPermissionId.LOCATION -> R.string.perm_location_desc
}
