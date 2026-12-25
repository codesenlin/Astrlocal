package com.astrlocal.ai.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.CrashGuard
import com.astrlocal.ai.ui.components.AuroraBackground
import com.astrlocal.ai.ui.components.DividerLine
import com.astrlocal.ai.ui.components.Dot
import com.astrlocal.ai.ui.components.GradientLine
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.screens.AccountScreen
import com.astrlocal.ai.ui.screens.ApiScreen
import com.astrlocal.ai.ui.screens.ChatScreen
import com.astrlocal.ai.ui.screens.DevScreen
import com.astrlocal.ai.ui.screens.ConsoleScreen
import com.astrlocal.ai.ui.screens.CronScreen
import com.astrlocal.ai.ui.screens.KnowledgeScreen
import com.astrlocal.ai.ui.screens.ModelHubScreen
import com.astrlocal.ai.ui.screens.OnboardingScreen
import com.astrlocal.ai.ui.screens.PersonaScreen
import com.astrlocal.ai.ui.screens.PlatformsScreen
import com.astrlocal.ai.ui.screens.PluginsScreen
import com.astrlocal.ai.ui.screens.SandboxScreen
import com.astrlocal.ai.ui.screens.SettingsScreen
import com.astrlocal.ai.ui.screens.GboxScreen
import com.astrlocal.ai.ui.screens.DevOptionsScreen
import com.astrlocal.ai.ui.screens.StickerScreen
import com.astrlocal.ai.ui.screens.SubAgentScreen
import com.astrlocal.ai.ui.theme.AccentGradient
import com.astrlocal.ai.ui.theme.AccentGradientSoft
import com.astrlocal.ai.ui.theme.Palette

enum class Screen(val title: String, val icon: ImageVector, val group: String) {
    Chat("对话", Icons.Rounded.ChatBubbleOutline, "工作区"),
    Models("模型", Icons.Rounded.Memory, "工作区"),
    Api("接口", Icons.Rounded.CloudQueue, "工作区"),
    Console("控制台", Icons.Rounded.Terminal, "工作区"),
    Settings("设置", Icons.Rounded.Tune, "工作区"),
    Account("账号", Icons.Rounded.AccountCircle, "工作区"),

    Platforms("消息平台", Icons.Rounded.SmartToy, "机器人"),
    Plugins("插件", Icons.Rounded.Extension, "机器人"),
    Persona("人格", Icons.Rounded.Face, "机器人"),
    Knowledge("知识库", Icons.Rounded.MenuBook, "机器人"),
    Cron("定时任务", Icons.Rounded.Schedule, "机器人"),
    SubAgent("子代理", Icons.Rounded.Hub, "机器人"),
    Stickers("表情包", Icons.Rounded.EmojiEmotions, "机器人"),
    Gbox("GBox", Icons.Rounded.Apps, "机器人"),
    Developers("开发者模式", Icons.Rounded.BugReport, "开发"),
    Dev("开发环境", Icons.Rounded.Code, "开发"),
    Sandbox("Linux 沙箱", Icons.Rounded.Terminal, "开发")
}

