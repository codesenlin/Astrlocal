package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.theme.Palette

/**
 * 开发者模式（隐藏入口：设置页连点版本号 8 次 + 密码 admin）。
 * 实验性功能先放在这里，默认不在侧边栏显示；确认稳定后再移到侧边栏。
 */
@Composable
fun DevOptionsScreen(container: AppContainer) {
    val settings by container.settings.state.collectAsState()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            SectionHeader("开发者模式", "实验功能先放这里，确认稳定后再移到侧边栏")
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "GBox（实验）",
                            style = MaterialTheme.typography.titleMedium,
                            color = Palette.Text,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "打开后侧边栏显示 GBox：用无障碍把消息转给 Gemini / ChatGPT 等外部 AI 应用",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = settings.gboxExperimental,
                        onCheckedChange = { on ->
                            container.settings.update { it.copy(gboxExperimental = on) }
                        }
                    )
                }
            }
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("说明", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.height(6.dp))
                Text(
                    "这里的开关只控制侧边栏是否显示对应入口；实验功能本身是否启用，仍在各自页面里。" +
                        "新做的实验性功能会先出现在这里，不会直接显示在侧边栏。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
        }
    }
}
