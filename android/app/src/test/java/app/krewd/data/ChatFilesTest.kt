package app.krewd.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as the web's chatFiles.test.ts. */
class ChatFilesTest {
    @Test fun `a file by its name`() {
        listOf(
            Triple("krewd-0.71.0.apk", FileKind.App, "APK"), Triple("Shot.PNG", FileKind.Picture, "PNG"), Triple("week.md", FileKind.Text, "MD"),
            Triple("report.pdf", FileKind.Pdf, "PDF"), Triple("page.html", FileKind.Page, "HTML"), Triple("costs.xlsx", FileKind.Table, "XLSX"),
            Triple("film.mp4", FileKind.Video, "MP4"), Triple("voice.mp3", FileKind.Sound, "MP3"), Triple("source.tar.gz", FileKind.Archive, "GZ"),
            Triple("part.step", FileKind.Other, "STEP"), Triple("Makefile", FileKind.Other, "File"), Triple(".hidden", FileKind.Other, "File"),
            Triple("v1.2 notes", FileKind.Other, "File"),
        ).forEach { (name, kind, type) -> assertEquals(name, kind to type, FileKind.of(name) to typeName(name)) }
    }

    @Test fun `a tile keeps the shape of its picture, within reason`() {
        assertEquals(0.5f, tileShape(1000, 500), 0f)
        assertEquals(1.8f, tileShape(1080, 9000), 0f)
        assertEquals(0.45f, tileShape(4000, 100), 0f)
        assertEquals(1f, tileShape(0, 0), 0f)
        assertEquals(listOf(0.5625f, 1.3f, 1.25f, 1f), listOf("a.mp4", "a.pdf", "a.html", "a.zip").map { tileShape(0, 0, it) })
        assertEquals(listOf(true, true, true, false, false), listOf("a.png", "a.mp4", "a.html", "a.md", "a.mp3").map(::hasPicture))
    }

    @Test fun `how many`() {
        assertEquals(listOf("1 file", "12 files", "the newest 500 of 730 files"), listOf(countWords(1, 1), countWords(12, 12), countWords(500, 730)))
    }
}
