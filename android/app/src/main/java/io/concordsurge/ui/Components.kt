package io.concordsurge.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import io.concordsurge.shared.model.SubscriptionUsage
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.LocalReducedMotion
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeElevation
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeIcon
import io.concordsurge.ui.theme.SurgeInteraction
import io.concordsurge.ui.theme.SurgeMotion
import io.concordsurge.ui.theme.SurgeRadius
import io.concordsurge.ui.theme.SurgeSans
import io.concordsurge.ui.theme.SurgeStroke
import io.concordsurge.ui.theme.extraColors
import io.concordsurge.ui.theme.surgeCardMaterial
import io.concordsurge.ui.theme.surgeFloat
import io.concordsurge.ui.theme.surgePressScale
import io.concordsurge.ui.theme.surgeSpecularRim
import io.concordsurge.ui.theme.telemetryColors
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Room the floating tab bar needs below the last item of a tab, without the system's own bar. */
val SurgeBottomBarPadding = 104.dp

/** Set by the shell of the tabs, whose pages scroll on behind the floating bar. */
val LocalListBottomPadding = staticCompositionLocalOf { 28.dp }

/** Space below the last item of a page. */
val ListBottomPadding: Dp
    @Composable @ReadOnlyComposable get() = LocalListBottomPadding.current

/** Scale feedback on pointer-down (delegates to [surgePressScale]). */
@Composable
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = SurgeInteraction.ScaleCard,
): Modifier = surgePressScale(interactionSource, pressedScale)

// ---- Cards ----

/** Every Tide 2.0 specular elevated card of the app. [accent] marks a selected or active card. */
@Composable
fun ConcordCard(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .surgeCardMaterial(
                    shape = ConcordShapes.card,
                    showSpecularRim = accent == null,
                )
                .then(
                    if (accent != null) {
                        Modifier.border(BorderStroke(SurgeStroke.data, accent), ConcordShapes.card)
                    } else {
                        Modifier
                    },
                )
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
            content = content,
        )
    }
}

