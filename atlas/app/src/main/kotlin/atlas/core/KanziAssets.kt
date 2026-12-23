package atlas.core

import java.io.File

/** Linux ADB 操作；所有命令由 AaosCommandRunner 绑定所选设备。 */
object KanziAssets {
    const val CACHE = "/data/user_de/0/com.yadea.launcher/cache"
    private const val LAUNCHER_ACTIVITY = "com.yadea.launcher/com.yadea.launcher.function.main.view.MainActivity"

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    fun selectFiles(inputs: List<File>): List<File> = inputs.flatMap { input ->
        if (input.isDirectory) input.listFiles()?.toList().orEmpty() else listOf(input)
    }.filter { it.isFile && it.extension.lowercase() in setOf("kzb", "xml", "cfg") }
        .distinctBy { it.absolutePath }
        .sortedBy { it.absolutePath }

    // § 在 Kotlin 原始字符串中代表 shell 的 $，避免混淆两层变量展开。
    internal val prepareRemote = """
        set -e
        stage=§1
        apk=§2
        cache=§3
        unzip -p "§apk" assets/servicemain.kzb.cfg > "§stage/required.raw"
        [ -s "§stage/required.raw" ] || { echo '无法读取 APK 内的 Kanzi 资源清单'; exit 1; }
        tr -d '\r' < "§stage/required.raw" > "§stage/required"
        printf '\n' >> "§stage/required"
        unzip -l "§apk" > "§stage/apk-listing"
        awk '§4 ~ "^assets/[^/]+[.](cfg|xml)§" {sub("^assets/", "", §4); print §4}' "§stage/apk-listing" > "§stage/extra"
        for file in "§stage"/input/*; do
            [ -f "§file" ] || continue
            name=§{file##*/}
            case "§name" in
                ''|.*|*[!A-Za-z0-9._-]*) echo "不支持的资源文件名：§name"; exit 1 ;;
                *.[kK][zZ][bB]) grep -Fx -- "§name" "§stage/required" >/dev/null || { echo "资源不在 APK 清单中：§name"; exit 1; } ;;
            esac
        done
        cat "§stage/required" "§stage/extra" > "§stage/all"
        while IFS= read -r name || [ -n "§name" ]; do
            case "§name" in
                ''|\#*) continue ;;
                .*|*[!A-Za-z0-9._-]*) echo "APK 清单包含不安全的文件名：§name"; exit 1 ;;
            esac
            [ -s "§stage/input/§name" ] && continue
            [ -s "§cache/§name" ] && continue
            [ -s "§stage/base/§name" ] && continue
            echo "从已安装 Launcher 补齐 §name"
            unzip -p "§apk" "assets/§name" > "§stage/base/§name"
            [ -s "§stage/base/§name" ] || { echo "APK 中缺少或无法读取资源：§name"; exit 1; }
        done < "§stage/all"
        echo '资源检查通过'
    """.trimIndent().replace('§', '$')

    internal val publishRemote = """
        set -e
        stage=§1
        cache=§2
        [ -d "§cache" ] || { echo 'Launcher 缓存目录不存在'; exit 1; }
        for file in "§stage"/base/* "§stage"/input/*; do
            [ -f "§file" ] || continue
            name=§{file##*/}
            tmp="§cache/.atlas-kanzi-§name.tmp"
            cp "§file" "§tmp"
            chmod 0644 "§tmp"
            mv -f "§tmp" "§cache/§name"
            echo "已写入 §name"
        done
        sync
    """.trimIndent().replace('§', '$')

    fun push(files: List<File>): String = """
        set -e
        files=(${files.joinToString(" ") { quote(it.absolutePath) }})
        ((${ '$' }{#files[@]} > 0)) || { echo '没有可推送的资源文件'; exit 1; }
        for file in "${'$'}{files[@]}"; do
            [ -s "${'$'}file" ] || { echo "文件不存在或为空：${'$'}file"; exit 1; }
        done
        adb root
        adb wait-for-device
        [ "${'$'}(adb shell id -u | tr -d '\r')" = 0 ] || { echo '设备不支持 adb root'; exit 1; }
        apk=${'$'}(adb shell pm path com.yadea.launcher | tr -d '\r' | sed -n 's/^package://p' | head -n 1)
        [ -n "${'$'}apk" ] || { echo '未找到已安装的 Launcher APK'; exit 1; }
        stage=${'$'}(adb shell mktemp -d /data/local/tmp/atlas-kanzi.XXXXXX | tr -d '\r')
        case "${'$'}stage" in /data/local/tmp/atlas-kanzi.*) ;; *) echo '无法创建临时目录'; exit 1 ;; esac
        trap 'adb shell rm -rf "${'$'}stage" >/dev/null 2>&1 || true' EXIT
        adb shell mkdir -p "${'$'}stage/input" "${'$'}stage/base"
        for file in "${'$'}{files[@]}"; do
            echo "准备 ${'$'}file"
            adb push "${'$'}file" "${'$'}stage/input/"
        done
        adb shell sh -s "${'$'}stage" "${'$'}apk" ${quote(CACHE)} <<'ATLAS_KANZI_PREPARE'
$prepareRemote
ATLAS_KANZI_PREPARE
        echo '资源已准备完成，正在重启 Launcher。'
        adb shell am force-stop com.yadea.launcher
        adb shell sh -s "${'$'}stage" ${quote(CACHE)} <<'ATLAS_KANZI_PUBLISH'
$publishRemote
ATLAS_KANZI_PUBLISH
        adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME -n $LAUNCHER_ACTIVITY
    """.trimIndent()

    val restore: String = """
        set -e
        adb root
        adb wait-for-device
        [ "${'$'}(adb shell id -u | tr -d '\r')" = 0 ] || { echo '设备不支持 adb root'; exit 1; }
        adb shell am force-stop com.yadea.launcher
        adb shell 'cd $CACHE && rm -rf -- ./* ./.[!.]* ./..?* && sync'
        echo '缓存目录已清空，正在启动 Launcher。'
        adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME -n $LAUNCHER_ACTIVITY
    """.trimIndent()
}
