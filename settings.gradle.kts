// Gradle 把 dependencyResolutionManagement / RepositoriesMode 标成了 @Incubating，
// 但 PREFER_SETTINGS + 镜像仓库是当前官方推荐写法，用法稳定；按惯例全文件抑制该提示。
@file:Suppress("UnstableApiUsage")

pluginManagement {
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        // Gradle Plugin Portal 的阿里云镜像。AGP 升级助手会往 plugins {} 里塞
        // org.gradle.toolchains.foojay-resolver-convention，它的 marker 只在 portal 上有；
        // 本机直连 plugins.gradle.org 直接 TLS 失败（0.5s），所以走这个镜像。
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        google()
        mavenCentral()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        // Gradle Plugin Portal 的阿里云镜像。AGP 升级助手会往 plugins {} 里塞
        // org.gradle.toolchains.foojay-resolver-convention，它的 marker 只在 portal 上有；
        // 本机直连 plugins.gradle.org 直接 TLS 失败（0.5s），所以走这个镜像。
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        google()
        mavenCentral()
    }
}

rootProject.name = "AstrLocal"
include(":app")
