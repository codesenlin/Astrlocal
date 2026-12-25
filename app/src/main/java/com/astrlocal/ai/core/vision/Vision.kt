package com.astrlocal.ai.core.vision

/**
 * 判断一个模型是不是「自己就看得懂图」。
 *
 * 是的话，图片直接以 data URL 发给它（OpenAI 的 image_url 格式），
 * 就不用先在本机跑一遍 OCR —— 本机 OCR 只能认字，认不出狗是什么品种、桌上有几把椅子。
 */
object Vision {

    /** 名字里带这些片段的，基本都是多模态模型 */
    private val hints = listOf(
        "vl",            // Qwen2.5-VL / Qwen3-VL / InternVL
        "vision",
        "visual",
        "-v-", "v1.5v",
        "gpt-4o", "gpt-4.1", "gpt-5", "o3", "o4",
        "gemini",
        "claude",
        "qvq",
        "omni",          // Qwen-Omni
        "multimodal", "multi-modal",
        "internvl", "llava", "pixtral", "minicpm-v",
        "glm-4v", "step-1v", "yi-vl", "cogvlm", "deepseek-vl",
        "llama-3.2-11b-vision", "llama-4", "maverick", "scout",
        "pixel", "seed-vl", "skywork-vl", "molmo"
    )

    /** 名字命中多模态特征即认为支持看图 */
    fun supports(vararg names: String?): Boolean {
        val text = names.filterNotNull().joinToString(" ").lowercase()
        return text.isNotBlank() && hints.any { text.contains(it) }
    }

    /** 界面上给用户一句解释：为什么这张图走了（或没走）视觉通道 */
    fun reason(modelName: String, usedVision: Boolean): String =
        if (usedVision) {
            "图片已直接发给「${modelName}」自己看（不再本地识别）"
        } else {
            "「${modelName}」不是多模态模型，图片在本机识别成文字/物品后一并发送"
        }
}
