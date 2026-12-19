package com.astrlocal.ai.ui.screens

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.astrlocal.ai.core.AppContainer
import com.astrlocal.ai.core.bot.Sticker
import com.astrlocal.ai.ui.components.GlassCard
import com.astrlocal.ai.ui.components.Pill
import com.astrlocal.ai.ui.components.PrimaryButton
import com.astrlocal.ai.ui.components.SectionHeader
import com.astrlocal.ai.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class PendingAdd(
    val bytes: ByteArray,
    val mime: String,
    val name: String,
    val note: String
)

/**
 * 表情包图库：给机器人收藏表情包、起名字。
 *
 * 机器人回复时如果写 [表情:名字]，BotCore 会把它换成平台图片消息；
 * 群里别人发的表情包会自动收藏并用识图取名（可在本页关掉）。
 */
@Composable
fun StickerScreen(container: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val list by container.stickers.items.collectAsState()
    val settings by container.settings.state.collectAsState()

    var pendingAdd by remember { mutableStateOf<PendingAdd?>(null) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                message = ""
                runCatching {
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: error("读不到这张图片")
                    }
                    if (bytes.size > 4 * 1024 * 1024) error("图片太大（超过 4 MB）")
                    val mime = context.contentResolver.getType(uri) ?: "image/png"
                    val naming = container.stickers.suggestName(bytes, mime)
                    pendingAdd = PendingAdd(bytes, mime, naming.name, naming.note)
                }.onFailure { message = "添加失败：${it.message ?: "读图出错"}" }
                busy = false
            }
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "header") {
            Column(Modifier.fillMaxWidth()) {
                SectionHeader(title = "表情包", subtitle = "给机器人收藏表情包，AI 会按名字发")
                Spacer(Modifier.height(10.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("机器人使用表情包", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "AI 合适的时候会在回复里发表情包",
                                style = MaterialTheme.typography.bodySmall,
                                color = Palette.TextFaint
                            )
                        }
                        Switch(
                            checked = settings.stickerEnabled,
                            onCheckedChange = { on ->
                                container.settings.update { it.copy(stickerEnabled = on) }
                            }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("自动收藏群里的表情包", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "别人发的表情包会自动下载收藏，并用识图自动取名",
                                style = MaterialTheme.typography.bodySmall,
                                color = Palette.TextFaint
                            )
                        }
                        Switch(
                            checked = settings.stickerAutoCollect,
                            onCheckedChange = { on ->
                                container.settings.update { it.copy(stickerAutoCollect = on) }
                            }
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton(
                        text = if (busy) "识图取名中…" else "添加表情包",
                        icon = Icons.Rounded.Add,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            message = ""
                            picker.launch("image/*")
                        }
                    )
                    if (message.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(message, style = MaterialTheme.typography.bodySmall, color = Palette.Amber)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "共 ${list.size} 个 · 点表情包可改名或删除",
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.TextFaint
                )
                Spacer(Modifier.height(2.dp))
            }
        }

        if (list.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(
                        "还没有表情包。点「添加表情包」，或者到群里发个表情包，机器人会自动收藏",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Palette.TextFaint
                    )
                }
            }
        } else {
            items(list, key = { it.id }) { sticker ->
                StickerCell(
                    sticker = sticker,
                    file = container.stickers.fileOf(sticker),
                    onClick = { editingId = sticker.id }
                )
            }
        }
    }

    // 选完图：确认名字与画面说明
    pendingAdd?.let { add ->
        var name by remember(add) { mutableStateOf(add.name) }
        var note by remember(add) { mutableStateOf(add.note) }
        AlertDialog(
            onDismissRequest = { pendingAdd = null },
            title = { Text("给表情包起个名字") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text("名字（AI 按这个名字发）") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        singleLine = true,
                        label = { Text("画面说明（可空）") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isBlank()) {
                        message = "名字不能为空"
                        return@TextButton
                    }
                    scope.launch {
                        val saved = container.stickers.add(add.bytes, add.mime, name, note, auto = false)
                        message = if (saved == null) "保存失败" else "已添加「${saved.name}」"
                        pendingAdd = null
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { pendingAdd = null }) { Text("取消") }
            }
        )
    }

    // 点表情包：改名 / 改说明 / 删除
    val editing = list.firstOrNull { it.id == editingId }
    if (editing != null) {
        var name by remember(editing.id) { mutableStateOf(editing.name) }
        var note by remember(editing.id) { mutableStateOf(editing.note) }
        AlertDialog(
            onDismissRequest = { editingId = null },
            title = { Text("表情包") },
            text = {
                Column {
                    StickerPreview(
                        file = container.stickers.fileOf(editing),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text("名字") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        singleLine = true,
                        label = { Text("画面说明") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isBlank()) {
                        message = "名字不能为空"
                        return@TextButton
                    }
                    scope.launch {
                        container.stickers.rename(editing.id, name)
                        container.stickers.updateNote(editing.id, note)
                        editingId = null
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        scope.launch {
                            container.stickers.remove(editing.id)
                            editingId = null
                        }
                    }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { editingId = null }) { Text("取消") }
                }
            }
        )
    }
}

@Composable
private fun StickerCell(sticker: Sticker, file: File, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .clip(RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            val bmp by produceState<ImageBitmap?>(null, file.absolutePath) {
                value = withContext(Dispatchers.IO) {
                    runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
                }
            }
            val img = bmp
            if (img != null) {
                Image(
                    bitmap = img,
                    contentDescription = sticker.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Text("图", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                sticker.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (sticker.auto) {
                Spacer(Modifier.width(4.dp))
                Pill("自动", Palette.Teal)
            }
        }
        if (sticker.note.isNotBlank()) {
            Text(
                sticker.note,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = Palette.TextFaint
            )
        }
    }
}

@Composable
private fun StickerPreview(file: File, modifier: Modifier = Modifier) {
    val bmp by produceState<ImageBitmap?>(null, file.absolutePath) {
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
        }
    }
    Box(modifier = modifier.clip(RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        val img = bmp
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = "表情包",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
        } else {
            Text("图片无法预览", style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
        }
    }
}
