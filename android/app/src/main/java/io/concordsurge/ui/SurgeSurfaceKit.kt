package io.concordsurge.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeCardBounds
import io.concordsurge.ui.theme.SurgeElevation
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.theme.SurgeRadius
import io.concordsurge.ui.theme.SurgeSans
import io.concordsurge.ui.theme.SurgeShadowRoom
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.lerpFloat
import io.concordsurge.ui.theme.surgeFloat
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * Surfaces, rows and controls of the "Tide" look (DESIGN.md). Cards are plain fields of tone with no
 * border; they float on a soft shadow in the theme's own hue ([surgeFloat]). Controls are ink: whatever
 * is selected or primary is filled with the text colour. Rows use bare glyphs; containers are for
 * entities only.
 */

private val CardShape = ConcordShapes.card

/** For whatever lies on a card. */
val SurgeInsetShape = ConcordShapes.tile

/** Where the text of a row with a badge starts, and with it the line below the row. */
private val BadgeTextIndent = SurgeIcon.bareIndent

/**
 * Bare leading glyph for rows and card headers: no container, [tint] or neutral onSurfaceVariant.
 * Containers ([SurgeRowBadgeIcon]) are reserved for entities and two-line creation choices.
 */
@Composable
fun SurgeRowGlyph(icon: ImageVector, tint: Color = Color.Unspecified, modifier: Modifier = Modifier, size: Dp = SurgeIcon.rowGlyph) =
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else tint,
        modifier = modifier.size(size),
    )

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

/**
 * Scrim of a header that floats over scrolling content: solid canvas behind the controls, so no row
 * ghosts through between them, and a fade only in the last [HeaderFade] below them.
 */
@Composable
fun Modifier.surgeHeaderScrim(): Modifier {
    val canvas = MaterialTheme.colorScheme.background
    return drawBehind {
        val fade = HeaderFade.toPx().coerceAtMost(size.height)
        val solid = size.height - fade
        drawRect(canvas, size = Size(size.width, solid))
        drawRect(
            brush = Brush.verticalGradient(listOf(canvas, canvas.copy(alpha = 0f)), startY = solid, endY = size.height),
            topLeft = Offset(0f, solid),
            size = Size(size.width, fade),
        )
    }
}

private val HeaderFade = 8.dp

/** Back arrow, title and the actions of the page, on a soft scrim of the canvas. */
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
            .heightIn(min = 60.dp)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SurgeCircleButton(
            icon = Icons.Rounded.ChevronLeft,
            contentDescription = "返回",
            onClick = onBack,
            iconSize = 28.dp,
        )
        Spacer(Modifier.width(2.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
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
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

/** A bar for the action of a page. */
@Composable
fun SurgeBottomBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Surface(
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    shape = RoundedCornerShape(topStart = SurgeRadius.card, topEnd = SurgeRadius.card),
    ) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

// ---- Cards ----

/** The card every grouped form and list lies on (DESIGN.md §1). */
@Composable
fun SurgeCardSurface(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.fillMaxWidth().surgeFloat(CardShape),
    ) {
        Column(
            modifier = Modifier
                .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier),
            content = content,
        )
    }
}

/**
 * Makes the rows of a lazy list look like one card, floating on one continuous shadow.
 *
 * A shadow of its own per row would lie across the neighbours and taper at every joint. So each row
 * casts the shadow of a card that runs on past every edge where the group continues, far enough that
 * its rounded end cannot reach the joint ([GroupShadowReach]), and then cuts that shadow exactly at its
 * own top and bottom where the group continues; where the group ends, and at the sides, it leaves
 * [SurgeShadowRoom]. The slices meet without gap or overlap. All of it is read in draw from the
 * current size, so rows whose height animates keep up without recomposing.
 */
@Composable
fun Modifier.surgeGroupedRow(index: Int, count: Int): Modifier {
    val slice = GroupSlices[(if (index == 0) GroupFirst else 0) or (if (index == count - 1) GroupLast else 0)]
    return fillMaxWidth()
        .then(slice.cut)
        .surgeFloat(slice.outline)
        .clip(slice.shape)
        .background(MaterialTheme.colorScheme.surfaceContainer)
}

private const val GroupFirst = 1
private const val GroupLast = 2

/** Past the joint the outline runs straight for [SurgeShadowRoom] before its corner begins. */
private val GroupShadowReach = SurgeRadius.card + SurgeShadowRoom

