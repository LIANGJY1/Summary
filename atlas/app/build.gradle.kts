import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.2.20"
    kotlin("plugin.compose") version "2.2.20"
    // 1.12.1：修复 CMP-10673（1.12.0-rc01 回归）——SelectionContainer 内跨兄弟 Text 拖拽选区时，
    // 文本节点拿到 start > end 的未规范化选区，draw 阶段 getPathForRange 抛 IllegalArgumentException
    // 整窗崩溃（题库答案为多段落 Text，每次拖选都可能触发，2026-10-02/10-13 各一次）。
    id("org.jetbrains.compose") version "1.12.1"
}

repositories {
    maven("https://maven.aliyun.com/repository/public")
    // androidx 构件只发布在 google 仓库；本机直连 dl.google.com 会 Connection reset，
    // 必须走阿里云 google 镜像（CMP 1.12.1 起新拉 androidx.compose.*:1.12.1 依赖时暴露）。
    maven("https://maven.aliyun.com/repository/google")
    mavenCentral()
    google()
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0") // CMP 1.12 配套版本（访问器已弃用为错误级）
    implementation("org.xerial:sqlite-jdbc:3.53.4.0")
    implementation("io.github.open-spaced-repetition:fsrs:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    // 题库导出：Chrome 出 PDF 后逐页垫主题底色（覆盖 @page 白边距）。Apache-2.0，纯本地无网络（NFR-6 审计见 PRD §6.4.77）。
    implementation("org.apache.pdfbox:pdfbox:2.0.32")
    testImplementation(kotlin("test"))
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.test { useJUnitPlatform() }

compose.desktop.application {
    mainClass = "atlas.MainKt"
    nativeDistributions {
        targetFormats(TargetFormat.Deb)
        packageName = "atlas"
        packageVersion = "1.0.0"
        description = "Atlas — AI 成长工作站（零模型本地知识库）"
        vendor = "atlas"
        linux { shortcut = true }
        // sqlite-jdbc 经反射加载驱动，jdeps 分析不到——必须显式带上 java.sql 模块
        modules("java.sql", "java.sql.rowset", "jdk.unsupported")
    }
    buildTypes {
        release {
            proguard { isEnabled.set(false) } // MVP 不做混淆，避免 ProGuard 反射规则问题
        }
    }
}
