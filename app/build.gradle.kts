plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

android {
    namespace = "com.astrlocal.ai"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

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
        versionCode = 23
        versionName = "1.10.2"

        ndk {
            abiFilters += listOf("arm64-v8a")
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
            version = "3.22.1"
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

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf("-Xjvm-default=all")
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

chaquopy {
    defaultConfig {
        version = "3.12"
        buildPython = listOf("C:/Users/Lenovo/AppData/Local/Programs/Python/Python312/python.exe")
        pip {
            // 纯 Python 包，构建期装进 APK；带 C 扩展的包装不上（没有交叉编译工具链）
            install("requests")
            install("beautifulsoup4")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // 识图：端侧文字识别（中英混排），不联网、不上传图片
    implementation("com.google.mlkit:text-recognition-chinese:16.0.0")
    // 物品/动物/场景识别（自带端侧模型，离线）
    implementation("com.google.mlkit:image-labeling:17.0.9")
    // 文件读写：用户自选文件夹（SAF）
    implementation("androidx.documentfile:documentfile:1.0.1")
    // 内置打包：解 Termux 的 .deb（data.tar.xz）用
    implementation("org.tukaani:xz:1.9")
}