/** One of the four kinds of slice (middle, first, last, alone), allocated once so rows never rebuild them. */
private class GroupSlice(first: Boolean, last: Boolean) {
    private val top = if (first) SurgeRadius.card else 0.dp
    private val bottom = if (last) SurgeRadius.card else 0.dp

    /** What the row draws: the card's own corners only where it begins or ends. */
    val shape: Shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)

    /** What the row's shadow is cast from: one radius all round, so the platform takes its fast round-rect path. */
    val outline: Shape = object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
            val reach = with(density) { GroupShadowReach.toPx() }
            return Outline.Rounded(
                RoundRect(
                    left = 0f,
                    top = if (first) 0f else -reach,
                    right = size.width,
                    bottom = if (last) size.height else size.height + reach,
                    cornerRadius = CornerRadius(with(density) { SurgeRadius.card.toPx() }),
                ),
            )
        }
    }

    /** Outside the shadow's layer, so that it cuts the shadow too. */
    val cut: Modifier = Modifier.drawWithContent {
        val room = SurgeShadowRoom.toPx()
        clipRect(
            left = -room,
            top = if (first) -room else 0f,
            right = size.width + room,
            bottom = if (last) size.height + room else size.height,
        ) {
            this@drawWithContent.drawContent()
        }
    }
}

private val GroupSlices = Array(4) { GroupSlice(first = (it and GroupFirst) != 0, last = (it and GroupLast) != 0) }

/** Above a card. */
@Composable
fun SurgeSectionLabel(text: String, modifier: Modifier = Modifier) = Text(
    text = text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.onSurface,
    modifier = modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp).semantics { heading() },
)

/** Below a card, about what is in it. */
@Composable
fun SurgeFootnote(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp),
    )

/** Physical-pixel-rounded 0.5dp separator thickness (always at least 1px). */
@Composable
fun surgeSeparatorThickness(): Dp {
    val density = LocalDensity.current
    return remember(density) {
        with(density) { maxOf(1, 0.5.dp.roundToPx()).toDp() }
    }
}

@Composable
fun SurgeIndentedDivider(modifier: Modifier = Modifier, start: Dp = BadgeTextIndent, end: Dp = 16.dp) = HorizontalDivider(
    modifier = modifier.padding(start = start, end = end),
    thickness = surgeSeparatorThickness(),
    color = MaterialTheme.extraColors.separator,
)

// ---- Rows ----

/** Neutral 34 dp container for entity icons (devices, profiles, providers). Plain rows use [SurgeRowGlyph]. */
@Composable
fun SurgeRowBadgeIcon(icon: ImageVector, tint: Color = Color.Unspecified, modifier: Modifier = Modifier, size: Dp = SurgeIcon.container) =
    SurgeIconTile(icon = icon, color = tint, modifier = modifier, size = size)

/**
 * [trailing] takes the place of the arrow. [icon] renders as a bare 22 dp glyph (text starts at
 * 54 dp); set [iconInContainer] for entity rows (devices, profiles), which start text at 66 dp.
 */
@Composable
fun SurgeListRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = Color.Unspecified,
    iconInContainer: Boolean = false,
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
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            if (iconInContainer) SurgeRowBadgeIcon(icon, tint) else SurgeRowGlyph(icon, tint)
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
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp),
            )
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
    tint = MaterialTheme.colorScheme.outline,
    modifier = modifier.size(18.dp),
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
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp),
            )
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
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
    if (!last) SurgeIndentedDivider(start = 16.dp)
}

