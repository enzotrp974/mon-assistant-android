package ch.monassistant.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.DraftCheck
import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.VoiceSessionState
import ch.monassistant.ui.MainUiState
import ch.monassistant.ui.ReviewPhase
import ch.monassistant.ui.theme.MonAssistantColors

/** Sous le message, pendant la question puis micro ouvert : ce qu'il peut dire, puis ce que l'assistant a compris. */
@Composable
internal fun ReviewListeningPanel(state: MainUiState, modifier: Modifier = Modifier, isCompact: Boolean = false) {
    val isAsking = state.reviewPhase == ReviewPhase.ASKING
    val doubt = state.currentDraft?.checks?.firstOrNull { it.status == DraftCheckStatus.TO_CONFIRM }
        ?.let { check -> listOf(check.label, check.detail).filter { it.isNotBlank() }.joinToString(" : ") }
    val headline = when {
        isAsking && doubt != null -> "Qu'est-ce que je mets ?"
        isAsking -> "C'est bon pour toi ?"
        state.isProofreading -> "Je vérifie les noms..."
        state.sessionState == VoiceSessionState.CONNECTING -> "Une seconde..."
        state.sessionState == VoiceSessionState.THINKING -> "D'accord, je change ça..."
        state.sessionState == VoiceSessionState.SPEAKING -> "Je te réponds..."
        else -> "Je t'écoute"
    }
    val isListening = state.sessionState == VoiceSessionState.LISTENING
    val detail = when {
        isAsking -> doubt ?: "Dis « c'est bon », ou ce que tu veux changer."
        // Sa question reste écrite jusqu'à ce qu'il réponde : son coupé, c'est son seul moyen de la connaître.
        state.lastAssistantMessage.isNotBlank() -> state.lastAssistantMessage
        isListening && state.lastUserTranscript.isBlank() -> doubt ?: "Dis « c'est bon », ou ce que tu veux changer."
        state.lastUserTranscript.isNotBlank() -> "« ${state.lastUserTranscript} »"
        else -> null
    }

    Surface(
        color = MonAssistantColors.EmeraldSoft,
        contentColor = MonAssistantColors.EmeraldInk,
        shape = RoundedCornerShape(24.dp),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Pendant sa question, le micro n'est coupé que le temps de parler : ce n'est pas une pause.
            VoiceOrb(
                sessionState = when {
                    isAsking -> VoiceSessionState.SPEAKING
                    state.isProofreading -> VoiceSessionState.THINKING
                    else -> state.sessionState
                },
                audioLevel = state.audioLevel,
                coreSize = if (isCompact) 36.dp else 52.dp
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = headline, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
                if (detail != null) {
                    Text(
                        text = detail,
                        fontSize = 18.sp,
                        lineHeight = 24.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** Un doute reste toujours visible, au-dessus des boutons : son coupé, rien d'autre ne le lui dirait. */
@Composable
internal fun DraftDoubtBanner(doubts: List<DraftCheck>, modifier: Modifier = Modifier) {
    if (doubts.isEmpty()) return
    Surface(
        color = MonAssistantColors.TerracottaSoft,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            doubts.take(2).forEach { doubt -> CheckLine(doubt) }
        }
    }
}

/** Ce qui a vraiment été vérifié dans le message, et ce qui ne l'est pas. */
@Composable
internal fun DraftChecksCard(checks: List<DraftCheck>, modifier: Modifier = Modifier) {
    if (checks.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        checks.forEach { check -> CheckLine(check) }
    }
}

@Composable
private fun CheckLine(check: DraftCheck) {
    val look = when (check.status) {
        DraftCheckStatus.VERIFIED ->
            CheckLook(Icons.Rounded.CheckCircle, MonAssistantColors.SuccessGreen, "Vérifié, c'est bien écrit")
        DraftCheckStatus.CORRECTED ->
            CheckLook(Icons.Rounded.AutoFixHigh, MonAssistantColors.SuccessGreen, "Je l'ai corrigé")
        DraftCheckStatus.TO_CONFIRM ->
            CheckLook(
                Icons.AutoMirrored.Rounded.HelpOutline,
                MonAssistantColors.Terracotta,
                check.detail.replaceFirstChar { it.uppercase() }.ifBlank { "À confirmer" }
            )
        DraftCheckStatus.NOT_CHECKED ->
            CheckLook(Icons.Rounded.CloudOff, MonAssistantColors.InkMuted, "Je n'ai pas pu tous les vérifier")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(imageVector = look.icon, contentDescription = null, tint = look.tint, modifier = Modifier.size(28.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = check.label,
                fontSize = 18.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Bold,
                color = MonAssistantColors.InkDark
            )
            Text(text = look.explanation, fontSize = 17.sp, lineHeight = 23.sp, color = MonAssistantColors.InkMuted)
        }
    }
}

private data class CheckLook(val icon: ImageVector, val tint: Color, val explanation: String)
