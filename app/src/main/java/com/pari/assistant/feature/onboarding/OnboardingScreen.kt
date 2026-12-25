package com.pari.assistant.feature.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pari.assistant.R
import com.pari.assistant.core.gemini.KeyValidationState
import com.pari.assistant.core.gemini.LiveSessionState
import com.pari.assistant.core.permissions.PermissionHelper
import com.pari.assistant.feature.home.AnimatedPariBackground
import com.pari.assistant.feature.home.AvatarView
import com.pari.assistant.feature.home.MouthFrame
import com.pari.assistant.feature.settings.PermissionRow
import com.pari.assistant.feature.settings.SettingsViewModel
import com.pari.assistant.ui.theme.PariColors
import kotlinx.coroutines.launch

/**
 * First-run 3-page onboarding (§3.5):
 *  Page 1: What Pari can do + animated avatar
 *  Page 2: Paste & test Gemini API key
 *  Page 3: Permissions checklist + clear Accessibility/Notification power warning
 */
@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { 3 })

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val apiKeyDraft by viewModel.apiKeyDraft.collectAsStateWithLifecycle()
    val keyValidation by viewModel.keyValidation.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()

    val runtimeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { viewModel.refreshPermissions() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshPermissions()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedPariBackground(state = LiveSessionState.IDLE)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(WindowInsets.statusBars.asPaddingValues())
                .padding(WindowInsets.navigationBars.asPaddingValues())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = {
                    viewModel.completeOnboarding()
                    onFinished()
                }) {
                    Text(stringResource(R.string.onboard_skip), color = PariColors.Muted)
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
            ) { page ->
                when (page) {
                    0 -> {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            AvatarView(
                                state = LiveSessionState.LISTENING,
                                mouthFrame = MouthFrame(),
                                character = settings.avatarCharacter,
                                interactive = false,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(340.dp),
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            Text(
                                text = stringResource(R.string.onboard_page1_title),
                                style = MaterialTheme.typography.displaySmall,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.onboard_page1_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = PariColors.Muted,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    1 -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 4.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.onboard_page2_title),
                                style = MaterialTheme.typography.displaySmall,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.onboard_page2_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = PariColors.Muted,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            OutlinedTextField(
                                value = apiKeyDraft,
                                onValueChange = viewModel::onApiKeyInput,
                                label = { Text(stringResource(R.string.settings_key_label)) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = PariColors.Primary,
                                    unfocusedBorderColor = PariColors.Hairline,
                                    focusedTextColor = PariColors.Text,
                                    unfocusedTextColor = PariColors.Text,
                                ),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        clipboard.getText()?.text?.let { viewModel.onApiKeyInput(it.trim()) }
                                    },
                                    shape = RoundedCornerShape(999.dp),
                                ) {
                                    Text(stringResource(R.string.settings_key_paste))
                                }
                                Button(
                                    onClick = viewModel::testApiKey,
                                    shape = RoundedCornerShape(999.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = PariColors.Primary),
                                ) {
                                    Text(stringResource(R.string.settings_key_test), color = Color.White)
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            val statusText = when (val s = keyValidation) {
                                KeyValidationState.NotSet -> stringResource(R.string.settings_key_status_not_set)
                                KeyValidationState.Testing -> stringResource(R.string.settings_key_status_testing)
                                KeyValidationState.Valid -> stringResource(R.string.settings_key_status_valid)
                                is KeyValidationState.Invalid -> "${stringResource(R.string.settings_key_status_invalid)} (${s.reason})"
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (keyValidation is KeyValidationState.Valid) PariColors.Success else PariColors.Muted,
                            )
                        }
                    }
                    else -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Text(
                                text = stringResource(R.string.onboard_page3_title),
                                style = MaterialTheme.typography.displaySmall,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.onboard_page3_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = PariColors.Muted,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(PariColors.Surface)
                                    .border(1.dp, PariColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                                    .padding(12.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.onboard_power_warning),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = PariColors.Text,
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                items(permissions.take(6), key = { it.id.code }) { perm ->
                                    PermissionRow(
                                        item = perm,
                                        onEnable = {
                                            val runtime = PermissionHelper.runtimePermissionsFor(perm.id)
                                            if (runtime.isNotEmpty() && !perm.isSpecialAccess) {
                                                runtimeLauncher.launch(runtime)
                                            } else {
                                                context.startActivity(PermissionHelper.deepLinkIntent(context, perm.id))
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Page indicator dots
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { idx ->
                    Box(
                        modifier = Modifier
                            .size(width = if (pagerState.currentPage == idx) 24.dp else 8.dp, height = 8.dp)
                            .clip(CircleShape)
                            .background(if (pagerState.currentPage == idx) PariColors.Accent else PariColors.Muted.copy(alpha = 0.4f)),
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = {
                    if (pagerState.currentPage < 2) {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                    } else {
                        viewModel.completeOnboarding()
                        onFinished()
                    }
                },
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PariColors.Primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
            ) {
                Text(
                    text = stringResource(if (pagerState.currentPage < 2) R.string.onboard_next else R.string.onboard_done),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