/** The head of a card: bare 20 dp glyph, SemiBold title, and room for one action. */
@Composable
fun SurgeCardHeader(title: String, icon: ImageVector, tint: Color = Color.Unspecified, trailing: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SurgeRowGlyph(icon, tint, size = SurgeIcon.headerGlyph)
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

/**
 * A capsule in a 12% shade of [tint], or solid when [filled]. A solid one is ink by default; its
 * text takes the colour of the canvas, which stays readable on ink, amber and vermilion alike.
 */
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
        color = if (filled) tint else tint.copy(alpha = SurgeAlpha.Tint),
        contentColor = content,
        modifier = modifier
            .pressScale(interaction, pressedScale = SurgeInteraction.ScalePill)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled),
    ) {
        Row(
            modifier = Modifier.height(38.dp).padding(horizontal = 16.dp),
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

/** A choice between a few short labels. The ink thumb slides to the chosen one. */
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
    val haptics = LocalHapticFeedback.current
    val selectedIndex = options.indexOf(selected)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .height(44.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp),
    ) {
        val segWidth = maxWidth / options.size
        if (selectedIndex >= 0) {
            val offset by animateDpAsState(
                targetValue = segWidth * selectedIndex,
                animationSpec = SurgeMotion.snappySpring(),
                label = "segmentThumb",
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset(offset.roundToPx(), 0) }
                    .width(segWidth)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
        Row(modifier = Modifier.fillMaxSize()) {
            options.forEach { option ->
                val chosen = option == selected
                val textColor by animateColorAsState(
                    if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "segmentText",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .selectable(
                            selected = chosen,
                            interactionSource = null,
                            indication = null,
                            enabled = enabled,
                            role = Role.RadioButton,
                        ) {
                            if (!chosen) {
                                haptics.tick()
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

/** Small tonal capsule for card headers and footers (Copy, Probe, Expand). */
@Composable
fun SurgeQuietAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .pressScale(interaction, pressedScale = SurgeInteraction.ScalePill)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .heightIn(min = 32.dp)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Neutral tonal action tile for equal-weight inline actions (e.g. quick top-rule shortcuts). */
@Composable
fun SurgeTonalAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentDot: Color? = null,
    icon: ImageVector? = null,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = ConcordShapes.tile,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = tint,
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(interaction, pressedScale = 0.96f)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (accentDot != null) {
                Box(Modifier.size(7.dp).background(accentDot, CircleShape))
                Spacer(Modifier.width(6.dp))
            } else if (icon != null) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** One of several choices in a form: filled with ink when chosen. */
@Composable
fun SurgeChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showCheckmark: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "choiceChipBg",
    )
    val fg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        label = "choiceChipFg",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(interaction, pressedScale = SurgeInteraction.ScalePill)
            .clip(ConcordShapes.tile)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(vertical = 5.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .heightIn(min = 38.dp)
                .clip(ConcordShapes.tile)
                .background(bg)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            if (selected && showCheckmark) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Dedicated two-line network endpoint row (IPv4, IPv6, URL) with full non-truncating value
 * and an independent 48dp copy hit-target. Never cram long endpoints into [SurgeListRow.value].
 */
@Composable
fun SurgeEndpointRow(
    title: String,
    endpoint: String,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = Color.Unspecified,
    badge: String? = null,
    badgeColor: Color = MaterialTheme.colorScheme.tertiary,
    selected: Boolean = false,
    onSelect: (() -> Unit)? = null,
    copyDescription: String = "复制地址",
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onSelect != null) {
                    Modifier.selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = onSelect,
                    )
                } else {
                    Modifier
                },
            )
            .padding(start = 16.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            SurgeRowGlyph(icon = icon, tint = tint)
            Spacer(Modifier.width(16.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!badge.isNullOrBlank()) {
                    MiniTag(text = badge, color = badgeColor)
                }
            }
            Text(
                text = endpoint,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        if (selected) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "当前配置地址",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(19.dp),
            )
        }
        IconButton(onClick = onCopy) {
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = copyDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/** One of the filters above a list; the chosen one is filled with ink. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SurgeFilterPill(
    text: String,
    selected: Boolean,
    excluded: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    excludeActionLabel: String? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        when {
            excluded -> MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
            selected -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        label = "filterPillBg",
    )
    val fg by animateColorAsState(
        when {
            excluded -> MaterialTheme.colorScheme.error
            selected -> MaterialTheme.colorScheme.onPrimary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "filterPillFg",
    )
    val touchModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = interaction,
            indication = null,
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick,
        )
    } else {
        Modifier.selectable(
            selected = selected,
            interactionSource = interaction,
            indication = null,
            role = Role.RadioButton,
            onClick = onClick,
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        // The capsule is 34 dp high, the area that reacts to touch 48 dp.
        modifier = Modifier
            .pressScale(interaction, pressedScale = SurgeInteraction.ScalePill)
            .semantics {
                when {
                    excluded -> stateDescription = "已排除"
                    selected -> stateDescription = "已选中"
                }
                if (onLongClick != null) {
                    customActions = listOf(
                        CustomAccessibilityAction(
                            label = excludeActionLabel ?: if (excluded) "取消排除" else "排除",
                        ) {
                            onLongClick()
                            true
                        },
                    )
                }
            }
            .then(touchModifier)
            .padding(vertical = 7.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(34.dp)
                .clip(CircleShape)
                .background(bg)
                .padding(horizontal = 14.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                textDecoration = if (excluded) androidx.compose.ui.text.style.TextDecoration.LineThrough else null,
                maxLines = 1,
            )
        }
    }
}

/** [onCard] for a field that lies on a card: only one on the canvas or on a sheet floats. */
@Composable
fun SurgeSearchBar(
    query: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    onCard: Boolean = false,
    onChange: (String) -> Unit,
) {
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
                    .then(if (onCard) Modifier else Modifier.surgeFloat(ConcordShapes.tile))
                    .clip(ConcordShapes.tile)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(start = 14.dp),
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

/**
 * In-place container morph of a card (see `DESIGN.md` §4):
 * - Expands directly in-place at the tapped card's vertical row (clamped smoothly to viewport
 *   insets only when content exceeds the space below) and spans the grid's full horizontal width.
 * - Uses a single unified surface background across both collapsed & expanded states.
 * - Reads animation state strictly in layout/draw phases (zero per-frame recomposition!) and
 *   cross-fades a pixel-identical [collapsedContent] layer with a fixed-size [expandedContent]
 *   layer inside the animated clip bounds so collapse hands off seamlessly with zero flicker.
 */
/**
 * Computes the vertical clip range `[top, bottom]` (in overlay viewport pixels) for the morphing
 * card so that a partially scrolled-off origin card remains clipped to its scroll container at
 * `progress == 0` (never bleeding over headers or segmented controls) and smoothly opens to the
 * full overlay viewport as it expands.
 */
internal fun computeExpandableOverlayVerticalClip(
    originClipBounds: SurgeCardBounds?,
    viewportHeight: Float,
    progress: Float,
): Pair<Float, Float>? {
    val clip = originClipBounds ?: return null
    val safeHeight = viewportHeight.coerceAtLeast(0f)
    val p = progress.coerceIn(0f, 1f)
    val openFraction = (p / 0.35f).coerceIn(0f, 1f)
    val clipTop = lerpFloat(clip.top.coerceIn(0f, safeHeight), 0f, openFraction)
    val clipBottom = lerpFloat(clip.bottom.coerceIn(clipTop, safeHeight), safeHeight, openFraction)
    return clipTop to clipBottom
}

/**
 * Returns `null` when [originBounds] has no vertical overlap with [originClipBounds] (e.g. a stale
 * off-screen card), so the overlay falls back to safe viewport-anchored bounds.
 */
internal fun sanitizeOriginBounds(
    originBounds: SurgeCardBounds?,
    originClipBounds: SurgeCardBounds?,
): SurgeCardBounds? {
    val origin = originBounds ?: return null
    if (origin.width <= 0f || origin.height <= 0f) return null
    val clip = originClipBounds ?: return origin
    return if (origin.bottom <= clip.top || origin.top >= clip.bottom) null else origin
}

@Composable
fun SurgeExpandableCardOverlay(
    originBounds: SurgeCardBounds?,
    expanded: Boolean,
    desiredExpandedHeight: Dp,
    onDismissRequest: () -> Unit,
    onCollapsed: () -> Unit,
    cardBackground: Modifier,
    originClipBounds: SurgeCardBounds? = null,
    collapsedCorner: Dp = SurgeRadius.policyCard,
    expandedCorner: Dp = SurgeRadius.card,
    horizontalMargin: Dp = 16.dp,
    collapsedContent: @Composable () -> Unit,
    expandedContent: @Composable (dragModifier: Modifier, onDismiss: () -> Unit) -> Unit,
) {
    val dark = isDark
    val progress = remember { Animatable(0f) }
    val dragOffsetY = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    BackHandler(enabled = expanded) {
        onDismissRequest()
    }

    LaunchedEffect(expanded) {
        if (expanded) {
            coroutineScope {
                launch { dragOffsetY.animateTo(0f, SurgeMotion.tactileSpring()) }
                launch { progress.animateTo(1f, SurgeMotion.ContainerMorphSpring) }
            }
        } else {
            // Wait for BOTH progress and dragOffsetY to finish settling at 0 before unmounting,
            // using critically-damped spring with tight threshold so handoff to the grid card is exact.
            coroutineScope {
                launch { dragOffsetY.animateTo(0f, SurgeMotion.ContainerCollapseSpring) }
                launch { progress.animateTo(0f, SurgeMotion.ContainerCollapseSpring) }
            }
            onCollapsed()
        }
    }

    val bottomClearanceDp = ListBottomPadding + 8.dp
    val maxScrimAlpha = if (dark) 0.56f else 0.32f
    val restingShadowPx = with(density) { SurgeElevation.card.toPx() }
    val maxShadowPx = with(density) { 20.dp.toPx() }
    val shadowTint = MaterialTheme.extraColors.cardShadow
    val scrimOverhang = WindowInsets.statusBars.getTop(density).toFloat()
    val dismissThresholdPx = with(density) { 96.dp.toPx() }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportW = with(density) { maxWidth.toPx() }
        val viewportH = with(density) { maxHeight.toPx() }
        val marginX = with(density) { horizontalMargin.toPx() }
        val topClearance = with(density) { 12.dp.toPx() }
        val bottomClearance = with(density) { bottomClearanceDp.toPx() }
        val usableH = (viewportH - topClearance - bottomClearance).coerceAtLeast(with(density) { 200.dp.toPx() })

        val targetW = (viewportW - marginX * 2f).coerceAtLeast(200f)
        val desiredH = with(density) { desiredExpandedHeight.toPx() }
        val fallbackOriginH = with(density) { 104.dp.toPx() }
        val origin = sanitizeOriginBounds(originBounds, originClipBounds) ?: SurgeCardBounds(
            left = marginX,
            top = topClearance + (usableH * 0.14f),
            width = ((targetW - with(density) { 14.dp.toPx() }) / 2f).coerceAtLeast(120f),
            height = fallbackOriginH,
        )

        val targetH = desiredH.coerceIn(
            origin.height.coerceAtMost(usableH),
            usableH,
        )
        val targetLeft = marginX
        // Anchor directly at the tapped card's row; slide upward smoothly only if needed to clear bottom bar.
        val maxTop = (viewportH - bottomClearance - targetH).coerceAtLeast(topClearance)
        val targetTop = origin.top.coerceIn(topClearance, maxTop)

        // Dimming scrim (draw-phase alpha -> zero recomposition per frame)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val p = progress.value.coerceIn(0f, 1f)
                    val dragProgress = (dragOffsetY.value / (targetH * 0.55f)).coerceIn(0f, 1f)
                    val scrimAlpha = (maxScrimAlpha * p * (1f - dragProgress * 0.65f)).coerceIn(0f, maxScrimAlpha)
                    if (scrimAlpha > 0.001f) {
                        // The page starts below the status bar; the dimming must not.
                        drawRect(
                            color = Color.Black.copy(alpha = scrimAlpha),
                            topLeft = Offset(0f, -scrimOverhang),
                            size = Size(size.width, size.height + scrimOverhang),
                        )
                    }
                }
                .pointerInput(expanded) {
                    if (expanded) {
                        detectTapGestures { onDismissRequest() }
                    }
                },
        )

        val velocityTracker = remember { VelocityTracker() }
        var currentDrag by remember { mutableFloatStateOf(0f) }
        val headerDragModifier = Modifier.pointerInput(expanded) {
            if (!expanded) return@pointerInput
            detectVerticalDragGestures(
                onDragStart = {
                    velocityTracker.resetTracking()
                    currentDrag = dragOffsetY.value
                },
                onVerticalDrag = { change, dragAmount ->
                    change.consume()
                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                    val next = currentDrag + dragAmount
                    // Rubber-band upward drag; track downward drag 1:1
                    currentDrag = if (next < 0f) next * 0.22f else next
                    scope.launch { dragOffsetY.snapTo(currentDrag) }
                },
                onDragEnd = {
                    val velY = velocityTracker.calculateVelocity().y
                    val projected = dragOffsetY.value + SurgeMotion.projectDrag(velY)
                    if (projected > dismissThresholdPx || velY > 900f) {
                        onDismissRequest()
                    } else {
                        scope.launch {
                            dragOffsetY.animateTo(0f, SurgeMotion.tactileSpring())
                        }
                    }
                },
                onDragCancel = {
                    currentDrag = 0f
                    scope.launch { dragOffsetY.animateTo(0f, SurgeMotion.tactileSpring()) }
                },
            )
        }

        val originWInt = origin.width.roundToInt().coerceAtLeast(1)
        val originHInt = origin.height.roundToInt().coerceAtLeast(1)
        val targetWInt = targetW.roundToInt().coerceAtLeast(1)
        val targetHInt = targetH.roundToInt().coerceAtLeast(1)

        // Clip the morphing card to the scroll container's viewport near p = 0 so a partially
        // scrolled-off card never bleeds above the grid over headers or segmented controls. At p = 0
        // this is the very rect the grid clips its slots to (clipToBounds, full width), so the resting
        // shadow is cut exactly where the slot's was; it opens to the whole viewport by p = 0.35.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    val clipRange = computeExpandableOverlayVerticalClip(
                        originClipBounds = originClipBounds,
                        viewportHeight = viewportH,
                        progress = progress.value,
                    )
                    if (clipRange != null) {
                        clipRect(
                            left = 0f,
                            top = clipRange.first,
                            right = size.width,
                            bottom = clipRange.second,
                        ) {
                            this@drawWithContent.drawContent()
                        }
                    } else {
                        drawContent()
                    }
                },
        ) {
            // Single unified morphing card surface: offset + fixed integer-pixel bounds + GPU clip/shadow.
            Box(
                modifier = Modifier
                    .offset {
                        val p = progress.value.coerceIn(0f, 1f)
                        IntOffset(
                            lerpFloat(origin.left, targetLeft, p).roundToInt(),
                            (lerpFloat(origin.top, targetTop, p) + dragOffsetY.value).roundToInt(),
                        )
                    }
                .layout { measurable, _ ->
                    val p = progress.value.coerceIn(0f, 1f)
                    val curW = lerpFloat(origin.width, targetW, p).roundToInt().coerceAtLeast(1)
                    val curH = lerpFloat(origin.height, targetH, p).roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(curW, curH))
                    layout(curW, curH) { placeable.place(0, 0) }
                }
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    val corner = lerp(collapsedCorner, expandedCorner, p)
                    shape = RoundedCornerShape(corner)
                    clip = true
                    // The slot hides itself (and its shadow) and hands over its pixels on one frame, so at
                    // p = 0 this must be the resting card's own shadow; it rises from there as the card lifts.
                    shadowElevation = lerpFloat(restingShadowPx, maxShadowPx, p)
                    ambientShadowColor = shadowTint
                    spotShadowColor = shadowTint
                }
                .then(cardBackground)
                // Consume unconsumed taps on dead space inside the card so they don't hit the scrim
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            // Layer 1: Pixel-identical collapsed card content pinned at origin size (fades out on expand, back in on collapse)
            Box(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(Constraints.fixed(originWInt, originHInt))
                        layout(
                            constraints.constrainWidth(originWInt),
                            constraints.constrainHeight(originHInt),
                        ) {
                            placeable.place(0, 0)
                        }
                    }
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        // Reaches full 1.0f slightly before p = 0 so final settle has zero alpha delta.
                        alpha = (1f - ((p - 0.04f) / 0.32f)).coerceIn(0f, 1f)
                    },
            ) {
                collapsedContent()
            }

            // Layer 2: Expanded card content measured ONCE at full target size (never reflows mid-morph!)
            Box(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(Constraints.fixed(targetWInt, targetHInt))
                        layout(
                            constraints.constrainWidth(targetWInt),
                            constraints.constrainHeight(targetHInt),
                        ) {
                            placeable.place(0, 0)
                        }
                    }
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        alpha = ((p - 0.14f) / 0.56f).coerceIn(0f, 1f)
                    },
            ) {
                expandedContent(headerDragModifier, onDismissRequest)
            }
        }
        }
    }
}

