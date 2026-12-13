package cn.zenoxs.tslmod.community

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

enum class ImageFormat(val mime: String, val ext: String) {
    PNG("image/png", "png"),
    JPEG("image/jpeg", "jpg"),
    WEBP("image/webp", "webp"),
}

/**
 * 发动态里选中的一张本地图：原图原样上传，客户端不重编码。
 * [modified] 与 [size] 一起进入 requestId 指纹：同一路径换了内容（大小相同）也会换新编号。
 */
data class PickedImage(val path: Path, val format: ImageFormat, val size: Long, val modified: Long = 0)

/**
 * 发动态的本地图片校验：格式按文件头判断（不看扩展名），数量 ≤ 9，单张 ≤ 30MB，
 * 整个请求体 ≤ 48MB（生产反向代理上限 50MB，留出余量）。
 */
object CommunityImages {
    const val MAX_IMAGES = 9
    const val MAX_IMAGE_BYTES = 30L * 1024 * 1024
    const val MAX_BODY_BYTES = 48L * 1024 * 1024
    const val MAX_CONTENT_CHARS = 2000
    const val RECENT_SCREENSHOTS = 12

    /** 选择框的扩展名过滤（只是方便挑选，真正的判断看文件头）。 */
    val DIALOG_PATTERNS = listOf("*.jpg", "*.jpeg", "*.png", "*.webp")

    sealed interface Check {
        data class Ok(val image: PickedImage) : Check
        data class Rejected(val reason: UiText) : Check
    }

    fun detect(header: ByteArray): ImageFormat? {
        fun at(i: Int) = if (i < header.size) header[i].toInt() and 0xff else -1
        return when {
            PNG_SIGNATURE.indices.all { at(it) == PNG_SIGNATURE[it] } -> ImageFormat.PNG
            at(0) == 0xff && at(1) == 0xd8 && at(2) == 0xff -> ImageFormat.JPEG
            ascii(header, 0, "RIFF") && ascii(header, 8, "WEBP") -> ImageFormat.WEBP
            else -> null
        }
    }

    /** 读文件头与大小，只做单张校验。读不了或不是支持的格式都算格式不支持。 */
    fun inspect(path: Path): Check {
        val size: Long
        val modified: Long
        val header = ByteArray(16)
        val read: Int
        try {
            if (!Files.isRegularFile(path)) return Check.Rejected(UiText.key(CommunityText.IMAGE_UNSUPPORTED))
            size = Files.size(path)
            modified = Files.getLastModifiedTime(path).toMillis()
            read = Files.newInputStream(path).use { it.readNBytes(header, 0, header.size) }
        } catch (_: IOException) {
            return Check.Rejected(UiText.key(CommunityText.IMAGE_UNSUPPORTED))
        } catch (_: SecurityException) {
            return Check.Rejected(UiText.key(CommunityText.IMAGE_UNSUPPORTED))
        }
        val format = detect(header.copyOf(read)) ?: return Check.Rejected(UiText.key(CommunityText.IMAGE_UNSUPPORTED))
        if (size > MAX_IMAGE_BYTES) return Check.Rejected(UiText.key(CommunityText.IMAGE_TOO_LARGE))
        return Check.Ok(PickedImage(path, format, size, modified))
    }

    /**
     * 把 [paths] 依次加入 [current]：已在列表里的同一文件跳过；超数量、超总量或单张不合格的不加入。
     * 返回新列表与第一个拒绝原因（给玩家看一条就够了）。
     */
    fun addAll(current: List<PickedImage>, paths: List<Path>, content: String): Pair<List<PickedImage>, UiText?> {
        val result = current.toMutableList()
        var problem: UiText? = null
        for (path in paths) {
            val normalized = path.toAbsolutePath().normalize()
            if (result.any { it.path == normalized }) continue
            if (result.size >= MAX_IMAGES) { problem = problem ?: UiText.key(CommunityText.IMAGE_TOO_MANY); break }
            when (val check = inspect(normalized)) {
                is Check.Rejected -> problem = problem ?: check.reason
                is Check.Ok -> {
                    if (estimateBodyBytes(content, result + check.image) > MAX_BODY_BYTES) {
                        problem = problem ?: UiText.key(CommunityText.IMAGE_TOTAL_TOO_LARGE)
                    } else {
                        result += check.image
                    }
                }
            }
        }
        return result to problem
    }

    /** 发布前的最终校验：没字没图、超数量、超总量。返回 null 表示可以发。 */
    fun validateDraft(content: String, images: List<PickedImage>): UiText? = when {
        content.isBlank() && images.isEmpty() -> UiText.key(CommunityText.COMPOSE_EMPTY)
        images.size > MAX_IMAGES -> UiText.key(CommunityText.IMAGE_TOO_MANY)
        images.any { it.size > MAX_IMAGE_BYTES } -> UiText.key(CommunityText.IMAGE_TOO_LARGE)
        estimateBodyBytes(content, images) > MAX_BODY_BYTES -> UiText.key(CommunityText.IMAGE_TOTAL_TOO_LARGE)
        else -> null
    }

    /** 发动态的请求体（契约 3.8）：v1 只发 `kind=moment`；图片字段名 `images`，文件名按序号与格式生成，不暴露本地路径。 */
    fun publishBody(content: String, images: List<PickedImage>, requestId: String, boundary: String = MultipartBody.randomBoundary()): MultipartBody {
        val builder = MultipartBody.Builder(boundary)
            .text("kind", "moment")
            .text("content", content)
            .text("requestId", requestId)
        images.forEachIndexed { i, image ->
            builder.file("images", "image-${i + 1}.${image.format.ext}", image.format.mime, image.path, image.size)
        }
        return builder.build()
    }

    fun estimateBodyBytes(content: String, images: List<PickedImage>) =
        publishBody(content, images, "p-0000000000000000000000", ESTIMATE_BOUNDARY).contentLength

    /** PNG 的 IHDR 宽高（解码前先看尺寸，拒绝超大图）；不是 PNG 返回 null。 */
    fun pngSize(header: ByteArray): Pair<Int, Int>? {
        if (header.size < 24 || detect(header) != ImageFormat.PNG || !ascii(header, 12, "IHDR")) return null
        fun int(i: Int) = ((header[i].toInt() and 0xff) shl 24) or ((header[i + 1].toInt() and 0xff) shl 16) or
            ((header[i + 2].toInt() and 0xff) shl 8) or (header[i + 3].toInt() and 0xff)
        val w = int(16); val h = int(20)
        return if (w > 0 && h > 0) w to h else null
    }

    /** 游戏 `screenshots` 目录里最近的 [limit] 张 PNG（按修改时间倒序）。目录不存在时返回空。 */
    fun recentScreenshots(dir: Path, limit: Int = RECENT_SCREENSHOTS): List<Path> {
        if (!Files.isDirectory(dir)) return emptyList()
        return try {
            Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().lowercase().endsWith(".png") }
                    .map { it to (runCatching { Files.getLastModifiedTime(it).toMillis() }.getOrDefault(0L)) }
                    .toList()
            }.sortedWith(compareByDescending<Pair<Path, Long>> { it.second }.thenByDescending { it.first.fileName.toString() })
                .take(limit).map { it.first }
        } catch (_: IOException) {
            emptyList()
        }
    }

    private val PNG_SIGNATURE = intArrayOf(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private const val ESTIMATE_BOUNDARY = "----TSLmodBoundaryEstimate00000000000"

    private fun ascii(bytes: ByteArray, offset: Int, text: String) =
        bytes.size >= offset + text.length && text.indices.all { bytes[offset + it].toInt() == text[it].code }
}
