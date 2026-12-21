package ch.monassistant.ui.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.KaraokeState
import ch.monassistant.ui.theme.MonAssistantColors
import ch.monassistant.ui.theme.MonAssistantTextStyles

@Composable
fun KaraokeTextCard(
    text: String,
    language: DraftLanguage,
    karaokeState: KaraokeState,
    modifier: Modifier = Modifier,
    maxTextHeight: Dp = 360.dp
) {
    val scrollState = rememberScrollState()
    var textLayoutResult by remember(text) { mutableStateOf<TextLayoutResult?>(null) }

    val isMatchingKaraoke = karaokeState.isSpeaking &&
        karaokeState.text == text &&
        karaokeState.highlightStart in 0 until karaokeState.highlightEnd &&
        karaokeState.highlightEnd <= text.length

    val annotatedText = remember(text, isMatchingKaraoke, karaokeState.highlightStart, karaokeState.highlightEnd) {
        buildAnnotatedString {
            append(text)
            if (isMatchingKaraoke) {
                addStyle(
                    style = SpanStyle(
                        background = MonAssistantColors.KaraokeHighlightBg,
                        color = MonAssistantColors.InkDark,
                        fontWeight = FontWeight.Bold
                    ),
                    start = karaokeState.highlightStart,
                    end = karaokeState.highlightEnd
                )
            }
        }
    }

    LaunchedEffect(isMatchingKaraoke, karaokeState.highlightStart, textLayoutResult) {
        val layout = textLayoutResult ?: return@LaunchedEffect
        if (!isMatchingKaraoke) return@LaunchedEffect
        val safeOffset = karaokeState.highlightStart.coerceIn(0, (text.length - 1).coerceAtLeast(0))
        if (text.isEmpty()) return@LaunchedEffect
        val line = layout.getLineForOffset(safeOffset)
        val lineTop = layout.getLineTop(line).toInt()
        val targetScroll = (lineTop - 96).coerceAtLeast(0)
        scrollState.animateScrollTo(targetScroll)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MonAssistantColors.CrispWhite),
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(
            width = if (isMatchingKaraoke) 2.dp else 1.dp,
            color = if (isMatchingKaraoke) MonAssistantColors.DeepEmerald else MonAssistantColors.WarmBorder
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = if (isMatchingKaraoke) {
                        MonAssistantColors.KaraokeHighlightBg
                    } else {
                        MonAssistantColors.EmeraldSoft
                    },
                    shape = RoundedCornerShape(50)
                ) {
                    Text(
                        text = if (isMatchingKaraoke) {
                            "Lecture en cours · ${language.displayName}"
                        } else {
                            language.displayName
                        },
                        color = MonAssistantColors.InkDark,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = maxTextHeight)
                    .verticalScroll(scrollState)
            ) {
                Text(
                    text = annotatedText,
                    style = MonAssistantTextStyles.DraftBody,
                    onTextLayout = { textLayoutResult = it },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