// ---- Forms ----

/**
 * Scaffold of the form pages: close (or back when [isSubPage]) on the left, a centred title, and on
 * the right optional actions plus an ink-filled tick that confirms.
 */
@Composable
fun SurgeModalFormPage(
    title: String,
    onDismiss: () -> Unit,
    isSubPage: Boolean = false,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    confirmBusy: Boolean = false,
    extraActions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val canvas = MaterialTheme.colorScheme.background
    val bars = WindowInsets.systemBars.asPaddingValues()
    val contentPadding = PaddingValues(
        start = 16.dp,
        end = 16.dp,
        top = bars.calculateTopPadding() + 68.dp,
        bottom = bars.calculateBottomPadding() + 36.dp,
    )

    Box(modifier = Modifier.fillMaxSize().background(canvas)) {
        content(contentPadding)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .surgeHeaderScrim()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            SurgeCircleButton(
                icon = if (isSubPage) Icons.Rounded.ChevronLeft else Icons.Rounded.Close,
                contentDescription = if (isSubPage) "返回" else "关闭",
                iconSize = if (isSubPage) 28.dp else 24.dp,
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.CenterStart),
            )

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 76.dp)
                    .semantics { heading() },
            )

            Row(
                modifier = Modifier.align(Alignment.CenterEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                extraActions()
                if (onConfirm != null) {
                    if (confirmBusy) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                            )
                        }
                    } else {
                        SurgeCircleButton(
                            icon = Icons.Rounded.Check,
                            contentDescription = "完成",
                            isPrimary = true,
                            enabled = confirmEnabled,
                            onClick = onConfirm,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Borderless inline key-value input row inside an inset-grouped card:
 * label on the left, right-aligned borderless text input on the right, tapping anywhere focuses input.
 */
@Composable
fun SurgeFormTextRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "可选",
    subtitle: String? = null,
    monospace: Boolean = false,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val focusRequester = remember { FocusRequester() }
    val baseStyle = MaterialTheme.typography.bodyLarge.copy(
        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        fontFamily = if (monospace) FontFamily.Monospace else SurgeSans,
        textAlign = TextAlign.End,
    )
    val placeholderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
            ) { focusRequester.requestFocus() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.padding(end = 14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            textStyle = baseStyle,
            keyboardOptions = keyboardOptions,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester),
            decorationBox = { inner ->
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = baseStyle.copy(color = placeholderColor),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

/** Borderless multi-line monospace input tucked directly inside an inset-grouped card (YAML / composite rules). */
@Composable
fun SurgeFormMultilineRow(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    minLines: Int = 4,
    maxLines: Int = 20,
    enabled: Boolean = true,
) {
    val style = MaterialTheme.typography.bodyMedium.copy(
        color = MaterialTheme.colorScheme.onSurface,
        fontFamily = FontFamily.Monospace,
        lineHeight = 20.sp,
    )
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = false,
        minLines = minLines,
        maxLines = maxLines,
        textStyle = style,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth()) {
                if (value.isEmpty() && placeholder.isNotEmpty()) {
                    Text(
                        text = placeholder,
                        style = style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f)),
                    )
                }
                inner()
            }
        },
    )
}

