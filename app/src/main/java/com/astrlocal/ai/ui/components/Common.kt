package com.astrlocal.ai.ui.components

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrlocal.ai.core.Backgrounds
import com.astrlocal.ai.core.Fit
import com.astrlocal.ai.ui.theme.AccentGradient
import com.astrlocal.ai.ui.theme.CardGradient
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AuroraBackground(
    modifier: Modifier = Modifier,
    background: Boolean = false,
    dim: Float = 0.35f,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    // 用户背景图：只有设置里开了背景且文件还在时才加载；失败就退回原来的光斑背景
    val bitmap by produceState<android.graphics.Bitmap?>(null, background) {
        value = if (background && Backgrounds.exists(context)) {
            withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(Backgrounds.file(context).absolutePath) }.getOrNull()
            }
        } else null
    }
    // 背景里缓慢漂移的光斑：不用图片，纯 Canvas 画，换配色时自动跟着变
    val drift = rememberInfiniteTransition(label = "aurora")
    val phase by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "phase"
    )
    Box(
        modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Palette.BgElevated, Palette.Bg, Palette.Bg)
                )
            )
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = dim.coerceIn(0f, 0.85f)))
            )
        } else Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // 左上：主色光晕，随 phase 慢慢呼吸
            val c1 = Offset(w * (0.10f + 0.05f * phase), -h * 0.05f + h * 0.05f * phase)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Palette.Violet.copy(alpha = 0.20f + 0.06f * phase), Color.Transparent),
                    center = c1,
                    radius = w * 0.85f
                ),
                radius = w * 0.85f,
                center = c1
            )

            // 右上：第二强调色
            val c2 = Offset(w * (1.02f - 0.06f * phase), h * 0.14f + h * 0.05f * phase)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Palette.Teal.copy(alpha = 0.12f), Color.Transparent),
                    center = c2,
                    radius = w * 0.70f
                ),
                radius = w * 0.70f,
                center = c2
            )

            // 底部：一点暖光，避免下半屏发死
            val c3 = Offset(w * 0.5f, h * (1.06f - 0.03f * phase))
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Palette.Violet.copy(alpha = 0.09f), Color.Transparent),
                    center = c3,
                    radius = w * 0.95f
                ),
                radius = w * 0.95f,
                center = c3
            )

            // 细网点：很淡的一层纹理，让大片留白不那么空
            val step = 36.dp.toPx()
            val dotColor = Palette.Text.copy(alpha = if (Palette.isDark) 0.035f else 0.05f)
            var y = step
            while (y < h) {
                var x = step
                while (x < w) {
                    drawCircle(dotColor, radius = 1.05f, center = Offset(x, y))
                    x += step
                }
                y += step
            }
        }
        content()
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    shape: Shape = RoundedCornerShape(20.dp),
    borderColor: Color = Palette.Stroke,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val base = modifier
        .clip(shape)
        .background(CardGradient)
        .border(1.dp, Brush.linearGradient(listOf(borderColor, borderColor.copy(alpha = 0.18f))), shape)

    val clickable = if (onClick != null) {
        base.then(Modifier.clickable { onClick() })
    } else base

    Column(clickable.padding(padding), content = content)
}

// modifier 放最后而不是第一个可选参数：调用点普遍按 (title, subtitle) 位置传参，
// 调序会波及几十处调用；Compose 的 ModifierParameter 规则在此按设计豁免。
@SuppressLint("ModifierParameter")
@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = Palette.Text)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextFaint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) trailing()
    }
}

@SuppressLint("ModifierParameter")
@Composable
fun Pill(
    text: String,
    color: Color = Palette.Teal,
    filled: Boolean = false,
    modifier: Modifier = Modifier
) {
    Box(
        modifier
            .clip(CircleShape)
            .background(if (filled) color.copy(alpha = 0.18f) else Color.Transparent)
            .border(1.dp, color.copy(alpha = 0.45f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun FitBadge(fit: Fit) {
    val color = when (fit) {
        Fit.RECOMMENDED -> Palette.Green
        Fit.GOOD -> Palette.Teal
        Fit.HEAVY -> Palette.Amber
        Fit.UNSUPPORTED -> Palette.Rose
    }
    Pill(fit.label, color, filled = true)
}

@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 20.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Palette.Violet,
            contentColor = Color.White,
            disabledContainerColor = Palette.SurfaceHigh,
            disabledContentColor = Palette.TextFaint
        )
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun GhostButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Palette.Stroke),
        contentPadding = PaddingValues(horizontal = 18.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.TextDim)
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun StatChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    accent: Color = Palette.Text
) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.035f))
            .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.titleMedium, color = accent, maxLines = 1)
    }
}

@Composable
fun GradientTitle(text: String, modifier: Modifier = Modifier, size: Int = 26) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.displaySmall.copy(fontSize = size.sp, fontWeight = FontWeight.Bold),
        color = Palette.Text
    )
}

@Composable
fun DividerLine(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    listOf(Color.Transparent, Palette.Stroke.copy(alpha = 0.8f), Color.Transparent)
                )
            )
    )
}

@Composable
fun Dot(color: Color, size: Dp = 8.dp, glow: Boolean = true) {
    Box(
        Modifier
            .size(if (glow) size + 6.dp else size)
            .clip(CircleShape)
            .background(if (glow) color.copy(alpha = 0.16f) else Color.Transparent),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(color))
    }
}

@Composable
fun AccentIcon(icon: ImageVector, tint: Color = Palette.VioletSoft, size: Dp = 20.dp) {
    Box(
        Modifier
            .size(size + 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(tint.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, Modifier.size(size), tint = tint)
    }
}

@Composable
fun GradientLine(modifier: Modifier = Modifier, height: Dp = 2.dp) {
    Box(modifier.fillMaxWidth().height(height).background(AccentGradient))
}
