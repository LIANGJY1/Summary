package atlas.core

import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlanStoreTest {

    private val today = LocalDate.of(2026, 11, 23)

    private val sample = PlanBoard(
        groups = listOf(
            PlanGroup("W1–3", listOf(PlanTask("log 收官", true, LocalDate.of(2026, 12, 13)), PlanTask("log 链自测", false, LocalDate.of(2026, 12, 13)))),
            PlanGroup("W4–5", listOf(PlanTask("property mini", false, LocalDate.of(2026, 12, 27)))),
        ),
        loose = listOf(PlanTask("补读笔记", false, LocalDate.of(2026, 11, 22))),
    )

    @Test
    fun `render 与 parse 往返无损`() {
        assertEquals(sample, PlanStore.parse(PlanStore.render(sample)))
    }

    @Test
    fun `容忍手写格式_星号 bullet_大写 X_缩进_无截止注释`() {
        val md = """
            # 计划

              * [X] 手写已完成
            - [ ] 无截止任务

            ## 周组
            - [x] 带截止 <!-- due: 2026-12-13 -->
        """.trimIndent()
        val board = PlanStore.parse(md)
        assertEquals(listOf(PlanTask("手写已完成", true), PlanTask("无截止任务", false)), board.loose)
        assertEquals(listOf(PlanGroup("周组", listOf(PlanTask("带截止", true, LocalDate.of(2026, 12, 13))))), board.groups)
    }

    @Test
    fun `旧版 hours 注释读时剥离不污染题面`() {
        val board = PlanStore.parse("- [ ] log 收官 <!-- hours: 3 -->\n")
        assertEquals(listOf(PlanTask("log 收官", false, null)), board.loose)
    }

    @Test
    fun `首个分组前的任务归未分组_组序保持`() {
        val board = PlanStore.parse("- [ ] 散任务\n## 甲\n- [ ] a\n## 乙\n- [ ] b\n")
        assertEquals(listOf("散任务"), board.loose.map { it.text })
        assertEquals(listOf("甲", "乙"), board.groups.map { it.name })
    }

    @Test
    fun `空内容与缺文件都是空板`() {
        assertEquals(PlanBoard(), PlanStore.parse(""))
        assertEquals(PlanBoard(), PlanStore.parse("# 计划\n\n随便一段散文\n"))
        val missing = File(System.getProperty("java.io.tmpdir"), "atlas-plan-missing-${System.nanoTime()}.md")
        assertEquals(PlanBoard(), PlanStore.load(missing))
    }

    @Test
    fun `截止写回 ISO 格式_无截止不写注释`() {
        val md = PlanStore.render(PlanBoard(loose = listOf(PlanTask("有", false, LocalDate.of(2026, 12, 13)), PlanTask("无"))))
        assertTrue("- [ ] 有 <!-- due: 2026-12-13 -->" in md)
        assertTrue("- [ ] 无\n" in md)
    }

    @Test
    fun `save 与 load 经文件往返`() {
        val f = File.createTempFile("atlas-plan-test", ".md")
        try {
            PlanStore.save(f, sample)
            assertEquals(sample, PlanStore.load(f))
        } finally {
            f.delete()
        }
    }

    @Test
    fun `紧迫度与展示标签`() {
        assertEquals(DueUrgency.OVERDUE, PlanStore.urgency(LocalDate.of(2026, 11, 22), today))
        assertEquals(DueUrgency.TODAY, PlanStore.urgency(today, today))
        assertEquals(DueUrgency.SOON, PlanStore.urgency(LocalDate.of(2026, 11, 30), today))
        assertEquals(DueUrgency.LATER, PlanStore.urgency(LocalDate.of(2026, 12, 1), today))
        assertEquals("2026-11-23", PlanStore.dueLabel(today))
        assertEquals("2026-12-13", PlanStore.dueLabel(LocalDate.of(2026, 12, 13)))
        assertEquals("2027-01-10", PlanStore.dueLabel(LocalDate.of(2027, 1, 10)))
    }

    @Test
    fun `progress 汇总计数与逾期临近`() {
        val p = PlanStore.progress(sample, today)
        assertEquals(4, p.total)
        assertEquals(1, p.done)
        assertEquals(1, p.overdue) // 未分组的 11-22 已逾期；已完成不计
        assertEquals(0, p.dueSoon) // 12-13/12-27 都在 7 天外
        assertEquals(0.25f, p.fraction)
        assertTrue(!p.complete)
        assertEquals(0, PlanStore.progress(PlanBoard(), today).total)
        val soon = PlanStore.progress(PlanBoard(loose = listOf(PlanTask("临", false, today.plusDays(3)))), today)
        assertEquals(1, soon.dueSoon)
    }

    @Test
    fun `勾选_增删_组内移动与越界保护`() {
        val toggled = PlanStore.toggleTask(sample, 0, 1)
        assertTrue(toggled.groups[0].tasks[1].done)
        assertEquals(sample, PlanStore.toggleTask(sample, 9, 0))
        val added = PlanStore.addTask(sample, null, PlanTask("新散任务"))
        assertEquals("新散任务", added.loose.last().text)
        val removed = PlanStore.removeTask(added, null, added.loose.lastIndex)
        assertEquals(sample.loose, removed.loose)
        val moved = PlanStore.moveTask(sample, 0, 0, +1)
        assertEquals(listOf("log 链自测", "log 收官"), moved.groups[0].tasks.map { it.text })
        assertEquals(sample, PlanStore.moveTask(sample, 0, 0, -1))
    }

    @Test
    fun `换组摘除并追加到目标尾部`() {
        val moved = PlanStore.moveTaskToGroup(sample, 0, 0, 1)
        assertEquals(listOf("log 链自测"), moved.groups[0].tasks.map { it.text })
        assertEquals(listOf("property mini", "log 收官"), moved.groups[1].tasks.map { it.text })
        val toLoose = PlanStore.moveTaskToGroup(sample, 1, 0, null)
        assertTrue(toLoose.groups[1].tasks.isEmpty())
        assertEquals("property mini", toLoose.loose.last().text)
        assertEquals(sample, PlanStore.moveTaskToGroup(sample, 0, 0, 0))
    }

    @Test
    fun `删组任务移入未分组_分组改名与排序`() {
        val removed = PlanStore.removeGroup(sample, 0)
        assertEquals(listOf("W4–5"), removed.groups.map { it.name })
        assertEquals(listOf("补读笔记", "log 收官", "log 链自测"), removed.loose.map { it.text })
        val renamed = PlanStore.renameGroup(sample, 1, "W4–6")
        assertEquals("W4–6", renamed.groups[1].name)
        val reordered = PlanStore.moveGroup(sample, 1, -1)
        assertEquals(listOf("W4–5", "W1–3"), reordered.groups.map { it.name })
        assertEquals(sample, PlanStore.moveGroup(sample, 0, -1))
    }

    @Test
    fun `展示序_按截止升序_无截止最后_同日稳定_手动序原样`() {
        val tasks = listOf(
            PlanTask("晚", false, LocalDate.of(2027, 3, 14)),
            PlanTask("无截止"),
            PlanTask("早", false, LocalDate.of(2026, 11, 27)),
            PlanTask("早二", false, LocalDate.of(2026, 11, 27)),
        )
        assertEquals(listOf(2, 3, 0, 1), PlanStore.displayOrder(tasks, byDue = true))
        assertEquals(listOf(0, 1, 2, 3), PlanStore.displayOrder(tasks, byDue = false))
        assertEquals(emptyList(), PlanStore.displayOrder(emptyList(), byDue = true))
    }

    @Test
    fun `空文本任务与空组名被忽略`() {
        val board = PlanStore.parse("- [ ]   \n## \n- [ ] 有效\n")
        assertEquals(listOf("有效"), board.loose.map { it.text })
        assertTrue(board.groups.isEmpty())
        assertNull(PlanStore.parse("- [ ] 任务").loose[0].due)
    }
}
