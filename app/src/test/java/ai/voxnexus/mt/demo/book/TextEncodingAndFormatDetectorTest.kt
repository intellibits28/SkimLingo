package ai.voxnexus.mt.demo.book

import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class TextEncodingAndFormatDetectorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun decodesUtf8WithAndWithoutBom() {
        val sample = "Hello \u2014 world.\n\nSecond line."
        val noBom = sample.toByteArray(StandardCharsets.UTF_8)
        val resNoBom = TextEncodingDetector.detectAndDecode(noBom)
        assertTrue(resNoBom is EncodingDetectionResult.Decoded)
        val decNoBom = resNoBom as EncodingDetectionResult.Decoded
        assertEquals(sample, decNoBom.text)
        assertEquals("UTF-8", decNoBom.charsetName)
        assertFalse(decNoBom.hadBom)
        assertFalse(decNoBom.isFallback)

        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + noBom
        val resBom = TextEncodingDetector.detectAndDecode(withBom)
        assertTrue(resBom is EncodingDetectionResult.Decoded)
        val decBom = resBom as EncodingDetectionResult.Decoded
        assertEquals(sample, decBom.text)
        assertEquals("UTF-8", decBom.charsetName)
        assertTrue(decBom.hadBom)
        assertFalse(decBom.isFallback)
    }

    @Test
    fun decodesUtf16BomFallbacks() {
        val sample = "Chapter 1\n\nHello world."
        val leBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + sample.toByteArray(StandardCharsets.UTF_16LE)
        val resLe = TextEncodingDetector.detectAndDecode(leBom) as EncodingDetectionResult.Decoded
        assertEquals("UTF-16LE", resLe.charsetName)
        assertTrue(resLe.hadBom)
        assertTrue(resLe.isFallback)
        assertEquals(sample, resLe.text)

        val beBom = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + sample.toByteArray(StandardCharsets.UTF_16BE)
        val resBe = TextEncodingDetector.detectAndDecode(beBom) as EncodingDetectionResult.Decoded
        assertEquals("UTF-16BE", resBe.charsetName)
        assertTrue(resBe.hadBom)
        assertTrue(resBe.isFallback)
        assertEquals(sample, resBe.text)
    }

    @Test
    fun decodesWindows1252FallbackAndReportsIt() {
        val sample = "\u201CHello,\u201D she said \u2014 let\u2019s visit the caf\u00e9."
        val cp1252 = Charset.forName("windows-1252")
        val bytes = sample.toByteArray(cp1252)

        val result = TextEncodingDetector.detectAndDecode(bytes)
        assertTrue("Expected Decoded for CP1252, got $result", result is EncodingDetectionResult.Decoded)
        val decoded = result as EncodingDetectionResult.Decoded
        assertEquals("windows-1252", decoded.charsetName)
        assertTrue(decoded.isFallback)
        assertEquals(sample, decoded.text)
    }

    @Test
    fun decodesGb18030AndShiftJisFallbacks() {
        val chineseSample = "\u7b2c\u4e00\u7ae0\n\n\u8fd9\u662f\u4e00\u4e2a\u6d4b\u8bd5\u6bb5\u843d\u3002"
        val gbBytes = chineseSample.toByteArray(Charset.forName("GB18030"))
        val gbRes = TextEncodingDetector.detectAndDecode(gbBytes)
        assertTrue("Expected Decoded for GB18030, got $gbRes", gbRes is EncodingDetectionResult.Decoded)
        val gbDec = gbRes as EncodingDetectionResult.Decoded
        assertEquals("GB18030", gbDec.charsetName)
        assertTrue(gbDec.isFallback)
        assertEquals(chineseSample, gbDec.text)

        val japaneseSample = "\u3053\u308c\u306f\u65e5\u672c\u8a9e\u306e\u30c6\u30b9\u30c8\u3067\u3059\u3002"
        val sjisBytes = japaneseSample.toByteArray(Charset.forName("Shift_JIS"))
        val sjisRes = TextEncodingDetector.detectAndDecode(sjisBytes)
        assertTrue("Expected Decoded for Shift_JIS, got $sjisRes", sjisRes is EncodingDetectionResult.Decoded)
        val sjisDec = sjisRes as EncodingDetectionResult.Decoded
        assertEquals("Shift_JIS", sjisDec.charsetName)
        assertTrue(sjisDec.isFallback)
        assertEquals(japaneseSample, sjisDec.text)
    }

    @Test
    fun rejectsBinaryEmptyAndUncertainBytesWithoutMojibake() {
        assertEquals(EncodingDetectionResult.Empty, TextEncodingDetector.detectAndDecode(ByteArray(0)))
        assertEquals(
            EncodingDetectionResult.Empty,
            TextEncodingDetector.detectAndDecode("   \n\t  ".toByteArray(StandardCharsets.UTF_8)),
        )

        val binary = byteArrayOf(0x41, 0x42, 0x00, 0x43, 0x44)
        assertTrue(TextEncodingDetector.detectAndDecode(binary) is EncodingDetectionResult.Uncertain)

        // Random high-byte garbage (long run of invalid/non-Latin bytes) should fail closed as Uncertain
        val garbage = byteArrayOf(
            0x81.toByte(), 0x8F.toByte(), 0x90.toByte(), 0x9D.toByte(),
            0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0x9F.toByte(),
        )
        assertTrue(TextEncodingDetector.detectAndDecode(garbage) is EncodingDetectionResult.Uncertain)
    }

    @Test
    fun resolvesFormatByExtensionAndContentSniff() {
        assertEquals(BookFormat.EPUB, BookFormatDetector.detectFromExtensionAndMagic("book.epub", ByteArray(0)))
        assertEquals(BookFormat.MARKDOWN, BookFormatDetector.detectFromExtensionAndMagic("notes.md", ByteArray(0)))
        assertEquals(BookFormat.TEXT, BookFormatDetector.detectFromExtensionAndMagic("article.txt", ByteArray(0)))

        val plainTxt = "Chapter 1\n\nJust a regular plain text paragraph with no markdown."
        assertEquals(BookFormat.TEXT, BookFormatDetector.resolveTextFormat("article.txt", plainTxt))

        val mdInTxt = "# Title\n\nRead [the guide](https://example.com) and run `make`.\n"
        assertEquals(BookFormat.MARKDOWN, BookFormatDetector.resolveTextFormat("copied.txt", mdInTxt))

        val zipHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        assertEquals(BookFormat.EPUB, BookFormatDetector.detectFromExtensionAndMagic("download", zipHeader))
    }

    @Test
    fun importerRejectsEmptyAndUnreadableFilesCleanly() {
        val importer = BookWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )

        val emptyRes = importer.importStream({ ByteArray(0).inputStream() }, "empty.txt")
        assertTrue(emptyRes is BookIntakeResult.Rejected)
        assertEquals(EpubValidationErrorCode.EMPTY_FILE, (emptyRes as BookIntakeResult.Rejected).issue.code)

        val binaryRes = importer.importStream(
            { byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x7F).inputStream() },
            "corrupt.txt",
        )
        assertTrue(binaryRes is BookIntakeResult.Rejected)
        assertEquals(
            EpubValidationErrorCode.UNREADABLE_ENCODING,
            (binaryRes as BookIntakeResult.Rejected).issue.code,
        )
    }
}
