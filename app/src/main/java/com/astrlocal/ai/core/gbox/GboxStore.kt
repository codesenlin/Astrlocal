package com.astrlocal.ai.core.gbox

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 持久化“已加入模型列表”的 GBox 应用 id 集合（SharedPreferences 名字 "gbox"）。
 * 只存用户启用集合；是否已安装由 GboxBridge.installed 实时查询。
 */
class GboxStore(context: Context) {

    private val appContext = context.applicationContext
    private val sp = appContext.getSharedPreferences("gbox", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(read())
    val enabled: StateFlow<Set<String>> = _enabled.asStateFlow()

    private fun read(): Set<String> = runCatching {
        sp.getStringSet("enabled", emptySet())?.toSet().orEmpty()
    }.getOrDefault(emptySet())

    /** 重新从磁盘读取（例如在系统里清过数据 / 别的页面改过）。 */
    fun refresh(context: Context) {
        _enabled.value = read()
    }

    fun setEnabled(id: String, on: Boolean) {
        val key = GboxBridge.normalizeId(id)
        if (key.isEmpty()) return
        val next = if (on) _enabled.value + key else _enabled.value - key
        _enabled.value = next
        runCatching { sp.edit().putStringSet("enabled", next).apply() }
    }

    fun isEnabled(id: String): Boolean = GboxBridge.normalizeId(id) in _enabled.value
}
