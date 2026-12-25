package com.astrlocal.ai.core.plugin

import com.astrlocal.ai.core.AppContainer

/**
 * 机器人（QQ / Telegram / 网页聊天…）和自定义插件之间的桥。
 *
 * BotCore 只认这个接口，不直接依赖 AppContainer，避免循环依赖；
 * 顺便把「回复里要不要附按钮」这种平台差异收在这里：
 * 聊天软件没法画按钮，就把按钮排成一行文字，用户回那几个字就当点了。
 */
class BotPluginBridge(private val container: AppContainer) {

    val store: CustomPluginStore get() = container.pluginStore

    /** 文本命中某条启用的插件指令时返回 (插件, 参数)。 */
    fun match(text: String): Pair<CustomPlugin, String>? = store.match(text)

    suspend fun run(plugin: CustomPlugin, args: String): PluginResult =
        container.pluginRunner.run(plugin, args)

    /**
     * 回复正文。
     *
     * 按钮不在这里拼 —— 由平台决定怎么呈现：Telegram 画 inline keyboard，
     * QQ / OneBot 这类只能发文字的平台，由 [com.astrlocal.ai.core.bot.BotPlatform.sendWithButtons] 的默认实现补一行提示。
     */
    fun render(result: PluginResult): String = result.text

    /** 用户回了一个按钮名字（允许带［］、/ 前缀、大小写不同），且上一条是插件回答 → 当成点按钮处理。 */
    fun buttonOf(text: String, last: Pair<CustomPlugin, String>?): String? {
        if (last == null) return null
        val t = text.trim()
            .removeSurrounding("［", "］")
            .removeSurrounding("[", "]")
            .removePrefix("/")
            .trim()
        return last.first.buttons.firstOrNull { it.equals(t, ignoreCase = true) }
    }
}
