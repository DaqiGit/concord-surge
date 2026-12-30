package io.concordsurge.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import io.concordsurge.shared.model.SubscriptionUsage
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.theme.SurgeRadius
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgePressScale

/** Room the floating tab bar needs below the last item of a tab, without the system's own bar. */
val SurgeBottomBarPadding = 100.dp

/** Set by the shell of the tabs, whose pages scroll on behind the floating bar. */
val LocalListBottomPadding = staticCompositionLocalOf { 28.dp }

/** Space below the last item of a page. */
val ListBottomPadding: Dp
    @Composable @ReadOnlyComposable get() = LocalListBottomPadding.current

/** Tactile Apple-style scale feedback on pointer-down (delegates to [surgePressScale]). */
@Composable
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = SurgeInteraction.ScaleCard,
): Modifier = surgePressScale(interactionSource, pressedScale)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailTopBar(
    title: String,
    onBack: () -> Unit,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = {
            Column {
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        },
        navigationIcon = {
            SurgeCircleButton(
                icon = Icons.Rounded.ChevronLeft,
                contentDescription = "返回",
                onClick = onBack,
                iconSize = 24.dp,
                modifier = Modifier.padding(start = 8.dp, end = 4.dp),
            )
        },
        actions = actions,
    )
}

// ---- Cards ----

/** Every card of the app. [accent] marks the selected one of several. */
@Composable
fun ConcordCard(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        shape = ConcordShapes.card,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        border = accent?.let { BorderStroke(1.5.dp, it) } ?: surgeCardRim(),
        // Clipped first, so that the ripple keeps to the corners.
        modifier = modifier.fillMaxWidth().clip(ConcordShapes.card)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        content = content,
    )
}

/** A title above a card. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 16.dp, bottom = 8.dp),
    )
}

/** A title inside a card. */
@Composable
fun CardTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = modifier)
}

@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier) {
        if (title != null) SectionTitle(title)
        ConcordCard(content = content)
    }
}

@Composable
fun ThinDivider(modifier: Modifier = Modifier) = HorizontalDivider(
    modifier = modifier,
    thickness = surgeSeparatorThickness(),
    color = MaterialTheme.extraColors.separator,
)

