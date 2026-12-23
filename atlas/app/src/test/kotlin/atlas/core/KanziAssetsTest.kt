package atlas.core

import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KanziAssetsTest {
    private fun fakeAdb(dir: java.io.File, failPush: Boolean = false) {
        dir.resolve("adb").apply {
            writeText("""#!/bin/sh
printf '%s\n' "${'$'}*" >> "${'$'}ADB_CALLS"
case "${'$'}*" in
  'shell id -u') echo 0 ;;
  'shell pm path com.yadea.launcher') echo package:/fake/launcher.apk ;;
  'shell mktemp -d /data/local/tmp/atlas-kanzi.XXXXXX') echo /data/local/tmp/atlas-kanzi.test ;;
esac
${if (failPush) "[ \"\u00241\" != push ] || exit 1" else ":"}
""")
            setExecutable(true)
        }
    }

    @Test
    fun pushSelectsOnlyResourceFilesAndHandlesSpecialPaths() {
        val root = Files.createTempDirectory("kanzi test").toFile()
        val resources = root.resolve("files ' and spaces").apply { mkdir() }
        listOf("scene.kzb", "javaIF.xml", "options.cfg", "ignore.txt").forEach { resources.resolve(it).writeText("test") }
        val log = root.resolve("calls")
        fakeAdb(root)
        val process = ProcessBuilder("bash", "-c", KanziAssets.push(KanziAssets.selectFiles(listOf(resources))))
            .redirectErrorStream(true).apply {
                environment()["PATH"] = "${root.absolutePath}:" + environment()["PATH"]
                environment()["ADB_CALLS"] = log.absolutePath
            }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        val calls = log.readLines()
        assertEquals(3, calls.count { it.startsWith("push ") })
        assertTrue(calls.any { "scene.kzb" in it })
        assertTrue(calls.any { "javaIF.xml" in it })
        assertTrue(calls.any { "options.cfg" in it })
        assertFalse(calls.any { "ignore.txt" in it })
        assertTrue(calls.indexOf("shell am force-stop com.yadea.launcher") < calls.indexOfFirst { it.startsWith("shell am start ") })
        assertTrue(calls.any { it.startsWith("shell am start ") })
        assertFalse(calls.contains("reboot"))
        root.deleteRecursively()
    }

    @Test
    fun emptyDirectoryFailsBeforeAdb() {
        val dir = Files.createTempDirectory("kanzi empty").toFile()
        val process = ProcessBuilder("bash", "-c", KanziAssets.push(KanziAssets.selectFiles(listOf(dir)))).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(1, process.waitFor(), output)
        assertTrue(output.contains("没有可推送的资源文件"))
        dir.deleteRecursively()
    }

    @Test
    fun restoreStopsWhenAdbIsNotRoot() {
        val dir = Files.createTempDirectory("kanzi no root").toFile()
        val log = dir.resolve("calls")
        dir.resolve("adb").apply {
            writeText("#!/bin/sh\nprintf '%s\\n' \"\$*\" >> \"\$ADB_CALLS\"\nif [ \"\$*\" = 'shell id -u' ]; then echo 2000; fi\n")
            setExecutable(true)
        }
        val process = ProcessBuilder("bash", "-c", KanziAssets.restore).redirectErrorStream(true).apply {
            environment()["PATH"] = "${dir.absolutePath}:" + environment()["PATH"]
            environment()["ADB_CALLS"] = log.absolutePath
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(1, process.waitFor(), output)
        assertTrue(output.contains("设备不支持 adb root"))
        assertFalse(log.readText().contains("rm -rf"))
        assertFalse(log.readText().contains("force-stop"))
        dir.deleteRecursively()
    }

    @Test
    fun restoreClearsOnlyLauncherCacheAfterStoppingLauncher() {
        val dir = Files.createTempDirectory("kanzi restore").toFile()
        val log = dir.resolve("calls")
        dir.resolve("adb").apply {
            writeText("#!/bin/sh\nprintf '%s\\n' \"\$*\" >> \"\$ADB_CALLS\"\nif [ \"\$*\" = 'shell id -u' ]; then echo 0; fi\n")
            setExecutable(true)
        }
        val process = ProcessBuilder("bash", "-c", KanziAssets.restore).redirectErrorStream(true).apply {
            environment()["PATH"] = "${dir.absolutePath}:" + environment()["PATH"]
            environment()["ADB_CALLS"] = log.absolutePath
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        val calls = log.readLines()
        assertEquals("shell am force-stop com.yadea.launcher", calls[calls.lastIndex - 2])
        assertEquals("shell cd ${KanziAssets.CACHE} && rm -rf -- ./* ./.[!.]* ./..?* && sync", calls[calls.lastIndex - 1])
        assertTrue(calls.last().startsWith("shell am start "))
        assertFalse(calls.contains("reboot"))
        dir.deleteRecursively()
    }

    @Test
    fun selectedKzbDoesNotIncludeUnselectedAdjacentFiles() {
        val dir = Files.createTempDirectory("kanzi files").toFile()
        val selected = dir.resolve("pet.kzb").apply { writeText("kzb") }
        dir.resolve("other.kzb").writeText("other")
        dir.resolve("javaIF.xml").writeText("xml")
        assertEquals(listOf(selected), KanziAssets.selectFiles(listOf(selected)))
        dir.deleteRecursively()
    }

    @Test
    fun failedPushDoesNotReboot() {
        val dir = Files.createTempDirectory("kanzi failed").toFile()
        val file = dir.resolve("pet.kzb").apply { writeText("kzb") }
        val log = dir.resolve("calls")
        fakeAdb(dir, failPush = true)
        val process = ProcessBuilder("bash", "-c", KanziAssets.push(listOf(file))).redirectErrorStream(true).apply {
            environment()["PATH"] = "${dir.absolutePath}:" + environment()["PATH"]
            environment()["ADB_CALLS"] = log.absolutePath
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(1, process.waitFor(), output)
        assertFalse(log.readLines().any { it.startsWith("shell am ") || it == "reboot" })
        dir.deleteRecursively()
    }

    @Test
    fun failedPreparationDoesNotStopOrStartLauncher() {
        val dir = Files.createTempDirectory("kanzi preparation failed").toFile()
        val file = dir.resolve("pet.kzb").apply { writeText("kzb") }
        val log = dir.resolve("calls")
        dir.resolve("adb").apply {
            writeText("""#!/bin/sh
printf '%s\n' "${'$'}*" >> "${'$'}ADB_CALLS"
case "${'$'}*" in
  'shell id -u') echo 0 ;;
  'shell pm path com.yadea.launcher') echo package:/fake/launcher.apk ;;
  'shell mktemp -d /data/local/tmp/atlas-kanzi.XXXXXX') echo /data/local/tmp/atlas-kanzi.test ;;
  'shell sh -s '*) exit 1 ;;
esac
""")
            setExecutable(true)
        }
        val process = ProcessBuilder("bash", "-c", KanziAssets.push(listOf(file))).redirectErrorStream(true).apply {
            environment()["PATH"] = "${dir.absolutePath}:" + environment()["PATH"]
            environment()["ADB_CALLS"] = log.absolutePath
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor() != 0, output)
        assertFalse(log.readLines().any { it.startsWith("shell am ") })
        dir.deleteRecursively()
    }

    @Test
    fun prepareExtractsMissingAssetsAndKeepsSelectedAndCachedFiles() {
        val root = Files.createTempDirectory("kanzi prepare").toFile()
        val stage = root.resolve("stage").apply { mkdir() }
        stage.resolve("input").mkdir(); stage.resolve("base").mkdir()
        stage.resolve("input/pet.kzb").writeText("new pet")
        val cache = root.resolve("cache").apply { mkdir() }
        cache.resolve("anim.kzb").writeText("existing animation")
        val apk = root.resolve("launcher.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            mapOf("servicemain.kzb.cfg" to "pet.kzb\nanim.kzb\nmain.kzb\n", "pet.kzb" to "old pet",
                "anim.kzb" to "old animation", "main.kzb" to "main", "application.cfg" to "config",
                "javaIF.xml" to "xml").forEach { (name, body) ->
                zip.putNextEntry(ZipEntry("assets/$name")); zip.write(body.toByteArray()); zip.closeEntry()
            }
        }
        val prepare = ProcessBuilder("sh", "-c", KanziAssets.prepareRemote, "prepare", stage.path, apk.path, cache.path)
            .redirectErrorStream(true).start()
        val output = prepare.inputStream.bufferedReader().readText()
        assertEquals(0, prepare.waitFor(), output)
        assertEquals("main", stage.resolve("base/main.kzb").readText())
        assertEquals("config", stage.resolve("base/application.cfg").readText())
        assertEquals("xml", stage.resolve("base/javaIF.xml").readText())
        assertFalse(stage.resolve("base/pet.kzb").exists())
        assertFalse(stage.resolve("base/anim.kzb").exists())
        val publish = ProcessBuilder("sh", "-c", KanziAssets.publishRemote, "publish", stage.path, cache.path)
            .redirectErrorStream(true).start()
        val publishOutput = publish.inputStream.bufferedReader().readText()
        assertEquals(0, publish.waitFor(), publishOutput)
        assertEquals("new pet", cache.resolve("pet.kzb").readText())
        assertEquals("existing animation", cache.resolve("anim.kzb").readText())
        assertEquals("main", cache.resolve("main.kzb").readText())
        root.deleteRecursively()
    }

    @Test
    fun prepareFailsWhenRequiredAssetMissingWithoutChangingCache() {
        val root = Files.createTempDirectory("kanzi missing").toFile()
        val stage = root.resolve("stage").apply { mkdir() }
        stage.resolve("input").mkdir(); stage.resolve("base").mkdir()
        stage.resolve("input/pet.kzb").writeText("new pet")
        val cache = root.resolve("cache").apply { mkdir() }
        val apk = root.resolve("launcher.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("assets/servicemain.kzb.cfg"))
            zip.write("pet.kzb\nmissing.kzb\n".toByteArray()); zip.closeEntry()
        }
        val process = ProcessBuilder("sh", "-c", KanziAssets.prepareRemote, "prepare", stage.path, apk.path, cache.path)
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor() != 0, output)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        root.deleteRecursively()
    }
}
