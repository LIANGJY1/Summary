package atlas.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class QuestionLeadingSlotTest {
    @Test
    fun `normal browsing puts status in the leading slot`() {
        assertEquals(
            QuestionLeadingSlot.STATUS,
            questionLeadingSlot(batchTagMode = false, reorderMode = false),
        )
    }

    @Test
    fun `temporary modes replace status in the leading slot`() {
        assertEquals(
            QuestionLeadingSlot.BATCH_SELECTION,
            questionLeadingSlot(batchTagMode = true, reorderMode = false),
        )
        assertEquals(
            QuestionLeadingSlot.REORDER_POSITION,
            questionLeadingSlot(batchTagMode = false, reorderMode = true),
        )
        assertEquals(
            QuestionLeadingSlot.BATCH_SELECTION,
            questionLeadingSlot(batchTagMode = true, reorderMode = true),
        )
    }

    @Test
    fun `reorder position text shrinks when reaching three digits`() {
        assertEquals(11f, reorderPositionFontSizeSp(9))
        assertEquals(11f, reorderPositionFontSizeSp(99))
        assertEquals(9f, reorderPositionFontSizeSp(100))
        assertEquals(8f, reorderPositionFontSizeSp(1_000))
    }

    @Test
    fun `status icon sits inside the card and shifts the whole question body`() {
        val metrics = questionCardHorizontalMetrics()

        assertEquals(16f, metrics.cardStartInsetDp)
        assertEquals(24f, metrics.statusSlotWidthDp)
        assertEquals(12f, metrics.statusGapDp)
        assertEquals(52f, metrics.contentStartDp)
        assertEquals(24f, metrics.contentEndDp)
        assertEquals(964f, metrics.contentWidthDp(cardWidthDp = 1_040f))
    }

    @Test
    fun `search results stay collapsed even if previously expanded and collapse-all count tracks visible expanded items`() {
        val visibleKeys = listOf("a.md#0", "a.md#100", "a.md#200")
        val expanded = setOf("a.md#0", "a.md#200", "b.md#50")

        // 常规浏览：只统计当前列表里已展开的项
        assertEquals(true, isQuestionExpanded("a.md#0", expanded, searchVisible = false))
        assertEquals(false, isQuestionExpanded("a.md#100", expanded, searchVisible = false))
        assertEquals(2, visibleExpandedCount(visibleKeys, expanded, searchVisible = false))

        // 搜索面板打开：结果默认一律收起，避免已展开项霸屏；一键收起计数归零
        assertEquals(false, isQuestionExpanded("a.md#0", expanded, searchVisible = true))
        assertEquals(false, isQuestionExpanded("a.md#200", expanded, searchVisible = true))
        assertEquals(0, visibleExpandedCount(visibleKeys, expanded, searchVisible = true))

        // 一键收起后全部归零
        assertEquals(0, visibleExpandedCount(visibleKeys, emptySet(), searchVisible = false))
    }
}