/** A title above a card. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.padding(start = 4.dp, bottom = 10.dp),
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
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

// ---- Choices ----

/** Narrower than Material's chip, so that a whole filter row fits on a phone. */
@Composable
fun ConcordChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "chipBg",
    )
    val fg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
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
        ) {
            Box(Modifier.height(32.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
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

/** Draw-phase animated rounded progress bar (zero relayout, clean ends). */
@Composable
fun UsageBar(fraction: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.secondary) {
    val reducedMotion = LocalReducedMotion.current
    val animated = animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = if (reducedMotion) tween(0) else tween(SurgeMotion.StandardMs, easing = SurgeMotion.SnappyOutCurve),
        label = "usageBar",
    )
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(5.dp)
            .drawBehind {
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(color = trackColor, cornerRadius = radius)
                val fillW = (size.width * animated.value).coerceIn(0f, size.width)
                if (fillW > 0.5f) {
                    drawRoundRect(
                        color = color,
                        size = Size(fillW.coerceAtLeast(size.height), size.height),
                        cornerRadius = radius,
                    )
                }
            },
    )
}

/** Traffic of a subscription with a bar when its size is known, and the day it ends. */
@Composable
fun SubscriptionUsageView(usage: SubscriptionUsage, modifier: Modifier = Modifier) {
    val text = Formatters.formatUsage(usage) ?: return
    val total = usage.total?.takeIf { it > 0 }
    val telemetry = MaterialTheme.telemetryColors
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (total != null && (usage.upload != null || usage.download != null)) {
            val fraction = usage.used.toFloat() / total
            UsageBar(
                fraction = fraction,
                color = when {
                    fraction >= 0.95f -> telemetry.critical
                    fraction >= 0.8f -> telemetry.caution
                    else -> telemetry.flow
                },
            )
        }
        val expired = usage.expireAtSec?.let { it * 1000 < System.currentTimeMillis() } == true
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (expired) telemetry.critical else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** An address, a host or another value to be read digit by digit: tabular figures in the app's face. */
@Composable
fun MonoText(text: String, modifier: Modifier = Modifier, color: Color = LocalContentColor.current, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

// ---- Messages, dialogs and sheets ----

/** Dialogs and sheets are windows of their own above the snackbar, so they show it themselves. */
val LocalMessages = staticCompositionLocalOf { SnackbarHostState() }

/**
 * Sonner-inspired floating specular pill toast with subtle semantic status dot and
 * swipe-to-dismiss momentum (Emil Kowalski principles).
 */
@Composable
fun ConcordSnackbarHost(modifier: Modifier = Modifier) {
    SnackbarHost(LocalMessages.current, modifier) { data ->
        val message = data.visuals.message
        val telemetry = MaterialTheme.telemetryColors
        val extras = MaterialTheme.extraColors
        val dotColor = when {
            message.contains("失败") || message.contains("异常") || message.contains("错误") || message.contains("无法") ->
                telemetry.critical
            message.contains("已") || message.contains("正确") || message.contains("成功") || message.contains("通过") ->
                telemetry.healthy
            else -> telemetry.flow
        }
        val offsetX = remember(data) { Animatable(0f) }
        val scope = rememberCoroutineScope()
        val velocityTracker = remember(data) { VelocityTracker() }
        val dismissThresholdPx = with(LocalDensity.current) { 72.dp.toPx() }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .widthIn(max = 420.dp)
                .graphicsLayer {
                    translationX = offsetX.value
                    alpha = (1f - (abs(offsetX.value) / (dismissThresholdPx * 2.4f))).coerceIn(0.25f, 1f)
                }
                .pointerInput(data) {
                    detectHorizontalDragGestures(
                        onDragStart = { velocityTracker.resetTracking() },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            scope.launch { offsetX.snapTo(offsetX.value + dragAmount) }
                        },
                        onDragEnd = {
                            val velX = velocityTracker.calculateVelocity().x
                            if (abs(offsetX.value) > dismissThresholdPx || abs(velX) > 700f) {
                                data.dismiss()
                            } else {
                                scope.launch {
                                    offsetX.animateTo(0f, SurgeMotion.tactileSpring(), initialVelocity = velX)
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch { offsetX.animateTo(0f, SurgeMotion.tactileSpring()) }
                        },
                    )
                }
                .shadow(
                    elevation = SurgeElevation.dock,
                    shape = ConcordShapes.compact,
                    clip = false,
                    ambientColor = extras.cardShadow,
                    spotColor = extras.cardShadow,
                )
                .clip(ConcordShapes.compact)
                .background(MaterialTheme.colorScheme.inverseSurface)
                .surgeSpecularRim(ConcordShapes.compact)
                .padding(horizontal = 14.dp, vertical = 11.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.weight(1f, fill = false),
            )
            data.visuals.actionLabel?.let { actionLabel ->
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.inversePrimary,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { data.performAction() }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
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

/** The text field of dialogs and forms. */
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
        fontFamily = if (monospace) FontFamily.Monospace else SurgeSans,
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
                        .border(BorderStroke(if (focused || isError) SurgeStroke.data else SurgeStroke.hairline, borderColor), ConcordShapes.tile)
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
        shape = ConcordShapes.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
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

/**
 * [bottomPadding] is the space below the content. A sheet whose content scrolls passes 0 and puts the
 * same space inside its scroll, where the shadow of its last card can use it instead of being cut flat
 * at the scroll's edge.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConcordSheet(
    title: String,
    onDismiss: () -> Unit,
    skipPartiallyExpanded: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    bottomPadding: Dp = 24.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // A long sheet stops below the clock instead of sliding under it.
        modifier = Modifier.statusBarsPadding(),
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = SurgeRadius.sheet, topEnd = SurgeRadius.sheet),
        containerColor = MaterialTheme.extraColors.sheetBackground,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 32.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.48f)),
            )
        },
    ) {
        SheetSystemBars()
        Column(modifier = Modifier.padding(bottom = bottomPadding)) {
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
    shape = ConcordShapes.compact,
    // It floats like the dock, so it is made of the same tone.
    containerColor = MaterialTheme.extraColors.dock,
    shadowElevation = 12.dp,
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
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tint = if (destructive) MaterialTheme.colorScheme.error else iconColor
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .surgeFloat(ConcordShapes.compact)
            .clip(ConcordShapes.compact)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(enabled = enabled, onClick = onClick)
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
                color = when {
                    !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    destructive -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                },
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
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

// ---- Large titles, grouped lists and the dock ----

/** The title of a tab. */
@Composable
fun SurgeLargeHeader(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        actions()
    }
}

/**
 * An icon button. Plain by default: a glyph in a 48 dp target that shows its circle only while
 * pressed. [isPrimary] fills the circle with ink for the one action that completes a page.
 */
@Composable
fun SurgeCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPrimary: Boolean = false,
    enabled: Boolean = true,
    iconSize: Dp = 23.dp,
    tint: Color = if (isPrimary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
) {
    val interaction = remember { MutableInteractionSource() }
    val ink = MaterialTheme.colorScheme.primary
    val pressAlpha = remember { Animatable(0f) }
    val reducedMotion = LocalReducedMotion.current
    LaunchedEffect(interaction, isPrimary, reducedMotion) {
        if (isPrimary) {
            pressAlpha.snapTo(0f)
            return@LaunchedEffect
        }
        var count = 0
        interaction.interactions.collect { ev ->
            when (ev) {
                is PressInteraction.Press -> count++
                is PressInteraction.Release, is PressInteraction.Cancel -> count = (count - 1).coerceAtLeast(0)
            }
            val target = if (count > 0) SurgeAlpha.Tint else 0f
            if (reducedMotion) {
                pressAlpha.snapTo(target)
            } else {
                pressAlpha.animateTo(target, tween(SurgeMotion.PressDownMs, easing = SurgeMotion.SnappyOutCurve))
            }
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(48.dp)
            .pressScale(interaction, pressedScale = SurgeInteraction.ScaleIcon)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(4.dp)
            .drawBehind {
                if (isPrimary) {
                    drawCircle(color = ink)
                } else {
                    val a = pressAlpha.value
                    if (a > 0.002f) drawCircle(color = ink.copy(alpha = a))
                }
            },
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
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp),
            )
        }
    }
}

/**
 * Neutral 34 dp container for **entity** icons (modules, profiles, devices) and two-line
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
    val glyphTint = if (hasSemanticTint) color else MaterialTheme.colorScheme.onSurface.copy(alpha = SurgeAlpha.Secondary)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(bg),
    ) {
        Icon(icon, contentDescription = null, tint = glyphTint, modifier = Modifier.size(size * 0.56f))
    }
}

/**
 * Pure Dynamic Type layout rule for [SurgeGroupedRow], [SurgeListRow], and [SurgeCheckRow]:
 * keeps compact values crisp and right-aligned at 1.0x, while gracefully stacking long values
 * onto a full-width secondary line at large system font scales (>= 1.2x) or extreme lengths so
 * values like `"请求 500 · DNS 500"` are never truncated with an ellipsis.
 */
internal fun shouldStackGroupedRowValue(
    title: String,
    value: String,
    fontScale: Float,
    hasSubtitle: Boolean = false,
): Boolean {
    if (value.isBlank()) return false
    val trimmed = value.trim()
    if (fontScale >= 1.2f && trimmed.length >= 6) return true
    if (fontScale >= 1.3f && (title.trim().length + trimmed.length) >= 10) return true
    if (!hasSubtitle && trimmed.length >= 24) return true
    return false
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
    titleColor: Color = Color.Unspecified,
    icon: ImageVector? = null,
    iconColor: Color = Color.Unspecified,
    iconInContainer: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    subtitle: String? = null,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    subtitleMaxLines: Int = Int.MAX_VALUE,
    value: String = "",
    enabled: Boolean = true,
    divider: Boolean = true,
    showChevron: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val indent = when {
        leading != null || (icon != null && iconInContainer) -> SurgeIcon.containerIndent
        icon != null -> SurgeIcon.bareIndent
        else -> 16.dp
    }
    val fontScale = LocalDensity.current.fontScale
    val stackValue = shouldStackGroupedRowValue(
        title = title,
        value = value,
        fontScale = fontScale,
        hasSubtitle = !subtitle.isNullOrEmpty(),
    )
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
                Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        maxLines = subtitleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (stackValue) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (value.isNotEmpty() && !stackValue) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp).widthIn(max = 220.dp),
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                trailing()
            } else if (onClick != null && showChevron) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (divider) ThinDivider(Modifier.padding(start = indent, end = 16.dp))
    }
}

/**
 * Draw-phase tactile switch (zero relayout / recomposition on toggle or press) supporting both
 * tap and horizontal drag-to-toggle with midpoint haptic commit. Without [onCheckedChange] it
 * only displays the state, for a row that is itself the toggleable switch.
 */
@Composable
fun SurgeSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.extraColors
    val haptics = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }

    val progress = remember { Animatable(if (checked) 1f else 0f) }
    val stretch = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }

    LaunchedEffect(checked, reducedMotion) {
        if (!dragging) {
            val target = if (checked) 1f else 0f
            if (reducedMotion) progress.snapTo(target) else progress.animateTo(target, SurgeMotion.tactileSpring())
        }
    }

    LaunchedEffect(interaction, enabled, reducedMotion) {
        if (!enabled || reducedMotion) {
            stretch.snapTo(0f)
            return@LaunchedEffect
        }
        var active = 0
        interaction.interactions.collect { ev ->
            when (ev) {
                is PressInteraction.Press -> active++
                is PressInteraction.Release, is PressInteraction.Cancel -> active = (active - 1).coerceAtLeast(0)
            }
            val target = if (active > 0) 1f else 0f
            stretch.animateTo(target, SurgeMotion.tactileSpring())
        }
    }

    val latestChecked by rememberUpdatedState(checked)
    val latestOnCheckedChange by rememberUpdatedState(onCheckedChange)
    val dragModifier = if (onCheckedChange != null && enabled) {
        Modifier.pointerInput(enabled) {
            val travelPx = 20.dp.toPx()
            var crossed = latestChecked
            detectHorizontalDragGestures(
                onDragStart = {
                    dragging = true
                    crossed = latestChecked
                    scope.launch { if (!reducedMotion) stretch.animateTo(1f, SurgeMotion.tactileSpring()) }
                },
                onHorizontalDrag = { change, dragAmount ->
                    change.consume()
                    val next = (progress.value + dragAmount / travelPx).coerceIn(0f, 1f)
                    scope.launch { progress.snapTo(next) }
                    val nowOn = next >= 0.5f
                    if (nowOn != crossed) {
                        crossed = nowOn
                        haptics.tick()
                    }
                },
                onDragEnd = {
                    dragging = false
                    val finalOn = progress.value >= 0.5f
                    scope.launch { stretch.animateTo(0f, SurgeMotion.tactileSpring()) }
                    if (finalOn != latestChecked) {
                        latestOnCheckedChange?.invoke(finalOn)
                    } else {
                        scope.launch {
                            progress.animateTo(if (latestChecked) 1f else 0f, SurgeMotion.tactileSpring())
                        }
                    }
                },
                onDragCancel = {
                    dragging = false
                    scope.launch {
                        stretch.animateTo(0f, SurgeMotion.tactileSpring())
                        progress.animateTo(if (latestChecked) 1f else 0f, SurgeMotion.tactileSpring())
                    }
                },
            )
        }
    } else {
        Modifier
    }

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
            .then(dragModifier)
            .size(width = 48.dp, height = 28.dp)
            .alpha(if (enabled) 1f else SurgeAlpha.Disabled)
            .drawBehind {
                val p = progress.value.coerceIn(0f, 1f)
                val s = stretch.value.coerceIn(0f, 1f)
                val trackColor = lerp(colors.switchOff, colors.switchOn, p)
                val thumbColor = lerp(colors.switchThumbOff, colors.switchThumbOn, p)
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(color = trackColor, cornerRadius = radius)
                // Subtle hairline rim on track
                val strokePx = maxOf(1f, 0.5.dp.toPx())
                drawRoundRect(
                    color = colors.specularBottom,
                    topLeft = Offset(strokePx / 2f, strokePx / 2f),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = radius,
                    style = Stroke(width = strokePx),
                )
                val inset = 3.dp.toPx()
                val thumbH = size.height - inset * 2f
                val thumbW = thumbH + (4.dp.toPx() * s)
                val maxTravel = (size.width - inset * 2f - thumbW).coerceAtLeast(0f)
                val thumbLeft = inset + maxTravel * p
                val thumbRadius = CornerRadius(thumbH / 2f, thumbH / 2f)
                drawRoundRect(
                    color = thumbColor,
                    topLeft = Offset(thumbLeft, inset),
                    size = Size(thumbW, thumbH),
                    cornerRadius = thumbRadius,
                )
            },
    )
}

