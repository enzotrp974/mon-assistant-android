package ch.monassistant.ui.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.KaraokeState
import ch.monassistant.ui.MainViewModel
import ch.monassistant.ui.theme.MonAssistantColors
import ch.monassistant.ui.theme.MonAssistantTextStyles

/**
 * La feuille de papier : objet éventuel, puis texte lu mot à mot.
 * Toucher n'importe quel mot relance la lecture à partir de ce mot exact.
 */
@Composable
fun KaraokeTextCard(
    text: String,
    karaokeState: KaraokeState,
    modifier: Modifier = Modifier,
    language: DraftLanguage? = null,
    subject: String? = null,
    onCopySubject: ((String) -> Unit)? = null,
    onNewMessage: (() -> Unit)? = null,
    onTapCharOffset: ((Int) -> Unit)? = null
) {
    val cleanSubject = subject?.trim().orEmpty()
    val subjectOffset = if (cleanSubject.isNotBlank()) MainViewModel.SUBJECT_PREFIX.length else 0
    val bodyOffset = if (cleanSubject.isNotBlank()) {
        MainViewModel.SUBJECT_PREFIX.length + cleanSubject.length + MainViewModel.SUBJECT_BODY_SEPARATOR.length
    } else {
        0
    }
    val fullSpokenText = if (cleanSubject.isNotBlank()) {
        "${MainViewModel.SUBJECT_PREFIX}$cleanSubject${MainViewModel.SUBJECT_BODY_SEPARATOR}$text"
    } else {
        text
    }
    val isReading = karaokeState.isSpeaking &&
        (karaokeState.text == fullSpokenText || karaokeState.text == text)

    val readingProgress = if (isReading && fullSpokenText.isNotEmpty() && karaokeState.highlightEnd > 0) {
        (karaokeState.highlightEnd.toFloat() / fullSpokenText.length.toFloat()).coerceIn(0.03f, 1f)
    } else {
        0f
    }

    val subjectKaraokeState = remember(karaokeState, cleanSubject, fullSpokenText, subjectOffset) {
        if (cleanSubject.isBlank() || karaokeState.text != fullSpokenText) {
            KaraokeState()
        } else {
            val start = karaokeState.highlightStart - subjectOffset
            val end = karaokeState.highlightEnd - subjectOffset
            if (karaokeState.isSpeaking && start >= 0 && end <= cleanSubject.length && start < end) {
                karaokeState.copy(text = cleanSubject, highlightStart = start, highlightEnd = end)
            } else {
                KaraokeState()
            }
        }
    }

    val bodyKaraokeState = remember(karaokeState, text, cleanSubject, fullSpokenText, bodyOffset) {
        if (karaokeState.text == text) {
            karaokeState
        } else if (cleanSubject.isNotBlank() && karaokeState.text == fullSpokenText) {
            val start = karaokeState.highlightStart - bodyOffset
            val end = karaokeState.highlightEnd - bodyOffset
            if (karaokeState.isSpeaking && start >= 0 && end <= text.length && start < end) {
                karaokeState.copy(text = text, highlightStart = start, highlightEnd = end)
            } else {
                KaraokeState()
            }
        } else {
            KaraokeState()
        }
    }

    Surface(
        color = MonAssistantColors.CrispWhite,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(
            width = 1.5.dp,
            color = if (isReading) MonAssistantColors.DeepEmerald else MonAssistantColors.WarmBorder
        ),
        shadowElevation = 2.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Discrète barre d'avancement en haut de la feuille pendant la lecture
            if (isReading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(MonAssistantColors.EmeraldSoft)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(readingProgress)
                            .height(4.dp)
                            .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp))
                            .background(MonAssistantColors.DeepEmerald)
                    )
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (language != null || onNewMessage != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (language != null) {
                            Text(
                                text = if (isReading) "Je lis · ${language.displayName}" else language.displayName,
                                fontSize = 16.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isReading) MonAssistantColors.EmeraldInk else MonAssistantColors.InkMuted
                            )
                        }
                        if (onNewMessage != null) {
                            Surface(
                                onClick = onNewMessage,
                                color = MonAssistantColors.WarmPaper,
                                contentColor = MonAssistantColors.EmeraldInk,
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(1.dp, MonAssistantColors.WarmBorder)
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
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }

                if (cleanSubject.isNotBlank()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Objet",
                                fontSize = 16.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MonAssistantColors.InkMuted,
                                modifier = Modifier.weight(1f)
                            )
                            if (onCopySubject != null) {
                                IconButton(
                                    onClick = { onCopySubject(cleanSubject) },
                                    modifier = Modifier.size(52.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = "Copier l'objet",
                                        tint = MonAssistantColors.DeepEmerald,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                        }
                        KaraokeText(
                            text = cleanSubject,
                            karaokeState = subjectKaraokeState,
                            style = MonAssistantTextStyles.DraftSubject,
                            onTapLocalOffset = onTapCharOffset?.let { handler ->
                                { localIdx -> handler(subjectOffset + localIdx) }
                            }
                        )
                    }
                    HorizontalDivider(color = MonAssistantColors.WarmBorder)
                }

                KaraokeText(
                    text = text,
                    karaokeState = bodyKaraokeState,
                    onTapLocalOffset = onTapCharOffset?.let { handler ->
                        { localIdx -> handler(bodyOffset + localIdx) }
                    }
                )

                if (onTapCharOffset != null) {
                    Text(
                        text = "Touche un mot pour écouter à partir de là",
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = MonAssistantColors.InkMuted
                    )
                }
            }
        }
    }
}