@Composable
fun AppRoot(container: AppContainer) {
    val settings by container.settings.state.collectAsState()
    val engine by container.engine.state.collectAsState()
    var onboarded by rememberSaveable { mutableStateOf(settings.onboarded) }
    var screen by rememberSaveable { mutableStateOf(Screen.Models) }
    var drawerOpen by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var crash by remember { mutableStateOf<String?>(null) }

    // Surface the previous crash (if any) on next launch, so a bug report costs one tap.
    LaunchedEffect(Unit) {
        crash = CrashGuard.peek(context)
    }

    // Flight recorder: every screen change lands in a small file, so an LMK kill or a native
    // abort (neither leaves a Java stack) still shows where the user was.
    LaunchedEffect(screen) {
        CrashGuard.note(context, "打开 ${screen.title}")
    }

    if (crash != null) {
        AlertDialog(
            onDismissRequest = { CrashGuard.clear(context); crash = null },
            title = { Text("上次运行异常退出") },
            text = {
                Text(
                    crash!!.take(1200),
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextDim
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(crash!!))
                }) { Text("复制") }
            },
            dismissButton = {
                TextButton(onClick = { CrashGuard.clear(context); crash = null }) { Text("忽略") }
            }
        )
    }

    if (!onboarded) {
        OnboardingScreen(
            container = container,
            onStart = {
                container.settings.update { it.copy(onboarded = true) }
                onboarded = true
                screen = Screen.Models
            }
        )
        return
    }

    BackHandler(enabled = drawerOpen || screen != Screen.Chat) {
        if (drawerOpen) drawerOpen = false else screen = Screen.Chat
    }

    AuroraBackground(background = settings.bgImage, dim = settings.bgDim) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            TopBar(screen = screen, engineLoaded = engine.loaded, onMenu = { drawerOpen = true })
            GradientLine(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .height(1.dp)
            )
            Box(Modifier.fillMaxSize()) {
                when (screen) {
                    Screen.Chat -> ChatScreen(
                        container = container,
                        onOpenDrawer = { drawerOpen = true },
                        onManageModels = { screen = Screen.Models }
                    )
                    Screen.Models -> ModelHubScreen(container, onGoChat = { screen = Screen.Chat })
                    Screen.Api -> ApiScreen(container)
                    Screen.Console -> ConsoleScreen(container)
                    Screen.Settings -> SettingsScreen(container)
                    Screen.Account -> AccountScreen(container)
                    Screen.Platforms -> PlatformsScreen(container)
                    Screen.Plugins -> PluginsScreen(container)
                    Screen.Persona -> PersonaScreen(container)
                    Screen.Knowledge -> KnowledgeScreen(container)
                    Screen.Cron -> CronScreen(container)
                    Screen.SubAgent -> SubAgentScreen(container)
                    Screen.Stickers -> StickerScreen(container)
                    Screen.Gbox -> GboxScreen(container)
                    Screen.Developers -> DevOptionsScreen(container)
                    Screen.Dev -> DevScreen(container)
                    Screen.Sandbox -> SandboxScreen(container) { screen = Screen.Chat }
                }
            }
        }

        // scrim
        AnimatedVisibility(
            visible = drawerOpen,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(160))
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable { drawerOpen = false }
            )
        }

        // right side drawer
        AnimatedVisibility(
            visible = drawerOpen,
            enter = slideInHorizontally(tween(260)) { it },
            exit = slideOutHorizontally(tween(220)) { it },
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            SidePanel(
                container = container,
                current = screen,
                onSelect = { drawerOpen = false; screen = it },
                onClose = { drawerOpen = false }
            )
        }
    }
}

@Composable
private fun TopBar(screen: Screen, engineLoaded: Boolean, onMenu: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    screen.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Palette.Text
                )
                Spacer(Modifier.width(10.dp))
                if (screen == Screen.Chat) {
                    Pill(
                        if (engineLoaded) "本地运行" else "未载入",
                        if (engineLoaded) Palette.Green else Palette.Amber
                    )
                }
            }
            Text(
                when (screen) {
                    Screen.Chat -> "完全离线 · 数据不出本机"
                    Screen.Models -> "从 ModelScope 下载并管理本地模型"
                    Screen.Api -> "OpenAI 兼容接口 · 局域网共享"
                    Screen.Console -> "运行状态与实时日志"
                    Screen.Settings -> "推理参数与偏好"
                    Screen.Account -> "AstrLocal账号 · 邮箱注册 / 登录"
                    Screen.Platforms -> "把 Telegram / QQ / Discord 接到本机模型"
                    Screen.Plugins -> "指令与自动能力的开关"
                    Screen.Persona -> "机器人以什么身份说话"
                    Screen.Knowledge -> "本地文档检索，回答有据可依"
                    Screen.Cron -> "到点主动发消息"
                    Screen.SubAgent -> "专职角色，随时 /ask"
                    Screen.Stickers -> "给机器人收藏表情包，AI 会按名字用它们"
                    Screen.Gbox -> "用无障碍把消息转给 Gemini / ChatGPT 等外部 AI 应用"
                    Screen.Developers -> "实验功能（确认后再移到侧边栏）"
                    Screen.Dev -> "真跑 shell、打包工程"
                    Screen.Sandbox -> "内置 Alpine，uname / apk / gcc 都能跑"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextFaint
            )
        }
        IconButton(onClick = onMenu) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Menu, "菜单", tint = Palette.Text, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * The drawer used to be a fixed Column: on a 720p phone the navigation block plus the footer
 * simply did not fit and nothing could scroll, so everything below the fold was unreachable.
 * It is now one LazyColumn (whole panel scrolls) and the width adapts to the screen.
 */
