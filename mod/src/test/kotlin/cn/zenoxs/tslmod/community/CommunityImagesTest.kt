package cn.zenoxs.tslmod.community

import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CommunityImagesTest {
    @TempDir
    lateinit var dir: Path

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52,
        0, 0, 0x07, 0x80.toByte(), 0, 0, 0x04, 0x38)
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 0, 16)
    private val webp = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)

    private fun file(name: String, header: ByteArray, size: Long = header.size.toLong()): Path {
        val path = dir.resolve(name)
        RandomAccessFile(path.toFile(), "rw").use { it.write(header); it.setLength(size) }
        return path
    }

    @Test
    fun `detects formats by header not by extension`() {
        assertEquals(ImageFormat.PNG, CommunityImages.detect(png))
        assertEquals(ImageFormat.JPEG, CommunityImages.detect(jpeg))
        assertEquals(ImageFormat.WEBP, CommunityImages.detect(webp))
        assertNull(CommunityImages.detect("GIF89a".toByteArray()))
        assertNull(CommunityImages.detect(byteArrayOf()))
        assertNull(CommunityImages.detect("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(Charsets.ISO_8859_1)))
        val disguised = file("photo.png", jpeg)
        assertEquals(ImageFormat.JPEG, (CommunityImages.inspect(disguised) as CommunityImages.Check.Ok).image.format)
        val text = file("notes.jpg", "hello".toByteArray())
        assertEquals(CommunityImages.Check.Rejected(UiText.key(CommunityText.IMAGE_UNSUPPORTED)), CommunityImages.inspect(text))
        assertEquals(CommunityImages.Check.Rejected(UiText.key(CommunityText.IMAGE_UNSUPPORTED)), CommunityImages.inspect(dir.resolve("missing.png")))
        assertEquals(CommunityImages.Check.Rejected(UiText.key(CommunityText.IMAGE_UNSUPPORTED)), CommunityImages.inspect(dir))
    }

    @Test
    fun `same path and size with new content yields a different fingerprint`() {
        val path = file("shot.png", png, 100)
        Files.setLastModifiedTime(path, FileTime.fromMillis(1_000_000))
        val before = (CommunityImages.inspect(path) as CommunityImages.Check.Ok).image
        Files.setLastModifiedTime(path, FileTime.fromMillis(2_000_000))
        val after = (CommunityImages.inspect(path) as CommunityImages.Check.Ok).image
        assertEquals(before.size, after.size)
        assertTrue(before != after, "requestId 指纹必须区分")
        var n = 0
        val key = SubmitKey { "p-generated${++n}" }
        assertTrue(key.idFor("x" to listOf(before)) != key.idFor("x" to listOf(after)))
    }

    @Test
    fun `single image size limit is 30MB`() {
        val exact = file("exact.png", png, CommunityImages.MAX_IMAGE_BYTES)
        assertTrue(CommunityImages.inspect(exact) is CommunityImages.Check.Ok)
        val big = file("big.png", png, CommunityImages.MAX_IMAGE_BYTES + 1)
        assertEquals(CommunityImages.Check.Rejected(UiText.key(CommunityText.IMAGE_TOO_LARGE)), CommunityImages.inspect(big))
    }

    @Test
    fun `adding images enforces count and total body limits and skips duplicates`() {
        val small = (1..10).map { file("s$it.png", png, 1024) }
        val (nine, tooMany) = CommunityImages.addAll(emptyList(), small, "正文")
        assertEquals(9, nine.size)
        assertEquals(UiText.key(CommunityText.IMAGE_TOO_MANY), tooMany)
        val (same, none) = CommunityImages.addAll(nine.take(2), listOf(small[0], small[1]), "")
        assertEquals(2, same.size); assertNull(none)

        // 两张 20MB + 一张 9MB 超过 48MB 总量：第三张被拒，前两张保留
        val a = file("a.jpg", jpeg, 20L * 1024 * 1024)
        val b = file("b.webp", webp, 20L * 1024 * 1024)
        val c = file("c.png", png, 9L * 1024 * 1024)
        val (kept, total) = CommunityImages.addAll(emptyList(), listOf(a, b, c), "")
        assertEquals(listOf(a, b), kept.map { it.path })
        assertEquals(UiText.key(CommunityText.IMAGE_TOTAL_TOO_LARGE), total)
        // 第一条拒绝原因优先：先是格式不支持
        val bad = file("bad.gif", "GIF89a".toByteArray())
        val (_, first) = CommunityImages.addAll(emptyList(), listOf(bad, a, b, c), "")
        assertEquals(UiText.key(CommunityText.IMAGE_UNSUPPORTED), first)
    }

    @Test
    fun `draft validation`() {
        assertEquals(UiText.key(CommunityText.COMPOSE_EMPTY), CommunityImages.validateDraft("  \n ", emptyList()))
        assertNull(CommunityImages.validateDraft("hi", emptyList()))
        val one = PickedImage(file("x.png", png, 100), ImageFormat.PNG, 100)
        assertNull(CommunityImages.validateDraft("", listOf(one)))
        assertEquals(UiText.key(CommunityText.IMAGE_TOO_MANY), CommunityImages.validateDraft("", List(10) { one }))
        val huge = one.copy(size = CommunityImages.MAX_IMAGE_BYTES + 1)
        assertEquals(UiText.key(CommunityText.IMAGE_TOO_LARGE), CommunityImages.validateDraft("", listOf(huge)))
        val heavy = one.copy(size = 25L * 1024 * 1024)
        assertEquals(UiText.key(CommunityText.IMAGE_TOTAL_TOO_LARGE), CommunityImages.validateDraft("", listOf(heavy, heavy)))
    }

    @Test
    fun `png header size`() {
        assertEquals(1920 to 1080, CommunityImages.pngSize(png))
        assertNull(CommunityImages.pngSize(jpeg))
        assertNull(CommunityImages.pngSize(png.copyOf(20)))
    }

    @Test
    fun `recent screenshots lists newest pngs only`() {
        val shots = dir.resolve("screenshots")
        Files.createDirectories(shots)
        val files = (1..15).map { i ->
            shots.resolve("2026-12-${"%02d".format(i)}_00.00.00.png").also {
                Files.write(it, png)
                Files.setLastModifiedTime(it, FileTime.fromMillis(1_000_000L * i))
            }
        }
        Files.write(shots.resolve("notes.txt"), byteArrayOf(1))
        Files.createDirectories(shots.resolve("folder.png"))
        val recent = CommunityImages.recentScreenshots(shots)
        assertEquals(12, recent.size)
        assertEquals(files.reversed().take(12), recent)
        assertTrue(CommunityImages.recentScreenshots(dir.resolve("absent")).isEmpty())
    }

    @Test
    fun `publish body uses moment kind, images field and generated file names`() {
        val a = PickedImage(file("我的截图 \"1\".png", png), ImageFormat.PNG, png.size.toLong())
        val b = PickedImage(file("photo.jpeg", jpeg), ImageFormat.JPEG, jpeg.size.toLong())
        val body = CommunityImages.publishBody("游戏里的截图", listOf(a, b), "p-abcdefghijklmnop", "XyZboundary")
        assertEquals("multipart/form-data; boundary=XyZboundary", body.contentType)
        val bytes = body.toByteArray()
        assertEquals(body.contentLength, bytes.size.toLong())
        val text = String(bytes, Charsets.ISO_8859_1)
        val utf8 = String(bytes, Charsets.UTF_8)
        assertTrue(utf8.startsWith("--XyZboundary\r\nContent-Disposition: form-data; name=\"kind\"\r\n\r\nmoment\r\n"))
        assertTrue(utf8.contains("--XyZboundary\r\nContent-Disposition: form-data; name=\"content\"\r\n\r\n游戏里的截图\r\n"))
        assertTrue(utf8.contains("name=\"requestId\"\r\n\r\np-abcdefghijklmnop\r\n"))
        assertTrue(text.contains("Content-Disposition: form-data; name=\"images\"; filename=\"image-1.png\"\r\nContent-Type: image/png\r\n\r\n"))
        assertTrue(text.contains("Content-Disposition: form-data; name=\"images\"; filename=\"image-2.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n"))
        assertTrue(text.endsWith("\r\n--XyZboundary--\r\n"))
        assertFalse(utf8.contains("我的截图"), "不上传本地文件名")
        assertFalse(utf8.contains(dir.toString()), "不上传本地路径")
        assertFalse(utf8.contains("title"), "动态不能带标题")
        // 原图原样嵌入
        val start = text.indexOf("image/png\r\n\r\n") + "image/png\r\n\r\n".length
        assertArrayEquals(png, bytes.copyOfRange(start, start + png.size))
        assertEquals(5, Regex("--XyZboundary\r\n").findAll(text).count(), "kind、content、requestId 与两张图")
    }
}
