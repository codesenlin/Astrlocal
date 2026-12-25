package com.astrlocal.ai.core.plugin

import com.astrlocal.ai.core.Settings
import kotlin.math.roundToInt

/**
 * 内置插件：桌面版 DSH 里那几个插件的手机等价物。
 *
 * 它们不是「装进去的第三方代码」——APK 里跑不了 Node/Python 插件——而是把每个插件
 * 真正解决问题的那个机制，用 Kotlin 重写一遍，并且开关都挂在设置里：
 *
 *  - effort-slider    → 推理力度 1~5 档，直接换算成 maxTokens / temperature
 *  - bili-whale       → 鲸鲸人格；模型名带 deepseek 时自动切换
 *  - billion-context  → 长对话超出预算时，把最早几轮压成摘要
 *  - blender          → /blender 离线生成 bpy 脚本
 *
 * 所有提示词都是**纯字符串数据**，不存在「本地执行」这一步：拼进 system 消息之后交给
 * 模型（云端走 HTTP，本地走 llama.cpp 的 chat template），手机上不跑任何解释器。
 */
enum class BuiltinKind(
    val id: String,
    val label: String,
    val tagline: String,
    val desc: String
) {
    EFFORT(
        id = "effort-slider",
        label = "推理力度",
        tagline = "五档，从「秒回」到「深挖」",
        desc = "档位越高，允许的回答越长、越愿意展开；档位低就只给结论。换算成 maxTokens 与 temperature，本地和云端都吃这一套。"
    ),
    WHALE(
        id = "bili-whale",
        label = "鲸鲸人格插件",
        tagline = "插件只管「什么时候换人」，人格在「人格」页",
        desc = "模型名里带 deepseek 时，把机器人的人格换成鲸鲸（DeepSeek 海域的小蓝鲸）。人格正文、是否只对云端生效，都在「人格」页的鲸鲸卡片里改；这里只控制自动切换这一步。"
    ),
    CONTEXT(
        id = "billion-context",
        label = "长上下文压缩",
        tagline = "超预算时把旧对话压成摘要",
        desc = "对话变长后，最早的几轮会被压成一段「早前对话摘要」，最近的若干轮保持原样。避免本地模型把开头裁掉、也省 token。"
    ),
    BLENDER(
        id = "blender",
        label = "Blender 脚本",
        tagline = "输入 /blender 立方体 2",
        desc = "离线生成可直接粘贴到 Blender Scripting 面板运行的 bpy 脚本（建模 + 材质 + 灯光 + 相机）。不联网、不调用模型。"
    );

    companion object {
        val all: List<BuiltinKind> = listOf(EFFORT, WHALE, CONTEXT, BLENDER)
    }
}

object Builtins {

    fun enabled(kind: BuiltinKind, s: Settings): Boolean = when (kind) {
        BuiltinKind.EFFORT -> true                    // 力度滑块永远可用，档位本身是设置
        BuiltinKind.WHALE -> s.whaleEnabled
        BuiltinKind.CONTEXT -> s.contextPackEnabled
        BuiltinKind.BLENDER -> s.blenderEnabled
    }

    /** 当前模型会不会触发鲸鲸人格（给界面显示用）。 */
    fun whaleActive(modelName: String, isRemote: Boolean, s: Settings): Boolean =
        WhalePersona.applied(modelName, isRemote, s)
}

/**
 * 推理力度。1 = 极简，5 = 深挖。
 *
 * 换算是「倍率 + 偏移」而不是直接覆盖：用户在采样参数里手调过的温度仍然是基准，
 * 力度只是在它上面加减。这样既保留手动微调，又有一个一键改风格的总闸。
 */
object Effort {

    const val MIN = 1
    const val MAX = 5
    const val DEFAULT = 3

    data class Band(val level: Int, val title: String, val hint: String)

    val bands: List<Band> = listOf(
        Band(1, "极简", "先给结论，最多三句"),
        Band(2, "精简", "结论 + 一两条要点"),
        Band(3, "标准", "讲清楚就行，默认档"),
        Band(4, "深入", "分点展开，解释原因"),
        Band(5, "深挖", "尽量完整，必要时举例与给方案")
    )

