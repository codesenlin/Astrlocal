// AGP 9 的新 DSL 里 externalNativeBuild / cmake 块仍标 @Incubating（接口会变但功能稳定），
// 抑制 IDE 的「不稳定的 API 用法」提示；这是 CMake 配置的标准写法。
@file:Suppress("UnstableApiUsage")

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.chaquopy)
}

android {
    namespace = "com.astrlocal.ai"
    // androidx.core 1.19 / compose-bom 2025.10 要求编译目标 >= 37；targetSdk 仍是 35，
    // 不改运行时行为，只用新 SDK 的编译期 API。
    compileSdk = 37
    ndkVersion = providers.gradleProperty("astr.ndkVersion").get()

    signingConfigs {
        // The default debug keystore lives in %USERPROFILE%\.android, which is not writable
        // on this machine, so the app carries its own keystore.
        getByName("debug") {
            storeFile = rootProject.file("keystore/astr-debug.jks")
            storePassword = "astrlocal"
            keyAlias = "astr"
            keyPassword = "astrlocal"
        }
    }

    defaultConfig {
        applicationId = "com.astrlocal.ai"
        minSdk = 26
        targetSdk = 35
        versionCode = 25
        versionName = "2.0.1"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-O3", "-fexceptions", "-frtti", "-std=c++17")
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = providers.gradleProperty("astr.cmakeVersion").get()
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES")
        }
        jniLibs {
            // libcloudflared.so is really a Go binary, not ELF we built: never let the
            // packager strip or rewrite it.
            keepDebugSymbols += "**/libcloudflared.so"
            useLegacyPackaging = true
        }
    }

    lint {
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-jvm-default=enable")
    }
}

chaquopy {
    defaultConfig {
        // 3.12 起 Chaquopy 只给 64 位 ABI 提供 libpython（arm64-v8a / x86_64），
        // 3.11 是最后一个四架构齐全的；为了保住四个 ABI 用 3.11。
        version = "3.11"
        // 构建期跑 pip 的本机 Python（Chaquopy 要求版本与目标 major.minor 一致且带 pip）。
        // 原仓库 Windows 上写的是 C:/Users/Lenovo/.../python.exe；这台 Linux 系统只有
        // Python 3.10，用 uv 装了 3.11（uv python install 3.11）。
        buildPython = listOf("/home/forest/.local/share/uv/python/cpython-3.11-linux-x86_64-gnu/bin/python3.11")
        pip {
            // 纯 Python 包，构建期装进 APK；带 C 扩展的包装不上（没有交叉编译工具链）
            install("requests")
            install("beautifulsoup4")
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.nanohttpd)

    // 识图：端侧文字识别（中英混排），不联网、不上传图片
    implementation(libs.mlkit.text.recognition.chinese)
    // 物品/动物/场景识别（自带端侧模型，离线）
    implementation(libs.mlkit.image.labeling)
    // 文件读写：用户自选文件夹（SAF）
    implementation(libs.androidx.documentfile)
    // 内置打包：解 Termux 的 .deb（data.tar.xz）用
    implementation(libs.xz)
}
