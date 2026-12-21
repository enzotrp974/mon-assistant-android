package ch.monassistant.ui.assistant

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ch.monassistant.core.model.VoiceSessionState
import ch.monassistant.ui.theme.MonAssistantColors

private val EmeraldLight = Color(0xFF2A7D6A)
private val PausedLight = Color(0xFFD9622B)
private val PausedDark = Color(0xFF9A3412)

/**
 * L'orbe du micro : un cœur en relief et un halo qui respire, puis suit la voix.
 * Sans [onClick], elle n'est qu'un décor (écran d'accueil de Papa).
 */
@Composable
fun VoiceOrb(
    sessionState: VoiceSessionState,
    audioLevel: Float,
    coreSize: Dp,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val breath by rememberInfiniteTransition(label = "orb").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath"
    )
    val level by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = tween(110),
        label = "level"
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed) 0.94f else 1f, tween(120), label = "press")

    val isPaused = sessionState == VoiceSessionState.PAUSED
    val isWarm = isPaused || sessionState == VoiceSessionState.ERROR
    val haloTint = if (isWarm) MonAssistantColors.Terracotta else MonAssistantColors.DeepEmerald
    val followsVoice = sessionState == VoiceSessionState.LISTENING ||
        sessionState == VoiceSessionState.SPEAKING
    val coreColors = if (isPaused) {
        listOf(PausedLight, MonAssistantColors.Terracotta, PausedDark)
    } else {
        listOf(EmeraldLight, MonAssistantColors.DeepEmerald, MonAssistantColors.EmeraldPressed)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(coreSize * 1.5f)
            .drawBehind {
                // Lu au moment du dessin : l'animation ne recompose pas l'écran.
                val swell = when {
                    isPaused -> 0f
                    followsVoice -> breath * 0.25f + level * 0.75f
                    else -> breath * 0.45f
                }
                val core = coreSize.toPx() / 2f
                val room = size.minDimension / 2f - core
                val outer = core + room * (0.72f + 0.28f * swell)
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to haloTint.copy(alpha = 0.26f),
                        core / outer to haloTint.copy(alpha = 0.22f),
                        1f to haloTint.copy(alpha = 0f),
                        center = center,
                        radius = outer
                    ),
                    radius = outer
                )
                drawCircle(
                    color = haloTint.copy(alpha = 0.10f),
                    radius = core + room * (0.28f + 0.30f * swell)
                )
            }
    ) {
        val core = Modifier
            .size(coreSize)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .shadow(
                elevation = if (pressed) 3.dp else 10.dp,
                shape = CircleShape,
                ambientColor = haloTint,
                spotColor = haloTint
            )
            .clip(CircleShape)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = coreColors,
                        center = Offset(size.width * 0.36f, size.height * 0.26f),
                        radius = size.minDimension * 0.86f
                    )
                )
            }
            .border(
                width = 1.5.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.38f), Color.White.copy(alpha = 0f))
                ),
                shape = CircleShape
            )
        Box(
            contentAlignment = Alignment.Center,
            modifier = if (onClick == null) {
                core
            } else {
                core.clickable(
                    interactionSource = interaction,
                    indication = ripple(color = Color.White),
                    role = Role.Button,
                    onClick = onClick
                )
            }
        ) {
            Icon(
                imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Mic,
                contentDescription = when {
                    onClick == null -> null
                    isPaused -> "Reprendre"
                    sessionState == VoiceSessionState.IDLE || sessionState == VoiceSessionState.ERROR -> "Parler"
                    else -> "Mettre en pause"
                },
                tint = Color.White,
                modifier = Modifier.size(coreSize * 0.42f)
            )
        }
    }
}

/** Petite bulle identique à celle qui flotte près du clavier, pour la faire reconnaître. */
@Composable
internal fun MiniBubble(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MonAssistantColors.DeepEmerald)
    ) {
        Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(22.dp)
        )
    }
}
