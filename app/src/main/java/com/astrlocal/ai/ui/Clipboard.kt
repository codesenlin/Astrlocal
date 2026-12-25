package com.astrlocal.ai.ui

import android.content.ClipData
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import kotlinx.coroutines.launch

/**
 * Compose 1.9 起 [LocalClipboard] 换成了新的 [androidx.compose.ui.platform.Clipboard] 接口：
 * 老的 `setText` / `getText` 没有了，只剩挂起的 `setClipEntry` / `getClipEntry`。
 *
 * 所以这里给一个「拷一段文本」的普通 lambda，内部自己起协程，调用方照旧在 onClick 里同步调用即可。
 */
@Composable
fun rememberClipText(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return { text ->
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("AstrLocal", text)))
        }
    }
}
