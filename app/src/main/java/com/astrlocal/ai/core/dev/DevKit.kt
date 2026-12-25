package com.astrlocal.ai.core.dev

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * App 内的「开发环境」。
 *
 * 说清楚边界：Android 里不可能跑一个完整的 APK 工具链（没有 JDK、没有 aapt2/d8/apksigner，
 * 也没有 Windows 的 PE 链接器），所以这里做的是三件真能做的事：
 *
 *  1. **跑 shell**：用系统自带的 `/system/bin/sh` + toybox（ls/cat/grep/tar/unzip/gzip 都有），
 *     脚本可以读写工作区目录，输出实时回显；
 *  2. **打包**：把工作区打成 zip（java.util.zip，纯本地），可以直接当源码包带走；
 *  3. **生成构建工程**：按模板写出可直接在电脑上 `gradle assembleRelease` 的 APK 工程骨架，
 *     或 `pyinstaller` 打包 exe 的脚本 —— 编译本身必须在电脑上，这一步替你把命令和文件都备好。
 *
 * 不做「假执行」：每条命令都是真的 fork 出去的进程，返回真实退出码与输出。
 */
object DevKit {

    data class RunResult(val code: Int, val output: String, val ms: Long) {
        val ok get() = code == 0
    }

    /** 执行一条 shell 命令。输出上限 20000 字，超时强杀。 */
    suspend fun run(
        command: String,
        timeoutMs: Long = 30_000,
        cwd: File? = null,
        env: Map<String, String> = emptyMap()
    ): RunResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        if (command.isBlank()) return@withContext RunResult(-1, "命令为空", 0)
        val out = StringBuilder()
        var code: Int
        var proc: Process? = null
        try {
            val builder = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
            if (cwd != null && cwd.isDirectory) builder.directory(cwd)
            builder.environment().apply {
                put("HOME", (cwd ?: File("/data/local/tmp")).absolutePath)
                put("TMPDIR", System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
                putAll(env)
            }
            proc = builder.start()
            val reader = proc.inputStream.bufferedReader()
            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = CharArray(2048)
            var timedOut = false
            while (true) {
                val n = try {
                    reader.read(buf)
                } catch (t: Throwable) {
                    -1
                }
                if (n <= 0) break
                out.appendRange(buf, 0, n)
                if (out.length > 20_000) {
                    out.append("\n…（输出已截断）")
                    break
                }
                if (System.currentTimeMillis() > deadline) {
                    timedOut = true
                    break
                }
            }
            if (timedOut) {
                runCatching { proc.destroyForcibly() }
                out.append("\n（超时 ${timeoutMs / 1000} 秒，已终止）")
                code = 124
            } else {
                code = if (proc.waitFor(3, TimeUnit.SECONDS)) proc.exitValue() else {
                    runCatching { proc.destroyForcibly() }
                    -1
                }
            }
        } catch (t: Throwable) {
            out.append(t::class.simpleName).append(": ").append(t.message)
            code = -1
        } finally {
            runCatching { proc?.destroy() }
        }
        RunResult(code, out.toString().trim(), System.currentTimeMillis() - started)
    }

    /** 系统里有哪些常用工具（给界面显示「能不能用」）。 */
    suspend fun tools(): List<Pair<String, Boolean>> = withContext(Dispatchers.IO) {
        val wanted = listOf("sh", "ls", "cat", "grep", "sed", "awk", "tar", "unzip", "gzip", "find", "python", "python3", "git")
        wanted.map { bin ->
            val r = run("command -v $bin", 4000)
            bin to (r.ok && r.output.isNotBlank())
        }
    }

