package com.astrlocal.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.sandbox.ProotSandbox
import com.astrlocal.ai.ui.components.GhostButton
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val Mono = FontFamily.Monospace

private const val MAX_LINES = 600

private enum class Kind { Cmd, Out, Err, Info }

private data class TermLine(val text: String, val kind: Kind)

private val HELP = listOf(
    "uname -a             内核与架构",
    "cat /etc/alpine-release   guest 版本",
    "apk update && apk add --no-cache gcc   装编译器（约 100MB，要网）",
    "apk add --no-cache python3           Alpine 自带的 python3",
    "ls /host              App 的私有目录（文件和模型都在这里）",
    "echo \$PATH            guest 的 PATH 是 Alpine 的",
    "clear                 清屏",
    "每条命令都是一个新的 proot 进程；cd 由界面记住，不需要你手动拼路径"
)

/**
 * Linux 沙箱终端：Alpine rootfs + PRoot，全部在 App 私有目录里，不装 Termux。
 *
 * 这里的所有阻塞动作（解包、起 proot）都在 Dispatchers.IO 上跑，输出经 Channel 回主线程，
 * UI 线程不做任何文件或进程操作。
 */
@Composable
fun SandboxScreen(container: AppContainer, onBack: () -> Unit = {}) {
    val sandbox = container.sandbox
    val state by sandbox.state.collectAsState()
    val scope = rememberCoroutineScope()

    var lines by remember { mutableStateOf(listOf<TermLine>()) }
    var input by rememberSaveable { mutableStateOf("") }
    var cwd by rememberSaveable { mutableStateOf("/root") }
    var running by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val outbox = remember { Channel<TermLine>(Channel.UNLIMITED) }

    fun echo(text: String, kind: Kind = Kind.Out) {
        outbox.trySend(TermLine(text, kind))
    }

    LaunchedEffect(outbox) {
        for (line in outbox) {
            lines = (lines + line).takeLast(MAX_LINES)
        }
    }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }

    fun run(text: String) {
        val cmd = text.trim()
        if (cmd.isEmpty() || running) return
        echo("$cwd $ $cmd", Kind.Cmd)
        when {
            cmd == "clear" -> {
                lines = emptyList()
                return
            }
            cmd == "help" -> {
                HELP.forEach { echo(it, Kind.Info) }
                return
            }
            cmd == "cd" || cmd.startsWith("cd ") -> {
                val arg = cmd.removePrefix("cd").trim().ifBlank { "/root" }
                val target = resolveDir(cwd, arg)
                val host = File(sandbox.hostPathOf(target))
                if (host.isDirectory) {
                    cwd = target
                    echo("→ $target", Kind.Info)
                } else {
                    echo("cd: $arg: 没有这个目录", Kind.Err)
                }
                return
            }
        }
        if (!sandbox.state.value.ready) {
            echo("沙箱还没初始化：先点上面的「初始化」", Kind.Err)
            return
        }
        running = true
        // apk 要下载上百 MB，默认 120s 不够；其它命令维持 120s 免得卡死界面
        val timeout = if (cmd.startsWith("apk ")) 900 else 120
        scope.launch {
            val code = withContext(Dispatchers.IO) {
                sandbox.runLine(cmd, cwd, { line -> echo(line, Kind.Out) }, timeoutSec = timeout)
            }
            echo("（退出码 $code）", if (code == 0) Kind.Info else Kind.Err)
            running = false
        }
    }

    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 16.dp)) {
        // 顶栏：返回 + 状态（App 的 TopBar 在上面，这里只做本页的返回与版本）
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, "返回", tint = Palette.Text)
            }
            Column(Modifier.weight(1f)) {
                Text("Linux 沙箱", style = MaterialTheme.typography.titleLarge, color = Palette.Text)
                Text(
                    if (state.ready) "Alpine ${state.alpineVersion} · proot 用户态 · 无 root"
                    else "Alpine rootfs 内置在 APK 里，解包后即可用",
                    style = MaterialTheme.typography.labelMedium,
                    color = Palette.TextFaint
                )
            }
            Pill(
                when {
                    state.busy -> "准备中"
                    state.ready -> "就绪"
                    else -> "未初始化"
                },
                when {
                    state.busy -> Palette.Amber
                    state.ready -> Palette.Green
                    else -> Palette.TextFaint
                }
            )
        }

        if (!state.ready) {
            InitCard(
                busy = state.busy,
                message = state.message,
                rootfs = state.rootfs.ifBlank { sandbox.rootfs.absolutePath },
                onInit = {
                    if (!state.busy) {
                        echo("开始解包 rootfs…", Kind.Info)
                        scope.launch {
                            // ensureReady 自己会写 state；这里只等它跑完
                            withContext(Dispatchers.IO) {
                                sandbox.ensureReady { line -> echo(line, Kind.Info) }
                            }
                            echo(
                                if (sandbox.state.value.ready) "可以用了：试试 uname -a" else "初始化没成功，看上面的报错",
                                if (sandbox.state.value.ready) Kind.Info else Kind.Err
                            )
                        }
                    }
                },
                onRefresh = { sandbox.refresh() }
            )
            Spacer(Modifier.height(10.dp))
        }

        // 终端本体
        GlassCard(
            Modifier.weight(1f).fillMaxWidth(),
            padding = 0.dp,
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color(0xFF05070B))
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        if (lines.isEmpty()) {
                            item {
                                Text(
                                    if (state.ready) "输入 help 看示例命令"
                                    else "先初始化 rootfs，然后就能在这里跑 Alpine 的命令",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = Mono,
                                        fontSize = 12.sp
                                    ),
                                    color = Palette.TextFaint
                                )
                            }
                        }
                        items(lines.size) { i ->
                            val l = lines[i]
                            Text(
                                l.text,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = Mono,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp
                                ),
                                color = when (l.kind) {
                                    Kind.Cmd -> Palette.VioletSoft
                                    Kind.Err -> Palette.Rose
                                    Kind.Info -> Palette.Teal
                                    Kind.Out -> Palette.Text
                                }
                            )
                        }
                    }
                    if (running) {
                        Row(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Palette.Amber.copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("运行中", style = MaterialTheme.typography.labelMedium, color = Palette.Amber)
                        }
                    }
                }

                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Palette.BgElevated)
                        .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "$cwd $",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono, fontSize = 12.sp),
                        color = Palette.VioletSoft
                    )
                    Spacer(Modifier.width(6.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = Mono,
                            fontSize = 12.5.sp
                        ),
                        singleLine = true,
                        placeholder = {
                            Text(
                                "uname -a",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono, fontSize = 12.sp),
                                color = Palette.TextFaint
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            run(input)
                            input = ""
                        })
                    )
                    Spacer(Modifier.width(6.dp))
                    IconButton(
                        onClick = {
                            run(input)
                            input = ""
                        },
                        enabled = !running && input.isNotBlank()
                    ) {
                        Icon(Icons.Rounded.PlayArrow, "运行", tint = Palette.VioletSoft)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickCmd("uname -a") { input = "uname -a"; run("uname -a") }
            QuickCmd("apk add gcc") { input = "apk add --no-cache gcc"; run("apk add --no-cache gcc") }
            QuickCmd("python3") { input = "python3 -V"; run("python3 -V") }
            QuickCmd("cd /host") { input = "cd /host"; run("cd /host") }
            QuickCmd("help") { run("help") }
            QuickCmd("清屏") {
                lines = emptyList()
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "guest 的 /host = ${sandbox.hostDir.absolutePath}",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )
    }
}