@Composable
private fun SidePanel(
    container: AppContainer,
    current: Screen,
    onSelect: (Screen) -> Unit,
    onClose: () -> Unit
) {
    val settings by container.settings.state.collectAsState()
    val engine by container.engine.state.collectAsState()
    val sessions by container.chat.sessions.collectAsState()
    val activeId by container.chat.activeId.collectAsState()
    val running by container.bot.running.collectAsState()
    val installed by container.models.installed.collectAsState()
    val platforms by container.botStore.platforms.collectAsState()
    val account by container.account.state.collectAsState()
    val api = container.api

    BoxWithConstraints(Modifier.fillMaxHeight()) {
        val panelWidth = if (maxWidth < 400.dp) maxWidth * 0.94f else 320.dp
        val groups = Screen.entries.filter { s ->
            when (s) {
                Screen.Gbox -> settings.gboxExperimental
                Screen.Developers -> settings.devUnlocked
                else -> true
            }
        }.groupBy { it.group }

        LazyColumn(
            Modifier
                .fillMaxHeight()
                .width(panelWidth)
                .background(Brush.horizontalGradient(listOf(Color(0xFF0C1220), Color(0xFF070A11))))
                .border(
                    1.dp,
                    Palette.Stroke.copy(alpha = 0.5f),
                    RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
                )
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 20.dp)
        ) {
            item(key = "brand") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(AccentGradient),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("A", color = Color(0xFF0B0F18), fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("AstrLocal", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(
                            if (account.loggedIn) account.displayName else "手机上的私有 AI",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                    Text(
                        "收起",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint,
                        modifier = Modifier.clickable { onClose() }.padding(6.dp)
                    )
                }
                Spacer(Modifier.height(16.dp))
            }

            groups.forEach { (group, groupScreens) ->
                item(key = "gh_$group") {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(group, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                        if (group == "机器人") {
                            Pill(
                                if (running) "运行中" else "未启动",
                                if (running) Palette.Green else Palette.TextFaint
                            )
                        }
                    }
                }
                items(groupScreens, key = { "nav_${it.name}" }) { item ->
                    val selected = item == current
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 1.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (selected) Modifier.background(AccentGradientSoft)
                                else Modifier
                            )
                            .clickable { onSelect(item) }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            item.icon, null, Modifier.size(18.dp),
                            tint = if (selected) Palette.VioletSoft else Palette.TextFaint
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (selected) Palette.Text else Palette.TextDim
                        )
                        Spacer(Modifier.weight(1f))
                        if (item == Screen.Models && installed.isNotEmpty()) {
                            Pill("${installed.size}", Palette.Teal)
                        }
                        if (item == Screen.Platforms) {
                            val enabled = platforms.count { it.enabled }
                            if (enabled > 0) Pill("$enabled", Palette.VioletSoft)
                        }
                    }
                }
                item(key = "gs_$group") { Spacer(Modifier.height(12.dp)) }
            }

            item(key = "sessions_header") {
                DividerLine()
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("会话", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
                    Icon(
                        Icons.Rounded.Add, "新建", Modifier.size(18.dp).clickable {
                            container.chat.newSession()
                            onSelect(Screen.Chat)
                        }, tint = Palette.TextDim
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            items(sessions, key = { "s_${it.id}" }) { s ->
                val isActive = s.id == activeId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .then(if (isActive) Modifier.background(Color.White.copy(alpha = 0.05f)) else Modifier)
                        .clickable {
                            container.chat.select(s.id)
                            onSelect(Screen.Chat)
                        }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        s.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isActive) Palette.Text else Palette.TextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        Icons.Rounded.DeleteOutline, "删除",
                        Modifier
                            .size(16.dp)
                            .clickable { container.chat.delete(s.id) },
                        tint = Palette.TextFaint
                    )
                }
            }

            item(key = "footer") {
                Spacer(Modifier.height(14.dp))
                DividerLine()
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (engine.loaded) Palette.Green else Palette.Amber)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            engine.modelTitle.ifBlank { "未载入模型" },
                            style = MaterialTheme.typography.labelLarge,
                            color = Palette.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (engine.loaded) "上下文 ${engine.nCtx} · ${"%.1f".format(engine.tokensPerSec)} tok/s"
                            else "前往「模型」下载",
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextFaint
                        )
                    }
                    Icon(Icons.Rounded.Bolt, null, Modifier.size(16.dp), tint = Palette.Teal)
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (api != null) Palette.Teal else Palette.TextFaint)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (api != null) "API ${api.lanUrl}" else "API 未启动 · 端口 ${settings.serverPort}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
