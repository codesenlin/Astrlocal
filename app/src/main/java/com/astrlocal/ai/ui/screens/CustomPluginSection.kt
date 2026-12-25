package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Terminal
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
import com.astrlocal.ai.core.plugin.CustomPlugin
import com.astrlocal.ai.ui.components.Dot
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * 自定义插件区（挂在「插件」页底部）。
 * 一条插件 = 指令 + 数据来源 + 回答风格 + 按钮，全部在手机上编辑，也可以让 AI 直接写。
 */
@Composable
fun CustomPluginSection(container: AppContainer) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CustomPluginBody(container)
    }
}

@Composable
private fun CustomPluginBody(container: AppContainer) {
    val store = container.pluginStore
    val plugins by store.plugins.collectAsState()
    var editing by remember { mutableStateOf<CustomPlugin?>(null) }
    var designing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CustomPlugin?>(null) }

    SectionHeader(
        "自定义插件",
        "自己做一条指令，例如 /天气：告诉它去哪找答案、怎么回答、底部放什么按钮"
    )

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Terminal, null, Modifier.size(18.dp), tint = Palette.Teal)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("插件在聊天和机器人里都能用", style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                Text(
                    "发「${plugins.firstOrNull()?.trigger ?: "/天气"} 舟山市 嵊泗县」这样的指令就会触发；输入法里打 / 也能看到提示。",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("新建插件", icon = Icons.Rounded.Add, modifier = Modifier.weight(1f)) {
                editing = CustomPlugin(name = "", trigger = "/", buttons = listOf("刷新"))
            }
            GhostButton("让 AI 写", icon = Icons.Rounded.AutoAwesome, modifier = Modifier.weight(1f)) {
                designing = true
            }
        }
    }

    plugins.forEach { p ->
        GlassCard(onClick = { editing = p }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(if (p.enabled) Palette.Green else Palette.TextFaint)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name.ifBlank { p.trigger }, style = MaterialTheme.typography.titleSmall, color = Palette.Text, maxLines = 1)
                        Spacer(Modifier.width(6.dp))
                        Pill(p.trigger, Palette.VioletSoft)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        p.desc.ifBlank { CustomPlugin.sourceLabel(p.source) },
                        style = MaterialTheme.typography.labelSmall,
                        color = Palette.TextFaint,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(checked = p.enabled, onCheckedChange = { store.setEnabled(p.id, it) })
                IconButton(onClick = { deleting = p }) {
                    Icon(Icons.Rounded.DeleteOutline, "删除", Modifier.size(18.dp), tint = Palette.TextFaint)
                }
            }
        }
    }

    val edit = editing
    if (edit != null) {
        PluginEditorDialog(
            initial = edit,
            onDismiss = { editing = null },
            onSave = { store.upsert(it); editing = null }
        )
    }

    if (designing) {
        PluginDesignerDialog(
            container = container,
            onDismiss = { designing = false },
            onCreated = { store.upsert(it); designing = false }
        )
    }

    val del = deleting
    if (del != null) {
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Palette.SurfaceHigh,
            title = { Text("删除插件", color = Palette.Text) },
            text = { Text("确定删除「${del.name.ifBlank { del.trigger }}」？", color = Palette.TextDim) },
            confirmButton = {
                TextButton(onClick = { store.remove(del.id); deleting = null }) { Text("删除", color = Palette.Rose) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消", color = Palette.TextDim) } }
        )
    }
}

