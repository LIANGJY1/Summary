# Gradle 依赖与缓存

> 跨项目复用的 Gradle 依赖解析与本机缓存知识。Q 序列即结构，供查阅与复习。

**Q1: [learning] kotlin-compiler-embeddable 等依赖下载慢时，怎样手动补 Gradle 缓存？**

Gradle 把 Maven 依赖缓存在本机 `~/.gradle/caches/modules-2/files-2.1/` 下，按 `<group>/<artifact>/<version>/<sha1>/<文件>` 组织。下载慢或失败时，可从 Maven 仓库手动下载对应版本的 jar，按同样的目录结构放入缓存，再重新 sync 项目。

1. **找版本**：在 mvnrepository.com 搜索依赖名（如 Kotlin Compiler Embeddable），进入 Central 仓库页找到项目所需版本，下载 jar。
2. **对目录**：放入 `caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-compiler-embeddable/<version>/` 下。注意 Gradle 实际按文件 sha1 建子目录（本机实测：`1.9.22/9cd4dc77…/kotlin-compiler-embeddable-1.9.22.jar`），手动补放时对齐同依赖已有条目的层级，只把 jar 丢在版本目录根下不一定被识别。
3. **重新 sync**：Gradle 命中本地缓存后不再走网络下载。
4. **适用范围**：该方法对任何走 Maven 解析的依赖通用，不限 kotlin-compiler-embeddable；Windows 路径为 `C:\Users\<用户>\.gradle\caches\…`，结构相同。

边界：手动补缓存绕过了解析期的元数据校验，版本与 sha1 必须与构建脚本声明一致；团队环境更稳妥的做法是配置镜像仓库或代理，手动补放适合单机应急。