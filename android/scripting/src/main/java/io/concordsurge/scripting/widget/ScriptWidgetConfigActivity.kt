package io.concordsurge.scripting.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.scripting.model.ScriptRecord
import io.concordsurge.scripting.storage.ScriptingPaths

/**
 * Home screen widget configuration activity (`APPWIDGET_CONFIGURE`) allowing users
 * to pick a script, enter custom `Widget.parameter`, and select a battery-friendly refresh interval.
 */
class ScriptWidgetConfigActivity : ComponentActivity() {

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        // Verify that the supplied appWidgetId actually belongs to our ScriptWidgetProvider so
        // third-party callers cannot launch this exported APPWIDGET_CONFIGURE activity with a
        // forged widget ID.
        val expectedProvider = ComponentName(this, ScriptWidgetProvider::class.java)
        val actualProvider = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider
        if (actualProvider != expectedProvider) {
            finish()
            return
        }

        val repo = ScriptingPaths.repository(this)
        val instanceStore = ScriptingPaths.widgetInstances(this)
        val scripts = repo.listScripts().filter { it.enabled }
        val existing = instanceStore.get(appWidgetId)

        setContent {
            StandaloneTideTheme {
                WidgetConfigScreen(
                    scripts = scripts,
                    initialScriptId = existing?.scriptId ?: scripts.firstOrNull()?.id.orEmpty(),
                    initialParameter = existing?.parameter ?: "",
                    initialEnvOverrides = existing?.envOverrides ?: emptyMap(),
                    initialIntervalMinutes = existing?.refreshIntervalMinutes ?: 30L,
                    onConfirm = { scriptId, param, envOverrides, interval ->
                        ScriptWidgetProvider.bindAndScheduleWidget(
                            context = this@ScriptWidgetConfigActivity,
                            appWidgetId = appWidgetId,
                            scriptId = scriptId,
                            parameter = param,
                            intervalMinutes = interval,
                            envOverrides = envOverrides,
                        )
                        val resultIntent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                    },
                    onCancel = { finish() },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WidgetConfigScreen(
    scripts: List<ScriptRecord>,
    initialScriptId: String,
    initialParameter: String,
    initialEnvOverrides: Map<String, String>,
    initialIntervalMinutes: Long,
    onConfirm: (scriptId: String, parameter: String, envOverrides: Map<String, String>, intervalMinutes: Long) -> Unit,
    onCancel: () -> Unit,
) {
    var selectedId by remember { mutableStateOf(initialScriptId) }
    var parameter by remember { mutableStateOf(initialParameter) }
    var envOverrides by remember { mutableStateOf(initialEnvOverrides) }
    var intervalMinutes by remember { mutableLongStateOf(initialIntervalMinutes) }
    val selectedScript = remember(scripts, selectedId) { scripts.firstOrNull { it.id == selectedId } }

    val colors = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .padding(16.dp),
    ) {
        Text(
            text = "配置桌面脚本小部件",
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "选择脚本、传入 Widget.parameter 参数并设定省电刷新周期",
            fontSize = 13.sp,
            color = colors.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(16.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    text = "选择脚本",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurfaceVariant,
                )
            }
            items(scripts, key = { it.id }) { script ->
                val selected = script.id == selectedId
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (selected) colors.primary else colors.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            selectedId = script.id
                            if (parameter.isBlank() && script.defaultParameter.isNotBlank()) {
                                parameter = script.defaultParameter
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = script.name,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) colors.onPrimary else colors.onSurface,
                            )
                            if (script.description.isNotBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = script.description,
                                    fontSize = 13.sp,
                                    color = if (selected) colors.onPrimary.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                                )
                            }
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                tint = colors.onPrimary,
                            )
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "脚本参数（Widget.parameter / \$argument）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(6.dp))
                TextField(
                    value = parameter,
                    onValueChange = { parameter = it },
                    placeholder = { Text("可选，例如订阅链接或自定义参数") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = colors.surfaceContainerHigh,
                        unfocusedContainerColor = colors.surfaceContainerHigh,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (selectedScript != null && (selectedScript.envSchema.isNotEmpty() || selectedScript.envValues.isNotEmpty())) {
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "模块环境变量（可选覆盖 ctx.env）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val schemaKeys = selectedScript.envSchema.map { it.key }
                    val keys = (schemaKeys + selectedScript.envValues.keys).distinct()
                    val schemaMap = selectedScript.envSchema.associateBy { it.key }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (k in keys) {
                            val field = schemaMap[k]
                            val currentVal = envOverrides[k] ?: selectedScript.envValues[k] ?: field?.defaultValue.orEmpty()
                            TextField(
                                value = currentVal,
                                onValueChange = { v -> envOverrides = envOverrides.toMutableMap().apply { put(k, v) } },
                                label = { Text(field?.label?.takeIf { it.isNotBlank() } ?: k, fontSize = 12.sp) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = colors.surfaceContainerHigh,
                                    unfocusedContainerColor = colors.surfaceContainerHigh,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "定时刷新周期（WorkManager 省电调度，最小 15 分钟）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (option in ScriptScheduleManager.presetIntervalsMinutes) {
                        val selected = option == intervalMinutes
                        val label = when (option) {
                            0L -> "仅手动"
                            60L -> "1 小时"
                            180L -> "3 小时"
                            360L -> "6 小时"
                            else -> "${option} 分钟"
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) colors.primary else colors.surfaceContainerHigh,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { intervalMinutes = option },
                        ) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (selected) colors.onPrimary else colors.onSurface,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceContainerHigh,
                    contentColor = colors.onSurface,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text("取消")
            }
            Button(
                onClick = { if (selectedId.isNotBlank()) onConfirm(selectedId, parameter.trim(), envOverrides, intervalMinutes) },
                enabled = selectedId.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text("添加小部件")
            }
        }
    }
}

@Composable
internal fun StandaloneTideTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val scheme = if (darkTheme) {
        darkColorScheme(
            background = Color(0xFF091111),
            surface = Color(0xFF16201F),
            surfaceContainer = Color(0xFF16201F),
            surfaceContainerHigh = Color(0xFF222D2C),
            surfaceContainerHighest = Color(0xFF313D3D),
            primary = Color(0xFFECF1F1),
            onPrimary = Color(0xFF0F1C1D),
            secondary = Color(0xFF63D4C6),
            tertiary = Color(0xFFF0B758),
            error = Color(0xFFF67A6E),
            onSurface = Color(0xFFECF1F1),
            onSurfaceVariant = Color(0xFFA0ACAB),
        )
    } else {
        lightColorScheme(
            background = Color(0xFFECF1F1),
            surface = Color(0xFFFCFEFE),
            surfaceContainer = Color(0xFFFCFEFE),
            surfaceContainerHigh = Color(0xFFE4EBEB),
            surfaceContainerHighest = Color(0xFFD2DBDA),
            primary = Color(0xFF0F1C1D),
            onPrimary = Color(0xFFFCFEFE),
            secondary = Color(0xFF00736C),
            tertiary = Color(0xFF955B0E),
            error = Color(0xFFBA312A),
            onSurface = Color(0xFF0F1C1D),
            onSurfaceVariant = Color(0xFF556262),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
