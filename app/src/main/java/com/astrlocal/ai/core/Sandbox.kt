package com.astrlocal.ai.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri

/**
 * 「Linux 沙箱」这一层到底能不能自己做？
 *
 * 试过的路，都堵死了：
 *  - 直接把 proot + Debian rootfs 塞进 APK：Android 10 起，targetSdk ≥ 29 的应用，
 *    数据目录是 noexec 挂载的，rootfs 里的 `/bin/bash` 根本 exec 不起来（返回 EACCES）。
 *    Termux 能用是因为它把 targetSdk 停在 28，我们不打算为了这个把整个 App 降级。
 *  - 自带 CPython：已改用 Chaquopy（17.2.0）把 libpython3.11.so 打进 APK（四 ABI），进程内跑，见 core/py/PyRuntime.kt；
 *
 * 所以这里做的是「把 Termux 当成官方允许的外挂沙箱」：用户自己决定装不装、开不开，
 * 我们用 RUN_COMMAND 把命令递进去，界面留在 Termux 里 —— 它本来就是完整的 Linux
 * 终端（apt / python / gcc / node 都有），比任何自绘的假终端都真。
 */
object Sandbox {

    const val TERMUX = "com.termux"
    const val TERMUX_API = "com.termux.api"
    const val INSTALL_URL = "https://f-droid.org/packages/com.termux/"
    const val TERMUX_RUN_PERMISSION = "com.termux.permission.RUN_COMMAND"

    /** 别的「Linux 环境」App，装了就只做跳转，不假装能驱动它们。 */
    private val otherLinuxApps = listOf(
        "io.termux.userland" to "UserLAnd",
        "com.termux.x11" to "Termux:X11",
        "com.termux.styling" to "Termux:Styling"
    )

    fun isInstalled(context: Context, pkg: String = TERMUX): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    /** Termux 是否给了「外部应用执行命令」的权限（用户在 Termux 里授权后才会 true）。 */
    fun canRunCommands(context: Context): Boolean =
        context.checkSelfPermission(TERMUX_RUN_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun installedOthers(context: Context): List<String> =
        otherLinuxApps.filter { isInstalled(context, it.first) }.map { it.second }

    /** 打开 Termux 的图形界面（就是它自己的终端窗口）。 */
    fun open(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_MAIN)
            .setClassName(TERMUX, "com.termux.app.TermuxActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return true
        val launch = context.packageManager.getLaunchIntentForPackage(TERMUX) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(launch) }.isSuccess
    }

    fun openUrl(context: Context, url: String) {
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Throwable) {
            // 系统里没有能处理该链接的 Activity 时静默忽略
        }
    }

    /**
     * 让 Termux 执行一条命令。
     *
     * 前置条件（缺一不可）：
     *  1. 装了 Termux；
     *  2. Termux 的 `~/.termux/termux.properties` 里有 `allow-external-apps=true`；
     *  3. 本应用在系统设置里被授予了 `com.termux.permission.RUN_COMMAND`。
     *
     * 返回 false 说明这三个条件至少缺一个，调用方要把原因说清楚。
     */
    // Termux 的 RUN_COMMAND 协议要求传 Termux 自己的 /data/data/com.termux/... 路径，
    // 与本应用的数据目录无关，SdCardPath 这条按设计豁免。
    @SuppressLint("SdCardPath")
    fun run(context: Context, command: String, background: Boolean = false): Boolean {
        if (!isInstalled(context)) return false
        val intent = Intent("com.termux.RUN_COMMAND").apply {
            setPackage(TERMUX)
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", command))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", background)
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    /** 首次安装后的三步引导，界面上照这个显示。 */
    val steps = listOf(
        "安装 Termux（F-Droid 版最稳，应用商店的版本偏旧）",
        "打开 Termux，执行 `pkg install python -y` 之类的命令装需要的工具",
        "在 Termux 里执行 `echo \"allow-external-apps=true\" >> ~/.termux/termux.properties` 并重启 Termux，本应用才有权把命令递进去"
    )
}
