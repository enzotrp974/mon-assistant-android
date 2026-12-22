package ch.monassistant.ui.assistant

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.ShortText
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.QuickRewriteAction
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.VoiceSessionState
import ch.monassistant.ui.AssistantScreenMode
import ch.monassistant.ui.MainUiState
import ch.monassistant.ui.MainViewModel
import ch.monassistant.ui.PermissionChecker
import ch.monassistant.ui.ReviewPhase
import ch.monassistant.ui.theme.AdaptiveButtonRow
import ch.monassistant.ui.theme.AssistantButton
import ch.monassistant.ui.theme.AssistantButtonRole
import ch.monassistant.ui.theme.AssistantHeader
import ch.monassistant.ui.theme.FeedbackBanner
import ch.monassistant.ui.theme.HeaderControlSize
import ch.monassistant.ui.theme.MonAssistantColors
import ch.monassistant.ui.theme.MonAssistantTextStyles

private const val HIDDEN_SETTINGS_PRESS_MS = 2000L

private enum class MicAction { START, MODIFY_DRAFT, READ_RECEIVED_MESSAGE }

@Composable
fun AssistantMainScreen(
    state: MainUiState,
    onToggleSound: () -> Unit,
    onStartVoiceSession: () -> Unit,
    onReadReceivedMessage: () -> Unit = {},
    onTogglePauseSession: () -> Unit,
    onStopVoiceSession: () -> Unit,
    onDismissContext: () -> Unit,
    onToggleKaraokePlayback: () -> Unit,
    onSpeakDraftFromOffset: (Int) -> Unit = {},
    onQuickRewrite: (QuickRewriteAction) -> Unit = {},
    onUndoQuickRewrite: () -> Unit = {},
    onDraftUsed: () -> Unit = {},
    onInsertDraft: () -> Unit,
    onModifyDraftByVoice: () -> Unit,
    onNewMessage: () -> Unit = {},
    onOpenDraftReview: () -> Unit,
    onShowFeedback: (message: String, isWarning: Boolean) -> Unit,
    onOpenRecentDrafts: () -> Unit,
    onOpenHiddenSettings: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    // Le geste qui a demandé le micro : on le reprend une fois l'autorisation donnée.
    var pendingMicAction by rememberSaveable { mutableStateOf(MicAction.START) }
    val runMicAction = { action: MicAction ->
        when (action) {
            MicAction.START -> onStartVoiceSession()
            MicAction.MODIFY_DRAFT -> onModifyDraftByVoice()
            MicAction.READ_RECEIVED_MESSAGE -> onReadReceivedMessage()
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            runMicAction(pendingMicAction)
        } else {
            onShowFeedback("Active le micro pour parler à ton assistant.", true)
        }
    }

    val withMicPermission = { action: MicAction ->
        if (PermissionChecker.hasMic(context)) {
            runMicAction(action)
        } else {
            pendingMicAction = action
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    BackHandler(enabled = state.assistantMode == AssistantScreenMode.DRAFT_REVIEW && state.currentDraft != null) {
        onNewMessage()
    }

    Scaffold(containerColor = MonAssistantColors.WarmPaper) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Appui long discret de 2 s sur le titre : Réglages Enzo.
            AssistantHeader(
                title = "Mon Assistant",
                isSoundEnabled = state.isSoundEnabled,
                onToggleSound = onToggleSound,
                titleModifier = Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var cancelled = false
                        val result = withTimeoutOrNull(HIDDEN_SETTINGS_PRESS_MS) {
                            val up = waitForUpOrCancellation()
                            if (up == null) cancelled = true
                            up
                        }
                        if (result == null && !cancelled) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onOpenHiddenSettings()
                            waitForUpOrCancellation()
                        }
                    }
                },
                action = { HistoryButton(onClick = onOpenRecentDrafts) }
            )

            if (state.assistantMode == AssistantScreenMode.DRAFT_REVIEW && state.currentDraft != null) {
                // Devant son message, toute la place va au texte : le bouton « Coller » dit déjà où il ira.
            } else if (!state.isContextDismissed && state.activeContext.hasTargetField) {
                AmbientContextChip(
                    contextSnapshot = state.activeContext,
                    onDismiss = onDismissContext
                )
            } else if (
                state.profile.enzoSetupCompleted &&
                (!state.permissions.hasOverlay || !state.permissions.hasAccessibility)
            ) {
                BubbleHealthBanner(
                    missingAccessibility = !state.permissions.hasAccessibility,
                    onFix = {
                        val intent = if (!state.permissions.hasAccessibility) {
                            PermissionChecker.accessibilitySettingsIntent()
                        } else {
                            PermissionChecker.overlaySettingsIntent(context)
                        }
                        runCatching { context.startActivity(intent) }
                    }
                )
            }

            val draft = state.currentDraft
            if (state.assistantMode == AssistantScreenMode.DRAFT_REVIEW && draft != null) {
                DraftReviewContent(
                    draft = draft,
                    state = state,
                    onCopySubject = { subject ->
                        copyTextToClipboard(context, subject)
                        onShowFeedback("Objet copié !", false)
                    },
                    onCopyBody = {
                        copyTextToClipboard(context, buildCopyText(draft))
                        onDraftUsed()
                        onShowFeedback("Message copié !", false)
                    },
                    onShare = { shareDraftIntent(context, draft) },
                    onToggleKaraoke = onToggleKaraokePlayback,
                    onSpeakDraftFromOffset = onSpeakDraftFromOffset,
                    onQuickRewrite = onQuickRewrite,
                    onUndoQuickRewrite = onUndoQuickRewrite,
                    onInsertDraft = onInsertDraft,
                    onModifyByVoice = { withMicPermission(MicAction.MODIFY_DRAFT) },
                    onStopListening = onStopVoiceSession,
                    onNewMessage = onNewMessage,
                    modifier = Modifier.weight(1f)
                )
            } else {
                ConversationContent(
                    state = state,
                    onStart = { withMicPermission(MicAction.START) },
                    onReadReceivedMessage = { withMicPermission(MicAction.READ_RECEIVED_MESSAGE) },
                    onTogglePause = onTogglePauseSession,
                    onStop = onStopVoiceSession,
                    onOpenDraftReview = onOpenDraftReview,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun HistoryButton(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = MonAssistantColors.CrispWhite,
        contentColor = MonAssistantColors.EmeraldInk,
        shape = CircleShape,
        border = BorderStroke(1.5.dp, MonAssistantColors.WarmBorder),
        modifier = Modifier.size(HeaderControlSize)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = "Historique de tes messages",
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
private fun AmbientContextChip(contextSnapshot: ScreenContextSnapshot, onDismiss: () -> Unit) {
    val suffix = if (contextSnapshot.existingDraft.isNotBlank()) " · je continue ton texte" else ""
    Surface(
        color = MonAssistantColors.EmeraldSoft,
        contentColor = MonAssistantColors.EmeraldInk,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Pour ${friendlyAppLabel(contextSnapshot)}$suffix",
                fontSize = 17.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(imageVector = Icons.Rounded.Close, contentDescription = "Ignorer le contexte")
            }
        }
    }
}

// --- Accueil et conversation ---

@Composable
private fun ConversationContent(
    state: MainUiState,
    onStart: () -> Unit,
    onReadReceivedMessage: () -> Unit,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    onOpenDraftReview: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isStopped = state.sessionState == VoiceSessionState.IDLE ||
        state.sessionState == VoiceSessionState.ERROR
    val hasMessages = state.lastAssistantMessage.isNotBlank() || state.lastUserTranscript.isNotBlank()
    val isWelcome = state.sessionState == VoiceSessionState.IDLE && !hasMessages &&
        state.sessionErrorMessage == null

    // Pendant la vérification, le micro se coupe tout seul : ce n'est pas une pause, il n'a rien à reprendre.
    val orbState = if (state.isProofreading) VoiceSessionState.THINKING else state.sessionState

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val viewportHeight = maxHeight
            // L'orbe s'adapte à la place réelle, puis laisse la vedette au texte de la conversation.
            val targetOrb = if (hasMessages) 96.dp else (viewportHeight * 0.25f).coerceIn(96.dp, 156.dp)
            val orbSize by animateDpAsState(targetOrb, label = "orbSize")

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = viewportHeight),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = if (isWelcome) {
                    Arrangement.SpaceEvenly
                } else {
                    Arrangement.spacedBy(18.dp, Alignment.CenterVertically)
                }
            ) {
                VoiceOrb(
                    sessionState = orbState,
                    audioLevel = state.audioLevel,
                    coreSize = orbSize,
                    onClick = when {
                        isStopped -> onStart
                        state.isProofreading -> null
                        else -> onTogglePause
                    }
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 6.dp)
                ) {
                    Text(
                        text = statusHeadline(state),
                        style = MonAssistantTextStyles.StatusHero,
                        color = MonAssistantColors.InkDark,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    if (isWelcome) {
                        Text(
                            text = if (state.isSoundEnabled) {
                                "Parle en français ou en portugais — je corrige et je relis avec toi"
                            } else {
                                "Parle en français ou en portugais — je corrige et je réponds par écrit, sans bruit"
                            },
                            style = MonAssistantTextStyles.Hint,
                            color = MonAssistantColors.InkMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 380.dp)
                        )
                    }
                }

                if (state.hasReceivedMessage && !hasMessages && state.sessionErrorMessage == null) {
                    AssistantButton(
                        text = "Lis-moi son message",
                        onClick = onReadReceivedMessage,
                        role = AssistantButtonRole.OUTLINE,
                        icon = Icons.AutoMirrored.Rounded.VolumeUp,
                        minHeight = 66.dp,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (isWelcome) {
                    ExamplesCard(
                        showBubbleTip = state.permissions.hasOverlay && state.permissions.hasAccessibility,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }

                state.webVerificationQuery?.let { query ->
                    NoticeText(text = "Je cherche : $query")
                }

                if (hasMessages) {
                    SpeechCard(state)
                }

                state.sessionErrorMessage?.let { message ->
                    FeedbackBanner(message = message, isWarning = true)
                }

                if (state.currentDraft != null) {
                    AssistantButton(
                        text = "Revoir mon message",
                        onClick = onOpenDraftReview,
                        role = AssistantButtonRole.OUTLINE
                    )
                }
            }
        }

        // Dans cette vue, seul un problème (micro refusé) mérite d'être affiché.
        if (state.insertionFeedback != null && state.isFeedbackWarning) {
            FeedbackBanner(message = state.insertionFeedback, isWarning = true)
        }

        if (isStopped) {
            if (state.sessionState == VoiceSessionState.ERROR) {
                AssistantButton(
                    text = "Réessayer",
                    onClick = onStart,
                    icon = Icons.Rounded.Refresh,
                    minHeight = 72.dp,
                    textStyle = MonAssistantTextStyles.BigButtonLabel,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else {
            val isPaused = state.sessionState == VoiceSessionState.PAUSED
            AdaptiveButtonRow {
                if (!state.isProofreading) {
                    AssistantButton(
                        text = if (isPaused) "Reprendre" else "Pause",
                        onClick = onTogglePause,
                        role = if (isPaused) AssistantButtonRole.PRIMARY else AssistantButtonRole.STOP,
                        icon = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        minHeight = 66.dp
                    )
                }
                AssistantButton(
                    text = "Arrêter",
                    onClick = onStop,
                    role = AssistantButtonRole.OUTLINE,
                    icon = Icons.Rounded.Stop,
                    minHeight = 66.dp
                )
            }
        }
    }
}

/** Des exemples à dire, pas des boutons : aucun relief ni flèche, pour ne pas inviter à toucher. */
@Composable
private fun ExamplesCard(showBubbleTip: Boolean, modifier: Modifier = Modifier) {
    Surface(
        color = MonAssistantColors.CrispWhite.copy(alpha = 0.7f),
        contentColor = MonAssistantColors.InkDark,
        shape = RoundedCornerShape(22.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ExampleLine(Icons.Rounded.Email, "«\u00A0Réponds que je passe mardi matin\u00A0»")
            ExampleLine(Icons.AutoMirrored.Rounded.Chat, "«\u00A0Écris à Paulo que j'arrive en retard\u00A0»")
            if (showBubbleTip) {
                HorizontalDivider(color = MonAssistantColors.WarmBorder)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MiniBubble()
                    Text(
                        text = "Dans WhatsApp ou un e-mail, touche cette bulle près du clavier.",
                        fontSize = 17.sp,
                        lineHeight = 24.sp,
                        color = MonAssistantColors.InkMuted,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ExampleLine(icon: ImageVector, text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MonAssistantColors.DeepEmerald,
                modifier = Modifier.size(26.dp)
            )
        }
        Text(text = text, fontSize = 18.sp, lineHeight = 25.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SpeechCard(state: MainUiState) {
    Surface(
        color = MonAssistantColors.CrispWhite,
        contentColor = MonAssistantColors.InkDark,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.lastAssistantMessage.isNotBlank()) {
                Text(
                    text = state.lastAssistantMessage,
                    style = if (state.isSoundEnabled) {
                        MonAssistantTextStyles.AssistantSpeech
                    } else {
                        MonAssistantTextStyles.AssistantSpeechMuted
                    }
                )
            }
            if (state.lastUserTranscript.isNotBlank()) {
                Text(
                    text = "Tu as dit\u00A0: «\u00A0${state.lastUserTranscript}\u00A0»",
                    fontSize = 18.sp,
                    lineHeight = 26.sp,
                    color = MonAssistantColors.InkMuted
                )
            }
        }
    }
}

@Composable
private fun NoticeText(text: String) {
    Text(
        text = text,
        fontSize = 17.sp,
        lineHeight = 24.sp,
        color = MonAssistantColors.InkMuted,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun BubbleHealthBanner(
    missingAccessibility: Boolean,
    onFix: () -> Unit
) {
    Surface(
        color = MonAssistantColors.TerracottaSoft,
        contentColor = MonAssistantColors.TerracottaInk,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.2.dp, MonAssistantColors.Terracotta),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = MonAssistantColors.TerracottaInk,
                modifier = Modifier.size(24.dp)
            )
            Text(
                text = if (missingAccessibility) {
                    "La petite bulle a été mise en pause par le téléphone."
                } else {
                    "La petite bulle n'est plus autorisée par-dessus les applis."
                },
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Surface(
                onClick = onFix,
                color = MonAssistantColors.DeepEmerald,
                contentColor = MonAssistantColors.CrispWhite,
                shape = RoundedCornerShape(999.dp)
            ) {
                Text(
                    text = "Réactiver",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }
}

// --- Relecture Karaoké ---

@Composable
private fun DraftReviewContent(
    draft: DraftMessage,
    state: MainUiState,
    onCopySubject: (String) -> Unit,
    onCopyBody: () -> Unit,
    onShare: () -> Unit,
    onToggleKaraoke: () -> Unit,
    onSpeakDraftFromOffset: (Int) -> Unit,
    onQuickRewrite: (QuickRewriteAction) -> Unit,
    onUndoQuickRewrite: () -> Unit,
    onInsertDraft: () -> Unit,
    onModifyByVoice: () -> Unit,
    onStopListening: () -> Unit,
    onNewMessage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val spokenDraftText = MainViewModel.buildDraftSpokenText(draft)
    val isReading = state.karaokeState.isSpeaking &&
        (state.karaokeState.text == spokenDraftText || state.karaokeState.text == draft.body)
    val canInsert = state.canInsert
    val isListening = state.reviewPhase == ReviewPhase.LISTENING
    // Pendant la relecture à la voix, l'écran ne garde que l'essentiel : le texte et deux gestes.
    val isGuided = state.reviewPhase != ReviewPhase.OFF

    val modifyButton: @Composable () -> Unit = {
        AssistantButton(
            text = "Modifier à la voix",
            onClick = onModifyByVoice,
            role = AssistantButtonRole.OUTLINE,
            icon = Icons.Rounded.Mic,
            modifier = Modifier.fillMaxWidth()
        )
    }
    val copyButton: @Composable (AssistantButtonRole) -> Unit = { role ->
        val isMain = role == AssistantButtonRole.PRIMARY
        AssistantButton(
            text = "Copier",
            onClick = onCopyBody,
            role = role,
            icon = Icons.Rounded.ContentCopy,
            minHeight = if (isMain) 68.dp else 58.dp,
            textStyle = if (isMain) {
                MonAssistantTextStyles.BigButtonLabel
            } else {
                MonAssistantTextStyles.ButtonLabel
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
    val replayButton: @Composable () -> Unit = {
        AssistantButton(
            text = "Réécouter",
            onClick = onToggleKaraoke,
            role = AssistantButtonRole.SOFT,
            icon = Icons.AutoMirrored.Rounded.VolumeUp,
            modifier = Modifier.fillMaxWidth()
        )
    }
    val shareButton: @Composable () -> Unit = {
        AssistantButton(
            text = "Partager",
            onClick = onShare,
            role = AssistantButtonRole.SOFT,
            icon = Icons.Rounded.Share,
            modifier = Modifier.fillMaxWidth()
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Sur un petit écran ou en grosse police, seules l'écoute et l'action principale restent
        // fixes ; le reste suit le texte, qui garde ainsi assez de place.
        val isTight = maxHeight / LocalDensity.current.fontScale < 560.dp

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!isTight || !isGuided) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = when {
                            isReading -> "Je lis · ${draft.language.displayName}"
                            state.reviewPhase == ReviewPhase.PASTING -> "Parfait !"
                            isTight -> "Message prêt"
                            else -> "Message prêt · ${draft.language.displayName}"
                        },
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isReading) MonAssistantColors.EmeraldInk else MonAssistantColors.InkMuted,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        onClick = onNewMessage,
                        color = MonAssistantColors.CrispWhite,
                        contentColor = MonAssistantColors.EmeraldInk,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.2.dp, MonAssistantColors.WarmBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Nouveau",
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            // Un nouveau message repart du haut de la feuille.
            key(draft.id) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    KaraokeTextCard(
                        text = draft.body,
                        karaokeState = state.karaokeState,
                        language = null,
                        subject = draft.subject,
                        onCopySubject = onCopySubject,
                        onNewMessage = null,
                        onTapCharOffset = onSpeakDraftFromOffset,
                        // Laisse la place à l'ombre de la feuille.
                        modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                    )
                    DraftChecksCard(draft.checks.filterNot { it.status == DraftCheckStatus.TO_CONFIRM })
                    if (isTight && isListening) replayButton()
                    if (isTight && !isGuided) {
                        QuickRewriteChipsRow(
                            language = draft.language,
                            rewritingAction = state.rewritingAction,
                            canUndo = state.previousDraftBeforeRewrite != null,
                            onSelect = onQuickRewrite,
                            onUndo = onUndoQuickRewrite
                        )
                        modifyButton()
                        if (canInsert) copyButton(AssistantButtonRole.OUTLINE) else shareButton()
                    }
                }
            }

            val doubts = draft.checks.filter { it.status == DraftCheckStatus.TO_CONFIRM }
            if (!isGuided) DraftDoubtBanner(doubts)

            if (!isTight && !isGuided) {
                QuickRewriteChipsRow(
                    language = draft.language,
                    rewritingAction = state.rewritingAction,
                    canUndo = state.previousDraftBeforeRewrite != null,
                    onSelect = onQuickRewrite,
                    onUndo = onUndoQuickRewrite
                )
            }

            state.insertionFeedback?.let { message ->
                FeedbackBanner(message = message, isWarning = state.isFeedbackWarning)
            }

            if (isGuided) {
                if (isListening || state.reviewPhase == ReviewPhase.ASKING) {
                    ReviewListeningPanel(state, isCompact = isTight)
                }
                AssistantButton(
                    text = if (canInsert) "C'est bon · Coller" else "C'est bon · Copier",
                    onClick = if (canInsert) onInsertDraft else onCopyBody,
                    icon = Icons.Rounded.Check,
                    minHeight = 68.dp,
                    textStyle = MonAssistantTextStyles.BigButtonLabel,
                    modifier = Modifier.fillMaxWidth()
                )
                AdaptiveButtonRow {
                    AssistantButton(
                        text = "Arrêter",
                        onClick = if (isListening) onStopListening else onToggleKaraoke,
                        role = AssistantButtonRole.STOP,
                        icon = Icons.Rounded.Stop,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isListening) {
                        if (!isTight) replayButton()
                    } else {
                        AssistantButton(
                            text = "Modifier",
                            onClick = onModifyByVoice,
                            role = AssistantButtonRole.OUTLINE,
                            icon = Icons.Rounded.Mic,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                return@Column
            }

            AssistantButton(
                text = if (isReading) "Arrêter" else "Lire à voix haute",
                onClick = onToggleKaraoke,
                role = if (isReading) AssistantButtonRole.STOP else AssistantButtonRole.SOFT,
                icon = if (isReading) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                modifier = Modifier.fillMaxWidth()
            )

            if (canInsert) {
                AssistantButton(
                    text = "C'est bon · Coller",
                    onClick = onInsertDraft,
                    icon = Icons.Rounded.Check,
                    minHeight = 68.dp,
                    textStyle = MonAssistantTextStyles.BigButtonLabel,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!isTight) {
                    AdaptiveButtonRow {
                        modifyButton()
                        copyButton(AssistantButtonRole.OUTLINE)
                    }
                }
            } else if (isTight) {
                copyButton(AssistantButtonRole.PRIMARY)
            } else {
                AdaptiveButtonRow {
                    copyButton(AssistantButtonRole.PRIMARY)
                    shareButton()
                }
                modifyButton()
            }
        }
    }
}

@Composable
private fun QuickRewriteChipsRow(
    language: DraftLanguage,
    rewritingAction: QuickRewriteAction?,
    canUndo: Boolean,
    onSelect: (QuickRewriteAction) -> Unit,
    onUndo: () -> Unit
) {
    val translateAction = if (language == DraftLanguage.PORTUGUESE) {
        QuickRewriteAction.TO_FRENCH
    } else {
        QuickRewriteAction.TO_PORTUGUESE
    }
    val actions = listOf(
        QuickRewriteAction.SHORTER,
        QuickRewriteAction.MORE_POLITE,
        translateAction
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (canUndo && rewritingAction == null) {
            Surface(
                onClick = onUndo,
                color = MonAssistantColors.TerracottaSoft,
                contentColor = MonAssistantColors.TerracottaInk,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.2.dp, MonAssistantColors.Terracotta)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = null,
                        tint = MonAssistantColors.TerracottaInk,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Revenir",
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
        actions.forEach { action ->
            val isBusy = rewritingAction == action
            val isAnyBusy = rewritingAction != null
            val chipIcon = when (action) {
                QuickRewriteAction.SHORTER -> Icons.AutoMirrored.Rounded.ShortText
                QuickRewriteAction.MORE_POLITE -> Icons.Rounded.ThumbUp
                QuickRewriteAction.TO_PORTUGUESE, QuickRewriteAction.TO_FRENCH -> Icons.Rounded.Translate
            }
            Surface(
                onClick = { if (!isAnyBusy) onSelect(action) },
                enabled = !isAnyBusy,
                color = if (isBusy) MonAssistantColors.EmeraldSoft else MonAssistantColors.CrispWhite,
                contentColor = MonAssistantColors.EmeraldInk,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(
                    width = if (isBusy) 1.5.dp else 1.dp,
                    color = if (isBusy) MonAssistantColors.DeepEmerald else MonAssistantColors.WarmBorder
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = MonAssistantColors.DeepEmerald
                        )
                    } else {
                        Icon(
                            imageVector = chipIcon,
                            contentDescription = null,
                            tint = MonAssistantColors.DeepEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = action.labelFr,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private fun statusHeadline(state: MainUiState): String {
    if (state.isProofreading) {
        return "Je vérifie les noms et les adresses..."
    }
    if (state.webVerificationQuery != null) {
        return "Je vérifie sur internet..."
    }
    return when (state.sessionState) {
        VoiceSessionState.IDLE -> "Touche le micro pour parler"
        VoiceSessionState.CONNECTING -> "Je me connecte..."
        VoiceSessionState.LISTENING -> "Je t'écoute..."
        VoiceSessionState.THINKING -> "Je réfléchis..."
        VoiceSessionState.SPEAKING -> if (state.isSoundEnabled) {
            "Je te réponds..."
        } else {
            "Je te réponds par écrit"
        }
        VoiceSessionState.PAUSED -> "En pause"
        VoiceSessionState.ERROR -> "Petit souci"
    }
}

private fun friendlyAppLabel(snapshot: ScreenContextSnapshot): String {
    if (snapshot.appLabel.isNotBlank()) return snapshot.appLabel
    return when {
        snapshot.packageName.contains("gm", ignoreCase = true) ||
            snapshot.packageName.contains("mail", ignoreCase = true) -> "E-mail"
        snapshot.packageName.contains("whatsapp", ignoreCase = true) -> "WhatsApp"
        snapshot.packageName.contains("messaging", ignoreCase = true) ||
            snapshot.packageName.contains("sms", ignoreCase = true) -> "Messages"
        else -> snapshot.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}

internal fun buildCopyText(draft: DraftMessage): String {
    val subject = draft.subject?.trim().orEmpty()
    return if (subject.isNotEmpty()) {
        "$subject\n\n${draft.body}"
    } else {
        draft.body
    }
}

private fun copyTextToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Mon Assistant", text))
}

private fun shareDraftIntent(context: Context, draft: DraftMessage) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        if (!draft.subject.isNullOrBlank()) {
            putExtra(Intent.EXTRA_SUBJECT, draft.subject)
        }
        putExtra(Intent.EXTRA_TEXT, draft.body)
    }
    context.startActivity(Intent.createChooser(intent, "Envoyer avec"))
}
