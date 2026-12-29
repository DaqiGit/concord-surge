package io.concordsurge.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The Surge look of the dashboard, the requests, the DNS records and the pages behind the menus:
 * borderless cards with wide corners on a black (or cool grey) canvas.
 */

/** Room for the floating bar below the last item of a tab. */
val SurgeTabBottomPadding = 112.dp

private val CardCorner = 20.dp
private val CardShape = RoundedCornerShape(CardCorner)

/** For whatever lies on a card. */
val SurgeInsetShape = RoundedCornerShape(12.dp)

/** Where the text of a row with a badge starts, and with it the line below the row. */
private val BadgeTextIndent = 58.dp

/** Backgrounds of badges, the same in both themes. */
object SurgeTints {
    val Blue = Color(0xFF0A84FF)
    val Green = Color(0xFF34C759)
    val Orange = Color(0xFFFF9500)
    val Red = Color(0xFFFF453A)
    val Purple = Color(0xFFAF52DE)
    val Pink = Color(0xFFE8468F)
    val Teal = Color(0xFF26A9C2)
    val Indigo = Color(0xFF5E5CE6)
    val Gray = Color(0xFF7C7C82)
}

// ---- Theme and pages ----

private fun ColorScheme.toSurge(dark: Boolean): ColorScheme = if (dark) {
    copy(
        primary = Color(0xFF0A84FF),
        onPrimary = Color.White,
        secondary = Color(0xFF34C759),
        onSecondary = Color(0xFF00210B),
        // Tonal buttons. Close to surfaceContainerHigh but not equal: Material looks content colours
        // up by value and would write blue on every tile.
        secondaryContainer = Color(0xFF2C2C2F),
        onSecondaryContainer = Color(0xFF409CFF),
        tertiary = Color(0xFFFF9F0A),
        background = Color.Black,
        onBackground = Color.White,
        surface = Color.Black,
        onSurface = Color.White,
        surfaceVariant = Color(0xFF242426),
        onSurfaceVariant = Color(0xFF98989F),
        surfaceContainer = Color(0xFF1C1C1E),
        surfaceContainerHigh = Color(0xFF2C2C2E),
        surfaceContainerHighest = Color(0xFF3A3A3C),
        outline = Color(0xFF636366),
        outlineVariant = Color(0xFF38383A),
        error = Color(0xFFFF453A),
    )
} else {
    // Text in the bright iOS colours is hard to read on white, so these are their darker variants.
    copy(
        primary = Color(0xFF006FDB),
        onPrimary = Color.White,
        secondary = Color(0xFF1F7F37),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE9E9EF),
        onSecondaryContainer = Color(0xFF0062C4),
        tertiary = Color(0xFFA65300),
        background = Color(0xFFF2F2F7),
        onBackground = Color(0xFF1C1C1E),
        surface = Color(0xFFF2F2F7),
        onSurface = Color(0xFF1C1C1E),
        surfaceVariant = Color(0xFFE8E8ED),
        onSurfaceVariant = Color(0xFF66666B),
        surfaceContainer = Color.White,
        surfaceContainerHigh = Color(0xFFF2F2F6),
        surfaceContainerHighest = Color(0xFFE5E5EB),
        outline = Color(0xFF8E8E93),
        outlineVariant = Color(0xFFE5E5EA),
        error = Color(0xFFD70015),
    )
}

/** The theme of the app decides, which may differ from the one of the system. */
private val isDark: Boolean
    @Composable get() = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** Puts the Surge colours in the Material roles, so that shared components on a page follow them. */
@Composable
fun SurgeKitTheme(content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val dark = isDark
    val colors = remember(base, dark) { base.toSurge(dark) }
    MaterialTheme(colorScheme = colors, shapes = MaterialTheme.shapes, typography = MaterialTheme.typography) {
        CompositionLocalProvider(LocalContentColor provides colors.onBackground, content = content)
    }
}

/** A page inside the tabs. The space of the status bar is up to whoever shows the tabs. */
@Composable
fun SurgeTabPage(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) = SurgeKitTheme {
    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), content = content)
}

/** A page on top of the tabs, with a way back. */
@Composable
fun SurgeSecondaryPage(
    title: String,
    onBack: () -> Unit,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) = SurgeKitTheme {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            SurgePageHeader(title, Modifier.statusBarsPadding(), onBack = onBack, subtitle = subtitle, actions = actions)
        },
        bottomBar = bottomBar,
        content = content,
    )
}

