package com.astrlocal.ai.ui.components

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.astrlocal.ai.ui.theme.Palette

/** 用 B 站 App 打开用户主页；没装 B 站就退回浏览器 */
object BiliLink {
    fun open(context: Context, mid: String) {
        val candidates = listOf(
            "bilibili://space/$mid",
            "bilibili://author/$mid",
            "https://space.bilibili.com/$mid"
        )
        for (uri in candidates) {
            val launched = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, uri.toUri())
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (launched) return
        }
        // 全部都打不开：静默放弃，不崩溃
    }
}

/**
 * 作者卡片：
 *  第一行：作者：皓影子帝的大肥鱼   [关注按钮]  → mid = 3747577897947004
 *  分隔线
 *  第二行：发布：皓影子帝ovo       [关注按钮]  → mid = 3546594423080960
 */
@Composable
fun AuthorCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current

    GlassCard(modifier = modifier.fillMaxWidth()) {
        Text(
            "关于作者",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )

        Spacer(Modifier.height(10.dp))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "作者：皓影子帝的大肥鱼",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = Palette.Text
            )
            Pill(
                "+ 关注",
                Palette.Rose,
                filled = true,
                modifier = Modifier.clickable { BiliLink.open(context, "3747577897947004") }
            )
        }

        DividerLine(Modifier.padding(vertical = 10.dp))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "发布：皓影子帝ovo",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = Palette.Text
            )
            Pill(
                "+ 关注",
                Palette.Rose,
                filled = true,
                modifier = Modifier.clickable { BiliLink.open(context, "3546594423080960") }
            )
        }

        Spacer(Modifier.height(10.dp))

        Text(
            "点击『关注』会打开哔哩哔哩 App 的对应主页",
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 10.5.sp),
            color = Palette.TextFaint
        )
    }
}
