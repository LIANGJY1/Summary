package atlas.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SourceQuestionReorderTest {
    @Test
    fun `reorders whole question blocks while keeping answers attached`() {
        val document = """标题

**Q1: 第一题**

第一题答案

**Q2: 第二题**

第二题答案
"""
        val entries = SourceQuestions.parse("knowledge-base/test.md", document, listOf("knowledge-base/test.md"))

        val reordered = SourceQuestions.reorderEntries(document, entries, fromIndex = 0, toIndex = 1)

        assertTrue(reordered != null)
        assertTrue(reordered!!.indexOf("**Q1: 第二题**") < reordered.indexOf("**Q2: 第一题**"))
        assertTrue(reordered.indexOf("第二题答案") < reordered.indexOf("**Q2: 第一题**"))
        assertTrue(reordered.indexOf("第一题答案") > reordered.indexOf("**Q2: 第一题**"))
    }

    @Test
    fun `does not reorder across non whitespace content`() {
        val document = """**Q1: 第一题**

答案一

第1章 第二部分

**Q2: 第二题**

答案二
"""
        val entries = SourceQuestions.parse("knowledge-base/test.md", document, listOf("knowledge-base/test.md"))

        assertEquals(null, SourceQuestions.reorderEntries(document, entries, fromIndex = 0, toIndex = 1))
    }

    @Test
    fun `reorders single and grouped questions within one section even when other sections and html anchors exist`() {
        val document = """# 第 45 章　综合实践

## 第1节 原生库构建

<a id="q1"></a>

**Q1: [learning] 第一题？**

第一题答案。

<a id="q2"></a>

**Q2: [learning] 第二题？**

第二题答案。

<a id="q3"></a>

**Q3: [learning] 第三题？**

第三题答案。

## 第2节 系统服务构建

<a id="q4"></a>

**Q4: [learning] 第四题？**

第四题答案。

<a id="q5"></a>

**Q5: [learning] 第五题？**

第五题答案。
"""
        val path = "knowledge-base/01-android/02-构建与启动/07-Android.bp/05-综合实践.md"
        val entries = SourceQuestions.parse(path, document, listOf(path))
        assertEquals(5, entries.size)

        // 单个拖拽：同节内 Q1 移到 Q2 之后（通过多选列表重载，模拟 UI 单个拖拽路径）
        val singleMoved = requireNotNull(
            SourceQuestions.reorderEntries(document, entries, fromIndices = listOf(0), toIndex = 1),
        )
        val afterSingle = SourceQuestions.parse(path, singleMoved, listOf(path))
        assertEquals(listOf("第二题？", "第一题？", "第三题？", "第四题？", "第五题？"), afterSingle.map { it.question })
        assertEquals(listOf(1, 2, 3, 4, 5), afterSingle.map { it.number })
        assertEquals("第二题答案。", afterSingle[0].answer)
        assertEquals("第一题答案。", afterSingle[1].answer)
        // 原位锚点与第二节完整保留
        assertTrue(singleMoved.contains("<a id=\"q1\"></a>\n\n**Q1: [learning] 第二题？**"))
        assertTrue(singleMoved.contains("<a id=\"q2\"></a>\n\n**Q2: [learning] 第一题？**"))
        assertTrue(singleMoved.contains("<a id=\"q3\"></a>\n\n**Q3: [learning] 第三题？**"))
        assertTrue(singleMoved.contains("## 第2节 系统服务构建\n\n<a id=\"q4\"></a>\n\n**Q4: [learning] 第四题？**"))

        // 同节内批量拖拽（第二节 Q4/Q5 对调）
        val section2Moved = requireNotNull(
            SourceQuestions.reorderEntries(document, entries, fromIndex = 3, toIndex = 4),
        )
        val afterSec2 = SourceQuestions.parse(path, section2Moved, listOf(path))
        assertEquals(listOf("第一题？", "第二题？", "第三题？", "第五题？", "第四题？"), afterSec2.map { it.question })
        assertTrue(section2Moved.contains("<a id=\"q4\"></a>\n\n**Q4: [learning] 第五题？**"))
        assertTrue(section2Moved.contains("<a id=\"q5\"></a>\n\n**Q5: [learning] 第四题？**"))

        // 跨节拖拽（Q3 跨过 ## 第2节 到 Q4 之后）依然拒绝
        assertEquals(null, SourceQuestions.reorderEntries(document, entries, fromIndices = listOf(2), toIndex = 3))
    }
}