/** [icon] is the outline shown at rest, [selectedIcon] the solid one on the active pill. */
@Immutable
data class SurgeTab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

/**
 * Tide 2.0 Liquid Glass floating capsule navigation dock:
 * - Compact translucent frosted capsule (`62dp`, `maxWidth = 380dp`, `CircleShape`) with top-lit
 *   specular rim and ambient elevation shadow so content breathes underneath.
 * - Velocity-stretching active indicator pill (`+0..8dp` while gliding, pure draw-phase).
 * - 1:1 horizontal finger-scrub across tabs with haptic detents + subtle `0.94 -> 1.0` icon pop.
 */
@Composable
fun SurgeDock(
    tabs: List<SurgeTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.isEmpty()) return
    val canvas = MaterialTheme.colorScheme.background
    val extras = MaterialTheme.extraColors
    val primary = MaterialTheme.colorScheme.primary
    val haptics = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()

    val count = tabs.size
    val safeIndex = selectedIndex.coerceIn(0, count - 1)
    val latestSafeIndex by rememberUpdatedState(safeIndex)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val pillIndex = remember { Animatable(safeIndex.toFloat()) }
    var scrubbing by remember { mutableStateOf(false) }

    LaunchedEffect(safeIndex, reducedMotion) {
        if (!scrubbing) {
            if (reducedMotion) {
                pillIndex.snapTo(safeIndex.toFloat())
            } else {
                pillIndex.animateTo(safeIndex.toFloat(), SurgeMotion.tactileSpring())
            }
        }
    }

    Box(
        contentAlignment = Alignment.BottomCenter,
        modifier = modifier
            .fillMaxWidth()
            .drawWithCache {
                val scrimBrush = Brush.verticalGradient(
                    0f to canvas.copy(alpha = 0f),
                    0.72f to canvas.copy(alpha = 0.68f),
                    1f to canvas.copy(alpha = 0.94f),
                    startY = 0f,
                    endY = size.height,
                )
                onDrawBehind { drawRect(scrimBrush) }
            }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 380.dp)
                .fillMaxWidth()
                .height(DockHeight)
                .shadow(
                    elevation = SurgeElevation.dock,
                    shape = CircleShape,
                    clip = false,
                    ambientColor = extras.cardShadow.copy(alpha = extras.cardShadow.alpha * 0.65f),
                    spotColor = extras.cardShadow.copy(alpha = extras.cardShadow.alpha * 0.65f),
                )
                .clip(CircleShape)
                .background(extras.glassFill)
                .surgeSpecularRim(
                    shape = CircleShape,
                    specularTop = extras.specularTop,
                    specularBottom = extras.specularBottom,
                    strokeWidth = 0.9.dp,
                )
                // Keeps taps between two tabs from reaching the page below.
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 8.dp)
                .pointerInput(count) {
                    if (count <= 1) return@pointerInput
                    var lastIdx = latestSafeIndex
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            scrubbing = true
                            val segW = size.width.toFloat() / count
                            if (segW > 0f) {
                                val idx = (offset.x / segW).toInt().coerceIn(0, count - 1)
                                lastIdx = idx
                                scope.launch { pillIndex.snapTo((offset.x / segW - 0.5f).coerceIn(0f, (count - 1).toFloat())) }
                            }
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val segW = size.width.toFloat() / count
                            if (segW > 0f) {
                                val pos = (change.position.x / segW - 0.5f).coerceIn(0f, (count - 1).toFloat())
                                val idx = pos.roundToInt().coerceIn(0, count - 1)
                                scope.launch { pillIndex.snapTo(pos) }
                                if (idx != lastIdx) {
                                    lastIdx = idx
                                    haptics.tick()
                                    latestOnSelect(idx)
                                }
                            }
                        },
                        onDragEnd = {
                            scrubbing = false
                            val target = lastIdx.coerceIn(0, count - 1)
                            scope.launch {
                                if (reducedMotion) {
                                    pillIndex.snapTo(target.toFloat())
                                } else {
                                    pillIndex.animateTo(target.toFloat(), SurgeMotion.tactileSpring())
                                }
                            }
                        },
                        onDragCancel = {
                            scrubbing = false
                            scope.launch { pillIndex.animateTo(latestSafeIndex.toFloat(), SurgeMotion.tactileSpring()) }
                        },
                    )
                }
                .drawBehind {
                    if (selectedIndex < 0) return@drawBehind
                    val tabW = size.width / count
                    val basePillW = DockPillWidth.toPx().coerceAtMost(tabW - 6.dp.toPx())
                    val pillH = DockPillHeight.toPx()
                    val pillTop = DockPillTop.toPx()
                    // Velocity-coupled horizontal stretch (+0..8dp while gliding, zero recomposition).
                    val stretchPx = if (reducedMotion) {
                        0f
                    } else {
                        (abs(pillIndex.velocity) * 2.4f).coerceIn(0f, 8f).dp.toPx()
                    }
                    val curW = (basePillW + stretchPx).coerceAtMost(tabW)
                    val centerX = (pillIndex.value.coerceIn(0f, (count - 1).toFloat()) + 0.5f) * tabW
                    val left = (centerX - curW / 2f).coerceIn(0f, (size.width - curW).coerceAtLeast(0f))
                    val radius = CornerRadius(pillH / 2f, pillH / 2f)
                    drawRoundRect(
                        color = primary,
                        topLeft = Offset(left, pillTop),
                        size = Size(curW, pillH),
                        cornerRadius = radius,
                    )
                },
        ) {
            Row(Modifier.fillMaxSize().selectableGroup()) {
                tabs.forEachIndexed { index, tab ->
                    val selected = index == selectedIndex
                    val interaction = remember { MutableInteractionSource() }
                    val iconColor by animateColorAsState(
                        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = tween(SurgeMotion.MicroMs, easing = SurgeMotion.SnappyOutCurve),
                        label = "tabIcon",
                    )
                    val textColor by animateColorAsState(
                        targetValue = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = tween(SurgeMotion.MicroMs, easing = SurgeMotion.SnappyOutCurve),
                        label = "tabText",
                    )
                    val iconScale = animateFloatAsState(
                        targetValue = if (selected || reducedMotion) 1f else 0.94f,
                        animationSpec = SurgeMotion.snappySpring(),
                        label = "tabIconScale",
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .pressScale(interaction, pressedScale = SurgeInteraction.ScaleTab)
                            .selectable(
                                selected = selected,
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Tab,
                            ) {
                                if (!selected) haptics.tick()
                                onSelect(index)
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(top = DockPillTop).height(DockPillHeight),
                        ) {
                            Icon(
                                if (selected) tab.selectedIcon else tab.icon,
                                contentDescription = null,
                                tint = iconColor,
                                modifier = Modifier
                                    .size(21.dp)
                                    .graphicsLayer {
                                        val s = iconScale.value
                                        scaleX = s
                                        scaleY = s
                                    },
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            // In dp, so that a large system font does not push it out of the capsule.
                            fontSize = with(LocalDensity.current) { 11.5.dp.toSp() },
                            lineHeight = with(LocalDensity.current) { 14.dp.toSp() },
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private val DockHeight = 62.dp
private val DockPillWidth = 52.dp
private val DockPillHeight = 29.dp
private val DockPillTop = 7.dp
