package atlas

import atlas.core.IgnoreRules
import atlas.core.Md
import atlas.core.MdStores
import atlas.fsrs.FsrsEngine
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmokeTest {

    @TempDir
    lateinit var tmp: File

    @Test
    fun `md 切块以 ## 小节为一等锚点`() {
        val text = """
            # 标题
            卷首内容
            ## 条目一
            条目一正文
            ## 条目二
            条目二正文
        """.trimIndent()
        val chunks = Md.chunksOf("a/b.md", text)
        assertEquals(3, chunks.size)
        assertEquals("条目一", chunks[1].section)
        assertTrue(chunks[1].body.contains("条目一正文"))
    }

    @Test
    fun `卡库写入后读回一致（文件为准）`() {
        val f = File(tmp, "cards.md")
        val cards = listOf(
            MdStores.CardEntry("id1", "卡面A", "卡背A", "Android", "手动", """{"due":"2026-09-20T00:00:00Z"}""", emptyList()),
            MdStores.CardEntry("id2", "卡面B", "卡背B", "面试题", "AI 生成", FsrsEngine.newCardJson(), listOf("log1")),
        )
        MdStores.saveCards(f, cards)
        val back = MdStores.loadCards(f)
        assertEquals(2, back.size)
        assertEquals("卡面A", back[0].front)
        assertEquals("Android", back[0].deck)
        assertEquals("log1", back[1].logs.first())
        assertEquals("id2", back[1].id)
    }

    @Test
    fun `三档边界：工作仓库仅本地、协作目录忽略`() {
        val rules = IgnoreRules(IgnoreRules.DEFAULT_IGNORED, listOf("honda27m-appstore-tools"))
        assertEquals(atlas.core.Tier.IGNORED, rules.tierOf(".git/config"))
        assertEquals(atlas.core.Tier.IGNORED, rules.tierOf("atlas/cards.md"))
        assertEquals(atlas.core.Tier.LOCAL_ONLY, rules.tierOf("honda27m-appstore-tools/README.md"))
        assertEquals(atlas.core.Tier.FULL, rules.tierOf("android/framework/term.md"))
    }

    @Test
    fun `FSRS 新卡立即可复习且评分输出合法状态`() {
        val fresh = FsrsEngine.newCardJson()
        assertTrue(FsrsEngine.isDue(fresh)) // 新卡立即可复习
        val r = FsrsEngine.review(fresh, FsrsEngine.Grade.GOOD)
        assertTrue(r.newJson.contains("due"))
        assertTrue(r.dueEpochMs > 0)
    }

    @Test
    fun `暂停卡往返且旧格式默认不暂停`() {
        val f = File(tmp, "cards.md")
        MdStores.saveCards(f, listOf(
            MdStores.CardEntry("id1", "卡面A", "卡背A", "Android", "手动", FsrsEngine.newCardJson(), emptyList(), suspended = true),
            MdStores.CardEntry("id2", "卡面B", "卡背B", "网络", "手动", FsrsEngine.newCardJson(), emptyList()),
        ))
        val back = MdStores.loadCards(f)
        assertTrue(back[0].suspended)
        assertFalse(back[1].suspended)
        assertTrue(f.readText().contains("- suspended: true"))
    }

    @Test
    fun `FSRS retention 可自定义可重置`() {
        assertEquals(0.9, FsrsEngine.desiredRetention(), 1e-9)
        FsrsEngine.schedulerFor(0.85)
        assertEquals(0.85, FsrsEngine.desiredRetention(), 1e-9)
        val fresh = FsrsEngine.newCardJson()
        val r = FsrsEngine.review(fresh, FsrsEngine.Grade.GOOD)
        assertTrue(r.newJson.contains("due"))
        FsrsEngine.resetParams()
        assertEquals(0.9, FsrsEngine.desiredRetention(), 1e-9)
    }
}
