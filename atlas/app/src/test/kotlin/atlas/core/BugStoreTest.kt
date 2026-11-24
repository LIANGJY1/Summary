package atlas.core

import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BugStoreTest {

    private val today = LocalDate.of(2026, 11, 24)

    private val sample = BugBoard(
        bugs = listOf(
            BugRecord("SIR-0001", "[模块] 执行某用例 test fail", "https://ones.example.invalid/issue/SIR-0001", BugStatus.TRACKING, LocalDate.of(2026, 11, 20), "外部分析：略\n\n解决方案：略"),
            BugRecord("SIR-0002", "已消化的一条", "https://ones.example.invalid/issue/SIR-0002", BugStatus.DIGESTED, LocalDate.of(2026, 11, 22)),
            BugRecord("SIR-0003", "无日期无笔记", "https://ones.example.invalid/issue/SIR-0003", BugStatus.RESOLVED),
        ),
    )

    @Test
    fun `render 与 parse 往返无损`() {
        assertEquals(sample, BugStore.parse(BugStore.render(sample)))
    }

    @Test
    fun `笔记里的井号标题不拆散记录_内部空行保留`() {
        val md = """
            ## SIR-0001 标题
            - 状态：跟踪中
            - ONES：https://x/issue/SIR-0001

            ## 分析
            第一段

            第二段
            ## SIR-0002 另一条
            - 状态：已消化
        """.trimIndent()
        val board = BugStore.parse(md)
        assertEquals(2, board.bugs.size)
        assertEquals("## 分析\n第一段\n\n第二段", board.bugs[0].note)
        assertEquals(BugStatus.DIGESTED, board.bugs[1].status)
    }

    @Test
    fun `容忍手改_缺元数据行_未知状态回跟踪中_首记录前散文丢弃`() {
        val md = "# Bug 跟踪\n\n随手一段散文\n\n## SIR-0009 只有标题\n笔记直接开始\n"
        val board = BugStore.parse(md)
        assertEquals(1, board.bugs.size)
        assertEquals(BugStatus.TRACKING, board.bugs[0].status)
        assertEquals("", board.bugs[0].link)
        assertNull(board.bugs[0].added)
        assertEquals("笔记直接开始", board.bugs[0].note)
        val unknown = BugStore.parse("## SIR-0010 t\n- 状态：随便写\n")
        assertEquals(BugStatus.TRACKING, unknown.bugs[0].status)
    }

    @Test
    fun `元数据只在小节开头识别_笔记中的状态行原样保留`() {
        val md = "## SIR-0011 t\n- 状态：已解决\n正文第一行\n- 状态：这不是元数据\n"
        val board = BugStore.parse(md)
        assertEquals(BugStatus.RESOLVED, board.bugs[0].status)
        assertEquals("正文第一行\n- 状态：这不是元数据", board.bugs[0].note)
    }

    @Test
    fun `空内容与缺文件都是空板`() {
        assertEquals(BugBoard(), BugStore.parse(""))
        assertEquals(BugBoard(), BugStore.parse("# Bug 跟踪\n\n散文\n"))
        val missing = File(System.getProperty("java.io.tmpdir"), "atlas-bugs-missing-${System.nanoTime()}.md")
        assertEquals(BugBoard(), BugStore.load(missing))
    }

    @Test
    fun `save 与 load 经文件往返`() {
        val f = File.createTempFile("atlas-bugs-test", ".md")
        try {
            BugStore.save(f, sample)
            assertEquals(sample, BugStore.load(f))
        } finally {
            f.delete()
        }
    }

    @Test
    fun `粘贴解析_标题加链接_编号取链接尾部_标题去重复编号`() {
        val paste = "SIR-0001 [模块][CarPlay] 执行某用例 test fail\nhttps://ones.example.invalid/project/#/team/T/issue/SIR-0001"
        val r = BugStore.parsePaste(paste)!!
        assertEquals("SIR-0001", r.id)
        assertEquals("[模块][CarPlay] 执行某用例 test fail", r.title)
        assertEquals("https://ones.example.invalid/project/#/team/T/issue/SIR-0001", r.link)
        assertEquals(BugStatus.TRACKING, r.status)
    }

    @Test
    fun `粘贴解析_仅链接_行内链接带尾逗号_缺链接或缺编号拒绝`() {
        val only = BugStore.parsePaste("https://ones.example.invalid/issue/SIR-0002")!!
        assertEquals("SIR-0002", only.id)
        assertEquals("SIR-0002", only.title)
        val inline = BugStore.parsePaste("看这个 https://ones.example.invalid/issue/SIR-0003，尽快")!!
        assertEquals("SIR-0003", inline.id)
        assertEquals("看这个 ，尽快", inline.title)
        assertNull(BugStore.parsePaste("SIR-0004 没有链接"))
        assertNull(BugStore.parsePaste("https://ones.example.invalid/project/#/team/T/overview"))
        assertNull(BugStore.parsePaste(""))
    }

    @Test
    fun `粘贴解析_链接无 issue 段时回退行首编号`() {
        val r = BugStore.parsePaste("SIR-0005 描述\nhttps://ones.example.invalid/other/SIR-0005")!!
        assertEquals("SIR-0005", r.id)
    }

    @Test
    fun `添加自动补日期_重复编号可定位`() {
        val added = BugStore.addBug(BugBoard(), BugRecord("SIR-0006", "t", "https://x/issue/SIR-0006"), today)
        assertEquals(today, added.bugs[0].added)
        assertEquals(0, BugStore.indexOfId(added, "SIR-0006"))
        assertEquals(-1, BugStore.indexOfId(added, "SIR-9999"))
        val kept = BugStore.addBug(added, BugRecord("SIR-0007", "t", "l", added = LocalDate.of(2026, 1, 1)), today)
        assertEquals(LocalDate.of(2026, 1, 1), kept.bugs[1].added)
    }

    @Test
    fun `改状态_改笔记_删除与越界保护`() {
        val resolved = BugStore.setStatus(sample, 0, BugStatus.RESOLVED)
        assertEquals(BugStatus.RESOLVED, resolved.bugs[0].status)
        val noted = BugStore.setNote(sample, 1, "新笔记")
        assertEquals("新笔记", noted.bugs[1].note)
        val removed = BugStore.removeBug(sample, 2)
        assertEquals(2, removed.bugs.size)
        assertEquals(sample, BugStore.setStatus(sample, 9, BugStatus.DIGESTED))
        assertEquals(sample, BugStore.setNote(sample, -1, "x"))
        assertEquals(sample, BugStore.removeBug(sample, 9))
        assertEquals(sample, BugStore.updateBug(sample, 9, sample.bugs[0]))
    }

    @Test
    fun `展示序_状态优先_同状态新日期在上_无日期最后`() {
        val bugs = listOf(
            BugRecord("A", "消化早", status = BugStatus.DIGESTED, added = LocalDate.of(2026, 11, 1)),
            BugRecord("B", "跟踪旧", status = BugStatus.TRACKING, added = LocalDate.of(2026, 11, 10)),
            BugRecord("C", "跟踪新", status = BugStatus.TRACKING, added = LocalDate.of(2026, 11, 20)),
            BugRecord("D", "跟踪无日期", status = BugStatus.TRACKING),
            BugRecord("E", "已解决", status = BugStatus.RESOLVED, added = LocalDate.of(2026, 11, 23)),
        )
        assertEquals(listOf(2, 1, 3, 4, 0), BugStore.displayOrder(bugs))
        assertEquals(emptyList(), BugStore.displayOrder(emptyList()))
    }

    @Test
    fun `计数按三态汇总`() {
        val c = BugStore.counts(sample.bugs)
        assertEquals(1, c[BugStatus.TRACKING])
        assertEquals(1, c[BugStatus.RESOLVED])
        assertEquals(1, c[BugStatus.DIGESTED])
        assertEquals(0, BugStore.counts(emptyList())[BugStatus.TRACKING])
    }
}
