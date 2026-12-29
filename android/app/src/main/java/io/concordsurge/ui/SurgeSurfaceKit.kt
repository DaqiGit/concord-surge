package io.concordsurge.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgePalette
import io.concordsurge.ui.theme.extraColors

/*
 * Unified Surge iOS surface primitives: borderless 16 dp inset cards on OLED black (or iOS
 * cool grey) canvas, delegating shared controls (badges, switches, circular buttons) to the
 * single canonical definitions in Components.kt.
 */

private val CardCorner = 26.dp
private val CardShape = RoundedCornerShape(CardCorner)

/** For whatever lies on a card. */
val SurgeInsetShape = RoundedCornerShape(14.dp)

/** Where the text of a row with a badge starts, and with it the line below the row. */
private val BadgeTextIndent = 66.dp

/** Canonical badge tints, aligned with [SurgePalette]. */
object SurgeTints {
    val Blue = SurgePalette.blue
    val Green = SurgePalette.green
    val Orange = SurgePalette.amber
    val Red = Color(0xFFFF453A)
    val Purple = SurgePalette.purple
    val Pink = SurgePalette.berry
    val Teal = SurgePalette.sky
    val Indigo = SurgePalette.indigo
    val Gray = SurgePalette.gray
}

// ---- Theme and pages ----

/** The theme of the app decides, which may differ from the one of the system. */
private val isDark: Boolean
    @Composable get() = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** A page inside the tabs, or one that brings its own bars. The space of the system bars is up to the caller. */
@Composable
fun SurgeTabPage(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) =
    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), content = content)

/** A page on top of the tabs, with a way back. */
@Composable
fun SurgeSecondaryPage(
    title: String,
    onBack: () -> Unit,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) = Scaffold(
    containerColor = MaterialTheme.colorScheme.background,
    contentColor = MaterialTheme.colorScheme.onBackground,
    topBar = { SurgePageHeader(title, onBack, Modifier.statusBarsPadding(), subtitle = subtitle, actions = actions) },
    bottomBar = bottomBar,
    content = content,
)

/** The title next to the round iOS back button, backed by a soft translucent scrim. */
@Composable
fun SurgePageHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val canvas = MaterialTheme.colorScheme.background
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to canvas,
                    0.82f to canvas.copy(alpha = 0.96f),
                    1f to canvas.copy(alpha = 0.85f),
                ),
            )
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SurgeCircleButton(
            icon = Icons.Rounded.ChevronLeft,
            contentDescription = "返回",
            onClick = onBack,
            iconSize = 24.dp,
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

/** A bar for the action of a page, with iOS glass top border & card corners. */
@Composable
fun SurgeBottomBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Surface(
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    shape = RoundedCornerShape(topStart = CardCorner, topEnd = CardCorner),
    border = BorderStroke(0.6.dp, MaterialTheme.extraColors.cardBorder),
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

// ---- Cards ----

/** [glow] is a soft colour in the upper left corner, for a state worth noticing. */
@Composable
fun SurgeCardSurface(
    modifier: Modifier = Modifier,
    glow: Color? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(
            0.6.dp,
            glow?.copy(alpha = 0.30f) ?: MaterialTheme.extraColors.cardBorder,
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .then(
                    if (glow == null) {
                        Modifier
                    } else {
                        Modifier.background(Brush.linearGradient(listOf(glow.copy(alpha = 0.16f), glow.copy(alpha = 0.02f))))
                    },
                )
                .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier),
            content = content,
        )
    }
}

/** Makes the rows of a lazy list look like one card. */
@Composable
fun Modifier.surgeGroupedRow(index: Int, count: Int): Modifier {
    val top = if (index == 0) CardCorner else 0.dp
    val bottom = if (index == count - 1) CardCorner else 0.dp
    return fillMaxWidth()
        .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
        .background(MaterialTheme.colorScheme.surfaceContainer)
}

/** Above a card. */
@Composable
fun SurgeSectionLabel(text: String, modifier: Modifier = Modifier) = Text(
    text = text,
    style = MaterialTheme.typography.titleSmall,
    fontWeight = FontWeight.SemiBold,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics { heading() },
)

/** Below a card, about what is in it. */
@Composable
fun SurgeFootnote(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )

@Composable
fun SurgeIndentedDivider(modifier: Modifier = Modifier, start: Dp = BadgeTextIndent, end: Dp = 16.dp) = HorizontalDivider(
    modifier = modifier.padding(start = start, end = end),
    thickness = Dp.Hairline,
    color = MaterialTheme.colorScheme.outlineVariant,
)

// ---- Rows ----

@Composable
fun SurgeRowBadgeIcon(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 34.dp) =
    SurgeIconTile(icon = icon, color = tint, modifier = modifier, size = size)

/** [trailing] takes the place of the arrow. */
@Composable
fun SurgeListRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = SurgeTints.Gray,
    summary: String? = null,
    summaryColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    value: String = "",
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .heightIn(min = 57.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            SurgeRowBadgeIcon(icon, tint)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!summary.isNullOrEmpty()) {
                Text(summary, style = MaterialTheme.typography.bodySmall, color = summaryColor)
            }
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        } else if (onClick != null) {
            Spacer(Modifier.width(6.dp))
            SurgeChevron()
        }
    }
}

@Composable
fun SurgeChevron(modifier: Modifier = Modifier) = Icon(
    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
    contentDescription = null,
    tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.48f),
    modifier = modifier.size(16.dp),
)