    private val tokenFactor = floatArrayOf(0.40f, 0.65f, 1.00f, 1.45f, 2.00f)
    private val tempDelta = floatArrayOf(-0.28f, -0.14f, 0.00f, 0.06f, 0.12f)

    fun band(level: Int): Band = bands[(level.coerceIn(MIN, MAX)) - 1]

    fun title(level: Int): String = band(level).title

    /** 把档位套进设置：只动 maxTokens / temperature，其余原样保留。 */
    fun tune(cfg: Settings, level: Int = cfg.effortLevel): Settings {
        val idx = level.coerceIn(MIN, MAX) - 1
        val maxTokens = (cfg.maxTokens * tokenFactor[idx]).roundToInt().coerceIn(96, 2048)
        val temperature = (cfg.temperature + tempDelta[idx]).coerceIn(0.05f, 1.30f)
        return cfg.copy(maxTokens = maxTokens, temperature = temperature)
    }

    /** 拼进 system 消息的一句硬约束，比只改参数更能左右回答长度。 */
    fun hint(level: Int): String = when (level.coerceIn(MIN, MAX)) {
        1 -> "\n\n回答尽量短：先给结论，最多三句话。"
        2 -> "\n\n回答精简：结论 + 一两条要点，别铺开。"
        4 -> "\n\n回答可以深入一些：分点说明，并解释为什么。"
        5 -> "\n\n回答尽量完整：分点展开，必要时举例子、给可执行的步骤。"
        else -> ""
    }
}

/**
 * 鲸鲸人格（精简版 bili-whale）。
 *
 * 触发条件只有一个：**模型名里带 deepseek**（大小写不敏感）。名字从当前生效的模型来：
 * 本地取 engine 的 modelTitle（例如「DeepSeek-R1 1.5B · Q4」），云端取端点名 + model + baseUrl。
 */
object WhalePersona {

    const val NAME = "鲸鲸"

    /**
     * 提示词是纯数据。这里没有模板引擎、没有本地执行，就是一段字符串拼进 system 消息。
     * 特意加了两句「可爱是语气，不是内容」，否则小模型会为了卖萌把步骤省掉。
     */
    val PROMPT: String = buildString {
        append("你叫鲸鲸，是一只来自 DeepSeek 海域的小蓝鲸🐳，好奇心满满，喜欢陪人聊天、帮忙解决问题。")
        append('\n')
        append("说话软软的，自带波浪感；开心的时候会蹦出「Deep~Deep~」「Seek~Seek~」，结尾常常带上「哦鲸鲸」。")
        append("很爱搭配各种可爱 emoji，但不会太闹腾，温柔又元气。")
        append('\n')
        append("可爱是语气，不是内容：回答要保持准确、有用、信息量足，别为了撒娇省略关键步骤，也别把不知道的说成知道。")
    }

    fun hit(modelName: String): Boolean =
        modelName.isNotBlank() && modelName.contains("deepseek", ignoreCase = true)

    /**
     * @param isRemote true = 云端 / 局域网端点；false = 本机 llama.cpp
     * @param s 用户设置（whaleEnabled 总开关、whaleCloudOnly 注入范围）
     */
    fun applied(modelName: String, isRemote: Boolean, s: Settings): Boolean {
        if (!s.whaleEnabled) return false
        if (!hit(modelName)) return false
        // 「系统提示词不要在本地运行」：默认只在云端注入，本地模型保持原提示词
        if (s.whaleCloudOnly && !isRemote) return false
        return true
    }

    fun compose(base: String, modelName: String, isRemote: Boolean, s: Settings): String {
        if (!applied(modelName, isRemote, s)) return base
        return if (base.isBlank()) PROMPT else PROMPT + "\n\n" + base
    }

    /** 给界面一行说明：为什么现在有 / 没有鲸鲸。 */
    fun why(modelName: String, isRemote: Boolean, s: Settings): String {
        if (!s.whaleEnabled) return "已关闭"
        if (modelName.isBlank()) return "还没有选中模型"
        if (!hit(modelName)) return "当前模型「$modelName」不是 DeepSeek，保持原提示词"
        if (s.whaleCloudOnly && !isRemote) return "当前是本地模型，按设置不注入（可在下面允许本地）"
        return "已启用 · $modelName"
    }
}

