package atlas

import atlas.core.Md
import atlas.core.MdStores
import atlas.core.SourceQuestions
import atlas.fsrs.FsrsEngine
import atlas.index.Indexer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AppStoreTest {

    @TempDir
    lateinit var tmp: File

    private fun buildStore(): Pair<AppStore, File> {
        val config = File(tmp, "config-${System.nanoTime()}")
        val store = AppStore(config)
        val root = File(tmp, "lib-${System.nanoTime()}").apply { mkdirs() }
        File(root, "atlas").mkdirs()
        File(root, "issue").mkdirs()
        File(root, "atlas/cards.md").writeText(
            """
            # Atlas 卡库（cards）

            > 本文件由 Atlas 维护，人可直接编辑；以文件内容为准。请保留 `- key: value` 元数据行格式。

            ## 卡A

            - deck: Android
            - source: 手动
            - id: cardA
            - fsrs: ${FsrsEngine.newCardJson()}

            ## 卡B

            - deck: Android
            - source: 手动
            - id: cardB
            - fsrs: ${FsrsEngine.newCardJson()}

            ## 卡C

            - deck: 网络
            - source: 手动
            - id: cardC
            - suspended: true
            - fsrs: ${FsrsEngine.newCardJson()}
            """.trimIndent(), Charsets.UTF_8,
        )
        File(root, "issue/x.md").writeText("# 某次 ANR 排查复盘\n\n## 未竟事项\n\n- Binder 线程池上限没读透\n", Charsets.UTF_8)
        store.settings = store.settings.copy(libraryPath = root.absolutePath)
        store.openLibrary(root.absolutePath, rescanIfNeeded = true)
        // rescan 在 IO 协程异步执行，轮询等扫描落地
        val deadline = System.currentTimeMillis() + 15_000
        while (store.scanning.value && System.currentTimeMillis() < deadline) Thread.sleep(100)
        while (store.notes.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(100)
        return store to root
    }

    @Test
    fun `题库读取唯一源文档并局部写回原文件`() {
        val config = File(tmp, "config-source-${System.nanoTime()}")
        val store = AppStore(config)
        val root = File(tmp, "source-lib-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, SourceQuestions.TARGET_PATH).apply {
            parentFile.mkdirs()
            writeText(
                """
                # 01 语法基础

                **Q1: 旧问题？**

                旧答案。

                **Q2: 第二题？**

                第二题答案。
                """.trimIndent(),
                Charsets.UTF_8,
            )
        }
        store.settings = store.settings.copy(libraryPath = root.absolutePath)
        store.openLibrary(root.absolutePath, rescanIfNeeded = false)

        assertEquals(2, store.sourceQuestions.size)
        assertEquals("旧问题？", store.sourceQuestions[0].question)
        assertEquals("第二题答案。", store.sourceQuestions[1].answer)
        assertTrue(store.saveSourceQuestion(store.sourceQuestions[0], "新问题？", "新答案。"))
        assertTrue(source.readText().contains("**Q1: 新问题？**\n\n新答案。"))
        assertTrue(source.readText().contains("**Q2: 第二题？**\n\n第二题答案。"))
        assertEquals("新问题？", store.sourceQuestions[0].question)
    }

    @Test
    fun `外部修改同源文档后题库自动重载`() {
        val config = File(tmp, "config-watch-source-${System.nanoTime()}")
        val store = AppStore(config)
        val root = File(tmp, "watch-source-lib-${System.nanoTime()}").apply { mkdirs() }
        val source = File(root, SourceQuestions.TARGET_PATH).apply {
            parentFile.mkdirs()
            writeText("**Q1: 初始问题？**\n\n初始答案。", Charsets.UTF_8)
        }
        store.settings = store.settings.copy(libraryPath = root.absolutePath)
        store.openLibrary(root.absolutePath, rescanIfNeeded = false)
        assertEquals("初始问题？", store.sourceQuestions.single().question)

        source.writeText("**Q1: 外部修改的问题？**\n\n外部修改的答案。", Charsets.UTF_8)
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && store.sourceQuestions.single().question != "外部修改的问题？") {
            Thread.sleep(200)
        }
        assertEquals("外部修改的问题？", store.sourceQuestions.single().question)
        assertEquals("外部修改的答案。", store.sourceQuestions.single().answer)
    }

    @Test
    fun `保存后面题目的答案不改前面题目的列表键`() {
        // 题库 LazyColumn 以 sourcePath#startOffset 为 key 锚定滚动位置：编辑 Q3 的答案
        // 只允许改写 Q3 自己的块，Q1/Q2 的偏移必须原样保留，否则保存后滚动位置丢失。
        val config = File(tmp, "config-anchor-${System.nanoTime()}")
        val store = AppStore(config)
        val root = File(tmp, "anchor-lib-${System.nanoTime()}").apply { mkdirs() }
        File(root, SourceQuestions.TARGET_PATH).apply {
            parentFile.mkdirs()
            writeText(
                """
                **Q1: 一？**

                答案一。

                **Q2: 二？**

                答案二。

                **Q3: 三？**

                答案三。
                """.trimIndent(),
                Charsets.UTF_8,
            )
        }
        store.settings = store.settings.copy(libraryPath = root.absolutePath)
        store.openLibrary(root.absolutePath, rescanIfNeeded = false)

        val offsetsBefore = store.sourceQuestions.map { it.startOffset }
        assertTrue(store.saveSourceQuestion(store.sourceQuestions[2], "三改？", "答案三变长了。\n\n- 多一行\n- 再多一行"))
        assertEquals(offsetsBefore[0], store.sourceQuestions[0].startOffset, "Q1 的 key 必须稳定，否则滚动锚点丢失")
        assertEquals(offsetsBefore[1], store.sourceQuestions[1].startOffset, "Q2 的 key 必须稳定，否则滚动锚点丢失")
        assertEquals(listOf("一？", "二？", "三改？"), store.sourceQuestions.map { it.question })
        assertEquals(3, store.sourceQuestions.size)
    }

    @Test
    fun `重载对读者原子_题目列表永不见空档`() {
        // 文件监听在 IO 线程重载，UI 线程随时取帧：若能读到 clear→addAll 之间的空列表，
        // LazyColumn 滚动位置会被钳回顶部。快照原子换入后，读者只应看到旧态或新态。
        val config = File(tmp, "config-atomic-${System.nanoTime()}")
        val store = AppStore(config)
        val root = File(tmp, "atomic-lib-${System.nanoTime()}").apply { mkdirs() }
        File(root, SourceQuestions.TARGET_PATH).apply {
            parentFile.mkdirs()
            writeText(
                """
                **Q1: 一？**

                答案一。

                **Q2: 二？**

                答案二。

                **Q3: 三？**

                答案三。
                """.trimIndent(),
                Charsets.UTF_8,
            )
        }
        store.settings = store.settings.copy(libraryPath = root.absolutePath)
        store.openLibrary(root.absolutePath, rescanIfNeeded = false)
        assertEquals(3, store.sourceQuestions.size)

        var sawEmpty = false
        var samples = 0L
        val reader = Thread {
            while (samples < 2_000_000 && !sawEmpty) {
                samples++
                if (store.sourceQuestions.isEmpty()) sawEmpty = true
            }
        }
        reader.start()
        repeat(30) { store.reloadKnowledgeFiles() }
        reader.join(15_000)
        assertFalse(sawEmpty, "读者在重载期间看到了空题目列表（快照原子性被破坏）")
        assertEquals(3, store.sourceQuestions.size)
    }

    @Test
    fun `不在 git 仓库时不标记题目改动`() {
        val config = File(tmp, "config-nogit-${System.nanoTime()}")
        val store = AppStore(config)
        val root = File(tmp, "nogit-lib-${System.nanoTime()}").apply { mkdirs() }
        File(root, SourceQuestions.TARGET_PATH).apply {
            parentFile.mkdirs()
            writeText("**Q1: 问题？**\n\n答案。", Charsets.UTF_8)
        }
        store.settings = store.settings.copy(libraryPath = root.absolutePath)
        store.openLibrary(root.absolutePath, rescanIfNeeded = false)
        assertEquals(1, store.sourceQuestions.size)
        assertEquals(null, store.computeSourceQuestionGitDiffs(), "git 不可用时应返回 null，UI 保持不标色")
    }

    @Test
    fun `相对 git HEAD 标记有改动的题目`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(
            runCatching {
                ProcessBuilder("git", "--version").start().waitFor() == 0
            }.getOrDefault(false),
            "测试环境没有 git 命令",
        )
        val config = File(tmp, "config-gitdiff-${System.nanoTime()}")
        val store = AppStore(config)
        val root = File(tmp, "gitdiff-lib-${System.nanoTime()}").apply { mkdirs() }
        val committedRel = "knowledge-base/android/架构.md"
        val committed = File(root, committedRel).apply {
            parentFile.mkdirs()
            writeText(
                """
                **Q1: 稳定题？**

                稳定答案。

                **Q2: 改答案题？**

                旧答案。

                **Q3: 旧题面？**

                稳定答案三。
                """.trimIndent(),
                Charsets.UTF_8,
            )
        }
        fun git(vararg args: String): Boolean =
            ProcessBuilder("git", "-C", root.absolutePath, *args)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
                .waitFor() == 0
        assertTrue(git("init"))
        assertTrue(git("add", "."))
        assertTrue(git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-m", "init"))
        // 提交后：Q2 改答案、Q3 改题面，另有一个从未提交过的新文档
        committed.writeText(
            """
            **Q1: 稳定题？**

            稳定答案。

            **Q2: 改答案题？**

            新答案，多了几个字。

            **Q3: 新题面？**

            稳定答案三。
            """.trimIndent(),
            Charsets.UTF_8,
        )
        val newRel = "knowledge-base/android/新文档.md"
        File(root, newRel).apply {
            parentFile.mkdirs()
            writeText("**Q1: 未提交题？**\n\n未提交答案。", Charsets.UTF_8)
        }

        store.settings = store.settings.copy(
            libraryPath = root.absolutePath,
            sourceQuestionPaths = store.settings.sourceQuestionPaths + committedRel + newRel,
        )
        store.openLibrary(root.absolutePath, rescanIfNeeded = false)

        val diffs = store.computeSourceQuestionGitDiffs()!!
        assertFalse(diffs["$committedRel#1"]!!.changed, "与 HEAD 一致的题目不应标色")
        val answerChanged = diffs["$committedRel#2"]!!
        assertTrue(answerChanged.changed, "答案相对 HEAD 有改动应标色")
        assertTrue(answerChanged.questionRanges.isEmpty(), "题面没变不应有题面差异区间")
        assertEquals(setOf(0), answerChanged.answerDirtyLines, "答案第一行有改动应标记行 0")
        val questionChanged = diffs["$committedRel#3"]!!
        assertTrue(questionChanged.changed, "题面相对 HEAD 有改动应标色")
        assertTrue(questionChanged.questionRanges.isNotEmpty(), "题面变了应给出变化字符区间")
        assertTrue(questionChanged.answerDirtyLines.isEmpty(), "答案没变不应有答案行标记")
        val brandNew = diffs["$newRel#1"]!!
        assertTrue(brandNew.changed, "未提交新文档的题目应标色")
        assertEquals(listOf(0 until "未提交题？".length), brandNew.questionRanges, "未提交题目题面整体标色")
    }

    @Test
    fun `题库选中文档持久化_重启恢复上次选择`() {
        val config = File(tmp, "config-persist-${System.nanoTime()}")
        val root = File(tmp, "persist-lib-${System.nanoTime()}").apply { mkdirs() }
        val aRel = "knowledge-base/android/A.md"
        val bRel = "knowledge-base/android/B.md"
        listOf(aRel, bRel).forEach { rel ->
            File(root, rel).apply {
                parentFile.mkdirs()
                writeText("**Q1: ${rel} 题？**\n\n答案。", Charsets.UTF_8)
            }
        }
        val firstStore = AppStore(config)
        firstStore.settings = firstStore.settings.copy(
            libraryPath = root.absolutePath,
            sourceQuestionPaths = firstStore.settings.sourceQuestionPaths + aRel + bRel,
        )
        firstStore.openLibrary(root.absolutePath, rescanIfNeeded = false)

        firstStore.selectSourceDocument(bRel)
        assertEquals(bRel, firstStore.selectedSourcePath)

        // 同一 config 目录新建 store 模拟重启（boot 会读 settings）：应恢复 B 而不是默认文档
        val secondStore = AppStore(config)
        secondStore.boot()
        assertEquals(bRel, secondStore.selectedSourcePath, "重启后应恢复上次选中的文档")
    }

    @Test
    fun `持久化的题库文档失效时回退到首篇可用文档`() {
        val config = File(tmp, "config-stale-${System.nanoTime()}")
        val root = File(tmp, "stale-lib-${System.nanoTime()}").apply { mkdirs() }
        val aRel = "knowledge-base/android/A.md"
        val bRel = "knowledge-base/android/B.md"
        listOf(aRel, bRel).forEach { rel ->
            File(root, rel).apply {
                parentFile.mkdirs()
                writeText("**Q1: ${rel} 题？**\n\n答案。", Charsets.UTF_8)
            }
        }
        val firstStore = AppStore(config)
        firstStore.settings = firstStore.settings.copy(
            libraryPath = root.absolutePath,
            sourceQuestionPaths = firstStore.settings.sourceQuestionPaths + aRel + bRel,
        )
        firstStore.openLibrary(root.absolutePath, rescanIfNeeded = false)
        firstStore.selectSourceDocument(bRel)

        // 关库后文档 B 被删除，再重启：应回退到 A
        File(root, bRel).delete()
        val secondStore = AppStore(config)
        secondStore.boot()
        assertEquals(aRel, secondStore.selectedSourcePath, "失效文档应回退到首篇可用文档")
    }

    @Test
    fun `题库左侧文档列表映射知识库并可切换`() {
        val config = File(tmp, "config-docs-${System.nanoTime()}")
        val store = AppStore(config)
        val root = File(tmp, "docs-lib-${System.nanoTime()}").apply { mkdirs() }
        File(root, SourceQuestions.TARGET_PATH).apply {
            parentFile.mkdirs()
            writeText("**Q1: 可解析的问题？**\n\n答案。", Charsets.UTF_8)
        }
        File(root, "knowledge-base/android/其他文档.md").apply {
            parentFile.mkdirs()
            writeText("# 其他文档", Charsets.UTF_8)
        }
        store.settings = store.settings.copy(libraryPath = root.absolutePath)
        store.openLibrary(root.absolutePath, rescanIfNeeded = false)

        assertTrue(store.knowledgeDocuments.contains(SourceQuestions.TARGET_PATH))
        assertTrue(store.knowledgeDocuments.contains("knowledge-base/android/其他文档.md"))
        store.selectSourceDocument("knowledge-base/android/其他文档.md")
        assertEquals("knowledge-base/android/其他文档.md", store.selectedSourcePath)
        assertTrue(store.sourceQuestions.isEmpty())
    }

    @Test
    fun `完成率分子分母与指标真实化`() {
        val (store, _) = buildStore()
        val m = store.metrics2()
        assertEquals(2, m.dueEvents30, "暂停卡不应计入到期分母")
        assertEquals(0, m.reviewed30)
        store.grade(FsrsEngine.Grade.GOOD)
        val m2 = store.metrics2()
        assertEquals(1, m2.reviewed30)
        assertEquals(0.5, m2.completionRate, 1e-9, "1 完成 / 2 到期")
        assertEquals(30, m2.daily.size)
        assertTrue(m2.daily.last().second >= 1, "今天应有复习记录")
    }

    @Test
    fun `暂停卡不进复习队列且可恢复`() {
        val (store, _) = buildStore()
        assertEquals(2, store.dueQueue.size)
        store.suspendCard("cardA", true)
        assertEquals(1, store.dueQueue.size)
        store.suspendCard("cardA", false)
        assertEquals(2, store.dueQueue.size)
    }

    @Test
    fun `上一题下一题只切换浏览位置不评分不移除卡片`() {
        val (store, _) = buildStore()
        val before = store.cards.map { it.id to it.fsrsJson }

        assertEquals("卡A", store.currentCard()?.front)
        assertTrue(store.nextReviewCard())
        assertEquals("卡B", store.currentCard()?.front)
        assertFalse(store.nextReviewCard())
        assertEquals(2, store.dueQueue.size)
        assertTrue(store.previousReviewCard())
        assertEquals("卡A", store.currentCard()?.front)
        assertEquals(before, store.cards.map { it.id to it.fsrsJson })
    }

    @Test
    fun `deckStats 按卡组聚合`() {
        val (store, _) = buildStore()
        val android = store.deckStats().single { it.deck == "Android" }
        assertEquals(2, android.total)
        assertEquals(0, android.suspended)
        assertEquals(2, android.due)
        val net = store.deckStats().single { it.deck == "网络" }
        assertEquals(1, net.suspended)
        assertEquals(0, net.due)
    }

    @Test
    fun `会话统计随评分累计`() {
        val (store, _) = buildStore()
        store.grade(FsrsEngine.Grade.GOOD)
        store.grade(FsrsEngine.Grade.AGAIN)
        val s = store.sessionSummary()
        assertEquals(2, s.count)
        assertEquals(1, s.dist["GOOD"])
        assertEquals(1, s.dist["AGAIN"])
    }

    @Test
    fun `文件监听_外部修改自动重载`() {
        val (store, root) = buildStore()
        val before = store.cards.size
        // 模拟第三方进程（agent/编辑器）改写 cards.md
        File(root, "atlas/cards.md").writeText(
            File(root, "atlas/cards.md").readText() +
                "\n\n## 卡D\n\n- deck: 面试题\n- source: 手动\n- id: cardD\n- fsrs: ${FsrsEngine.newCardJson()}\n",
            Charsets.UTF_8,
        )
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && store.cards.size == before) Thread.sleep(200)
        assertEquals(before + 1, store.cards.size, "≤3s 监听应重载新卡")
    }

    @Test
    fun `打开并编辑同源题库时保留旧版协作文件`() {
        val root = File(tmp, "legacy-library").apply { mkdirs() }
        val legacyFiles = listOf("atlas/questions.md", "atlas/inbox/pending.md", "atlas/outbox/task.md")
            .associateWith { path -> "# 历史文件：$path\n" }
        legacyFiles.forEach { (path, content) ->
            File(root, path).apply { parentFile.mkdirs(); writeText(content) }
        }
        val source = File(root, SourceQuestions.TARGET_PATH).apply {
            parentFile.mkdirs()
            writeText("# 同源题库\n\n**Q1: 原题？**\n\n原答案。\n")
        }
        val store = AppStore(File(tmp, "legacy-config"))
        store.openLibrary(root.absolutePath, rescanIfNeeded = false)
        assertTrue(store.createSourceQuestions(SourceQuestions.TARGET_PATH, listOf(SourceQuestions.Draft("新题？", "新答案。"))))

        assertTrue(source.readText().contains("**Q2: 新题？**"))
        assertEquals(listOf("原题？", "新题？"), store.sourceQuestions.map { it.question })
        legacyFiles.forEach { (path, content) -> assertEquals(content, File(root, path).readText()) }
    }
}