/** 手填插件：指令、用法、数据来源、回答风格、按钮。 */
@Composable
fun PluginEditorDialog(
    initial: CustomPlugin,
    onDismiss: () -> Unit,
    onSave: (CustomPlugin) -> Unit
) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var trigger by rememberSaveable { mutableStateOf(initial.trigger) }
    var usage by rememberSaveable { mutableStateOf(initial.usage) }
    var desc by rememberSaveable { mutableStateOf(initial.desc) }
    var source by rememberSaveable { mutableStateOf(initial.source) }
    var url by rememberSaveable { mutableStateOf(initial.url) }
    var style by rememberSaveable { mutableStateOf(initial.style) }
    var buttons by rememberSaveable { mutableStateOf(initial.buttons.joinToString(",")) }
    var error by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        GlassCard(modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp), tint = Palette.VioletSoft)
                    Spacer(Modifier.width(8.dp))
                    Text(if (initial.trigger == "/") "新建插件" else "编辑插件", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                    Spacer(Modifier.weight(1f))
                    Text("关闭", color = Palette.TextDim, style = MaterialTheme.typography.labelMedium, modifier = Modifier.clickable { onDismiss() })
                }

                Spacer(Modifier.height(10.dp))
                Field("插件名", name, { name = it }, "例如 天气")
                Field("指令", trigger, { trigger = it.trim() }, "以 / 开头，例如 /天气", mono = true)
                Field("没带参数时的提示", usage, { usage = it }, "例如：请输入 /天气 城市 或 /天气 城市 区县", lines = 2)
                Field("说明", desc, { desc = it }, "一句话，列表里显示")

                Text("数据来源", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CustomPlugin.SOURCES.forEach { [id, label] ->
                        val on = source == id
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (on) Color.White else Palette.TextDim,
                            modifier = Modifier
                                .background(if (on) Palette.Violet else Palette.SurfaceHigh, RoundedCornerShape(8.dp))
                                .clickable { source = id }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }
                if (source == CustomPlugin.SOURCE_HTTP) {
                    Field("接口地址", url, { url = it }, "https://…?q={q}（{city} 与 {district} 也可用）", mono = true, lines = 2)
                }
                if (source == CustomPlugin.SOURCE_SEARCH) {
                    Text(
                        "会先用「设置 · 联网搜索」里选的服务查一次，再把结果交给模型复述。",
                        style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                Field("回答风格", style, { style = it }, "例如：先用一句话给结论，再列三条要点，不要超过 120 字", lines = 4)
                Field("按钮（逗号分隔，最多 2 个）", buttons, { buttons = it }, "刷新,复制", mono = true)

                if (error.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(error, color = Palette.Rose, style = MaterialTheme.typography.labelSmall)
                }

                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("取消", modifier = Modifier.weight(1f)) { onDismiss() }
                    PrimaryButton("保存", modifier = Modifier.weight(1f)) {
                        error = when {
                            trigger.isBlank() || !trigger.startsWith("/") -> "指令要以 / 开头"
                            trigger.contains(' ') -> "指令里不能有空格"
                            name.isBlank() -> "给插件起个名字"
                            source == CustomPlugin.SOURCE_HTTP && !url.startsWith("http") -> "自定义 URL 要以 http 开头"
                            else -> ""
                        }
                        if (error.isBlank()) {
                            onSave(
                                initial.copy(
                                    name = name.trim(),
                                    trigger = trigger.trim(),
                                    usage = usage.trim(),
                                    desc = desc.trim(),
                                    source = source,
                                    url = url.trim(),
                                    style = style.trim(),
                                    buttons = buttons.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.take(2)
                                        .ifEmpty { listOf("刷新") }
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 对话框：一句话需求 → AI 写出插件 JSON → 预览 → 保存。聊天页和插件页共用。 */
@Composable
fun PluginDesignerDialog(
    container: AppContainer,
    onDismiss: () -> Unit,
    onCreated: (CustomPlugin) -> Unit
) {
    val scope = rememberCoroutineScope()
    var need by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf<CustomPlugin?>(null) }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        GlassCard(modifier = Modifier.fillMaxWidth().heightIn(max = 620.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp), tint = Palette.Amber)
                    Spacer(Modifier.width(8.dp))
                    Text("创作属于你的机器人插件！", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "用一句话说清你要什么，AI 会写成一条指令。写好后可以在这里改，也能在「插件」页开关。",
                    style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = need,
                    onValueChange = { need = it },
                    placeholder = { Text("例如：做一个 /汇率 指令，输入 /汇率 美元 就告诉我现在美元兑人民币多少", style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                    textStyle = MaterialTheme.typography.bodySmall,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Palette.Violet,
                        unfocusedBorderColor = Palette.Stroke
                    )
                )

                val d = draft
                if (d != null) {
                    Spacer(Modifier.height(10.dp))
                    GlassCard(padding = 10.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Pill(d.trigger, Palette.Teal)
                            Spacer(Modifier.width(6.dp))
                            Text(d.name, style = MaterialTheme.typography.titleSmall, color = Palette.Text)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(d.desc.ifBlank { CustomPlugin.sourceLabel(d.source) }, style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                        if (d.usage.isNotBlank()) Text(d.usage, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
                        if (d.style.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text("回答风格：${d.style}", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint, maxLines = 3)
                        }
                        Text(
                            "来源：${CustomPlugin.sourceLabel(d.source)}" + if (d.buttons.isNotEmpty()) " · 按钮：${d.buttons.joinToString("/")}" else "",
                            style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint
                        )
                    }
                }

                if (error.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(error, color = Palette.Rose, style = MaterialTheme.typography.labelSmall)
                }

                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("取消", modifier = Modifier.weight(1f)) { onDismiss() }
                    PrimaryButton(
                        text = when {
                            busy -> "生成中…"
                            d == null -> "让 AI 写"
                            else -> "保存这个插件"
                        },
                        modifier = Modifier.weight(1f),
                        enabled = !busy
                    ) {
                        val cur = draft
                        if (cur != null) {
                            onCreated(cur)
                            return@PrimaryButton
                        }
                        if (need.isBlank()) {
                            error = "先说说你想要什么功能"
                            return@PrimaryButton
                        }
                        busy = true
                        error = ""
                        scope.launch {
                            val r = container.pluginDesigner.design(need)
                            busy = false
                            r.onSuccess { draft = it }
                                .onFailure { error = it.message ?: "生成失败" }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    mono: Boolean = false,
    lines: Int = 1
) {
    Spacer(Modifier.height(8.dp))
    Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
    Spacer(Modifier.height(3.dp))
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        placeholder = { Text(placeholder, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = lines == 1,
        maxLines = lines,
        textStyle = MaterialTheme.typography.bodySmall.copy(
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            fontSize = if (mono) 12.5.sp else 13.sp
        ),
        keyboardOptions = KeyboardOptions(imeAction = if (lines == 1) ImeAction.Next else ImeAction.Default),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Palette.Violet,
            unfocusedBorderColor = Palette.Stroke
        )
    )
}