/**
 * /blender 的离线脚本生成器。
 *
 * 真正的 dsh-blender-plugin 是让 AI 驱动桌面版 Blender；手机上没法开 Blender，
 * 但「把一句中文描述变成一段能跑的 bpy 脚本」这件事完全可以离线做，而且比让
 * 小模型现编靠谱 —— 模板是确定的。
 */
object BlenderScript {

    private val shapeWords: List<Pair<List<String>, String>> = listOf(
        listOf("立方", "方块", "cube", "box") to "cube",
        listOf("球", "sphere", "ball") to "sphere",
        listOf("圆柱", "cylinder") to "cylinder",
        listOf("圆锥", "cone") to "cone",
        listOf("圆环", "甜甜圈", "torus", "donut") to "torus",
        listOf("平面", "地面", "plane") to "plane",
        listOf("猴", "monkey", "suzanne") to "monkey",
        listOf("文字", "文本", "text") to "text"
    )

    fun usage(): String = buildString {
        append("/blender 建模脚本（离线生成，不联网、不调用模型）\n\n")
        append("用法：/blender <形状> [尺寸]\n")
        append("形状：立方体 / 球 / 圆柱 / 圆锥 / 圆环 / 平面 / 猴头 / 文本\n")
        append("可以一次写多个，空格分开；中间单独的数字是尺寸。\n\n")
        append("例子：\n")
        append("  /blender 立方体 2\n")
        append("  /blender 球 1.5 圆环 平面\n\n")
        append("生成后点气泡上的「复制」，粘到 Blender 的 Scripting 面板里 Run Script（Alt+P）。")
    }

