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

    @Test
    fun `备注_往返无损与多格式手写容忍`() {
        val rich = PlanBoard(
            loose = listOf(
                PlanTask(
                    "散任务",
                    false,
                    LocalDate.of(2026, 12, 4),
                    listOf(
                        PlanNote(LocalDate.of(2026, 12, 5), "临时排查问题，推迟两天"),
                        PlanNote(null, "无日期补充说明"),
                    ),
                ),
            ),
            groups = listOf(
                PlanGroup(
                    "Atlas",
                    listOf(
                        PlanTask(
                            "分区与镜像",
                            false,
                            LocalDate.of(2026, 12, 4),
                            listOf(PlanNote(LocalDate.of(2026, 12, 7), "周末补完分区表")),
                        ),
                    ),
                ),
            ),
        )
        val md = PlanStore.render(rich)
        assertTrue("  - 2026-12-05 临时排查问题，推迟两天\n" in md)
        assertTrue("  - 无日期补充说明\n" in md)
        assertEquals(rich, PlanStore.parse(md))

        val handwritten = """
            # 计划

              - 孤立备注应忽略
            - [ ] 任务甲 <!-- due: 2026-12-04 -->
                * 2026-12-05 四空格星号备注
            	- Tab 缩进无日期备注
              - 2026-12-99 非法日期当普通文本
              -   
            ## 分组A
              - 组内首个任务前的孤立备注应忽略
            - [x] 任务乙
              - 2026-12-06 已完成也能带备注
        """.trimIndent()
        val parsed = PlanStore.parse(handwritten)
        assertEquals(
            listOf(
                PlanNote(LocalDate.of(2026, 12, 5), "四空格星号备注"),
                PlanNote(null, "Tab 缩进无日期备注"),
                PlanNote(null, "2026-12-99 非法日期当普通文本"),
            ),
            parsed.loose[0].notes,
        )
        assertEquals(
            listOf(PlanNote(LocalDate.of(2026, 12, 6), "已完成也能带备注")),
            parsed.groups[0].tasks[0].notes,
        )
    }

    @Test
    fun `备注_增删改_换行折叠_越界保护与日期标签`() {
        val added = PlanStore.addNote(sample, 0, 1, PlanNote(LocalDate.of(2026, 12, 7), "第一行\n第二行  "))
        assertEquals(listOf(PlanNote(LocalDate.of(2026, 12, 7), "第一行 第二行")), added.groups[0].tasks[1].notes)

        val blankIgnored = PlanStore.addNote(added, 0, 1, PlanNote(LocalDate.of(2026, 12, 7), "   \n "))
        assertEquals(added, blankIgnored)

        val updated = PlanStore.updateNote(added, 0, 1, 0, LocalDate.of(2026, 12, 6), "已修改原因")
        assertEquals(listOf(PlanNote(LocalDate.of(2026, 12, 6), "已修改原因")), updated.groups[0].tasks[1].notes)
        assertEquals(updated, PlanStore.updateNote(updated, 0, 1, 5, LocalDate.of(2026, 12, 6), "越界"))
        assertEquals(updated, PlanStore.updateNote(updated, 0, 1, 0, LocalDate.of(2026, 12, 6), "  "))

        val removed = PlanStore.removeNote(updated, 0, 1, 0)
        assertTrue(removed.groups[0].tasks[1].notes.isEmpty())
        assertEquals(removed, PlanStore.removeNote(removed, 0, 1, 0))

        // 任务移动、换组、删组时备注随行
        val movedToGroup = PlanStore.moveTaskToGroup(updated, 0, 1, 1)
        assertEquals("已修改原因", movedToGroup.groups[1].tasks.last().notes[0].text)
        val groupRemoved = PlanStore.removeGroup(movedToGroup, 1)
        assertEquals("已修改原因", groupRemoved.loose.last().notes[0].text)

        assertEquals("12-07", PlanStore.noteDateLabel(LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 7)))
        assertEquals("2025-12-31", PlanStore.noteDateLabel(LocalDate.of(2025, 12, 31), LocalDate.of(2026, 12, 7)))
    }

    @Test
    fun `子任务与子任务备注_往返无损与不与父备注冲突`() {
        val board = PlanBoard(
            groups = listOf(
                PlanGroup(
                    "Atlas",
                    listOf(
                        PlanTask(
                            text = "分区与镜像",
                            done = false,
                            due = LocalDate.of(2026, 12, 4),
                            notes = listOf(PlanNote(LocalDate.of(2026, 12, 7), "内容较多需分阶段")),
                            subtasks = listOf(
                                PlanSubtask("分区", done = true, notes = listOf(PlanNote(LocalDate.of(2026, 12, 7), "GPT 与动态分区已完成"))),
                                PlanSubtask("镜像", done = false),
                                PlanSubtask("ota", done = false),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val md = PlanStore.render(board)
        assertTrue("  - 2026-12-07 内容较多需分阶段\n" in md)
        assertTrue("  - [x] 分区\n" in md)
        assertTrue("    - 2026-12-07 GPT 与动态分区已完成\n" in md)
        assertTrue("  - [ ] 镜像\n" in md)
        assertEquals(board, PlanStore.parse(md))

        // 手写混排（子任务在前、父备注在后，且带 Tab 与 * 列表符）
        val handwritten = """
            ## Atlas
            - [ ] 分区与镜像
              * [x] 分区
            	- 2026-12-06 Tab 缩进子备注
              - 2026-12-07 退回两空格算父备注
              - [ ] ota
        """.trimIndent()
        val parsed = PlanStore.parse(handwritten)
        val task = parsed.groups[0].tasks[0]
        assertEquals(listOf(PlanNote(LocalDate.of(2026, 12, 7), "退回两空格算父备注")), task.notes)
        assertEquals(2, task.subtasks.size)
        assertEquals(listOf(PlanNote(LocalDate.of(2026, 12, 6), "Tab 缩进子备注")), task.subtasks[0].notes)
        assertEquals("ota", task.subtasks[1].text)
    }

    @Test
    fun `子任务与子备注_增删改勾选_松耦合统计与越界保护`() {
        val withSub = PlanStore.addSubtask(sample, 0, 1, PlanSubtask("分区"))
            .let { PlanStore.addSubtask(it, 0, 1, PlanSubtask("镜像")) }
        assertEquals(listOf("分区", "镜像"), withSub.groups[0].tasks[1].subtasks.map { it.text })

        // 空白子任务忽略、越界不动
        assertEquals(withSub, PlanStore.addSubtask(withSub, 0, 1, PlanSubtask("   ")))
        assertEquals(withSub, PlanStore.addSubtask(withSub, 9, 0, PlanSubtask("越界")))

        // 勾选所有子任务不自动勾选父任务（松耦合），顶部 progress 仍只计顶层任务
        val toggled1 = PlanStore.toggleSubtask(withSub, 0, 1, 0)
        val toggled2 = PlanStore.toggleSubtask(toggled1, 0, 1, 1)
        assertTrue(toggled2.groups[0].tasks[1].subtasks.all { it.done })
        assertTrue(!toggled2.groups[0].tasks[1].done)
        assertEquals(PlanStore.progress(sample, today), PlanStore.progress(toggled2, today))

        // 重命名子任务
        val renamed = PlanStore.updateSubtask(toggled2, 0, 1, 0, "GPT分区")
        assertEquals("GPT分区", renamed.groups[0].tasks[1].subtasks[0].text)
        assertEquals(renamed, PlanStore.updateSubtask(renamed, 0, 1, 0, "  "))

        // 子任务备注增删改
        val subNoteAdded = PlanStore.addSubtaskNote(renamed, 0, 1, 0, PlanNote(LocalDate.of(2026, 12, 7), "子备注1\n换行"))
        assertEquals(listOf(PlanNote(LocalDate.of(2026, 12, 7), "子备注1 换行")), subNoteAdded.groups[0].tasks[1].subtasks[0].notes)
        val subNoteUpdated = PlanStore.updateSubtaskNote(subNoteAdded, 0, 1, 0, 0, LocalDate.of(2026, 12, 6), "子备注改")
        assertEquals(PlanNote(LocalDate.of(2026, 12, 6), "子备注改"), subNoteUpdated.groups[0].tasks[1].subtasks[0].notes[0])
        val subNoteRemoved = PlanStore.removeSubtaskNote(subNoteUpdated, 0, 1, 0, 0)
        assertTrue(subNoteRemoved.groups[0].tasks[1].subtasks[0].notes.isEmpty())

        // 父任务换组时子任务与子备注随行
        val moved = PlanStore.moveTaskToGroup(subNoteUpdated, 0, 1, 1)
        assertEquals("GPT分区", moved.groups[1].tasks.last().subtasks[0].text)
        assertEquals("子备注改", moved.groups[1].tasks.last().subtasks[0].notes[0].text)

        // 删除子任务
        val subRemoved = PlanStore.removeSubtask(subNoteRemoved, 0, 1, 0)
        assertEquals(listOf("镜像"), subRemoved.groups[0].tasks[1].subtasks.map { it.text })
        assertEquals(subRemoved, PlanStore.removeSubtask(subRemoved, 0, 1, 5))
    }
}
