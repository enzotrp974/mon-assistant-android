package ch.monassistant.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Les rôles de bouton de l'application, du plus fort au plus discret. */
enum class AssistantButtonRole(
    internal val container: Color,
    internal val content: Color,
    internal val border: Color?
) {
    /** L'action évidente de l'écran : une seule par zone. */
    PRIMARY(MonAssistantColors.DeepEmerald, Color.White, null),

    /** Action utile, moins forte que la principale. */
    SOFT(
        MonAssistantColors.EmeraldSoft,
        MonAssistantColors.EmeraldInk,
        MonAssistantColors.DeepEmerald.copy(alpha = 0.35f)
    ),

    /** Action de rechange. */
    OUTLINE(
        MonAssistantColors.CrispWhite,
        MonAssistantColors.EmeraldInk,
        MonAssistantColors.ControlBorder
    ),

    /** Interrompre : pause, arrêt de la lecture. */
    STOP(
        MonAssistantColors.TerracottaSoft,
        MonAssistantColors.TerracottaInk,
        MonAssistantColors.Terracotta.copy(alpha = 0.4f)
    )
}

internal val DisabledButtonContainer = MonAssistantColors.WarmSurfaceVariant
internal val DisabledButtonContent = MonAssistantColors.InkMuted

/**
 * Bouton unique de l'application. La hauteur est un minimum : en police Samsung 130 % le texte
 * passe à la ligne au lieu d'être coupé.
 */
@Composable
fun AssistantButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: AssistantButtonRole = AssistantButtonRole.PRIMARY,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    minHeight: Dp = 58.dp,
    textStyle: TextStyle = MonAssistantTextStyles.ButtonLabel
) {
    // Pendant un chargement, le bouton garde ses couleurs : il travaille, il n'est pas éteint.
    val colors: ButtonColors = ButtonDefaults.buttonColors(
        containerColor = role.container,
        contentColor = role.content,
        disabledContainerColor = if (loading) role.container else DisabledButtonContainer,
        disabledContentColor = if (loading) role.content else DisabledButtonContent
    )
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        colors = colors,
        shape = RoundedCornerShape(minHeight / 3),
        border = role.border?.takeIf { enabled }?.let { BorderStroke(1.5.dp, it) },
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = minHeight)
    ) {
        if (loading) {
            CircularProgressIndicator(
                color = LocalContentColor.current,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
        } else if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(10.dp))
        }
        Text(
            text = text,
            style = textStyle,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (trailingIcon != null) {
            Spacer(modifier = Modifier.width(10.dp))
            Icon(imageVector = trailingIcon, contentDescription = null, modifier = Modifier.size(24.dp))
        }
    }
}

/**
 * Rangée de boutons qui ne coupe jamais un libellé : largeurs égales si chacun tient sur une ligne,
 * sinon largeurs selon le contenu, sinon (petit écran, grosse police) empilés en pleine largeur.
 */
@Composable
fun AdaptiveButtonRow(
    modifier: Modifier = Modifier,
    spacing: Dp = 10.dp,
    content: @Composable () -> Unit
) {
    Layout(content = content, modifier = modifier.fillMaxWidth()) { measurables, constraints ->
        val width = constraints.maxWidth
        if (measurables.isEmpty()) return@Layout layout(width, 0) {}
        val gap = spacing.roundToPx()
        val available = width - gap * (measurables.size - 1)
        val wanted = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val cell = available / measurables.size

        val widths = when {
            wanted.all { it <= cell } -> List(measurables.size) { cell }
            wanted.sum() <= available -> {
                val extra = (available - wanted.sum()) / measurables.size
                wanted.map { it + extra }
            }
            else -> null
        }

        if (widths != null) {
            val height = measurables.indices.maxOf { measurables[it].maxIntrinsicHeight(widths[it]) }
            val placeables = measurables.mapIndexed { index, item ->
                item.measure(Constraints.fixed(widths[index], height))
            }
            layout(width, height) {
                var x = 0
                placeables.forEach { item ->
                    item.placeRelative(x, 0)
                    x += item.width + gap
                }
            }
        } else {
            val placeables = measurables.map {
                it.measure(Constraints(minWidth = width, maxWidth = width))
            }
            val height = placeables.sumOf { it.height } + gap * (placeables.size - 1)
            layout(width, height) {
                var y = 0
                placeables.forEach { item ->
                    item.placeRelative(0, y)
                    y += item.height + gap
                }
            }
        }
    }
}