/** Drill-down navigation row inside a form (`代理类型  HTTP >`, `规则类型  DOMAIN-SUFFIX >`, `高级 >`). */
@Composable
fun SurgeFormNavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String = "",
    valueColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    valueDotColor: Color? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (valueDotColor != null) {
                    Box(Modifier.size(7.dp).background(valueDotColor, CircleShape))
                }
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyLarge,
                    color = valueColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        SurgeChevron()
    }
}

/** Inline menu picker row (`混合网络  自动 ↕`, `组类型  手动选择 ↕`). */
@Composable
fun <T> SurgeFormPickerRow(
    title: String,
    selected: T,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled) { open = true }
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = optionLabel(selected),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.Rounded.UnfoldMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.size(17.dp),
                )
            }
            ConcordMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { opt ->
                    val chosen = opt == selected
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = optionLabel(opt),
                                fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        trailingIcon = if (chosen) {
                            {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            open = false
                            if (!chosen) {
                                haptics.tick()
                                onSelect(opt)
                            }
                        },
                    )
                }
            }
        }
    }
}

/** Toggle row inside a form card (`不提示错误`, `UDP 转发`, `包含所有代理策略`). */
@Composable
fun SurgeFormSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        SurgeSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Action row inside a form card (`从分享链接导入`, `+ 添加策略…`). */
@Composable
fun SurgeFormActionRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    plusBadgeColor: Color? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (plusBadgeColor != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(22.dp)
                    .background(plusBadgeColor, CircleShape),
            ) {
                Icon(
                    Icons.Rounded.Add,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(15.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = color,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** Selection row inside drill-down pickers (`代理类型`, `规则类型`, `目标策略`). */
@Composable
fun SurgeFormCheckRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingDotColor: Color? = null,
    trailingBadge: String? = null,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .selectable(selected = selected, role = Role.RadioButton) {
                haptics.tick()
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingDotColor != null) {
            Box(Modifier.size(8.dp).background(leadingDotColor, CircleShape))
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!trailingBadge.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = trailingBadge,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "已选中",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
