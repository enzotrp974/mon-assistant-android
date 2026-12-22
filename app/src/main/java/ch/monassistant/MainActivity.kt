package ch.monassistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.runtime.LaunchIntents
import ch.monassistant.core.runtime.MonAssistantRuntime
import ch.monassistant.ui.assistant.buildCopyText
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
        if (savedInstanceState == null) {
            handleLaunchIntent(intent)
        }

        setContent {
            MonAssistantTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                LaunchedEffect(uiState.profile.enzoSetupCompleted, uiState.permissions.hasOverlay) {
                    if (uiState.profile.enzoSetupCompleted && uiState.permissions.hasOverlay) {
                        PermissionChecker.startOverlayServiceIfPermitted(this@MainActivity)
                    }
                }

                LaunchedEffect(uiState.shouldFinishToTargetApp) {
                    if (uiState.shouldFinishToTargetApp) {
                        viewModel.consumeFinishToTargetApp()
                        moveTaskToBack(true)
                    }
                }

                LaunchedEffect(uiState.shouldUseAcceptedDraft) {
                    if (uiState.shouldUseAcceptedDraft) {
                        viewModel.consumeAcceptedDraft()
                        handleDraftAcceptedByVoice(canInsert = uiState.canInsert)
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
                            onCompleteSetup = viewModel::completeEnzoSetup,
                            onPreviewInterface = viewModel::enterDemoPreviewMode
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
                            onStartVoiceSession = viewModel::startVoiceSession,
                            onReadReceivedMessage = viewModel::readReceivedMessage,
                            onTogglePauseSession = viewModel::togglePauseSession,
                            onStopVoiceSession = viewModel::stopVoiceSession,
                            onDismissContext = viewModel::dismissContext,
                            onToggleKaraokePlayback = viewModel::toggleKaraokePlayback,
                            onSpeakDraftFromOffset = viewModel::speakDraftFromCharOffset,
                            onQuickRewrite = viewModel::quickRewriteDraft,
                            onUndoQuickRewrite = viewModel::undoQuickRewrite,
                            onDraftUsed = viewModel::onDraftUsedByCopyOrShare,
                            onInsertDraft = { handleInsertCurrentDraft() },
                            onModifyDraftByVoice = viewModel::modifyDraftByVoice,
                            onNewMessage = viewModel::startNewMessage,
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
                        onPreviewKaraoke = viewModel::loadDemoDraft,
                        onCheckAppUpdate = { viewModel.checkForAppUpdate(BuildConfig.VERSION_NAME) }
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
        val perms = PermissionChecker.checkAll(this)
        viewModel.refreshPermissions(perms)
        if (viewModel.uiState.value.profile.enzoSetupCompleted && perms.hasOverlay) {
            PermissionChecker.startOverlayServiceIfPermitted(this)
        }
    }

    override fun onPause() {
        MonAssistantRuntime.updateOwnAppForeground(false)
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            viewModel.onAppBackgrounded()
        }
        super.onStop()
    }

    /** « C'est bon » à la voix : même effet que le bouton, et jamais d'envoi. */
    private fun handleDraftAcceptedByVoice(canInsert: Boolean) {
        if (canInsert) {
            handleInsertCurrentDraft()
            return
        }
        val draft = viewModel.uiState.value.currentDraft ?: return
        copyDraft(draft)
        viewModel.onDraftUsedByCopyOrShare()
        viewModel.showInsertionFeedback("Message copié !")
    }

    private fun copyDraft(draft: DraftMessage) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Mon Assistant", buildCopyText(draft)))
    }

    private fun handleInsertCurrentDraft() {
        val draft = viewModel.uiState.value.currentDraft ?: return
        if (!MonAssistantRuntime.isAccessibilityConnected()) {
            copyDraft(draft)
            viewModel.closeConversationBeforePasting()
            viewModel.showInsertionFeedback(
                "Je n'ai pas pu le coller tout seul. Il est copié : reste appuyé dans ton message, puis « Coller ».",
                isWarning = true
            )
            return
        }
        viewModel.scheduleBackgroundInsert()
        moveTaskToBack(true)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        val token = intent?.getStringExtra(LaunchIntents.EXTRA_INTERNAL_LAUNCH_TOKEN)
        val isAuthorizedInternal = MonAssistantRuntime.consumeInternalLaunchToken(token)
        if (isAuthorizedInternal) {
            val mode = intent?.getStringExtra(LaunchIntents.EXTRA_LAUNCH_MODE)
            val autoStart = intent?.getBooleanExtra(LaunchIntents.EXTRA_AUTO_START, false) ?: false
            val pinnedTarget = MonAssistantRuntime.consumePendingPinnedTarget()
            viewModel.onLaunchIntent(
                mode = mode,
                autoStart = autoStart,
                pinnedTarget = pinnedTarget
            )
        } else {
            // Exported launcher activity ignores untrusted auto-start / context extras from third-party apps.
            viewModel.onLaunchIntent(
                mode = LaunchIntents.MODE_STANDALONE,
                autoStart = false,
                pinnedTarget = null
            )
        }
    }
}