/** Large on a tab. With [onBack] it is one line next to the round back button. */
@Composable
fun SurgePageHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(start = if (onBack == null) 20.dp else 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            SurgeCircleActionButton(Icons.AutoMirrored.Outlined.ArrowBack, "返回", onBack)
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = if (onBack == null) {
                    MaterialTheme.typography.headlineLarge.copy(fontSize = 32.sp, lineHeight = 40.sp)
                } else {
                    MaterialTheme.typography.titleLarge
                },
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        actions()
    }
}

/** A bar for the action of a page, with the corners of a card. */
@Composable
fun SurgeBottomBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Surface(
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    shape = RoundedCornerShape(topStart = CardCorner, topEnd = CardCorner),
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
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
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .then(
                    if (glow == null) {
                        Modifier
                    } else {
                        Modifier.background(Brush.linearGradient(listOf(glow.copy(alpha = 0.20f), glow.copy(alpha = 0.03f))))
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
    thickness = 0.5.dp,
    color = MaterialTheme.colorScheme.outlineVariant,
)

// ---- Rows ----

@Composable
fun SurgeRowBadgeIcon(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 30.dp) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.27f))
            .background(Brush.linearGradient(listOf(lerp(tint, Color.Black, 0.14f), lerp(tint, Color.White, 0.10f)))),
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.62f))
    }
}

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
            .heightIn(min = 54.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            SurgeRowBadgeIcon(icon, tint)
            Spacer(Modifier.width(12.dp))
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
            Spacer(Modifier.width(4.dp))
            SurgeChevron()
        }
    }
}

@Composable
fun SurgeChevron(modifier: Modifier = Modifier) = Icon(
    Icons.Outlined.ChevronRight,
    contentDescription = null,
    tint = MaterialTheme.colorScheme.outline,
    modifier = modifier.size(20.dp),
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

/** [label] names the switch for screen readers. */
@Composable
fun SurgeIosSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String? = null,
) {
    val track by animateColorAsState(
        when {
            checked -> SurgeTints.Green
            isDark -> Color(0xFF59595E)
            else -> Color(0xFFD5D5DA)
        },
        label = "track",
    )
    val shift by animateDpAsState(if (checked) 22.dp else 2.dp, label = "thumb")
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
            .minimumInteractiveComponentSize()
            .alpha(if (enabled) 1f else 0.45f)
            .size(width = 51.dp, height = 31.dp)
            .clip(CircleShape)
            .background(track),
    ) {
        Box(Modifier.offset(x = shift).size(27.dp).background(Color.White, CircleShape))
    }
}

@Composable
fun SurgeCircleActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.06f),
        modifier = modifier.alpha(if (enabled) 1f else 0.4f),
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(22.dp))
        }
    }
}

/** A capsule in a shade of [tint], or full of it when [filled]. */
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
    val content = if (filled) MaterialTheme.colorScheme.onPrimary else tint
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (filled) tint else tint.copy(alpha = 0.15f),
        contentColor = content,
        modifier = modifier.alpha(if (enabled) 1f else 0.4f),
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

/** The track is translucent, so that it shows on the canvas as well as on a card. */
@Composable
fun <T> SurgePillSegments(
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    val dark = isDark
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clip(CircleShape)
            .background(Color(0xFF767680).copy(alpha = if (dark) 0.28f else 0.14f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { option ->
            val chosen = option == selected
            val thumb = if (dark) Color(0xFF5B5B60) else Color.White
            val background by animateColorAsState(if (chosen) thumb else thumb.copy(alpha = 0f), label = "segment")
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(background)
                    .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton) { if (!chosen) onSelect(option) }
                    .padding(horizontal = 6.dp),
            ) {
                Text(
                    text = label(option),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** One of the filters above a list; only the chosen one has a background. */
@Composable
fun SurgeFilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        // The capsule is 34 dp high, the area that reacts to touch 46 dp.
        modifier = Modifier
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(34.dp)
                .clip(CircleShape)
                .background(
                    when {
                        !selected -> Color.Transparent
                        isDark -> MaterialTheme.colorScheme.surfaceContainerHigh
                        else -> MaterialTheme.colorScheme.surfaceContainer
                    },
                )
                .padding(horizontal = 13.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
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