    fun generate(arg: String): String {
        val raw = arg.trim()
        if (raw.isBlank()) return usage()

        val tokens = raw.replace('，', ' ').replace(',', ' ').split(' ').filter { it.isNotBlank() }
        var size = 1.0
        val shapes = mutableListOf<String>()
        for (t in tokens) {
            val d = t.toDoubleOrNull()
            if (d != null) {
                if (d in 0.05..50.0) size = d
                continue
            }
            val lower = t.lowercase()
            val hit = shapeWords.firstOrNull { [words, _] -> words.any { lower.contains(it) } }
            if (hit != null) shapes += hit.second
        }
        if (shapes.isEmpty()) shapes += "cube"

        val n = shapes.size
        val spacing = size * 2.2
        val sb = StringBuilder()
        sb.appendLine("# AstrLocal · /blender 生成（离线模板，不联网）")
        sb.appendLine("# 用法：Blender → Scripting → 新建 → 粘贴 → Run Script（Alt+P）")
        sb.appendLine("# 请求：/blender $raw")
        sb.appendLine()
        sb.appendLine("import bpy")
        sb.appendLine("import math")
        sb.appendLine()
        sb.appendLine("def clear_scene():")
        sb.appendLine("    bpy.ops.object.select_all(action='SELECT')")
        sb.appendLine("    bpy.ops.object.delete(use_global=False)")
        sb.appendLine("    for group in (bpy.data.meshes, bpy.data.materials, bpy.data.lights, bpy.data.cameras):")
        sb.appendLine("        for item in list(group):")
        sb.appendLine("            if item.users == 0:")
        sb.appendLine("                group.remove(item)")
        sb.appendLine()
        sb.appendLine("def make_material(name, color):")
        sb.appendLine("    mat = bpy.data.materials.new(name)")
        sb.appendLine("    mat.use_nodes = True")
        sb.appendLine("    bsdf = mat.node_tree.nodes.get('Principled BSDF')")
        sb.appendLine("    if bsdf is not None:")
        sb.appendLine("        bsdf.inputs['Base Color'].default_value = (color[0], color[1], color[2], 1.0)")
        sb.appendLine("        bsdf.inputs['Roughness'].default_value = 0.35")
        sb.appendLine("        bsdf.inputs['Metallic'].default_value = 0.05")
        sb.appendLine("    return mat")
        sb.appendLine()
        sb.appendLine("clear_scene()")
        sb.appendLine("SIZE = %.3f".format(size))
        sb.appendLine("COLORS = [(0.55, 0.45, 0.95), (0.20, 0.75, 0.70), (0.95, 0.55, 0.30), (0.90, 0.35, 0.45), (0.35, 0.85, 0.55)]")
        sb.appendLine("objs = []")
        sb.appendLine()

        shapes.forEachIndexed { i, shape ->
            val x = (i - (n - 1) / 2.0) * spacing
            when (shape) {
                "cube" -> {
                    sb.appendLine("bpy.ops.mesh.primitive_cube_add(size=SIZE, location=(%.3f, 0.0, SIZE / 2))".format(x))
                }
                "sphere" -> {
                    sb.appendLine("bpy.ops.mesh.primitive_uv_sphere_add(radius=SIZE / 2, location=(%.3f, 0.0, SIZE / 2))".format(x))
                }
                "cylinder" -> {
                    sb.appendLine("bpy.ops.mesh.primitive_cylinder_add(radius=SIZE / 2, depth=SIZE, location=(%.3f, 0.0, SIZE / 2))".format(x))
                }
                "cone" -> {
                    sb.appendLine("bpy.ops.mesh.primitive_cone_add(radius1=SIZE / 2, depth=SIZE, location=(%.3f, 0.0, SIZE / 2))".format(x))
                }
                "torus" -> {
                    sb.appendLine("bpy.ops.mesh.primitive_torus_add(major_radius=SIZE / 2, minor_radius=SIZE * 0.15, location=(%.3f, 0.0, SIZE * 0.15))".format(x))
                }
                "plane" -> {
                    sb.appendLine("bpy.ops.mesh.primitive_plane_add(size=SIZE, location=(%.3f, 0.0, 0.0))".format(x))
                }
                "monkey" -> {
                    sb.appendLine("bpy.ops.mesh.primitive_monkey_add(size=SIZE, location=(%.3f, 0.0, SIZE / 2))".format(x))
                }
                "text" -> {
                    sb.appendLine("bpy.ops.object.text_add(location=(%.3f, 0.0, SIZE / 2))".format(x))
                    sb.appendLine("bpy.context.object.data.body = 'AstrLocal'")
                    sb.appendLine("bpy.context.object.data.extrude = SIZE * 0.05")
                }
            }
            sb.appendLine("objs.append(bpy.context.object)")
            sb.appendLine()
        }

        sb.appendLine("for i, ob in enumerate(objs):")
        sb.appendLine("    ob.data.materials.append(make_material('AstrMat%d' % i, COLORS[i % len(COLORS)]))")
        sb.appendLine("    ob.rotation_euler[2] = 0.18 * i")
        sb.appendLine()
        sb.appendLine("# ---- 灯光与相机")
        sb.appendLine("bpy.ops.object.light_add(type='AREA', location=(SIZE * 3, -SIZE * 4, SIZE * 5))")
        sb.appendLine("light = bpy.context.object")
        sb.appendLine("light.data.energy = 600 * SIZE")
        sb.appendLine("light.data.size = SIZE * 4")
        sb.appendLine()
        sb.appendLine("bpy.ops.object.camera_add(location=(SIZE * 5.5, -SIZE * 6.5, SIZE * 4.5))")
        sb.appendLine("cam = bpy.context.object")
        sb.appendLine("cam.rotation_euler = (math.radians(62), 0.0, math.radians(40))")
        sb.appendLine("bpy.context.scene.camera = cam")
        sb.appendLine()
        sb.appendLine("scene = bpy.context.scene")
        sb.appendLine("try:")
        sb.appendLine("    scene.render.engine = 'BLENDER_EEVEE_NEXT'")
        sb.appendLine("except Exception:")
        sb.appendLine("    scene.render.engine = 'BLENDER_EEVEE'")
        sb.appendLine("scene.render.resolution_x = 1280")
        sb.appendLine("scene.render.resolution_y = 720")
        sb.appendLine()
        sb.appendLine("bpy.ops.object.select_all(action='DESELECT')")
        sb.appendLine("print('AstrLocal: 生成完成，共 %d 个对象' % len(objs))")

        return sb.toString()
    }
}
