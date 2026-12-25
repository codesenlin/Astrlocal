package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.ModelCatalog
import com.astrlocal.ai.ui.components.AccentIcon
import com.astrlocal.ai.ui.components.AuroraBackground
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.GradientTitle
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.StatChip
import com.astrlocal.ai.ui.theme.AccentGradient
import com.astrlocal.ai.ui.theme.Palette

@Composable
fun OnboardingScreen(container: AppContainer, onStart: () -> Unit) {
    val device = container.device
    val recommended = ModelCatalog.entries
        .filter { device.fit(it.approxMb) != com.astrlocal.ai.core.Fit.UNSUPPORTED }
        .minByOrNull { device.fit(it.approxMb).rank } ?: ModelCatalog.entries.first()

    AuroraBackground {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
        ) {
            Spacer(Modifier.height(28.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(AccentGradient),
                    contentAlignment = Alignment.Center
                ) {
                    Text("A", color = Color(0xFF080B12), fontWeight = FontWeight.Bold, fontSize = 20.sp)
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("AstrLocal", style = MaterialTheme.typography.titleLarge, color = Palette.Text)
                    Text(
                        "本地大模型 · 手机端",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint
                    )
                }
            }

            Spacer(Modifier.height(36.dp))

            GradientTitle("把大模型\n装进你的口袋", size = 34)
            Spacer(Modifier.height(14.dp))
            Text(
                "下载一个 GGUF 模型，之后所有对话都在本机完成 —— 不联网、不上传、不被限速。同一个模型还能通过局域网分享给你的电脑和其他设备。",
                style = MaterialTheme.typography.bodyLarge,
                color = Palette.TextDim,
                lineHeight = 24.sp
            )

            Spacer(Modifier.height(30.dp))

            FeatureRow(
                Icons.Rounded.CloudDownload,
                "从 ModelScope 直接下载",
                "内置精选模型库，选中即下，支持断点续传"
            )
            Spacer(Modifier.height(14.dp))
            FeatureRow(
                Icons.Rounded.Lock,
                "对话不出本机",
                "推理在手机 CPU 上完成，聊天记录只存在本地"
            )
            Spacer(Modifier.height(14.dp))
            FeatureRow(
                Icons.Rounded.Hub,
                "OpenAI 兼容接口",
                "一键开启 HTTP 服务，让其他 App 接入你的模型"
            )

            Spacer(Modifier.height(28.dp))

            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AccentIcon(Icons.Rounded.Bolt, Palette.Teal)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("已识别本机配置", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            device.deviceName,
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatChip("内存", device.ramLabel, Modifier.weight(1f))
                    StatChip("大核", "${device.bigCores} 核", Modifier.weight(1f))
                    StatChip("可用存储", device.storageLabel, Modifier.weight(1f))
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Palette.Teal.copy(alpha = 0.08f))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Bolt, null, Modifier.size(16.dp), tint = Palette.Teal)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "为你推荐：${recommended.shortName}（约 ${recommended.approxMb} MB）",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.Teal
                    )
                }
            }

            Spacer(Modifier.height(30.dp))

            PrimaryButton(
                text = "开始使用",
                icon = Icons.AutoMirrored.Rounded.ArrowForward,
                modifier = Modifier.fillMaxWidth(),
                onClick = onStart
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "第一步需要先下载一个模型文件（约 400 MB 起），建议在 Wi-Fi 环境下进行。",
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextFaint,
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun FeatureRow(icon: ImageVector, title: String, desc: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.04f))
                .border(1.dp, Color.White.copy(alpha = 0.07f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(17.dp), tint = Palette.VioletSoft)
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
            Spacer(Modifier.height(2.dp))
            Text(desc, style = MaterialTheme.typography.bodyMedium, color = Palette.TextFaint)
        }
    }
}
