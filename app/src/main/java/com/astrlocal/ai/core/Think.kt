package com.astrlocal.ai.core

/**
 * 思考过程（reasoning）的拆分。
 *
 * 现在主流的小模型有几种标记方式：
 *  - Qwen3 / DeepSeek 蒸馏版：思考段用尖括号 think 标签包起来
 *  - 部分社区微调：thinking 标签
 *  - 少数直接 REASONING 标签
 * 我们只在渲染层做一次拆分，原始内容照旧存库，所以升级不会丢数据。
 */
object Think {

    // 标签用拼接生成，避免源码里出现容易被工具误处理的字面量
    private const val LT = "<"
    private const val GT = ">"
    private const val SLASH = "/"

    val OPEN_THINK = LT + "think" + GT
    val CLOSE_THINK = LT + SLASH + "think" + GT
    val OPEN_THINKING = LT + "thinking" + GT
    val CLOSE_THINKING = LT + SLASH + "thinking" + GT
    val OPEN_REASONING = LT + "reasoning" + GT
    val CLOSE_REASONING = LT + SLASH + "reasoning" + GT

    private val START_TAGS = listOf(OPEN_THINK, OPEN_THINKING, OPEN_REASONING)
    private val END_TAGS = listOf(CLOSE_THINK, CLOSE_THINKING, CLOSE_REASONING)

    data class Parts(
        val thinking: String,
        val answer: String,
        val inThinking: Boolean
    ) {
        val hasThinking: Boolean get() = thinking.isNotBlank()
    }

    fun split(raw: String): Parts {
        if (raw.isEmpty()) return Parts("", "", false)

        val lower = raw.lowercase()
        var startIdx = -1
        var startTag = ""
        for (tag in START_TAGS) {
            val i = lower.indexOf(tag)
            if (i >= 0 && (startIdx !in 0..i)) {
                startIdx = i
                startTag = tag
            }
        }
        if (startIdx < 0) return Parts("", raw, false)

        val bodyStart = startIdx + startTag.length
        var endIdx = -1
        var endTag = ""
        for (tag in END_TAGS) {
            val i = lower.indexOf(tag, bodyStart)
            if (i >= 0 && (endIdx !in 0..i)) {
                endIdx = i
                endTag = tag
            }
        }
        if (endIdx < 0) {
            // 还在思考，后面的内容都属于思考过程
            val prefix = raw.substring(0, startIdx)
            val thinking = raw.substring(bodyStart)
            return Parts(thinking.trim(), prefix.trim(), true)
        }
        val thinking = raw.substring(bodyStart, endIdx)
        val answer = raw.substring(endIdx + endTag.length)
        val prefix = raw.substring(0, startIdx)
        return Parts(thinking.trim(), (prefix + answer).trim(), false)
    }

    /** 流式输出里判断「思考段是否已经闭合」，用于记录思考耗时。 */
    fun thinkFinished(raw: String): Boolean {
        val p = split(raw)
        return !p.inThinking && p.hasThinking
    }

    /** 去掉思考段，只留正文（给机器人回复、复制、导出用）。 */
    fun strip(raw: String): String = split(raw).answer.trim().ifBlank { raw.trim() }
}
