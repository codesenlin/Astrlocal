package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.plugin.WhalePersona
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.theme.Palette

/**
 * 内置人格「鲸鲸」。
 *
 * 它是**人格**（系统提示词），不是聊天页里的开关 —— 机器人回复时按这里的设置注入。
 * 触发条件：当前模型名字里带 deepseek（云端/局域网端点看端点名与模型名，本机看模型标题）。
 */
@Composable
fun WhalePersonaCard(container: AppContainer) {
    val settings by container.settings.state.collectAsState()
    val active = WhalePersona.applied(container.currentModelName(), container.isRemoteActive(), settings)

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("鲸鲸", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                    Spacer(Modifier.padding(horizontal = 4.dp))
                    Pill("内置", Palette.Teal)
                    if (active) {
                        Spacer(Modifier.padding(horizontal = 3.dp))
                        Pill("当前生效", Palette.Violet, filled = true)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    WhalePersona.why(container.currentModelName(), container.isRemoteActive(), settings),
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Switch(
                checked = settings.whaleEnabled,
                onCheckedChange = { on -> container.settings.update { it.copy(whaleEnabled = on) } }
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("只对云端 / 局域网模型生效", style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
                Text(
                    "开启后，本机模型保持原来的提示词；云端模型名带 deepseek 时自动换鲸鲸。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint
                )
            }
            Switch(
                checked = settings.whaleCloudOnly,
                onCheckedChange = { on -> container.settings.update { it.copy(whaleCloudOnly = on) } }
            )
        }

        Spacer(Modifier.height(12.dp))
        Text("提示词", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Spacer(Modifier.height(6.dp))
        Text(
            WhalePersona.PROMPT,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                lineHeight = 17.sp
            ),
            color = Palette.TextDim,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .padding(12.dp)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "提示词只作为文本随请求发送，不在本机执行任何代码。",
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextFaint
        )
    }
}
