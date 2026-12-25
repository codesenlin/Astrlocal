package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.bot.BotLog
import com.astrlocal.ai.core.bot.PlatformConfig
import com.astrlocal.ai.core.bot.QQOfficialPlatform
import com.astrlocal.ai.core.bot.QqGroupAdmin
import com.astrlocal.ai.ui.components.Dot
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import com.astrlocal.ai.ui.rememberClipText
import androidx.compose.runtime.collectAsState

/**
 * QQ 官方机器人的「群管理」面板。
 *
 * 文档依据（bot.q.qq.com/wiki/develop/api-v2 · 群聊管理）：
 *  - 群成员批量移除  POST /v2/groups/{group_openid}/batch_remove_members
 *  - 设置成员禁言    POST /v2/groups/{group_openid}/restrict_chat_setting
 *  - 撤回群消息      DELETE /v2/groups/{group_openid}/messages/{message_id}
 *  - 群黑名单        POST /v2/groups/{group_openid}/member_blacklist
 * 每个动作都受「设置」里的开关控制，关掉就灰着不能点。
 */
@Composable
fun QqGroupPanel(container: AppContainer, cfg: PlatformConfig, onDismiss: () -> Unit) {
    val settings by container.settings.state.collectAsState()
    val traffic by container.bot.traffic.collectAsState()
    val platform = container.bot.platformRuntime(cfg.id) as? QQOfficialPlatform
    val scope = rememberCoroutineScope()

    // 从最近的群消息里猜一个 group_openid，省得用户自己去找
    val knownGroups = remember(traffic) {
        traffic.mapNotNull { line ->
            val idx = line.text.indexOf("qq:group:")
            if (idx < 0) null else line.text.substring(idx + "qq:group:".length).takeWhile { it.isLetterOrDigit() }
        }.distinct()
    }

    var group by rememberSaveable { mutableStateOf(knownGroups.firstOrNull().orEmpty()) }
    var info by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var members by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    fun run(action: String, block: suspend () -> QqGroupAdmin.AdminResult) {
        if (busy) return
        busy = true
        status = "$action…"
        scope.launch {
            val r = block()
            status = if (r.ok) "$action 成功" else "$action 失败：${r.message}"
            if (r.ok && r.raw.isNotBlank() && r.raw.length > 2) info = r.raw.take(1200)
            busy = false
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        GlassCard(modifier = Modifier.fillMaxWidth().heightIn(max = 620.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Groups, null, Modifier.size(18.dp), tint = Palette.VioletSoft)
                Spacer(Modifier.width(8.dp))
                Text("QQ 群管理", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.weight(1f))
                Pill(if (platform?.state?.collectAsState()?.value?.phase?.name == "ONLINE") "已连接" else "未连接", Palette.Teal)
                Spacer(Modifier.width(8.dp))
                Text("关闭", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.clickable { onDismiss() })
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "踢人 / 禁言要求机器人是群管理员，并在 q.qq.com 后台打开「移除群成员」「禁言成员」权限。" +
                    "openid 不是 QQ 号，只能用接口查（下面「拉取成员」）。",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint
            )

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = group,
                onValueChange = { group = it.trim() },
                label = { Text("群 openid", style = MaterialTheme.typography.labelSmall) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
            )
            if (knownGroups.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    knownGroups.take(3).forEach { g ->
                        Text(
                            g.take(10) + "…",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = Palette.Teal,
                            modifier = Modifier
                                .background(Palette.SurfaceHigh, RoundedCornerShape(6.dp))
                                .clickable { group = g }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton("群信息", icon = Icons.Rounded.Refresh) {
                    run("拉取群信息") {
                        platform?.groupInfo(group) ?: QqGroupAdmin.AdminResult(false, "平台还没启动，先开启机器人")
                    }
                }
                GhostButton("拉取成员", icon = Icons.Rounded.Groups) {
                    run("拉取成员") {
                        val p = platform ?: return@run QqGroupAdmin.AdminResult(false, "平台还没启动")
                        val r = p.groupMembers(group)
                        if (r.ok) {
                            members = parseMembers(r.raw)
                            info = "成员 ${members.size} 个"
                        }
                        r
                    }
                }
            }

            if (status.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (status.contains("成功")) Palette.Green else Palette.Amber
                )
            }
            if (info.isNotBlank() && members.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    info,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = Palette.TextFaint,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.height(6.dp))
            // 权限开关：关掉后对应按钮不可点
            SwitchRow("允许踢人", settings.qqAdminKick) { v -> container.settings.update { it.copy(qqAdminKick = v) } }
            SwitchRow("允许禁言 / 解禁", settings.qqAdminMute) { v -> container.settings.update { it.copy(qqAdminMute = v) } }
            SwitchRow("允许撤回我的消息", settings.qqAdminRecall) { v -> container.settings.update { it.copy(qqAdminRecall = v) } }
            SwitchRow("允许黑名单", settings.qqAdminBlacklist) { v -> container.settings.update { it.copy(qqAdminBlacklist = v) } }

            Spacer(Modifier.height(6.dp))
            if (members.isEmpty()) {
                Text("还没有成员列表。填好群 openid 后点「拉取成员」。", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                    items(members, key = { it.first }) { [openid, nick] ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(nick.ifBlank { "（无昵称）" }, style = MaterialTheme.typography.bodySmall, color = Palette.Text)
                                Text(openid, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), color = Palette.TextFaint, maxLines = 1)
                            }
                            IconButton(
                                enabled = settings.qqAdminMute && !busy,
                                onClick = { run("禁言") { platform?.muteMember(group, openid, 600) ?: QqGroupAdmin.AdminResult(false, "平台还没启动") } }
                            ) { Icon(Icons.AutoMirrored.Rounded.VolumeOff, "禁言10分钟", Modifier.size(18.dp), tint = if (settings.qqAdminMute) Palette.Amber else Palette.TextFaint) }
                            IconButton(
                                enabled = settings.qqAdminMute && !busy,
                                onClick = { run("解禁") { platform?.unmuteMember(group, openid) ?: QqGroupAdmin.AdminResult(false, "平台还没启动") } }
                            ) { Icon(Icons.AutoMirrored.Rounded.VolumeUp, "解除禁言", Modifier.size(18.dp), tint = if (settings.qqAdminMute) Palette.Teal else Palette.TextFaint) }
                            IconButton(
                                enabled = settings.qqAdminBlacklist && !busy,
                                onClick = { run("拉黑") { platform?.setBlacklist(group, openid, true) ?: QqGroupAdmin.AdminResult(false, "平台还没启动") } }
                            ) { Icon(Icons.Rounded.Block, "拉黑", Modifier.size(18.dp), tint = if (settings.qqAdminBlacklist) Palette.Rose else Palette.TextFaint) }
                            PrimaryButton(
                                text = "踢出",
                                enabled = settings.qqAdminKick && !busy,
                                onClick = { run("踢出") { platform?.kickMembers(group, listOf(openid)) ?: QqGroupAdmin.AdminResult(false, "平台还没启动") } }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "撤回：机器人只能撤回自己发的消息。把消息 id 填进「追踪」里看到的那条即可（暂未做输入框，先用接口）。",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint
            )
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.height(28.dp))
    }
}

/** 从成员列表 JSON 里取 (openid, 昵称)。字段名在不同版本里略有差异，逐个试。 */
private fun parseMembers(raw: String): List<Pair<String, String>> = runCatching {
    val root = org.json.JSONObject(raw)
    val arr = root.optJSONArray("members") ?: root.optJSONArray("data") ?: return emptyList()
    (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optString("member_openid", o.optString("openid", o.optString("user_openid", "")))
        val nick = o.optString("nick", o.optString("nickname", o.optString("username", "")))
        if (id.isBlank()) null else id to nick
    }
}.getOrDefault(emptyList())

/** QQ 平台的事件追踪：群里到底有没有事件过来，一眼就能看出来。 */
@Composable
fun QqTraceDialog(container: AppContainer, cfg: PlatformConfig, onDismiss: () -> Unit) {
    val platform = container.bot.platformRuntime(cfg.id) as? QQOfficialPlatform
    val fallback = remember { MutableStateFlow<List<String>>(emptyList()) }
    val traceFlow = platform?.trace ?: fallback
    val trace by traceFlow.collectAsState()
    val logs by container.bot.logs.collectAsState()
    val mine: List<BotLog> = remember(logs, cfg.id) {
        logs.filter { it.text.contains("QQ") || it.text.contains("群") }.take(20)
    }

    Dialog(onDismissRequest = onDismiss) {
        GlassCard(modifier = Modifier.fillMaxWidth().heightIn(max = 620.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(if (platform == null) Palette.TextFaint else Palette.Teal)
                Spacer(Modifier.width(8.dp))
                Text("QQ 诊断", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.weight(1f))
                Text("关闭", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.clickable { onDismiss() })
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "先看「事件计数」：在群里 @ 机器人后点刷新，如果 GROUP_AT_MESSAGE_CREATE 一直是 0，" +
                    "说明平台根本没推消息（权限/机器人不在群里）；如果是 0 以上但没回复，就看下面的发送错误。",
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint
            )
            Spacer(Modifier.height(8.dp))

            LazyColumn(Modifier.fillMaxWidth()) {
                item {
                    // ---- 诊断报告 ----
                    val report = remember { mutableStateOf(platform?.report() ?: "机器人未运行") }
                    val clipText = rememberClipText()
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val scope = rememberCoroutineScope()
                    val testText = remember { mutableStateOf("这是一条来自 AstrLocal 的测试消息") }
                    val testConv = remember { mutableStateOf("") }
                    val testResult = remember { mutableStateOf("") }
                    var sending by remember { mutableStateOf(false) }

                    Text("诊断报告", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                    Text(
                        report.value,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.5.sp),
                        color = Palette.TextDim,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Palette.Bg, RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton("刷新诊断", Modifier.weight(1f)) { report.value = platform?.report() ?: "机器人未运行" }
                        GhostButton("复制全部", Modifier.weight(1f)) {
                            clipText(report.value + "\n\n" + trace.joinToString("\n"))
                            android.widget.Toast.makeText(ctx, "诊断信息已复制", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text("发送测试消息", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                    OutlinedTextField(
                        value = testConv.value,
                        onValueChange = { testConv.value = it.trim() },
                        label = { Text("群 openid（从事件追踪里复制，或填 qq:group:xxx）", fontSize = 11.sp) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = testText.value,
                        onValueChange = { testText.value = it },
                        label = { Text("内容", fontSize = 11.sp) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    GhostButton(
                        if (sending) "发送中…" else "发送并显示原始响应",
                        Modifier.fillMaxWidth()
                    ) {
                        val p = platform ?: return@GhostButton
                        val conv = testConv.value.ifBlank { "" }
                        val id = when {
                            conv.startsWith("qq:") -> conv
                            conv.isBlank() -> ""
                            else -> "qq:group:$conv"
                        }
                        if (id.isBlank()) {
                            testResult.value = "先填群 openid"
                            return@GhostButton
                        }
                        sending = true
                        scope.launch {
                            testResult.value = p.testSend(id, testText.value)
                            sending = false
                        }
                    }
                    if (testResult.value.isNotBlank()) {
                        Text(
                            testResult.value,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.sp),
                            color = if (testResult.value.startsWith("HTTP 2")) Palette.Green else Palette.Rose,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Palette.Bg, RoundedCornerShape(8.dp))
                                .padding(8.dp)
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    Text("事件流水（最新在上）", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                }
                if (trace.isEmpty()) {
                    item {
                        Text("还没有事件。先让机器人连上，再在群里 @ 它一次。", color = Palette.Amber, style = MaterialTheme.typography.labelMedium)
                    }
                }
                items(trace) { line ->
                    Text(
                        line,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.5.sp),
                        color = if (line.contains("REJECT") || line.contains("失败")) Palette.Rose else Palette.TextDim,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
                if (mine.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(8.dp))
                        Text("相关日志", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                    }
                    items(mine) { l ->
                        Text(
                            "${l.time} ${l.text}",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = Palette.TextFaint,
                            modifier = Modifier.padding(vertical = 1.dp)
                        )
                    }
                }
            }
        }
    }
}

/** 让陌生人也能用的空态提示（保持与其它页面一致的外观）。 */
@Composable
internal fun QqNote(text: String, color: Color = Palette.TextFaint) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = color)
}
