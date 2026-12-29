package atlas

import atlas.core.SourceQuestions
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SourceQuestionsTest {

    @Test
    fun `解析 Q 标记并把下一个 Q 之前的 markdown 作为答案`() {
        val text = """
            # 语法基础

            ## 目录
            - Q1～Q2

            **Q1: 为什么要使用 until？**

            `..` 是闭区间。

            ### 例子
            ```kotlin
            0 until size
            ```

            **Q2: Int 除法为什么会丢失精度？**

            两个 Int 相除仍然是 Int。
        """.trimIndent()

        val questions = SourceQuestions.parse(SourceQuestions.TARGET_PATH, text)

        assertEquals(2, questions.size)
        assertEquals(1, questions[0].number)
        assertEquals("为什么要使用 until？", questions[0].question)
        assertTrue(questions[0].answer.contains("### 例子"))
        assertTrue(questions[0].answer.contains("0 until size"))
        assertEquals("Int 除法为什么会丢失精度？", questions[1].question)
        assertEquals("两个 Int 相除仍然是 Int。", questions[1].answer)
    }

    @Test
    fun `只识别目标文件并兼容中文冒号`() {
        val text = "**Q1：中文冒号问题？**\n\n答案。"

        assertTrue(SourceQuestions.isSupportedPath("knowledge-base/04-language/kotlin/01-语法基础.md"))
        assertTrue(!SourceQuestions.isSupportedPath("language/kotlin/02-对象与类型设计.md"))
        val question = SourceQuestions.parse(SourceQuestions.TARGET_PATH, text).single()
        assertEquals("中文冒号问题？", question.question)
    }

    @Test
    fun `局部替换题目答案且保留其他文档内容`() {
        val text = """
            # 语法基础

            **Q1: 旧问题？**

            旧答案。

            **Q2: 第二题？**

            第二题答案。
        """.trimIndent()
        val original = SourceQuestions.parse(SourceQuestions.TARGET_PATH, text)

        val updated = SourceQuestions.replace(original[0], "新问题？", "新答案。\n\n- 保留 Markdown")

        assertTrue(updated.contains("# 语法基础"))
        assertTrue(updated.contains("**Q1: 新问题？**"))
        assertTrue(updated.contains("新答案。\n\n- 保留 Markdown"))
        assertTrue(updated.contains("**Q2: 第二题？**\n\n第二题答案。"))
        assertTrue(!updated.contains("旧问题"))
        assertTrue(!updated.contains("旧答案"))
    }

    @Test
    fun `章节标题独立于上一题答案`() {
        val text = """
            **Q1: 第一题？**

            第一题答案。

            第 2 章 函数与集合

            **Q2: 第二题？**

            第二题答案。
        """.trimIndent()

        val questions = SourceQuestions.parse(SourceQuestions.TARGET_PATH, text)
        val sections = SourceQuestions.parseSections(SourceQuestions.TARGET_PATH, text)

        assertEquals("第一题答案。", questions[0].answer)
        assertEquals("函数与集合", sections.single().title)
        assertTrue(sections.single().startOffset >= questions[0].endOffset)
    }

    @Test
    fun `Markdown 标题形式的章标题同样切断答案`() {
        // 01-语法基础.md 的实际写法是 "## 第 2 章 函数与集合"：不识别时章标题会被
        // 上一题答案吞掉（答案一直延伸到下一题标记）
        val text = """
            **Q3: 上一题？**

            上一题答案。

            ## 第 2 章 函数与集合

            **Q4: 下一题？**

            下一题答案。
        """.trimIndent()

        val questions = SourceQuestions.parse(SourceQuestions.TARGET_PATH, text)
        val sections = SourceQuestions.parseSections(SourceQuestions.TARGET_PATH, text)

        assertEquals("上一题答案。", questions[0].answer, "章标题不得混入上一题答案")
        assertFalse(questions[0].answer.contains("函数与集合"))
        assertEquals(listOf("函数与集合"), sections.map { it.title })
        assertTrue(sections.single().startOffset >= questions[0].endOffset)
    }

    @Test
    fun `全角空格分隔的节标题被识别且忽略一级文档章标题`() {
        val text = """
            # 第 2 章　Soong

            [上一章](00-构建体系.md) · [本篇目录](README.md)

            ## 第1节　模块声明

            **Q1: 第一题？**

            第一题答案。

            ## 第2节　模块查找与可见性

            **Q2: 第二题？**

            第二题答案。
        """.trimIndent()

        val questions = SourceQuestions.parse(SourceQuestions.TARGET_PATH, text)
        val sections = SourceQuestions.parseSections(SourceQuestions.TARGET_PATH, text)

        assertEquals(2, questions.size)
        assertEquals("第一题答案。", questions[0].answer, "全角空格节标题不得混入上一题答案")
        assertFalse(questions[0].answer.contains("模块查找与可见性"))
        assertEquals(listOf("模块声明", "模块查找与可见性"), sections.map { it.title })
        assertTrue(sections[0].startOffset < questions[0].startOffset)
        assertTrue(sections[1].startOffset >= questions[0].endOffset)
        assertTrue(sections[1].startOffset < questions[1].startOffset)
    }

    @Test
    fun `下一题前方的 HTML 锚点不混入上一题答案且编辑与改状态均保留双方锚点`() {
        val text = """
            ## 第2节 原生头文件与链接

            <a id="q6"></a>

            **Q6: [learning] 何时需要转交头文件依赖？**

            当本库的公开头文件包含另一个头文件库时使用。

            <a id="q7"></a>

            **Q7: [learning] export_header_lib_headers 和 export_include_dirs 是什么？**

            两者作用范围不同。
        """.trimIndent()

        val questions = SourceQuestions.parse(SourceQuestions.TARGET_PATH, text)

        assertEquals(2, questions.size)
        assertEquals("当本库的公开头文件包含另一个头文件库时使用。", questions[0].answer)
        assertFalse(questions[0].answer.contains("""<a id="q7"></a>"""))
        assertEquals("两者作用范围不同。", questions[1].answer)

        val edited = SourceQuestions.replace(questions[0], "新题面？", "新答案。")
        assertTrue(edited.contains("""<a id="q6"></a>"""))
        assertTrue(edited.contains("""<a id="q7"></a>"""))
        assertTrue(edited.contains("**Q6: [learning] 新题面？**\n\n新答案。\n\n<a id=\"q7\"></a>\n\n**Q7:"))

        val statusUpdated = SourceQuestions.updateStatus(questions[0], atlas.core.QuestionStatus.DONE)
        assertTrue(statusUpdated.contains("""<a id="q6"></a>"""))
        assertTrue(statusUpdated.contains("""<a id="q7"></a>"""))
        assertTrue(statusUpdated.contains("**Q6: [done] 何时需要转交头文件依赖？**"))
    }

    @Test
    fun `代码块末尾包含 HTML 锚点示例时不被误截断`() {
        val text = """
            **Q1: Markdown 里怎么写题号锚点？**

            ```html
            <a id="q2"></a>
            ```

            **Q2: 下一题？**

            答案二。
        """.trimIndent()

        val questions = SourceQuestions.parse(SourceQuestions.TARGET_PATH, text)

        assertEquals(2, questions.size)
        assertTrue(questions[0].answer.contains("""<a id="q2"></a>"""))
        assertTrue(questions[0].answer.endsWith("```"))
    }

    @Test
    fun `支持设置多个文档和目录规则`() {
        val configured = listOf("knowledge-base/language/java/", "knowledge-base/docs/面试.md")

        assertTrue(SourceQuestions.isSupportedPath("knowledge-base/language/java/01-基础.md", configured))
        assertTrue(SourceQuestions.isSupportedPath("knowledge-base/docs/面试.md", configured))
        assertTrue(!SourceQuestions.isSupportedPath("knowledge-base/language/kotlin/01-语法基础.md", configured))
    }

    @Test
    fun `题库目录只保留配置文档和目录下的 Markdown`() {
        val documents = listOf(
            "knowledge-base/language/java/01-基础.md",
            "knowledge-base/language/java/02-集合.md",
            "knowledge-base/language/kotlin/01-语法基础.md",
            "knowledge-base/docs/面试.md",
        )
        val configured = listOf("knowledge-base/language/java/", "knowledge-base/docs/面试.md")

        assertEquals(
            listOf(
                "knowledge-base/docs/面试.md",
                "knowledge-base/language/java/01-基础.md",
                "knowledge-base/language/java/02-集合.md",
            ),
            SourceQuestions.supportedDocuments(documents, configured),
        )
    }
}
