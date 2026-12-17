package atlas

import atlas.ui.DesktopPage
import atlas.ui.ToolCategory
import atlas.ui.ToolsDestination
import atlas.ui.filterTools
import atlas.ui.resolveToolsDestination
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NavigationModelTest {
    @Test
    fun `桌面从题库进入并只显示四个主要页签`() {
        assertEquals(listOf("题库", "计划", "Bug", "工具"), DesktopPage.tabs.map { it.label })
        assertEquals(DesktopPage.QUESTIONS, DesktopPage.start)
    }

    @Test
    fun `工具目录按用途保留全部工具入口`() {
        val catalog = ToolCategory.entries.map { category ->
            ToolsDestination.entries.filter { it.category == category }.map { it.title }
        }
        assertEquals(
            listOf(
                listOf("日志解密", "题库导出", "MD 转 PDF", "提示词库"),
                listOf("设备工具箱", "AAOS 调试", "萌宠调试", "WMS 查看器"),
                listOf("任务自动化", "输入法修复", "Codex 登录修复"),
            ),
            catalog,
        )
    }

    @Test
    fun `工具页未指定目标时默认选中首个工具`() {
        assertEquals(ToolsDestination.LOG_DECRYPT, resolveToolsDestination(null))
        assertEquals(ToolsDestination.WMS_VIEWER, resolveToolsDestination(ToolsDestination.WMS_VIEWER))
    }

    @Test
    fun `工具侧栏筛选支持按标题说明分类匹配且忽略大小写`() {
        assertEquals(ToolsDestination.entries, filterTools("   "))
        assertEquals(listOf(ToolsDestination.CODEX_PROXY), filterTools("codex"))
        assertEquals(listOf(ToolsDestination.QUIZ_EXPORT, ToolsDestination.MD_TO_PDF), filterTools("PDF"))
        assertEquals(listOf(ToolsDestination.MD_TO_PDF), filterTools("markdown"))
        assertEquals(
            listOf(
                ToolsDestination.DEVICE_TOOLS,
                ToolsDestination.AAOS_DEBUG,
                ToolsDestination.PET_DEBUG,
                ToolsDestination.WMS_VIEWER,
            ),
            filterTools("设备调试"),
        )
        assertTrue(filterTools("不存在的工具关键词").isEmpty())
    }
}
