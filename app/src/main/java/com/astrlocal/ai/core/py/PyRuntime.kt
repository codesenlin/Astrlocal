package com.astrlocal.ai.core.py

import android.content.Context
import com.chaquo.python.PyException
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform

/**
 * 内置 CPython 3.11（Chaquopy 17.2.0）。
 *
 * libpython3.11.so 就在 APK 的 lib/<abi> 里（四 ABI 都有），进程内直接跑 —— 不需要 Termux，
 * 不经过 execve，因此不受 targetSdk≥29 的 noexec 限制。自带 stdlib，外加构建期
 * pip 装进来的 requests / beautifulsoup4（纯 Python 包）。
 */
object PyRuntime {

    @Volatile
    private var booted = false

    @Volatile
    private var bootFail: String? = null

    private val python: Python
        get() = Python.getInstance()

    val PRELUDE = """
        import sys, os, json, math, random, re, time, datetime
    """.trimIndent()

    fun ensure(context: Context): String? {
        if (booted) return null
        bootFail?.let { return it }
        return try {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(context.applicationContext))
            }
            booted = true
            null
        } catch (t: Throwable) {
            val msg = t.message ?: t.toString()
            bootFail = msg
            msg
        }
    }

    /** 例如 "CPython 3.11.17" */
    fun version(context: Context): String {
        ensure(context)?.let { return "启动失败：$it" }
        return runCatching {
            val v = python.getModule("sys").get("version").toString()
            "CPython " + v.substringBefore(" (")
        }.getOrElse { "未知" }
    }

    /** 装了哪些第三方包：requests / bs4 在构建期 pip 进来的 */
    fun packages(): List<String> = listOf("requests", "bs4")

    data class RunResult(
        val ok: Boolean,
        val stdout: String,
        val stderr: String,
        val ms: Long
    )

    /**
     * 跑一段 Python 代码，返回标准输出与异常。
     * 每次都新建一个干净的 globals，不共享上一条脚本的变量。
     */
    fun run(context: Context, code: String): RunResult {
        val t0 = System.currentTimeMillis()
        ensure(context)?.let {
            return RunResult(false, "", "Python 启动失败：$it", 0)
        }
        val io = python.getModule("io")
        val sys = python.getModule("sys")
        val out = io.callAttr("StringIO")
        val err = io.callAttr("StringIO")
        val oldOut = sys.get("stdout")
        val oldErr = sys.get("stderr")
        var error = ""
        try {
            sys.put("stdout", out)
            sys.put("stderr", err)
            val builtins = python.getModule("builtins")
            val globals = builtins.callAttr("dict")
            globals.put("__name__", PyObject.fromJava("__main__"))
            builtins.callAttr("exec", code, globals, globals)
        } catch (e: PyException) {
            error = (e.message ?: "Python 异常").trim()
        } catch (t: Throwable) {
            error = t.message ?: t.toString()
        } finally {
            runCatching { sys.put("stdout", oldOut) }
            runCatching { sys.put("stderr", oldErr) }
        }
        val stdout = runCatching { out.callAttr("getvalue").toString() }.getOrDefault("")
        val stderr = runCatching { err.callAttr("getvalue").toString() }.getOrDefault("")
        val ms = System.currentTimeMillis() - t0
        return RunResult(
            ok = error.isEmpty(),
            stdout = clip(stdout),
            stderr = clip(listOf(stderr, error).filter { it.isNotBlank() }.joinToString("\n")),
            ms = ms
        )
    }

    private fun clip(s: String, max: Int = 8000): String =
        if (s.length <= max) s else s.take(max) + "\n…（输出过长，已截断）"
}