/** Mot en cours de lecture, ou `null` si rien n'est lu ou si la plage ne correspond pas à [text]. */
internal fun activeKaraokeRange(state: KaraokeState, text: String): TextRange? {
    if (!state.isSpeaking || state.text != text) return null
    if (state.highlightStart !in 0 until state.highlightEnd || state.highlightEnd > text.length) return null
    return TextRange(state.highlightStart, state.highlightEnd)
}

/**
 * Le surligneur est dessiné derrière le texte, sans toucher à la graisse : passer un mot en gras
 * changerait sa largeur et ferait sauter les lignes pendant la lecture.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KaraokeText(
    text: String,
    karaokeState: KaraokeState,
    style: TextStyle = MonAssistantTextStyles.DraftBody,
    onTapLocalOffset: ((Int) -> Unit)? = null
) {
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    val requester = remember { BringIntoViewRequester() }
    val active = activeKaraokeRange(karaokeState, text)
    val currentLayout = layout
    val activeLine = if (active != null && currentLayout != null) {
        currentLayout.getLineForOffset(active.start)
    } else {
        null
    }

    LaunchedEffect(activeLine, currentLayout) {
        if (activeLine == null || currentLayout == null) return@LaunchedEffect
        val firstLine = (activeLine - 1).coerceAtLeast(0)
        val lastLine = (activeLine + 1).coerceAtMost(currentLayout.lineCount - 1)
        requester.bringIntoView(
            Rect(
                left = 0f,
                top = currentLayout.getLineTop(firstLine),
                right = currentLayout.size.width.toFloat(),
                bottom = currentLayout.getLineBottom(lastLine)
            )
        )
    }

    val tapModifier = if (onTapLocalOffset != null) {
        Modifier.pointerInput(text, onTapLocalOffset) {
            detectTapGestures { tapPos ->
                val measured = layout ?: return@detectTapGestures
                val offset = measured.getOffsetForPosition(tapPos)
                onTapLocalOffset(offset.coerceIn(0, (text.length - 1).coerceAtLeast(0)))
            }
        }
    } else {
        Modifier
    }

    Text(
        text = text,
        style = style,
        color = MonAssistantColors.InkDark,
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .then(tapModifier)
            .bringIntoViewRequester(requester)
            .drawBehind {
                val measured = layout ?: return@drawBehind
                if (active == null) return@drawBehind
                val padX = 5.dp.toPx()
                val radius = CornerRadius(7.dp.toPx())
                markerRects(measured, text, active).forEach { word ->
                    val inset = word.height * 0.08f
                    drawRoundRect(
                        color = MonAssistantColors.KaraokeHighlightBg,
                        topLeft = Offset(word.left - padX, word.top + inset),
                        size = Size(word.width + padX * 2, word.height - inset * 2),
                        cornerRadius = radius
                    )
                }
            }
    )
}

/** Un rectangle par ligne touchée par [range], espaces de bord exclus. */
private fun markerRects(layout: TextLayoutResult, text: String, range: TextRange): List<Rect> {
    if (range.end > layout.layoutInput.text.length) return emptyList()
    val firstLine = layout.getLineForOffset(range.start)
    val lastLine = layout.getLineForOffset(range.end - 1)
    return (firstLine..lastLine).mapNotNull { line ->
        val from = maxOf(range.start, layout.getLineStart(line))
        val to = minOf(range.end, layout.getLineEnd(line))
        val visible = (from until to).filterNot { text[it].isWhitespace() }
        if (visible.isEmpty()) return@mapNotNull null
        val first = layout.getBoundingBox(visible.first())
        val last = layout.getBoundingBox(visible.last())
        Rect(first.left, first.top, last.right, first.bottom)
    }
}
