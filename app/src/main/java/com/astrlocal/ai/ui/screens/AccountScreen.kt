package com.astrlocal.ai.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.launch

// 账号：邮箱注册 / 登录，账号统一显示为「AstrLocal账号」。
@Composable
fun AccountScreen(container: AppContainer) {
    val account by container.account.state.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var email by remember(account.email) { mutableStateOf(account.email) }
    var code by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 28.dp)
    ) {
        item {
            SectionHeader("AstrLocal账号", "注册需要邮箱 · 账号统一显示为 AstrLocal账号")
            Spacer(Modifier.height(10.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                if (account.loggedIn) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(46.dp).clip(CircleShape).background(Palette.Violet),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("A", color = Color(0xFF0B0F18), fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(account.displayName, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                            Text(account.email, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                        }
                        Pill("已登录", Palette.Green, filled = true)
                    }
                    Spacer(Modifier.height(12.dp))
                    GhostButton("退出登录", Modifier.fillMaxWidth(), Icons.Rounded.Logout) {
                        container.account.logout()
                        msg = "已退出登录"
                    }
                } else {
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it.trim() },
                        singleLine = true,
                        label = { Text("邮箱") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    GhostButton(
                        "发送验证码",
                        Modifier.fillMaxWidth(),
                        Icons.Rounded.Mail,
                        enabled = email.isNotBlank() && !busy
                    ) {
                        busy = true
                        msg = "正在发送验证码…"
                        scope.launch {
                            container.account.sendCode(email).fold(
                                onSuccess = { msg = it.ifBlank { "验证码已发送，请查收邮箱" } },
                                onFailure = { msg = "发送失败：${it.message ?: "网络错误"}" }
                            )
                            busy = false
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.filter(Char::isDigit).take(8) },
                        singleLine = true,
                        label = { Text("邮箱验证码（服务端不需要可留空）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton(
                        "注册 / 登录",
                        Modifier.fillMaxWidth(),
                        Icons.Rounded.Login,
                        enabled = email.isNotBlank() && !busy
                    ) {
                        busy = true
                        msg = "正在提交…"
                        scope.launch {
                            container.account.register(email, code).fold(
                                onSuccess = {
                                    msg = it.ifBlank { "注册成功" }
                                    code = ""
                                    Toast.makeText(ctx, "AstrLocal账号 登录成功", Toast.LENGTH_SHORT).show()
                                },
                                onFailure = { msg = "注册失败：${it.message ?: "网络错误"}" }
                            )
                            busy = false
                        }
                    }
                }
                if (msg.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(msg, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("关于账号", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.height(6.dp))
                Text(
                    "账号统一显示为「AstrLocal账号」。注册需要邮箱，验证码发到该邮箱；" +
                        "接口地址 cat-email.cnplaymc.xyz（POST JSON，邮箱字段 target）。" +
                        "登录状态只保存在本机，退出登录不会删除服务端记录。",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
        }
    }
}