@Composable
fun MiniTag(text: String, color: Color, modifier: Modifier = Modifier) {
    Surface(shape = ConcordShapes.tag, color = color.copy(alpha = 0.12f), modifier = modifier) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

// ---- Choices ----

@Composable
fun OptionRow(
    title: String,
    summary: String,
    selected: Boolean,
    enabled: Boolean,
    trailing: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) { if (!selected) onClick() }
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = trailing,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A switch between a few choices of equal weight. */
@Composable
fun <T> SegmentedControl(
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ConcordShapes.chip)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { option ->
            val chosen = option == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(ConcordShapes.chip)
                    .background(if (chosen) MaterialTheme.extraColors.segmentThumb else Color.Transparent)
                    .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton) {
                        if (!chosen) onSelect(option)
                    }
                    .padding(horizontal = 4.dp),
            ) {
                Text(
                    text = label(option),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                    color = when {
                        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f)
                        chosen -> MaterialTheme.colorScheme.onSurface
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Narrower than Material's chip, so that a whole filter row fits on a phone. */
@Composable
fun ConcordChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "chipBg",
    )
    val fg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "chipFg",
    )
    Box(
        contentAlignment = Alignment.Center,
        // The chip is 32 dp high, the area that reacts to touch 44 dp.
        modifier = modifier
            .pressScale(interaction, pressedScale = 0.95f)
            .clip(ConcordShapes.chip)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.Checkbox,
                onClick = onClick,
            )
            .padding(vertical = 6.dp),
    ) {
        Surface(
            shape = ConcordShapes.chip,
            color = bg,
            contentColor = fg,
            border = if (selected) {
                BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.48f))
            } else {
                null
            },
        ) {
            Box(Modifier.height(32.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Scrolls sideways when it has to, with the same margin at both ends. */
@Composable
fun ChipRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

// ---- Search ----

@Composable
fun SearchField(query: String, placeholder: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface)
    BasicTextField(
        value = query,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { field ->
            Surface(
                shape = ConcordShapes.tile,
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Row(
                    modifier = Modifier.height(46.dp).padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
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
                                Icons.Outlined.Clear,
                                contentDescription = "清除搜索",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        },
    )
}

// ---- States ----

/**
 * For a list with the newest item on top. A keyed list holds on to the item it shows first, so new
 * ones would pile up out of sight above it; this follows them as long as the reader is at the top.
 */
@Composable
fun rememberNewestFirstListState(newestKey: Any?): LazyListState {
    val listState = rememberLazyListState()
    val shown = remember { arrayOf(newestKey) }
    // Runs after the new items are composed and before they are measured.
    SideEffect {
        if (shown[0] == newestKey) return@SideEffect
        shown[0] = newestKey
        if (listState.firstVisibleItemIndex == 0 && !listState.isScrollInProgress) listState.requestScrollToItem(0)
    }
    return listState
}

@Composable
fun EmptyState(
    title: String,
    summary: String = "",
    loading: Boolean = false,
    icon: ImageVector? = null,
    action: (@Composable () -> Unit)? = null,
) {
    // Centred in what the floating bar leaves free.
    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = ListBottomPadding), contentAlignment = Alignment.Center) {
        // Little is left of the screen above an open keyboard.
        val compact = maxHeight < 260.dp
        Column(
            modifier = Modifier.padding(horizontal = 32.dp, vertical = if (compact) 8.dp else 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                Spacer(Modifier.height(16.dp))
            } else if (icon != null && !compact) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.height(14.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            if (summary.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (action != null) {
                Spacer(Modifier.height(16.dp))
                action()
            }
        }
    }
}

/** A plain bar: Material's own draws a dot at the far end even at 0 %. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageBar(fraction: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    LinearProgressIndicator(
        progress = { fraction.coerceIn(0f, 1f) },
        color = color,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        gapSize = 0.dp,
        drawStopIndicator = {},
        modifier = modifier.fillMaxWidth().height(5.dp).clip(ConcordShapes.tag),
    )
}

/** Traffic of a subscription with a bar when its size is known, and the day it ends. */
@Composable
fun SubscriptionUsageView(usage: SubscriptionUsage, modifier: Modifier = Modifier) {
    val text = Formatters.formatUsage(usage) ?: return
    val total = usage.total?.takeIf { it > 0 }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (total != null && (usage.upload != null || usage.download != null)) {
            val fraction = usage.used.toFloat() / total
            UsageBar(
                fraction = fraction,
                color = when {
                    fraction >= 0.95f -> MaterialTheme.colorScheme.error
                    fraction >= 0.8f -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.primary
                },
            )
        }
        val expired = usage.expireAtSec?.let { it * 1000 < System.currentTimeMillis() } == true
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (expired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun MonoText(text: String, modifier: Modifier = Modifier, color: Color = LocalContentColor.current, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

// ---- Messages, dialogs and sheets ----

/** Dialogs and sheets are windows of their own above the snackbar, so they show it themselves. */
val LocalMessages = staticCompositionLocalOf { SnackbarHostState() }

@Composable
fun ConcordSnackbarHost(modifier: Modifier = Modifier) {
    SnackbarHost(LocalMessages.current, modifier) { data ->
        Snackbar(
            snackbarData = data,
            shape = ConcordShapes.tile,
            containerColor = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        )
    }
}

@Composable
private fun InlineMessage() {
    val data = LocalMessages.current.currentSnackbarData ?: return
    Surface(
        shape = ConcordShapes.tile,
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    ) {
        Text(
            text = data.visuals.message,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/** Clean iOS inset-filled text field for dialogs & forms (replaces boxy Material OutlinedTextField). */
@Composable
fun SurgeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    supportingText: String? = null,
    isError: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    monospace: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val borderColor by animateColorAsState(
        when {
            isError -> MaterialTheme.colorScheme.error
            focused -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.extraColors.cardBorder
        },
        label = "fieldBorder",
    )
    val textStyle = (if (monospace) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium).copy(
        fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            textStyle = textStyle,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = keyboardOptions,
            visualTransformation = visualTransformation,
            interactionSource = interaction,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { field ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (singleLine) 44.dp else 96.dp)
                        .clip(ConcordShapes.tile)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(BorderStroke(if (focused || isError) 1.25.dp else 0.75.dp, borderColor), ConcordShapes.tile)
                        .padding(
                            start = 13.dp,
                            end = if (singleLine && value.isNotEmpty()) 4.dp else 13.dp,
                            top = if (singleLine) 0.dp else 10.dp,
                            bottom = if (singleLine) 0.dp else 10.dp,
                        ),
                    verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                text = placeholder,
                                style = textStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                maxLines = if (singleLine) 1 else 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        field()
                    }
                    if (singleLine && value.isNotEmpty()) {
                        IconButton(
                            onClick = { onValueChange("") },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Cancel,
                                contentDescription = "清除",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            },
        )
        if (!supportingText.isNullOrBlank()) {
            Text(
                text = supportingText,
                style = MaterialTheme.typography.labelSmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

/** [scroll] is for plain content; a dialog with a list of its own has to turn it off. */
@Composable
fun ConcordDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    dismissOnClickOutside: Boolean = true,
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = dismissOnClickOutside),
        shape = RoundedCornerShape(26.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
                InlineMessage()
            }
        },
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}

/** Asks before something that cannot be undone. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    dismiss: String = "取消",
    destructive: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    ConcordDialog(
        title = title,
        onDismiss = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) {
                Text(confirm, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
    ) { Text(text, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
fun DiscardChangesDialog(onDismiss: () -> Unit, onDiscard: () -> Unit) = ConfirmDialog(
    title = "放弃未保存的修改？",
    text = "离开后，这次修改的内容不会保留。",
    confirm = "放弃",
    dismiss = "继续编辑",
    onDismiss = onDismiss,
    onConfirm = onDiscard,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConcordSheet(
    title: String,
    onDismiss: () -> Unit,
    skipPartiallyExpanded: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.extraColors.sheetBackground,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.48f)),
            )
        },
    ) {
        SheetSystemBars()
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leading != null) {
                    leading()
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
            }
            // Above the content: the end of a long sheet is below the edge of the screen.
            Box(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp)) { InlineMessage() }
            content()
        }
    }
}

/** Menus open above cards, whose colour Material would give them as well. */
@Composable
fun ConcordMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) = DropdownMenu(
    expanded = expanded,
    onDismissRequest = onDismissRequest,
    shape = RoundedCornerShape(20.dp),
    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    shadowElevation = 12.dp,
    border = BorderStroke(0.5.dp, MaterialTheme.extraColors.cardBorder),
    content = content,
)

/** The window of a sheet takes its bars from the system's theme, which the app's may differ from. */
@Suppress("DEPRECATION")
@Composable
private fun SheetSystemBars() {
    val view = LocalView.current
    val lightSheet = MaterialTheme.extraColors.sheetBackground.luminance() > 0.5f
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, view).run {
            // The scrim behind the status bar is dark in both themes.
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = lightSheet
        }
    }
}

/**
 * One choice of an action sheet. Two-line creation choices (with a [summary]) keep the neutral 34 dp
 * container; single-line quick actions use a bare 22 dp glyph. Override with [useContainer].
 */
@Composable
fun SheetRow(
    icon: ImageVector,
    title: String,
    summary: String,
    iconColor: Color = Color.Unspecified,
    destructive: Boolean = false,
    showChevron: Boolean = true,
    useContainer: Boolean = summary.isNotBlank(),
    onClick: () -> Unit,
) {
    val tint = if (destructive) MaterialTheme.colorScheme.error else iconColor
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp)
            .clip(ConcordShapes.compact)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(surgeCardRim(), ConcordShapes.compact)
            .clickable(onClick = onClick)
            .heightIn(min = if (useContainer) 64.dp else 52.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (useContainer) SurgeIconTile(icon = icon, color = tint) else SurgeRowGlyph(icon = icon, tint = tint)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            if (summary.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (showChevron) {
            Spacer(Modifier.width(8.dp))
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline.copy(alpha = SurgeAlpha.Disabled),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

// ---- Surge style: large titles, grouped lists and glass ----

/** The title of a tab, with generous iOS 26 top breathing room. */
@Composable
fun SurgeLargeHeader(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        actions()
    }
}

@Composable
private fun glassFill(): Brush = MaterialTheme.extraColors.run { Brush.verticalGradient(listOf(glassTop, glassBottom)) }

@Composable
private fun glassEdge(): BorderStroke =
    MaterialTheme.extraColors.run { BorderStroke(0.5.dp, Brush.verticalGradient(listOf(glassEdgeTop, glassEdgeBottom))) }

/** A crisp iOS nav-bar circular button (36 dp visual circle inside a 44 dp touch target). */
@Composable
fun SurgeCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPrimary: Boolean = false,
    enabled: Boolean = true,
    iconSize: Dp = 19.dp,
    tint: Color = if (isPrimary) Color.White else MaterialTheme.colorScheme.onSurface,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .pressScale(interaction, pressedScale = 0.90f)
            .size(36.dp)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .clip(CircleShape)
            .then(
                if (isPrimary) {
                    // Solid primaryFill, no sheen or bright rim: white glyph stays ≥ 4.5:1.
                    Modifier.background(MaterialTheme.extraColors.primaryFill)
                } else {
                    Modifier.background(glassFill()).border(glassEdge(), CircleShape)
                },
            )
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

/** Rows in one rounded container, with a title above and an explanation below it. */
@Composable
fun SurgeInsetGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier) {
        if (title != null) SectionTitle(title)
        ConcordCard(content = content)
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
    }
}

/**
 * Neutral 34 dp / 10 dp container for **entity** icons (modules, profiles, devices) and two-line
 * creation choices only (`surfaceContainerHigh` + onSurface 72% glyph). Plain rows and card headers
 * use a bare [SurgeRowGlyph]. An explicit semantic status [color] renders a 12% tinted container.
 */
@Composable
fun SurgeIconTile(
    icon: ImageVector,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
    size: Dp = SurgeIcon.container,
    shape: Shape = ConcordShapes.icon,
) {
    val hasSemanticTint = color != Color.Unspecified
    val bg = if (hasSemanticTint) color.copy(alpha = SurgeAlpha.Tint) else MaterialTheme.colorScheme.surfaceContainerHigh
    val rim = if (hasSemanticTint) color.copy(alpha = SurgeAlpha.Track) else MaterialTheme.extraColors.cardBorder
    val glyphTint = if (hasSemanticTint) color else MaterialTheme.colorScheme.onSurface.copy(alpha = SurgeAlpha.Secondary)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(bg)
            .border(BorderStroke(0.5.dp, rim), shape),
    ) {
        Icon(icon, contentDescription = null, tint = glyphTint, modifier = Modifier.size(size * 0.56f))
    }
}

/**
 * One row of a [SurgeInsetGroup]. [icon] renders as a bare 22 dp glyph (divider indent 54 dp); set
 * [iconInContainer] or pass [leading] for entity rows (indent 66 dp). The [divider] below it starts
 * where the text does; the last row goes without. [trailing] takes the place of the arrow.
 */
@Composable
fun SurgeGroupedRow(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconColor: Color = Color.Unspecified,
    iconInContainer: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    subtitle: String? = null,
    subtitleMaxLines: Int = Int.MAX_VALUE,
    value: String = "",
    enabled: Boolean = true,
    divider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val indent = when {
        leading != null || (icon != null && iconInContainer) -> SurgeIcon.containerIndent
        icon != null -> SurgeIcon.bareIndent
        else -> 16.dp
    }
    Column(modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
                .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
                .heightIn(min = 52.dp)
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(16.dp))
            } else if (icon != null) {
                if (iconInContainer) SurgeIconTile(icon, iconColor) else SurgeRowGlyph(icon, iconColor)
                Spacer(Modifier.width(16.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = subtitleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (value.isNotEmpty()) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp).widthIn(max = 160.dp),
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                trailing()
            } else if (onClick != null) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.48f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (divider) ThinDivider(Modifier.padding(start = indent, end = 16.dp))
    }
}

/** Without [onCheckedChange] it only shows the state, for a row that is itself the switch. */
@Composable
fun SurgeSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.extraColors
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val track by animateColorAsState(if (checked) colors.switchOn else colors.switchOff, label = "track")
    val thumbWidth by animateDpAsState(
        targetValue = if (pressed && enabled) 31.dp else 27.dp,
        animationSpec = SurgeMotion.tactileSpring(),
        label = "thumbWidth",
    )
    val thumbX by animateDpAsState(
        targetValue = if (checked) (49.dp - thumbWidth) else 2.dp,
        animationSpec = SurgeMotion.tactileSpring(),
        label = "thumbX",
    )
    Box(
        modifier = modifier
            .then(
                if (onCheckedChange != null) {
                    Modifier.minimumInteractiveComponentSize().toggleable(
                        value = checked,
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        role = Role.Switch,
                        onValueChange = { next ->
                            haptics.tick()
                            onCheckedChange(next)
                        },
                    )
                } else {
                    Modifier
                },
            )
            .size(width = 51.dp, height = 31.dp)
            .alpha(if (enabled) 1f else 0.48f)
            .background(track, CircleShape),
    ) {
        Box(
            Modifier
                .offset { IntOffset(thumbX.roundToPx(), 2.dp.roundToPx()) }
                .size(width = thumbWidth, height = 27.dp)
                .shadow(2.dp, CircleShape)
                .background(Color.White, CircleShape),
        )
    }
}

@Immutable
data class SurgeTab(val label: String, val icon: ImageVector)

/** Android 12+ supports hardware RenderEffect blur. */
private val CanBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Records page content into [layer] so the floating Liquid Glass tab bar can blur what scrolls behind it. */
fun Modifier.recordBackdrop(layer: GraphicsLayer): Modifier = if (!CanBlur) this else drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

/**
 * Hardware-blurred backdrop with a cached [BlurEffect] instance (zero per-frame allocations).
 */
@Composable
private fun Modifier.blurredBackdrop(backdrop: GraphicsLayer): Modifier {
    if (!CanBlur) return this
    val density = LocalDensity.current
    val blurEffect = remember(density) {
        val radius = with(density) { 22.dp.toPx() }
        BlurEffect(radius, radius, TileMode.Clamp)
    }
    val blurred = rememberGraphicsLayer()
    val canvas = MaterialTheme.colorScheme.background
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInRoot() }.drawBehind {
        blurred.renderEffect = blurEffect
        blurred.record {
            drawRect(canvas)
            translate(-origin.x, -origin.y) { drawLayer(backdrop) }
        }
        drawLayer(blurred)
    }
}

/**
 * iOS 26 Liquid Glass floating capsule tab bar:
 * real frosted backdrop blur (cached BlurEffect), crisp specular top rim,
 * pure-white unselected icons and vivid blue selected icon inside a soft glass selection pill.
 */
@Composable
fun SurgeFloatingGlassTabBar(
    tabs: List<SurgeTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdrop: GraphicsLayer? = null,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
            .padding(start = 18.dp, end = 18.dp, bottom = 10.dp)
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .height(64.dp)
            .shadow(18.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.48f), spotColor = Color.Black.copy(alpha = 0.48f))
            .clip(CircleShape)
            .then(if (backdrop != null) Modifier.blurredBackdrop(backdrop) else Modifier)
            .background(glassFill(), alpha = if (CanBlur && backdrop != null) 0.72f else 0.96f)
            .border(glassEdge(), CircleShape)
            // Keeps taps between two tabs from reaching the page below.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(4.dp),
    ) {
        val tabWidth = maxWidth / tabs.size
        val position by animateDpAsState(
            targetValue = tabWidth * selectedIndex.coerceAtLeast(0),
            animationSpec = SurgeMotion.tactileSpring(),
            label = "tab",
        )
        if (selectedIndex >= 0) {
            Box(
                Modifier
                    .offset { IntOffset(position.roundToPx(), 0) }
                    .width(tabWidth)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(MaterialTheme.extraColors.glassSelection)
                    .border(
                        BorderStroke(
                            0.5.dp,
                            Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = 0.24f), Color.Transparent),
                            ),
                        ),
                        CircleShape,
                    ),
            )
        }
        Row(Modifier.fillMaxSize().selectableGroup()) {
            val haptics = LocalHapticFeedback.current
            tabs.forEachIndexed { index, tab ->
                val selected = index == selectedIndex
                val interaction = remember { MutableInteractionSource() }
                val iconColor by animateColorAsState(
                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    label = "tabIcon",
                )
                val textColor by animateColorAsState(
                    if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                    },
                    label = "tabText",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pressScale(interaction, pressedScale = 0.93f)
                        .clip(CircleShape)
                        .selectable(
                            selected = selected,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                        ) {
                            if (!selected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(index)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(tab.icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(25.dp))
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = tab.label,
                        // In dp, so that a large system font does not push it out of the bar.
                        fontSize = with(LocalDensity.current) { 10.5.dp.toSp() },
                        lineHeight = with(LocalDensity.current) { 13.dp.toSp() },
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
