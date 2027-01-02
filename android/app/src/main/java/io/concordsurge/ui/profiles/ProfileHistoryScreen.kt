package io.concordsurge.ui.profiles

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.shared.model.DiffHunk
import io.concordsurge.shared.model.DiffLine
import io.concordsurge.shared.model.DiffLineKind
import io.concordsurge.shared.model.PendingSubscriptionUpdatePreview
import io.concordsurge.shared.model.ProfileHistoryDiff
import io.concordsurge.shared.model.ProfileHistoryEntry
import io.concordsurge.ui.ConcordCard
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.ThinDivider
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeRadius

@Composable
fun ProfileHistoryScreen(
    profileName: String,
    entries: List<ProfileHistoryEntry>,
    loading: Boolean,
    error: String?,
    onBack: () -> Unit,
    onSelectVersion: (ProfileHistoryEntry) -> Unit,
) {
    SurgeSecondaryPage(
        title = "历史版本",
        subtitle = profileName.ifBlank { null },
        onBack = onBack,
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when {
                loading -> EmptyState("正在读取历史版本", loading = true)
                !error.isNullOrBlank() -> EmptyState(
                    title = "无法读取历史版本",
                    summary = error,
                    icon = Icons.Outlined.History,
                )
                entries.isEmpty() -> EmptyState(
                    title = "暂无历史版本",
                    summary = "保存配置、远程修改或更新订阅前会自动保留旧快照，最多保留 20 版。",
                    icon = Icons.Outlined.History,
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = ListBottomPadding,
                    ),
                ) {
                    item(key = "history_group") {
                        SurgeInsetGroup(
                            title = "历史快照 (${entries.size})",
                            footer = "每次覆盖前自动备份，最多保留 20 版（其中订阅更新最多 5 版）。点击任一版本查看相对当前配置的变更并恢复。",
                        ) {
                            entries.forEachIndexed { index, entry ->
                                ProfileHistoryRow(
                                    entry = entry,
                                    onClick = { onSelectVersion(entry) },
                                )
                                if (index < entries.lastIndex) {
                                    SurgeIndentedDivider(start = 16.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileHistoryRow(
    entry: ProfileHistoryEntry,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = Formatters.formatDateTime(entry.timestampMs),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Category/source tags stay neutral per DESIGN.md §1.1.
                MiniTag(entry.source.label, MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text = "该次变更 +${entry.addedLines} / -${entry.removedLines} 行 · ${Formatters.formatBytes(entry.byteSize)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = SurgeAlpha.Disabled),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun ProfileHistoryDiffScreen(
    profileName: String,
    isSubscription: Boolean,
    diff: ProfileHistoryDiff?,
    loading: Boolean,
    rollingBack: Boolean,
    onBack: () -> Unit,
    onConfirmRollback: (versionId: String) -> Unit,
) {
    var confirmOpen by remember { mutableStateOf(false) }
    val entry = diff?.entry
    val hasDiff = diff != null && (diff.addedLines > 0 || diff.removedLines > 0)

    SurgeSecondaryPage(
        title = "版本对比",
        subtitle = entry?.let { "${Formatters.formatDateTime(it.timestampMs)} · ${it.source.label}" }
            ?: profileName.ifBlank { null },
        onBack = onBack,
        bottomBar = {
            if (!loading && entry != null && diff.error.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ThinDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (hasDiff) "恢复后 +${diff.addedLines} / -${diff.removedLines} 行" else "与当前配置一致",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (hasDiff) "恢复前当前配置将另存为历史版本" else "内容无差异，无需恢复",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            SurgePillButton(
                                text = if (rollingBack) "恢复中…" else "恢复到此版本",
                                filled = true,
                                enabled = !rollingBack && hasDiff,
                                onClick = { confirmOpen = true },
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (rollingBack) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            when {
                loading -> EmptyState("正在计算版本差异", loading = true)
                diff == null || !diff.error.isNullOrBlank() || entry == null -> EmptyState(
                    title = "无法读取版本对比",
                    summary = diff?.error ?: "历史版本不存在或已失效",
                    icon = Icons.Outlined.History,
                )
                else -> {
                    val flatItems = remember(diff.hunks) { buildFlatDiffItems(diff.hunks) }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = 24.dp,
                        ),
                    ) {
                        item(key = "summary_card") {
                            ConcordCard(modifier = Modifier.padding(bottom = 12.dp)) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "回滚预览：当前配置 → 此历史版本",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "${profileName.ifBlank { "配置" }} · 快照大小 ${Formatters.formatBytes(entry.byteSize)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "+${diff.addedLines} 行",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = if (diff.addedLines > 0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = "-${diff.removedLines} 行",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = if (diff.removedLines > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = "（+ 恢复新增，- 恢复移除）",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (diff.truncated || diff.fallbackUsed) {
                                        Text(
                                            text = buildString {
                                                if (diff.fallbackUsed) append("差异规模较大，已自动切换为轻量对比模式。")
                                                if (diff.truncated) {
                                                    if (isNotEmpty()) append(" ")
                                                    append("预览已截断以保持流畅，执行恢复时仍会完整还原该版本。")
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        if (!hasDiff) {
                            item(key = "no_diff_card") {
                                ConcordCard {
                                    Text(
                                        text = "此历史版本与当前配置内容完全一致。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = flatItems,
                                key = { index, _ -> "diff_$index" },
                            ) { _, item ->
                                when (item) {
                                    is FlatDiffItem.Omitted -> {
                                        Text(
                                            text = "省略 ${item.count} 行未变更内容",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp),
                                        )
                                    }
                                    is FlatDiffItem.HunkHeader -> {
                                        Surface(
                                            shape = RoundedCornerShape(
                                                topStart = SurgeRadius.compact,
                                                topEnd = SurgeRadius.compact,
                                            ),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = if (item.topGap) 8.dp else 0.dp),
                                        ) {
                                            Text(
                                                text = "@@ 当前 L${item.oldStart} → 历史 L${item.newStart} @@",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                    is FlatDiffItem.Line -> {
                                        DiffLineRow(line = item.line, isLastInHunk = item.isLastInHunk)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmOpen && entry != null) {
        val confirmText = buildString {
            append("确定将「")
            append(profileName.ifBlank { "当前配置" })
            append("」恢复到 ")
            append(Formatters.formatDateTime(entry.timestampMs))
            append(" 的历史版本？\n\n回滚前，当前配置也会自动保存为一个历史版本，恢复过程会先校验配置合法性。")
            if (isSubscription) {
                append("\n\n提示：这是订阅配置，后续更新订阅会基于三方合并尽量保留你的本地改动。")
            }
        }
        ConfirmDialog(
            title = "恢复到此版本",
            text = confirmText,
            confirm = "确认恢复",
            destructive = false,
            onDismiss = { confirmOpen = false },
            onConfirm = { onConfirmRollback(entry.id) },
        )
    }
}

private sealed class FlatDiffItem {
    data class Omitted(val count: Int) : FlatDiffItem()
    data class HunkHeader(val oldStart: Int, val newStart: Int, val topGap: Boolean) : FlatDiffItem()
    data class Line(val line: DiffLine, val isLastInHunk: Boolean) : FlatDiffItem()
}

private fun buildFlatDiffItems(hunks: List<DiffHunk>): List<FlatDiffItem> = buildList {
    hunks.forEachIndexed { hunkIdx, hunk ->
        if (hunk.omittedBefore > 0) {
            add(FlatDiffItem.Omitted(hunk.omittedBefore))
        }
        add(
            FlatDiffItem.HunkHeader(
                oldStart = hunk.oldStart,
                newStart = hunk.newStart,
                topGap = hunkIdx > 0 && hunk.omittedBefore == 0,
            ),
        )
        hunk.lines.forEachIndexed { lineIdx, line ->
            add(FlatDiffItem.Line(line = line, isLastInHunk = lineIdx == hunk.lines.lastIndex))
        }
    }
}

@Composable
fun SubscriptionUpdateConfirmScreen(
    preview: PendingSubscriptionUpdatePreview?,
    loading: Boolean,
    confirming: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val canConfirm = !loading && !confirming && preview != null && preview.error.isNullOrBlank()
    SurgeSecondaryPage(
        title = "确认订阅更新",
        subtitle = preview?.profileName?.takeIf { it.isNotBlank() },
        onBack = onCancel,
        bottomBar = {
            if (!loading && preview != null && preview.error.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ThinDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TextButton(
                                onClick = onCancel,
                                enabled = !confirming,
                            ) {
                                Text("取消")
                            }
                            Spacer(Modifier.weight(1f))
                            SurgePillButton(
                                text = if (confirming) "更新中…" else "确认更新",
                                filled = true,
                                enabled = canConfirm,
                                onClick = onConfirm,
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (confirming) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            when {
                loading -> EmptyState("正在生成订阅变更预览", loading = true)
                preview == null || !preview.error.isNullOrBlank() -> EmptyState(
                    title = "无法读取订阅变更预览",
                    summary = preview?.error ?: "待确认的订阅更新已过期，请重新点击更新订阅",
                    icon = Icons.Outlined.History,
                )
                else -> {
                    val flatItems = remember(preview.hunks) { buildFlatDiffItems(preview.hunks) }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = 24.dp,
                        ),
                    ) {
                        item(key = "sub_confirm_summary") {
                            ConcordCard(modifier = Modifier.padding(bottom = 12.dp)) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "首次建立订阅合并基准",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "此订阅首次启用智能保留更新，本次按远端同步并建立合并基准，之后更新将自动保留你的本地修改（当前配置会自动保存在历史版本中）。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "+${preview.addedLines} 行",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = if (preview.addedLines > 0) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = "-${preview.removedLines} 行",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = if (preview.removedLines > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = "（本地配置 → 远端订阅）",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (preview.truncated || preview.fallbackUsed) {
                                        Text(
                                            text = buildString {
                                                if (preview.fallbackUsed) append("差异规模较大，已自动切换为轻量对比模式。")
                                                if (preview.truncated) {
                                                    if (isNotEmpty()) append(" ")
                                                    append("预览已截断以保持流畅，确认后将完整同步远端订阅。")
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        itemsIndexed(
                            items = flatItems,
                            key = { index, _ -> "sub_diff_$index" },
                        ) { _, item ->
                            when (item) {
                                is FlatDiffItem.Omitted -> {
                                    Text(
                                        text = "省略 ${item.count} 行未变更内容",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                    )
                                }
                                is FlatDiffItem.HunkHeader -> {
                                    Surface(
                                        shape = RoundedCornerShape(
                                            topStart = SurgeRadius.compact,
                                            topEnd = SurgeRadius.compact,
                                        ),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = if (item.topGap) 8.dp else 0.dp),
                                    ) {
                                        Text(
                                            text = "@@ 本地 L${item.oldStart} → 远端 L${item.newStart} @@",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                                is FlatDiffItem.Line -> {
                                    DiffLineRow(line = item.line, isLastInHunk = item.isLastInHunk)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffLineRow(
    line: DiffLine,
    isLastInHunk: Boolean,
) {
    val shape = if (isLastInHunk) {
        RoundedCornerShape(bottomStart = SurgeRadius.compact, bottomEnd = SurgeRadius.compact)
    } else {
        RectangleShape
    }
    val tint = when (line.kind) {
        DiffLineKind.ADD -> MaterialTheme.colorScheme.secondary.copy(alpha = SurgeAlpha.Tint)
        DiffLineKind.REMOVE -> MaterialTheme.colorScheme.error.copy(alpha = SurgeAlpha.Tint)
        DiffLineKind.CONTEXT -> Color.Transparent
    }
    val sign = when (line.kind) {
        DiffLineKind.ADD -> "+"
        DiffLineKind.REMOVE -> "-"
        DiffLineKind.CONTEXT -> " "
    }
    val signColor = when (line.kind) {
        DiffLineKind.ADD -> MaterialTheme.colorScheme.secondary
        DiffLineKind.REMOVE -> MaterialTheme.colorScheme.error
        DiffLineKind.CONTEXT -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = SurgeAlpha.Disabled)
    }
    val textColor = when (line.kind) {
        DiffLineKind.ADD, DiffLineKind.REMOVE -> MaterialTheme.colorScheme.onSurface
        DiffLineKind.CONTEXT -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val lineNoText = (line.newLineNumber ?: line.oldLineNumber)?.toString().orEmpty()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .background(tint)
            .padding(
                start = 8.dp,
                end = 12.dp,
                top = 2.dp,
                bottom = if (isLastInHunk) 8.dp else 2.dp,
            ),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = lineNoText,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 17.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = SurgeAlpha.Secondary),
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(36.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = sign,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = signColor,
            modifier = Modifier.width(12.dp),
        )
        Text(
            text = line.text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            ),
            color = textColor,
            modifier = Modifier.weight(1f),
        )
    }
}
