package atlas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat

class MarkdownTableTest {
    @Test
    fun `parses gfm table header and rows`() {
        val table = parseMarkdownTable(
            listOf(
                "| 类型 | 语法 |",
                "| --- | --- |",
                "| 普通参数 | 显式 this |",
                "| 隐式参数 | 接收者 |",
            ),
            0,
        )

        requireNotNull(table)
        assertEquals(listOf("类型", "语法"), table.headers)
        assertEquals(listOf("普通参数", "显式 this"), table.rows[0])
        assertEquals(4, table.endExclusive)
    }

    @Test
    fun `normalizes short rows to the header column count`() {
        val table = parseMarkdownTable(
            listOf(
                "| 项目 | 说明 |",
                "| --- | --- |",
                "| 只有一列 |",
            ),
            0,
        )

        requireNotNull(table)
        assertEquals(listOf("只有一列", ""), table.rows.single())
    }

    @Test
    fun `parses column alignments and computes proportional column weights`() {
        val table = parseMarkdownTable(
            listOf(
                "| 产物 | 编译产物路径 | 设备安装路径 |",
                "| :--- | :---: | ---: |",
                "| 静态库 `libexample.a` | `out/soong/.intermediates/<模块目录>/<静态变体>/libexample.a` | 通常不单独安装，用于链接其他模块 |",
                "| 共享库 `libexample.so` | `out/soong/.intermediates/<模块目录>/<共享变体>/libexample.so` | 64 位通常为 `/system/lib64/libexample.so`，32 位为 `/system/lib/libexample.so` |",
            ),
            0,
        )
        requireNotNull(table)
        assertEquals(
            listOf(MarkdownTableAlign.Start, MarkdownTableAlign.Center, MarkdownTableAlign.End),
            table.alignments,
        )
        val weights = markdownTableColumnWeights(table)
        assertEquals(3, weights.size)
        assertTrue(weights[1] > weights[0] * 1.6f, "长路径列应获得明显更宽的比例，避免折成多行：$weights")
        assertTrue(weights[1] <= weights[0] * 3.81f, "列宽比应受控，避免短列被压扁：$weights")

        assertEquals("int", singleBacktickCodeCell("`int`"))
        assertEquals(null, singleBacktickCodeCell("静态库 `libexample.a`"))
        assertEquals(null, singleBacktickCodeCell("`a` `b`"))
    }

    @Test
    fun `renders refined markdown table previews in dark and light themes`() {
        val syscallsMd = """
            这行是 Bionic `SYSCALLS.TXT` 里的一条桩生成记录，格式为 `返回值类型 函数名:内核调用名(参数列表) 适用架构`。`gensyscalls.py` 解析它，用来决定生成什么函数符号、写哪个调用号、参数怎么摆、给哪些架构生成。

            | 片段 | 解析字段 | 对生成汇编的作用（以 x86_64 为例） |
            |---|---|---|
            | `int` | 返回值类型 `return_type` | 只写进声明字符串 `decl`；汇编桩返回值统一走 `rax`，不看它 |
            | `__openat` | 函数名 `func` | 生成 `ENTRY(__openat)` 符号 |
            | `:openat` | 内核调用名 `name` | 拼出宏 `__NR_openat`（257），生成 `movl ${'$'}__NR_openat, %eax` |
            | `(int, const char*, int, mode_t)` | 参数列表 `params`（4 项） | x86_64 模板只数个数：4 > 3，多生成 `movq %rcx, %r10` 换第 4 参位置 |
            | `all` | 适用架构 | 展开为 `arm`、`arm64`、`x86`、`x86_64` 四个架构，各生成一份桩 |

            这一行最终在 `syscalls-x86_64.S` 里产出的核心指令是：

            ```asm
            ENTRY(__openat)            # 来自 __openat
                movq    %rcx, %r10     # 因为参数有 4 个 (>3)
                movl    ${'$'}__NR_openat, %eax  # 来自 :openat
                syscall                # 共用模板：进内核执行对应调用号
            ```
        """.trimIndent()

        val ccLibraryMd = """
            以默认输出根 `out` 和设备侧普通 system 变体为例：

            | 产物 | 编译产物路径 | 设备安装路径 |
            |---|---|---|
            | 静态库 `libexample.a` | `out/soong/.intermediates/<模块目录>/<静态变体>/libexample.a` | 通常不单独安装，用于链接其他模块 |
            | 共享库 `libexample.so` | `out/soong/.intermediates/<模块目录>/<共享变体>/libexample.so` | 64 位通常为 `/system/lib64/libexample.so`，32 位为 `/system/lib/libexample.so` |
            | 头文件库 `libexample_headers` | `out/soong/.intermediates/<模块目录>/headers` | 仅编译期提供 `-I` 搜索路径 |

            共享库若被选入产品，打包前通常暂存到 `out/target/product/<TARGET_DEVICE>/system/lib64/`。
        """.trimIndent()

        val outDir = File("build/ui-previews").apply { mkdirs() }
        listOf(
            Triple("real-obsidian-table-syscalls.png", true to AtlasThemes.BLACK.dark, syscallsMd),
            Triple("real-obsidian-table.png", true to AtlasThemes.BLACK.dark, ccLibraryMd),
            Triple("real-snow-table.png", false to AtlasThemes.SNOW.light, syscallsMd),
        ).forEach { (fileName, cfg, md) ->
            val (dark, spec) = cfg
            val scene = ImageComposeScene(width = 960, height = 640, density = Density(1f)) {
                AtlasTheme(dark = dark, spec = spec) {
                    Box(Modifier.fillMaxSize().background(Theme.Elevated).padding(28.dp)) {
                        MarkdownText(md)
                    }
                }
            }
            try {
                val bytes = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
                assertTrue(bytes.size > 1024)
                File(outDir, fileName).writeBytes(bytes)
            } finally {
                scene.close()
            }
        }
    }
}
