package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.engine.EnginePhase
import com.astrlocal.ai.ui.components.DividerLine
import com.astrlocal.ai.ui.components.Dot
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.components.StatChip
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.launch

@Composable
fun ConsoleScreen(container: AppContainer) {
    val engine by container.engine.state.collectAsState()
    val logs by container.engine.logLines.collectAsState()
    val listState = rememberLazyListState()

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) listState.animateScrollToItem(logs.size - 1)
    }

    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 28.dp)
    ) {
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(
                        when (engine.phase) {
                            EnginePhase.READY -> Palette.Green
                            EnginePhase.GENERATING -> Palette.Teal
                            EnginePhase.LOADING -> Palette.Amber
                            EnginePhase.ERROR -> Palette.Rose
                            else -> Palette.TextFaint
                        }
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            when (engine.phase) {
                                EnginePhase.READY -> "引擎就绪"
                                EnginePhase.GENERATING -> "正在生成"
                                EnginePhase.LOADING -> "正在载入"
                                EnginePhase.ERROR -> "引擎异常"
                                else -> "未载入模型"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = Palette.Text
                        )
                        Text(
                            engine.message.ifBlank { "—" },
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Pill("${engine.nCtx} ctx", Palette.VioletSoft)
                }

                if (engine.phase == EnginePhase.LOADING && engine.progress >= 0f) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { engine.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = Palette.Amber,
                        trackColor = Color.White.copy(alpha = 0.08f)
                    )
                }

                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatChip(
                        "生成速度",
                        if (engine.tokensPerSec > 0) "%.1f tok/s".format(engine.tokensPerSec) else "—",
                        Modifier.weight(1f),
                        Palette.Teal
                    )
                    StatChip("上次 token", if (engine.lastTokens > 0) "${engine.lastTokens}" else "—", Modifier.weight(1f))
                    StatChip("词表", if (engine.nVocab > 0) "${engine.nVocab}" else "—", Modifier.weight(1f))
                }

                if (engine.desc.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        engine.desc,
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint
                    )
                }

                Spacer(Modifier.height(14.dp))
                DividerLine()
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton(
                        "重载",
                        Modifier.weight(1f),
                        Icons.Rounded.Refresh,
                        enabled = !engine.busy && engine.modelPath.isNotBlank()
                    ) {
                        if (engine.modelPath.isNotBlank()) {
                            container.scope.launch {
                                container.engine.load(
                                    engine.modelPath,
                                    engine.modelId,
                                    engine.modelTitle,
                                    container.settings.value
                                )
                            }
                        }
                    }
                    GhostButton(
                        "卸载",
                        Modifier.weight(1f),
                        Icons.Rounded.PowerSettingsNew,
                        enabled = engine.loaded && !engine.busy
                    ) {
                        container.engine.release()
                        container.settings.update { it.copy(activeModelId = "") }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
        }

        item {
            SectionHeader(
                "实时日志",
                "${logs.size} 条 · llama.cpp 运行输出",
                trailing = {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.DeleteSweep, "清空",
                            Modifier.width(16.dp),
                            tint = Palette.TextFaint
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "清空",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint,
                            modifier = Modifier.padding(2.dp).clickableClear(container)
                        )
                    }
                }
            )
            Spacer(Modifier.height(10.dp))
        }

        if (logs.isEmpty()) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("暂无日志", style = MaterialTheme.typography.bodyMedium, color = Palette.TextFaint)
                }
                Spacer(Modifier.height(16.dp))
            }
        } else {
            item {
                GlassCard(Modifier.fillMaxWidth(), padding = 0.dp) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .padding(12.dp)
                    ) {
                        items(logs) { line ->
                            Text(
                                line,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                ),
                                color = when {
                                    line.contains("失败") || line.contains("异常") -> Palette.Rose
                                    line.contains("就绪") || line.contains("启动") -> Palette.Teal
                                    else -> Palette.TextDim
                                }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }

        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Memory, null, Modifier.width(18.dp), tint = Palette.VioletSoft)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("推理内核", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            com.astrlocal.ai.core.engine.LlamaEngine.version,
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                    Pill("arm64-v8a", Palette.TextDim)
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bolt, null, Modifier.width(18.dp), tint = Palette.Amber)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "线程 ${container.settings.value.threads} · batch ${container.settings.value.batch} · 纯 CPU 推理（无 GPU 加速副本）",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Download, null, Modifier.width(16.dp), tint = Palette.TextFaint)
                Spacer(Modifier.width(8.dp))
                Text(
                    "模型目录：${container.models.modelsDir.absolutePath}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint,
                    maxLines = 2
                )
            }
        }
    }
}

private fun Modifier.clickableClear(container: AppContainer): Modifier =
    this.clickable { container.engine.clearLogs() }