    /** 把目录打成 zip，返回 (文件, 条目数)。 */
    suspend fun pack(source: File, target: File): Pair<File?, Int> = withContext(Dispatchers.IO) {
        if (!source.exists()) return@withContext null to 0
        var count = 0
        runCatching {
            target.parentFile?.mkdirs()
            ZipOutputStream(target.outputStream().buffered()).use { zos ->
                val base = source.absolutePath
                source.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.absolutePath.removePrefix(base).trimStart(File.separatorChar)
                    zos.putNextEntry(ZipEntry(rel))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                    count++
                }
            }
        }.onFailure { return@withContext null to count }
        target to count
    }

    /** APK 工程骨架：能在电脑上一次跑通的最小 gradle 工程。 */
    fun apkProject(appName: String, packageName: String): Map<String, String> {
        val safe = appName.ifBlank { "MyApp" }.replace("[^A-Za-z0-9_]".toRegex(), "")
        return mapOf(
            "settings.gradle.kts" to """
                pluginManagement {
                    repositories { google(); mavenCentral(); gradlePluginPortal() }
                }
                dependencyResolutionManagement { repositories { google(); mavenCentral() } }
                rootProject.name = "${safe.ifBlank { "MyApp" }}"
                include(":app")
            """.trimIndent(),
            "build.gradle.kts" to """
                plugins {
                    id("com.android.application") version "8.7.3" apply false
                    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
                }
            """.trimIndent(),
            "gradle.properties" to """
                org.gradle.jvmargs=-Xmx2048m
                android.useAndroidX=true
                kotlin.code.style=official
            """.trimIndent(),
            "app/build.gradle.kts" to """
                plugins {
                    id("com.android.application")
                    id("org.jetbrains.kotlin.android")
                }
                android {
                    namespace = "$packageName"
                    compileSdk = 35
                    defaultConfig {
                        applicationId = "$packageName"
                        minSdk = 26
                        targetSdk = 35
                        versionCode = 1
                        versionName = "1.0"
                    }
                    buildTypes { release { isMinifyEnabled = false } }
                    compileOptions {
                        sourceCompatibility = JavaVersion.VERSION_17
                        targetCompatibility = JavaVersion.VERSION_17
                    }
                    kotlinOptions { jvmTarget = "17" }
                }
                dependencies {
                    implementation("androidx.core:core-ktx:1.13.1")
                    implementation("androidx.appcompat:appcompat:1.7.0")
                }
            """.trimIndent(),
            "app/src/main/AndroidManifest.xml" to """
                <?xml version="1.0" encoding="utf-8"?>
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application android:label="${safe.ifBlank { "MyApp" }}" android:theme="@style/Theme.AppCompat.DayNight.NoActionBar">
                        <activity android:name=".MainActivity" android:exported="true">
                            <intent-filter>
                                <action android:name="android.intent.action.MAIN" />
                                <category android:name="android.intent.category.LAUNCHER" />
                            </intent-filter>
                        </activity>
                    </application>
                </manifest>
            """.trimIndent(),
            "app/src/main/java/${packageName.replace('.', '/')}/MainActivity.kt" to """
                package $packageName

                import android.os.Bundle
                import androidx.appcompat.app.AppCompatActivity

                class MainActivity : AppCompatActivity() {
                    override fun onCreate(savedInstanceState: Bundle?) {
                        super.onCreate(savedInstanceState)
                    }
                }
            """.trimIndent(),
            "BUILD.md" to """
                # 构建步骤（在电脑上）

                1. 安装 JDK 17 与 Android SDK（platform 35 / build-tools 36）。
                2. 在工程根目录创建 `local.properties`，写 `sdk.dir=<你的 SDK 路径>`。
                3. `gradle wrapper --gradle-version 8.11.1`，然后 `./gradlew assembleRelease`。
                4. 产物：`app/build/outputs/apk/release/app-release-unsigned.apk`，用 apksigner 签名。

                用 Android Studio 打开这个目录也可以直接 Build APK。
            """.trimIndent()
        )
    }

    /** 把工程骨架写到目录里，返回写入的文件数。 */
    suspend fun writeProject(dir: File, files: Map<String, String>): Int = withContext(Dispatchers.IO) {
        var n = 0
        files.forEach { [path, content] ->
            val f = File(dir, path)
            f.parentFile?.mkdirs()
            runCatching {
                f.writeText(content)
                n++
            }
        }
        n
    }

    /** 打 exe 的脚本（在电脑上跑，需要 Python + PyInstaller）。 */
    fun exeGuide(): String = """
        # Windows 上打包成 exe（在你的电脑上执行）
        # 1. 安装 Python 3.11+，勾选 Add to PATH
        # 2. 打开 PowerShell：
        pip install pyinstaller
        pyinstaller --onefile --noconsole --name MyApp main.py

        # 产物在 dist/MyApp.exe
        # 图标：--icon app.ico      控制台版去掉 --noconsole
        # 体积大是因为 Python 运行时被打进去了，属正常
    """.trimIndent()

    /** 打 APK 的说明（App 里只能生成工程，编译要在电脑上）。 */
    fun apkGuide(): String = """
        # 在电脑上把工程编译成 APK
        sdk.dir=D:/android-sdk        # local.properties
        gradle wrapper --gradle-version 8.11.1
        ./gradlew assembleRelease
        # 签名
        apksigner sign --ks my.jks --out app-release.apk app-release-unsigned.apk
        zipalign -c 4 app-release.apk
    """.trimIndent()
}
