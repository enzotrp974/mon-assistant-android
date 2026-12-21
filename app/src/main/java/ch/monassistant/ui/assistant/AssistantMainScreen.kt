package ch.monassistant.ui.assistant

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.VoiceSessionState
import ch.monassistant.ui.AssistantScreenMode
import ch.monassistant.ui.MainUiState
import ch.monassistant.ui.PermissionChecker
import ch.monassistant.ui.theme.MonAssistantColors
import ch.monassistant.ui.theme.MonAssistantTextStyles

@Composable
fun AssistantMainScreen(
    state: MainUiState,
    onToggleSound: () -> Unit,
    onStartVoiceSession: () -> Unit,
    onTogglePauseSession: () -> Unit,
    onStopVoiceSession: () -> Unit,
    onDismissContext: () -> Unit,
    onToggleKaraokePlayback: () -> Unit,
    onInsertDraft: () -> Unit,
    onModifyDraftByVoice: () -> Unit,
    onOpenDraftReview: () -> Unit,
    onShowFeedback: (String) -> Unit,
    onOpenRecentDrafts: () -> Unit,
    onOpenHiddenSettings: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onStartVoiceSession()
        } else {
            onShowFeedback("Active le micro pour parler à ton assistant.")
        }
    }

    val startVoiceWithPermissionCheck = {
        if (PermissionChecker.hasMic(context)) {
            onStartVoiceSession()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Scaffold(
        containerColor = MonAssistantColors.WarmPaper
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top bar: discreet 2s long-press on "Mon Assistant" opens Enzo HiddenSettingsSheet
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var cancelled = false
                                val result = withTimeoutOrNull(2000L) {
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
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = "Mon Assistant",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = MonAssistantColors.InkDark,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = onOpenRecentDrafts,
                        color = MonAssistantColors.CrispWhite,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                        modifier = Modifier.size(56.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = "Brouillons récents",
                                tint = MonAssistantColors.InkDark,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = onToggleSound,
                        color = if (state.isSoundEnabled) {
                            MonAssistantColors.EmeraldSoft
                        } else {
                            MonAssistantColors.TerracottaSoft
                        },
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (state.isSoundEnabled) {
                                MonAssistantColors.DeepEmerald.copy(alpha = 0.3f)
                            } else {
                                MonAssistantColors.Terracotta.copy(alpha = 0.35f)
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 56.dp)
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (state.isSoundEnabled) {
                                    Icons.AutoMirrored.Rounded.VolumeUp
                                } else {
                                    Icons.AutoMirrored.Rounded.VolumeOff
                                },
                                contentDescription = null,
                                tint = if (state.isSoundEnabled) {
                                    MonAssistantColors.DeepEmerald
                                } else {
                                    MonAssistantColors.Terracotta
                                }
                            )
                            Text(
                                text = if (state.isSoundEnabled) "Son activé" else "Son coupé",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (state.isSoundEnabled) {
                                    MonAssistantColors.EmeraldInk
                                } else {
                                    MonAssistantColors.Terracotta
                                }
                            )
                        }
                    }
                }
            }

            // Ambient context chip (dismissible)
            if (!state.isContextDismissed && state.activeContext.hasTargetField) {
                AmbientContextChip(
                    contextSnapshot = state.activeContext,
                    onDismiss = onDismissContext
                )
            }

            // Main content area
            when (state.assistantMode) {
                AssistantScreenMode.CONVERSATION -> {
                    LiveConversationContent(
                        state = state,
                        onOrbClick = {
                            if (state.sessionState == VoiceSessionState.IDLE ||
                                state.sessionState == VoiceSessionState.ERROR
                            ) {
                                startVoiceWithPermissionCheck()
                            } else {
                                onTogglePauseSession()
                            }
                        },
                        onStart = startVoiceWithPermissionCheck,
                        onTogglePause = onTogglePauseSession,
                        onStop = onStopVoiceSession,
                        onOpenDraftReview = onOpenDraftReview,
                        modifier = Modifier.weight(1f)
                    )
                }

                AssistantScreenMode.DRAFT_REVIEW -> {
                    val draft = state.currentDraft
                    if (draft != null) {
                        DraftReviewContent(
                            draft = draft,
                            state = state,
                            onCopySubject = { subject ->
                                copyTextToClipboard(context, subject)
                                onShowFeedback("Objet copié !")
                            },
                            onCopyBody = {
                                val combined = buildCopyText(draft)
                                copyTextToClipboard(context, combined)
                                onShowFeedback("Message copié !")
                            },
                            onShare = {
                                shareDraftIntent(context, draft)
                            },
                            onToggleKaraoke = onToggleKaraokePlayback,
                            onInsertDraft = onInsertDraft,
                            onModifyByVoice = {
                                if (PermissionChecker.hasMic(context)) {
                                    onModifyDraftByVoice()
                                } else {
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        LiveConversationContent(
                            state = state,
                            onOrbClick = startVoiceWithPermissionCheck,
                            onStart = startVoiceWithPermissionCheck,
                            onTogglePause = onTogglePauseSession,
                            onStop = onStopVoiceSession,
                            onOpenDraftReview = onOpenDraftReview,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AmbientContextChip(
    contextSnapshot: ScreenContextSnapshot,
    onDismiss: () -> Unit
) {
    val label = friendlyAppLabel(contextSnapshot)
    val suffix = if (contextSnapshot.existingDraft.isNotBlank()) " · Brouillon repris" else ""
    Surface(
        color = MonAssistantColors.EmeraldSoft,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MonAssistantColors.DeepEmerald.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Contexte : $label$suffix",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MonAssistantColors.EmeraldInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Ignorer le contexte",
                    tint = MonAssistantColors.EmeraldInk
                )
            }
        }
    }
}

@Composable
private fun LiveConversationContent(
    state: MainUiState,
    onOrbClick: () -> Unit,
    onStart: () -> Unit,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    onOpenDraftReview: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Spacer(modifier = Modifier.height(6.dp))

            PulsingVoiceOrb(
                sessionState = state.sessionState,
                audioLevel = state.audioLevel,
                onClick = onOrbClick
            )

            Text(
                text = statusHeadline(state),
                style = MonAssistantTextStyles.StatusHero,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            if (state.webVerificationQuery != null) {
                Surface(
                    color = MonAssistantColors.KaraokeHighlightBg,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = "Vérification : ${state.webVerificationQuery}",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MonAssistantColors.InkDark,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }

            if (state.lastAssistantMessage.isNotBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = state.lastAssistantMessage,
                            style = MonAssistantTextStyles.AssistantSpeech
                        )
                        if (state.lastUserTranscript.isNotBlank()) {
                            Text(
                                text = "Tu as dit : « ${state.lastUserTranscript} »",
                                fontSize = 16.sp,
                                lineHeight = 22.sp,
                                color = MonAssistantColors.InkMuted
                            )
                        }
                    }
                }
            } else if (state.lastUserTranscript.isNotBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Tu as dit : « ${state.lastUserTranscript} »",
                        fontSize = 18.sp,
                        lineHeight = 26.sp,
                        color = MonAssistantColors.InkDark,
                        modifier = Modifier.padding(18.dp)
                    )
                }
            }

            if (state.sessionErrorMessage != null) {
                Surface(
                    color = MonAssistantColors.TerracottaSoft,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MonAssistantColors.Terracotta.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.sessionErrorMessage,
                        fontSize = 17.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Medium,
                        color = MonAssistantColors.InkDark,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            if (state.fallbackNotice != null) {
                Surface(
                    color = MonAssistantColors.WarmSurfaceVariant,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Connexion adaptée pour rester fluide.",
                        fontSize = 15.sp,
                        color = MonAssistantColors.InkMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }

            if (state.currentDraft != null) {
                OutlinedButton(
                    onClick = onOpenDraftReview,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.heightIn(min = 54.dp)
                ) {
                    Text(
                        text = "Revoir le brouillon en cours",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Bottom controls
        Spacer(modifier = Modifier.height(10.dp))
        val isActive = state.sessionState in setOf(
            VoiceSessionState.CONNECTING,
            VoiceSessionState.LISTENING,
            VoiceSessionState.THINKING,
            VoiceSessionState.SPEAKING,
            VoiceSessionState.PAUSED
        )

        if (!isActive) {
            Button(
                onClick = onStart,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MonAssistantColors.DeepEmerald,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp)
            ) {
                Icon(
                    imageVector = if (state.sessionState == VoiceSessionState.ERROR) {
                        Icons.Rounded.Refresh
                    } else {
                        Icons.Rounded.Mic
                    },
                    contentDescription = null,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = if (state.sessionState == VoiceSessionState.ERROR) "Réessayer" else "Parler",
                    style = MonAssistantTextStyles.BigButtonLabel
                )
            }
        } else {
            val isPaused = state.sessionState == VoiceSessionState.PAUSED
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onTogglePause,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isPaused) {
                            MonAssistantColors.DeepEmerald
                        } else {
                            MonAssistantColors.TerracottaSoft
                        },
                        contentColor = if (isPaused) Color.White else MonAssistantColors.Terracotta
                    ),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(64.dp)
                ) {
                    Icon(
                        imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isPaused) "Reprendre" else "Pause",
                        style = MonAssistantTextStyles.BigButtonLabel
                    )
                }

                OutlinedButton(
                    onClick = onStop,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.5.dp, MonAssistantColors.WarmBorder),
                    modifier = Modifier.height(64.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "Arrêter",
                        tint = MonAssistantColors.InkDark,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PulsingVoiceOrb(
    sessionState: VoiceSessionState,
    audioLevel: Float,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "orbPulse")
    val idleBreath by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(1300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath"
    )
    val levelScale by animateFloatAsState(
        targetValue = 1f + (audioLevel.coerceIn(0f, 1f) * 0.28f),
        animationSpec = tween(110),
        label = "audioLevel"
    )

    val outerScale = when (sessionState) {
        VoiceSessionState.LISTENING,
        VoiceSessionState.SPEAKING -> levelScale * idleBreath
        VoiceSessionState.CONNECTING,
        VoiceSessionState.THINKING -> idleBreath * 1.06f
        else -> 1f
    }

    val coreColor = when (sessionState) {
        VoiceSessionState.PAUSED -> MonAssistantColors.Terracotta
        VoiceSessionState.ERROR -> MonAssistantColors.ErrorRed
        VoiceSessionState.THINKING -> MonAssistantColors.EmeraldPressed
        else -> MonAssistantColors.DeepEmerald
    }
    val haloColor = when (sessionState) {
        VoiceSessionState.PAUSED -> MonAssistantColors.TerracottaSoft
        VoiceSessionState.ERROR -> MonAssistantColors.ErrorSoft
        else -> MonAssistantColors.EmeraldSoft
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(164.dp)
    ) {
        Box(
            modifier = Modifier
                .size(144.dp)
                .scale(outerScale)
                .clip(CircleShape)
                .background(haloColor)
        )
        Surface(
            onClick = onClick,
            color = coreColor,
            shape = CircleShape,
            shadowElevation = 6.dp,
            modifier = Modifier.size(108.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = when (sessionState) {
                        VoiceSessionState.PAUSED -> Icons.Rounded.Pause
                        else -> Icons.Rounded.Mic
                    },
                    contentDescription = "Microphone",
                    tint = Color.White,
                    modifier = Modifier.size(46.dp)
                )
            }
        }
    }
}

@Composable
private fun DraftReviewContent(
    draft: DraftMessage,
    state: MainUiState,
    onCopySubject: (String) -> Unit,
    onCopyBody: () -> Unit,
    onShare: () -> Unit,
    onToggleKaraoke: () -> Unit,
    onInsertDraft: () -> Unit,
    onModifyByVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isSpeakingThisDraft = state.karaokeState.isSpeaking && state.karaokeState.text == draft.body

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!draft.subject.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MonAssistantColors.WarmBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Objet",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = MonAssistantColors.InkMuted
                            )
                            Text(
                                text = draft.subject,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = MonAssistantColors.InkDark
                            )
                        }
                        OutlinedButton(
                            onClick = { onCopySubject(draft.subject) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Copier")
                        }
                    }
                }
            }

            KaraokeTextCard(
                text = draft.body,
                language = draft.language,
                karaokeState = state.karaokeState
            )

            FilledTonalButton(
                onClick = onToggleKaraoke,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (isSpeakingThisDraft) {
                        MonAssistantColors.TerracottaSoft
                    } else {
                        MonAssistantColors.EmeraldSoft
                    },
                    contentColor = if (isSpeakingThisDraft) {
                        MonAssistantColors.Terracotta
                    } else {
                        MonAssistantColors.EmeraldInk
                    }
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
            ) {
                Icon(
                    imageVector = if (isSpeakingThisDraft) {
                        Icons.Rounded.Stop
                    } else {
                        Icons.AutoMirrored.Rounded.VolumeUp
                    },
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = if (isSpeakingThisDraft) "Arrêter" else "Lire à voix haute",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (state.insertionFeedback != null) {
                Surface(
                    color = MonAssistantColors.SuccessSoft,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.insertionFeedback,
                        color = MonAssistantColors.SuccessGreen,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!state.isContextDismissed && state.activeContext.hasTargetField) {
                Button(
                    onClick = onInsertDraft,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MonAssistantColors.DeepEmerald,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "C'est bon · Coller",
                        style = MonAssistantTextStyles.BigButtonLabel
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onModifyByVoice,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1.25f)
                            .height(58.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Modifier à la voix", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }

                    OutlinedButton(
                        onClick = onCopyBody,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(0.75f)
                            .height(58.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copier", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onCopyBody,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MonAssistantColors.DeepEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(64.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Copier", style = MonAssistantTextStyles.BigButtonLabel)
                    }

                    Button(
                        onClick = onShare,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MonAssistantColors.EmeraldPressed,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(64.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Partager", style = MonAssistantTextStyles.BigButtonLabel)
                    }
                }

                OutlinedButton(
                    onClick = onModifyByVoice,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Modifier à la voix", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun statusHeadline(state: MainUiState): String {
    if (state.webVerificationQuery != null) {
        return "Je vérifie sur internet..."
    }
    return when (state.sessionState) {
        VoiceSessionState.IDLE -> "Appuie sur Parler"
        VoiceSessionState.CONNECTING -> "Je me connecte..."
        VoiceSessionState.LISTENING -> "Je t'écoute..."
        VoiceSessionState.THINKING -> "Je réfléchis..."
        VoiceSessionState.SPEAKING -> if (state.isSoundEnabled) {
            "Je te réponds..."
        } else {
            "Réponse affichée (son coupé)"
        }
        VoiceSessionState.PAUSED -> "En pause"
        VoiceSessionState.ERROR -> "Petit souci de connexion"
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

private fun buildCopyText(draft: DraftMessage): String {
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