/** One of several choices; a tick marks the chosen one. */
@Composable
fun SurgeCheckRow(
    title: String,
    summary: String,
    selected: Boolean,
    enabled: Boolean,
    value: String = "",
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) { if (!selected) onClick() }
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.size(22.dp)) {
            if (selected) Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** A fact about something, with a line to the next one unless it is the [last]. */
@Composable
fun SurgeKeyValueRow(key: String, value: String, last: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(key, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
    if (!last) SurgeIndentedDivider(start = 16.dp)
}

/** The head of a card with a badge, and room for one action. */
@Composable
fun SurgeCardHeader(title: String, icon: ImageVector, tint: Color, trailing: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SurgeRowBadgeIcon(icon, tint)
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

// ---- Controls ----

/** [label] names the switch for screen readers. Delegates to the canonical [SurgeSwitch]. */
@Composable
fun SurgeIosSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String? = null,
) = SurgeSwitch(
    checked = checked,
    onCheckedChange = onCheckedChange,
    modifier = modifier.then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
    enabled = enabled,
)

@Composable
fun SurgeCircleActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) = SurgeCircleButton(
    icon = icon,
    contentDescription = contentDescription,
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    tint = tint,
)

/** A capsule in a shade of [tint], or full of it when [filled], with tactile press-scale feedback. */
@Composable
fun SurgePillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    filled: Boolean = false,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val content = if (filled) MaterialTheme.colorScheme.onPrimary else tint
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = CircleShape,
        color = if (filled) tint else tint.copy(alpha = 0.15f),
        contentColor = content,
        border = if (filled) {
            BorderStroke(0.6.dp, Color.White.copy(alpha = 0.24f))
        } else {
            BorderStroke(0.6.dp, tint.copy(alpha = 0.20f))
        },
        modifier = modifier
            .pressScale(interaction, pressedScale = 0.95f)
            .alpha(if (enabled) 1f else 0.4f),
    ) {
        Row(
            modifier = Modifier.height(36.dp).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** iOS UISegmentedControl style selector with a physically sliding spring thumb. */
@Composable
fun <T> SurgePillSegments(
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    if (options.isEmpty()) return
    val dark = isDark
    val haptics = LocalHapticFeedback.current
    val outerShape = RoundedCornerShape(11.dp)
    val thumbShape = RoundedCornerShape(8.5.dp)
    val selectedIndex = options.indexOf(selected)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .height(38.dp)
            .clip(outerShape)
            .background(MaterialTheme.extraColors.segmentTrack)
            .border(BorderStroke(0.6.dp, MaterialTheme.extraColors.cardBorder), outerShape)
            .padding(2.5.dp),
    ) {
        val segWidth = maxWidth / options.size
        if (selectedIndex >= 0) {
            val offset by animateDpAsState(
                targetValue = segWidth * selectedIndex,
                animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMedium),
                label = "segmentThumb",
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset(offset.roundToPx(), 0) }
                    .width(segWidth)
                    .fillMaxHeight()
                    .then(if (!dark) Modifier.shadow(2.dp, thumbShape, ambientColor = Color.Black.copy(alpha = 0.14f)) else Modifier)
                    .clip(thumbShape)
                    .background(MaterialTheme.extraColors.segmentThumb)
                    .then(
                        if (dark) {
                            Modifier.border(
                                BorderStroke(0.6.dp, Color.White.copy(alpha = 0.14f)),
                                thumbShape,
                            )
                        } else {
                            Modifier
                        },
                    ),
            )
        }
        Row(modifier = Modifier.fillMaxSize()) {
            options.forEach { option ->
                val chosen = option == selected
                val textColor by animateColorAsState(
                    if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "segmentText",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(thumbShape)
                        .selectable(
                            selected = chosen,
                            interactionSource = null,
                            indication = null,
                            enabled = enabled,
                            role = Role.RadioButton,
                        ) {
                            if (!chosen) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(option)
                            }
                        }
                        .padding(horizontal = 6.dp),
                ) {
                    Text(
                        text = label(option),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** One of the filters above a list; only the chosen one has a raised glass-tinted pill. */
@Composable
fun SurgeFilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val dark = isDark
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        when {
            !selected -> Color.Transparent
            dark -> MaterialTheme.colorScheme.surfaceContainerHigh
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        label = "filterPillBg",
    )
    val fg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "filterPillFg",
    )
    Box(
        contentAlignment = Alignment.Center,
        // The capsule is 34 dp high, the area that reacts to touch 46 dp.
        modifier = Modifier
            .pressScale(interaction, pressedScale = 0.95f)
            .clip(CircleShape)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(vertical = 6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(34.dp)
                .clip(CircleShape)
                .background(bg)
                .then(
                    if (selected) {
                        Modifier.border(BorderStroke(0.6.dp, MaterialTheme.extraColors.cardBorder), CircleShape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 13.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun SurgeSearchBar(query: String, placeholder: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    BasicTextField(
        value = query,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { field ->
            Row(
                modifier = Modifier
                    .height(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(BorderStroke(0.6.dp, MaterialTheme.extraColors.cardBorder), RoundedCornerShape(14.dp))
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = style,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    field()
                }
                if (query.isEmpty()) {
                    Spacer(Modifier.width(12.dp))
                } else {
                    IconButton(onClick = { onChange("") }) {
                        Icon(
                            Icons.Outlined.Cancel,
                            contentDescription = "清除搜索",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        },
    )
}