@Composable
private fun InitCard(
    busy: Boolean,
    message: String,
    rootfs: String,
    onInit: () -> Unit,
    onRefresh: () -> Unit
) {
    GlassCard(Modifier.fillMaxWidth()) {
        SectionHeader(
            title = "首次使用需要初始化（约 5 秒）",
            subtitle = "解包 4MB Alpine minirootfs 到应用私有目录，之后不用联网",
            trailing = { Pill(if (busy) "解包中" else "待解包", if (busy) Palette.Amber else Palette.TextFaint) }
        )
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
            color = Palette.TextDim
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "rootfs：$rootfs",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(
                text = if (busy) "解包中…" else "初始化",
                modifier = Modifier.weight(1f),
                enabled = !busy,
                onClick = onInit
            )
            GhostButton(
                text = "刷新状态",
                modifier = Modifier.weight(1f),
                onClick = onRefresh
            )
        }
    }
}

@Composable
private fun QuickCmd(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, Palette.Stroke, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = Mono),
            color = Palette.TextDim
        )
    }
}

/** guest 里的相对路径 → 绝对路径（只做字符串规整，真正是否存在由 host 上的目录判断）。 */
private fun resolveDir(cwd: String, arg: String): String {
    val base = if (arg.startsWith("/")) arg else if (cwd == "/") "/$arg" else "$cwd/$arg"
    val out = ArrayDeque<String>()
    base.split('/').forEach { part ->
        when (part) {
            "", "." -> Unit
            ".." -> if (out.isNotEmpty()) out.removeLast()
            else -> out.addLast(part)
        }
    }
    return "/" + out.joinToString("/")
}
