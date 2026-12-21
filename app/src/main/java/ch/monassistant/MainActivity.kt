package ch.monassistant

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.monassistant.core.runtime.LaunchIntents
import ch.monassistant.core.runtime.MonAssistantRuntime
import ch.monassistant.ui.AppRoute
import ch.monassistant.ui.MainViewModel
import ch.monassistant.ui.PermissionChecker
import ch.monassistant.ui.assistant.AssistantMainScreen
import ch.monassistant.ui.history.RecentDraftsSheet
import ch.monassistant.ui.onboarding.DadOnboardingScreen
import ch.monassistant.ui.settings.HiddenSettingsSheet
import ch.monassistant.ui.setup.EnzoSetupScreen
import ch.monassistant.ui.theme.MonAssistantColors
import ch.monassistant.ui.theme.MonAssistantTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleLaunchIntent(intent)

        setContent {
            MonAssistantTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                LaunchedEffect(uiState.profile.enzoSetupCompleted) {
                    if (uiState.profile.enzoSetupCompleted) {
                        PermissionChecker.startOverlayServiceIfPermitted(this@MainActivity)
                    }
                }

                LaunchedEffect(uiState.shouldFinishToTargetApp) {
                    if (uiState.shouldFinishToTargetApp) {
                        viewModel.consumeFinishToTargetApp()
                        finish()
                    }
                }

                when (uiState.route) {
                    AppRoute.LOADING -> {
                        Surface(
                            color = MonAssistantColors.WarmPaper,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = MonAssistantColors.DeepEmerald)
                            }
                        }
                    }

                    AppRoute.ENZO_SETUP -> {
                        EnzoSetupScreen(
                            apiKeyInput = uiState.apiKeyInput,
                            hasSavedApiKey = uiState.hasSavedApiKey,
                            isValidatingKey = uiState.isValidatingKey,
                            keyValidationResult = uiState.keyValidationResult,
                            modelConfig = uiState.modelConfig,
                            permissions = uiState.permissions,
                            onApiKeyChange = viewModel::updateApiKeyInput,
                            onValidateKey = viewModel::validateAndSaveApiKey,
                            onRefreshPermissions = viewModel::refreshPermissions,
                            onCompleteSetup = viewModel::completeEnzoSetup
                        )
                    }

                    AppRoute.DAD_ONBOARDING -> {
                        DadOnboardingScreen(
                            initialFirstName = uiState.profile.firstName,
                            initialSignature = uiState.profile.signature,
                            isSoundEnabled = uiState.isSoundEnabled,
                            karaokeState = uiState.karaokeState,
                            onToggleSound = viewModel::toggleSound,
                            onSpeakWelcome = viewModel::speakOnboardingWelcome,
                            onToggleWelcomePlayback = viewModel::toggleOnboardingWelcome,
                            onFinishOnboarding = viewModel::completeDadOnboarding
                        )
                    }

                    AppRoute.ASSISTANT_MAIN -> {
                        AssistantMainScreen(
                            state = uiState,
                            onToggleSound = viewModel::toggleSound,
                            onStartVoiceSession = { viewModel.startVoiceSession() },
                            onTogglePauseSession = viewModel::togglePauseSession,
                            onStopVoiceSession = viewModel::stopVoiceSession,
                            onDismissContext = viewModel::dismissContext,
                            onToggleKaraokePlayback = viewModel::toggleKaraokePlayback,
                            onInsertDraft = viewModel::insertCurrentDraft,
                            onModifyDraftByVoice = viewModel::modifyDraftByVoice,
                            onOpenDraftReview = viewModel::openDraftReviewIfAvailable,
                            onShowFeedback = viewModel::showInsertionFeedback,
                            onOpenRecentDrafts = { viewModel.setShowRecentDrafts(true) },
                            onOpenHiddenSettings = { viewModel.setShowHiddenSettings(true) }
                        )

                        if (uiState.showRecentDrafts) {
                            RecentDraftsSheet(
                                drafts = uiState.recentDrafts,
                                onDismiss = { viewModel.setShowRecentDrafts(false) },
                                onOpenDraft = viewModel::openRecentDraft
                            )
                        }
                    }
                }

                if (uiState.showHiddenSettings) {
                    HiddenSettingsSheet(
                        state = uiState,
                        onDismiss = { viewModel.setShowHiddenSettings(false) },
                        onApiKeyChange = viewModel::updateApiKeyInput,
                        onValidateKey = viewModel::validateAndSaveApiKey,
                        onSaveModelConfig = viewModel::updateModelConfig,
                        onSaveProfile = viewModel::saveProfileSettings,
                        onUpsertMemory = viewModel::upsertMemory,
                        onDeleteMemory = viewModel::deleteMemory,
                        onRefreshPermissions = viewModel::refreshPermissions,
                        onResetDadOnboarding = viewModel::resetDadOnboarding,
                        onReopenEnzoSetup = viewModel::reopenEnzoSetup,
                        onPreviewKaraoke = viewModel::loadDemoDraft
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        MonAssistantRuntime.updateOwnAppForeground(true)
        viewModel.refreshPermissions(PermissionChecker.checkAll(this))
    }

    override fun onPause() {
        MonAssistantRuntime.updateOwnAppForeground(false)
        super.onPause()
    }

    private fun handleLaunchIntent(intent: Intent?) {
        val mode = intent?.getStringExtra(LaunchIntents.EXTRA_LAUNCH_MODE)
        val autoStart = intent?.getBooleanExtra(LaunchIntents.EXTRA_AUTO_START, false) ?: false
        viewModel.onLaunchIntent(mode = mode, autoStart = autoStart)
    }
}