private val HeaderTitleStyle = TextStyle(fontSize = 23.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)
private val SoundLabelStyle = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
private const val SOUND_ON = "Son activé"
private const val SOUND_OFF = "Son coupé"
internal val HeaderControlSize = 52.dp
private val HeaderGap = 8.dp
private val SoundIconSize = 22.dp
private val SoundIconGap = 6.dp
private val SoundPadding = 14.dp

/**
 * Barre du haut. Sur une ligne tant que le plus long mot du titre tient à côté des boutons (le titre
 * passe alors sur deux lignes au besoin) ; sinon le bouton du son descend sous le titre. La décision est mesurée, donc valable à toute largeur et toute taille de police.
 */
@Composable
fun AssistantHeader(
    title: String,
    isSoundEnabled: Boolean,
    onToggleSound: () -> Unit,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val neededWidth = remember(title, density, action != null) {
            with(density) {
                val titleWidth = title.split(' ')
                    .maxOf { word -> measurer.measure(word, HeaderTitleStyle).size.width }
                    .toDp()
                val soundWidth = maxOf(
                    measurer.measure(SOUND_ON, SoundLabelStyle).size.width,
                    measurer.measure(SOUND_OFF, SoundLabelStyle).size.width
                ).toDp() + SoundIconSize + SoundIconGap + SoundPadding * 2
                val actionWidth = if (action != null) HeaderControlSize + HeaderGap else 0.dp
                titleWidth + HeaderGap + actionWidth + soundWidth + 4.dp
            }
        }
        val singleLine = neededWidth <= maxWidth

        val titleContent: @Composable (Modifier) -> Unit = { slot ->
            Row(
                modifier = slot.heightIn(min = HeaderControlSize).then(titleModifier),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = title, style = HeaderTitleStyle, color = MonAssistantColors.InkDark)
            }
        }

        if (singleLine) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HeaderGap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                titleContent(Modifier.weight(1f))
                action?.invoke()
                SoundToggle(isSoundEnabled, onToggleSound)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HeaderGap),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    titleContent(Modifier.weight(1f))
                    action?.invoke()
                }
                SoundToggle(isSoundEnabled, onToggleSound, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SoundToggle(isSoundEnabled: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val ink = if (isSoundEnabled) MonAssistantColors.EmeraldInk else MonAssistantColors.TerracottaInk
    Surface(
        onClick = onToggle,
        color = if (isSoundEnabled) MonAssistantColors.EmeraldSoft else MonAssistantColors.TerracottaSoft,
        contentColor = ink,
        shape = RoundedCornerShape(50),
        border = BorderStroke(
            width = 1.5.dp,
            color = if (isSoundEnabled) {
                MonAssistantColors.DeepEmerald.copy(alpha = 0.35f)
            } else {
                MonAssistantColors.Terracotta.copy(alpha = 0.5f)
            }
        ),
        modifier = modifier.semantics {
            role = Role.Button
            onClick(label = if (isSoundEnabled) "Couper le son" else "Remettre le son", action = null)
        }
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = HeaderControlSize)
                .padding(horizontal = SoundPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SoundIconGap, Alignment.CenterHorizontally)
        ) {
            Icon(
                imageVector = if (isSoundEnabled) {
                    Icons.AutoMirrored.Rounded.VolumeUp
                } else {
                    Icons.AutoMirrored.Rounded.VolumeOff
                },
                contentDescription = null,
                modifier = Modifier.size(SoundIconSize)
            )
            Text(text = if (isSoundEnabled) SOUND_ON else SOUND_OFF, style = SoundLabelStyle)
        }
    }
}

/** Retour court après un geste : vert quand c'est fait, terracotta quand il reste quelque chose à faire. */
@Composable
fun FeedbackBanner(message: String, isWarning: Boolean, modifier: Modifier = Modifier) {
    Surface(
        color = if (isWarning) MonAssistantColors.TerracottaSoft else MonAssistantColors.SuccessSoft,
        contentColor = if (isWarning) MonAssistantColors.TerracottaInk else MonAssistantColors.SuccessInk,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isWarning) Icons.Rounded.Info else Icons.Rounded.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(26.dp)
            )
            Text(text = message, fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** « C'est fait » : une étiquette verte, sans l'allure d'un bouton. */
@Composable
fun GrantedBadge(modifier: Modifier = Modifier) {
    Surface(
        color = MonAssistantColors.SuccessSoft,
        contentColor = MonAssistantColors.SuccessInk,
        shape = RoundedCornerShape(50),
        modifier = modifier.semantics(mergeDescendants = true) {}
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Text(text = "OK", fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
        }
    }
}
