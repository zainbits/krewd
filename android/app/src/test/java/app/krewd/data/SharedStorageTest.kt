package app.krewd.data

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat

class SharedStorageTest {
    private val root = Files.createTempDirectory("krewd-storage").toFile()
    private val files = SharedStorage(root)
    private val data = "hello".toByteArray()
    private val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))

    @After fun cleanup() {
        Files.deleteIfExists(root.resolve("link").toPath())
        root.deleteRecursively()
    }

    @Test fun organize() {
        files.mkdir("Documents/Archive")
        files.put("Download/a", 5, hash) { it.write(data) }
        assertTrue(files.list("Download", 0).contains("\"name\":\"a\""))
        assertTrue(files.list("Download", 1).isEmpty())
        files.move("Download/a", "Documents/Archive/a")
        val target = root.resolve("Documents/Archive/a")
        assertArrayEquals(data, target.readBytes())
        assertTrue(runCatching { files.put("Documents/Archive/a", 5, hash) { it.write(data) } }.isFailure)
        root.resolve("Download/b").writeText("other")
        assertTrue(runCatching { files.move("Download/b", "Documents/Archive/a") }.isFailure)
        assertArrayEquals(data, target.readBytes())
        assertTrue(root.resolve("Download/b").exists())
    }

    @Test fun rejectUnsafePaths() {
        Files.createSymbolicLink(root.resolve("link").toPath(), requireNotNull(root.parentFile).toPath())
        for (path in listOf("..", "/tmp", "a/../b", "Android/data", "android", "link/x", "a//b", ".")) {
            assertTrue(path, runCatching { files.mkdir(path) }.isFailure)
        }
        Files.delete(root.resolve("link").toPath())
    }

    @Test fun discardIncompleteOrCorruptTransfers() {
        for (bytes in listOf("bad", "other")) {
            assertTrue(runCatching { files.put("a", 5, hash) { it.write(bytes.toByteArray()) } }.isFailure)
            assertTrue(root.listFiles()!!.isEmpty())
        }
    }
}
