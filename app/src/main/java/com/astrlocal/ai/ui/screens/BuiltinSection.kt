package com.astrlocal.ai.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.plugin.BlenderScript
import com.astrlocal.ai.core.plugin.BuiltinKind
import com.astrlocal.ai.core.plugin.Effort
import com.astrlocal.ai.core.plugin.WhalePersona
import com.astrlocal.ai.ui.components.DividerLine
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.rememberClipText
import com.astrlocal.ai.ui.theme.Palette
import kotlin.math.roundToInt

/**
 * 内置插件区（挂在「插件」页顶部）。
 *
 * 这四个不是「下载安装的插件」，是编译进 APK 的能力，所以没有安装/卸载，只有开关。
 * 每一项都写清楚它到底改了什么，避免变成「一个开关，看不见效果」。
 */
@Composable
fun BuiltinPluginsSection(container: AppContainer) {
    val s by container.settings.state.collectAsState()
    val modelName = container.currentModelName()
    val isRemote = container.activeRemote != null

    SectionHeader("内置插件", "从桌面版搬过来的四个能力，已编译进 APK，开关即时生效")

    // ---------------------------------------------------------------- 推理力度
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(BuiltinKind.EFFORT.label, style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Text(
                    "${BuiltinKind.EFFORT.tagline} · 当前 ${Effort.title(s.effortLevel)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Pill("${s.effortLevel}/5", Palette.VioletSoft)
        }
        Spacer(Modifier.height(6.dp))
        Text(BuiltinKind.EFFORT.desc, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
        Spacer(Modifier.height(6.dp))
        Slider(
            value = s.effortLevel.toFloat(),
            onValueChange = { v ->
                val lv = v.roundToInt().coerceIn(Effort.MIN, Effort.MAX)
                if (lv != s.effortLevel) container.settings.update { it.copy(effortLevel = lv) }
            },
            valueRange = Effort.MIN.toFloat()..Effort.MAX.toFloat(),
            steps = Effort.MAX - Effort.MIN - 1,
            colors = SliderDefaults.colors(
                thumbColor = Palette.Violet,
                activeTrackColor = Palette.VioletSoft,
                inactiveTrackColor = Palette.Stroke
            )
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Effort.bands.forEach { b ->
                Text(
                    b.title,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (b.level == s.effortLevel) Palette.VioletSoft else Palette.TextFaint
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            Effort.band(s.effortLevel).hint,
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextDim
        )
    }

    // ---------------------------------------------------------------- 鲸鲸人格
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(WhalePersona.NAME + "人格", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Text(
                    BuiltinKind.WHALE.tagline,
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Switch(
                checked = s.whaleEnabled,
                onCheckedChange = { container.settings.update { c -> c.copy(whaleEnabled = it) } }
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(BuiltinKind.WHALE.desc, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
        Spacer(Modifier.height(8.dp))
        // 当前会不会触发，一眼能看出来，不用猜
        Text(
            WhalePersona.why(modelName, isRemote, s),
            style = MaterialTheme.typography.labelMedium,
            color = if (WhalePersona.applied(modelName, isRemote, s)) Palette.Teal else Palette.TextFaint
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("只用在云端 / 局域网模型", style = MaterialTheme.typography.labelMedium, color = Palette.Text)
                Text(
                    "开启时，本机跑的模型不加这段系统提示词（小模型上下文紧张，也容易被语气带偏）",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint
                )
            }
            Switch(
                checked = s.whaleCloudOnly,
                onCheckedChange = { container.settings.update { c -> c.copy(whaleCloudOnly = it) } }
            )
        }
        Spacer(Modifier.height(8.dp))
        Text("提示词（纯文本，本地不执行，只在请求时拼进 system 消息）", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
        Spacer(Modifier.height(4.dp))
        Text(
            WhalePersona.PROMPT,
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextDim,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Palette.BgElevated)
                .padding(10.dp)
        )
    }

    // ---------------------------------------------------------------- 长上下文压缩
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(BuiltinKind.CONTEXT.label, style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Text(
                    BuiltinKind.CONTEXT.tagline,
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Switch(
                checked = s.contextPackEnabled,
                onCheckedChange = { container.settings.update { c -> c.copy(contextPackEnabled = it) } }
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(BuiltinKind.CONTEXT.desc, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
        Spacer(Modifier.height(6.dp))
        Text(
            "预算：上下文 ${s.ctxSize} · 输出最多 ${Effort.tune(s).maxTokens} tokens；超出时保留最近 60%，其余压成「早前对话摘要」。",
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextFaint
        )
    }

    // ---------------------------------------------------------------- Blender
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(BuiltinKind.BLENDER.label, style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Text(
                    BuiltinKind.BLENDER.tagline,
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Switch(
                checked = s.blenderEnabled,
                onCheckedChange = { container.settings.update { c -> c.copy(blenderEnabled = it) } }
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(BuiltinKind.BLENDER.desc, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
        Spacer(Modifier.height(8.dp))
        Text(
            "试试：/blender 立方体 2 球 圆环    →    聊天页输入后会生成可运行的 bpy 脚本",
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextDim,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Palette.BgElevated)
                .padding(10.dp)
        )
        Spacer(Modifier.height(8.dp))
        CopyHint("复制一条示例", "/blender 立方体 2 球 圆环")
    }

    DividerLine(Modifier.padding(vertical = 6.dp))
}

@Composable
private fun CopyHint(label: String, text: String) {
    val clipText = rememberClipText()
    val context = LocalContext.current
    TextButton(onClick = {
        clipText(text)
        Toast.makeText(context, "已复制：$text", Toast.LENGTH_SHORT).show()
    }) { Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.Teal) }
}

/**
 * 聊天页的「力度」弹窗：滑一下就知道自己选了什么，不用去设置页翻。
 */
@Composable
fun EffortDialog(container: AppContainer, onDismiss: () -> Unit) {
    val s by container.settings.state.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("推理力度", color = Palette.Text) },
        text = {
            Column {
                Text(
                    "只影响「回答多长、愿不愿意展开」，不改事实与安全边界。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "${s.effortLevel} · ${Effort.title(s.effortLevel)}",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.VioletSoft
                )
                Text(
                    Effort.band(s.effortLevel).hint,
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextDim
                )
                Slider(
                    value = s.effortLevel.toFloat(),
                    onValueChange = { v ->
                        val lv = v.roundToInt().coerceIn(Effort.MIN, Effort.MAX)
                        if (lv != s.effortLevel) container.settings.update { it.copy(effortLevel = lv) }
                    },
                    valueRange = Effort.MIN.toFloat()..Effort.MAX.toFloat(),
                    steps = Effort.MAX - Effort.MIN - 1,
                    colors = SliderDefaults.colors(
                        thumbColor = Palette.Violet,
                        activeTrackColor = Palette.VioletSoft,
                        inactiveTrackColor = Palette.Stroke
                    )
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Effort.bands.forEach { b ->
                        Text(
                            b.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (b.level == s.effortLevel) Palette.VioletSoft else Palette.TextFaint
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "换算：输出上限 ${Effort.tune(s).maxTokens} tokens · 温度 ${"%.2f".format(Effort.tune(s).temperature)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint,
                    fontFamily = FontFamily.Monospace
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("好", color = Palette.VioletSoft) }
        }
    )
}

/** 给别的地方复用的一行式提示（Blender 用法之类）。 */
@Composable
fun BlenderUsageHint() {
    Text(
        BlenderScript.usage(),
        style = MaterialTheme.typography.labelMedium,
        color = Palette.TextDim
    )
}
